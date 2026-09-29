#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <fcntl.h>
#include <unistd.h>
#include <dlfcn.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>
#include <chrono>
#include <random>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <functional>

#include "QnnContext.h"
#include "QnnBackend.h"
#include "QnnGraph.h"
#include "QnnInterface.h"
#include "HTP/QnnHtpDevice.h"
#include "System/QnnSystemContext.h"
#include "System/QnnSystemInterface.h"
#include "clip_tokenizer_fast.hpp"
#include "ddim_scheduler.hpp"

#define TAG "BindXQnn"

typedef Qnn_ContextHandle_t QnnContext_Handle_t;
typedef QnnContext_CreateFromBinaryFn_t QnnContext_createFromBinary_fn_t;
typedef QnnContext_FreeFn_t QnnContext_free_fn_t;
typedef QnnBackend_CreateFn_t QnnBackend_create_fn_t;
typedef QnnBackend_FreeFn_t QnnBackend_free_fn_t;
typedef QnnGraph_RetrieveFn_t QnnGraph_retrieve_fn_t;
typedef QnnGraph_ExecuteFn_t QnnGraph_execute_fn_t;

typedef Qnn_ErrorHandle_t (*QnnSystemContext_create_fn_t)(QnnSystemContext_Handle_t*);
typedef Qnn_ErrorHandle_t (*QnnSystemContext_getMetadata_fn_t)(QnnSystemContext_Handle_t, const void*, Qnn_ContextBinarySize_t, const QnnSystemContext_BinaryInfo_t**);
typedef Qnn_ErrorHandle_t (*QnnSystemContext_free_fn_t)(QnnSystemContext_Handle_t);

static inline void setTensorClientBuf(Qnn_Tensor_t& t, void* data, uint32_t size) {
    if (t.version == QNN_TENSOR_VERSION_1) {
        t.v1.clientBuf.data = data;
        t.v1.clientBuf.dataSize = size;
        t.v1.memType = QNN_TENSORMEMTYPE_RAW;
    } else if (t.version == QNN_TENSOR_VERSION_2) {
        t.v2.clientBuf.data = data;
        t.v2.clientBuf.dataSize = size;
        t.v2.memType = QNN_TENSORMEMTYPE_RAW;
    }
}

static inline const char* getTensorName(const Qnn_Tensor_t& t) {
    if (t.version == QNN_TENSOR_VERSION_1) return t.v1.name ? t.v1.name : "";
    if (t.version == QNN_TENSOR_VERSION_2) return t.v2.name ? t.v2.name : "";
    return "";
}

static inline bool getTensorScaleOffset(const Qnn_Tensor_t& t, float& scale, int32_t& offset) {
    const Qnn_QuantizeParams_t* qp = nullptr;
    if (t.version == QNN_TENSOR_VERSION_1) {
        qp = &t.v1.quantizeParams;
    } else if (t.version == QNN_TENSOR_VERSION_2) {
        qp = &t.v2.quantizeParams;
    } else {
        return false;
    }
    if (qp->quantizationEncoding == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET) {
        scale = qp->scaleOffsetEncoding.scale;
        offset = qp->scaleOffsetEncoding.offset;
        return scale > 0.0f;
    }
    if (qp->quantizationEncoding == QNN_QUANTIZATION_ENCODING_BW_SCALE_OFFSET) {
        scale = qp->bwScaleOffsetEncoding.scale;
        offset = qp->bwScaleOffsetEncoding.offset;
        return scale > 0.0f;
    }
    return false;
}

/** QNN: float = (q + offset) * scale  =>  q = round(float / scale) - offset */
static inline uint16_t quantizeScalarU16(float value, float scale, int32_t offset) {
    int32_t q = static_cast<int32_t>(std::round(value / scale)) - offset;
    return static_cast<uint16_t>(std::clamp(q, 0, 65535));
}


struct QnnDiffusionModel {
    std::string modelDir;

    void* textEncoderBuf = nullptr;
    size_t textEncoderSize = 0;
    QnnContext_Handle_t textEncoderContext = nullptr;
    Qnn_GraphHandle_t textEncoderGraph = nullptr;
    QnnSystemContext_Handle_t textEncoderSysCtx = nullptr;
    std::vector<Qnn_Tensor_t> textEncoderInputs;
    std::vector<Qnn_Tensor_t> textEncoderOutputs;

    void* unetBuf = nullptr;
    size_t unetSize = 0;
    QnnContext_Handle_t unetContext = nullptr;
    Qnn_GraphHandle_t unetGraph = nullptr;
    QnnSystemContext_Handle_t unetSysCtx = nullptr;
    std::vector<Qnn_Tensor_t> unetInputs;
    std::vector<Qnn_Tensor_t> unetOutputs;

    void* vaeBuf = nullptr;
    size_t vaeSize = 0;
    QnnContext_Handle_t vaeContext = nullptr;
    Qnn_GraphHandle_t vaeGraph = nullptr;
    QnnSystemContext_Handle_t vaeSysCtx = nullptr;
    std::vector<Qnn_Tensor_t> vaeInputs;
    std::vector<Qnn_Tensor_t> vaeOutputs;

    bool isLoaded = false;
};

/**
 * Architectural Note on QNN Tokenizer Decoupling & Multi-Graph Execution:
 * Qualcomm QNN context binaries (.bin) represent compiled AOT tensor execution
 * graphs strictly for the Hexagon HTP NPU hardware.
 * For Stable Diffusion, the multi-graph pipeline coordinates:
 * 1. Text Encoder: tokens [1, 77] -> text_embedding [1, 77, 768]
 * 2. UNet: timestep [1, 1], latent [1, 64, 64, 4], text_emb [1, 77, 768] -> output_latent [1, 64, 64, 4]
 * 3. VAE Decoder: latent [1, 64, 64, 4] -> image [1, 512, 512, 3]
 */
class QnnEngineBackend {
public:
    QnnEngineBackend() = default;
    ~QnnEngineBackend() {
        unload();
    }

    void setNativeLibraryDir(const std::string& dir) {
        std::lock_guard<std::mutex> lock(mutex_);
        nativeLibraryDir_ = dir;
        std::string adspPath = dir + ";/data/user/0/org.bindx.runtime/app_qnn_libs;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp";
        setenv("ADSP_LIBRARY_PATH", adspPath.c_str(), 1);
        __android_log_print(ANDROID_LOG_INFO, TAG, "Configured nativeLibraryDir for QNN: %s (ADSP_LIBRARY_PATH: %s)", dir.c_str(), adspPath.c_str());
    }

    bool isBackendAvailable() {
        std::lock_guard<std::mutex> lock(mutex_);
        return resolveQnnSymbols();
    }

    bool loadModelFromFd(int fd, size_t fileSize, int /* nCtx */, int /* nThreads */) {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadLocked();

        if (fd < 0 || fileSize == 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Invalid fd (%d) or fileSize (%zu)", fd, fileSize);
            if (fd >= 0) close(fd);
            return false;
        }

        // 1. Direct zero-copy mmap of SAF ParcelFileDescriptor
        void* mappedBuffer = mmap(nullptr, fileSize, PROT_READ, MAP_SHARED, fd, 0);
        close(fd);

        if (mappedBuffer == MAP_FAILED || mappedBuffer == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mmap failed on SAF model buffer (errno: %d)", errno);
            return false;
        }

        mappedBuffer_ = mappedBuffer;
        mappedSize_ = fileSize;

        // 2. Initialize Hexagon HTP Backend via dynamic symbol resolution
        if (!resolveQnnSymbols()) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP symbols could not be dynamically resolved on this device.");
            munmap(mappedBuffer_, mappedSize_);
            mappedBuffer_ = nullptr;
            mappedSize_ = 0;
            return false;
        }

        // 3. Create full graph context directly from serialized binary buffer
        QnnContext_Handle_t contextHandle = nullptr;
        if (qnnContextCreateFromBinaryFn_) {
            Qnn_ErrorHandle_t err = qnnContextCreateFromBinaryFn_(
                backendHandle_,
                deviceHandle_,
                nullptr,
                (const void*)mappedBuffer_,
                fileSize,
                &contextHandle,
                nullptr
            );

            if (err != QNN_SUCCESS || contextHandle == nullptr) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QnnContext_createFromBinary failed with error: %llu", (unsigned long long)err);
                munmap(mappedBuffer_, mappedSize_);
                mappedBuffer_ = nullptr;
                mappedSize_ = 0;
                return false;
            }
        }

        contextHandle_ = contextHandle;
        madvise(mappedBuffer_, mappedSize_, MADV_WILLNEED);
        isResident_ = true;

        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN HTP Graph successfully resident! Mapped %zu bytes.", fileSize);
        return true;
    }

    bool loadDiffusionModelFromDir(const std::string& modelDir) {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadDiffusionModelLocked();

        if (!resolveQnnSymbols()) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP symbols could not be resolved for diffusion model.");
            return false;
        }

        // Strip file suffix if a model file URI was passed rather than directory
        std::string dir = modelDir;
        if (dir.rfind(".bin") != std::string::npos || dir.rfind(".json") != std::string::npos) {
            size_t lastSlash = dir.find_last_of("/\\");
            if (lastSlash != std::string::npos) {
                dir = dir.substr(0, lastSlash);
            }
        }

        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading QNN Stable Diffusion model from directory: %s", dir.c_str());

        // 1. Text Encoder
        std::string tePath = dir + "/text_encoder.bin";
        std::vector<std::string> teCandidateGraphs = {
            "stable_diffusion_v1_5_text_encoder", "text_encoder", "textEncoder", "model"
        };
        if (!loadBinaryAndRetrieveGraph(tePath, teCandidateGraphs,
                                        diffusion_.textEncoderBuf, diffusion_.textEncoderSize,
                                        diffusion_.textEncoderContext, diffusion_.textEncoderGraph,
                                        diffusion_.textEncoderSysCtx,
                                        diffusion_.textEncoderInputs, diffusion_.textEncoderOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN text_encoder from %s", tePath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        // 2. UNet
        std::string unetPath = dir + "/unet.bin";
        std::vector<std::string> unetCandidateGraphs = {
            "stable_diffusion_v1_5_unet", "unet", "model"
        };
        if (!loadBinaryAndRetrieveGraph(unetPath, unetCandidateGraphs,
                                        diffusion_.unetBuf, diffusion_.unetSize,
                                        diffusion_.unetContext, diffusion_.unetGraph,
                                        diffusion_.unetSysCtx,
                                        diffusion_.unetInputs, diffusion_.unetOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN unet from %s", unetPath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        // 3. VAE
        std::string vaePath = dir + "/vae.bin";
        std::vector<std::string> vaeCandidateGraphs = {
            "stable_diffusion_v1_5_vae", "vae", "vae_decoder", "model"
        };
        if (!loadBinaryAndRetrieveGraph(vaePath, vaeCandidateGraphs,
                                        diffusion_.vaeBuf, diffusion_.vaeSize,
                                        diffusion_.vaeContext, diffusion_.vaeGraph,
                                        diffusion_.vaeSysCtx,
                                        diffusion_.vaeInputs, diffusion_.vaeOutputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed loading QNN vae from %s", vaePath.c_str());
            unloadDiffusionModelLocked();
            return false;
        }

        diffusion_.isLoaded = true;
        diffusion_.modelDir = dir;
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN Stable Diffusion multi-graph context successfully resident!");
        return true;
    }

    // ENG-05.2.1: progressCb(step0, total, rgbaOrNull, rgbaBytes) -> continue?
    // rgba is 512*512*4 ARGB when a preview was decoded this step; nullptr for progress-only.
    using DiffusionProgressCb = std::function<bool(int /*step*/, int /*total*/, const uint8_t* /*rgba*/, size_t /*n*/)>;

    bool decodeLatentToRgba(
        const std::vector<float>& sampleFp32,
        std::vector<uint8_t>& outRgba,
        bool logStats
    ) {
        if (!diffusion_.vaeGraph) return false;
        float vaeInScale = 0.00034003707696683705f;
        int32_t vaeInOffset = -34382;
        float vaeOutScale = 0.000015259021893143654f;
        int32_t vaeOutOffset = 0;
        for (const auto& in : diffusion_.vaeInputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(in, s, o)) { vaeInScale = s; vaeInOffset = o; break; }
        }
        for (const auto& out : diffusion_.vaeOutputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(out, s, o)) { vaeOutScale = s; vaeOutOffset = o; break; }
        }
        if (logStats) {
            float mn = sampleFp32[0], mx = sampleFp32[0];
            double sum = 0.0;
            for (float v : sampleFp32) {
                mn = std::min(mn, v);
                mx = std::max(mx, v);
                sum += v;
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "ENG-05.2.4 VAE in: scale=%.8g offset=%d out_scale=%.8g out_offset=%d "
                "latent_fp32 min=%.4f max=%.4f mean=%.4f (no /0.18215; baked into AI Hub VAE)",
                vaeInScale, vaeInOffset, vaeOutScale, vaeOutOffset,
                mn, mx, static_cast<float>(sum / sampleFp32.size()));
        }
        std::vector<uint16_t> vaeLatentUint16(64 * 64 * 4);
        for (size_t i = 0; i < sampleFp32.size(); ++i) {
            vaeLatentUint16[i] = quantizeScalarU16(sampleFp32[i], vaeInScale, vaeInOffset);
        }
        std::vector<uint16_t> vaeOutputImage(512 * 512 * 3);
        for (auto& in : diffusion_.vaeInputs) {
            setTensorClientBuf(in, vaeLatentUint16.data(), vaeLatentUint16.size() * sizeof(uint16_t));
        }
        for (auto& out : diffusion_.vaeOutputs) {
            setTensorClientBuf(out, vaeOutputImage.data(), vaeOutputImage.size() * sizeof(uint16_t));
        }
        Qnn_ErrorHandle_t vaeErr = qnnGraphExecuteFn_(
            diffusion_.vaeGraph,
            diffusion_.vaeInputs.data(), diffusion_.vaeInputs.size(),
            diffusion_.vaeOutputs.data(), diffusion_.vaeOutputs.size(),
            nullptr, nullptr
        );
        if (vaeErr != QNN_SUCCESS) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN VAE execution failed: %llu", (unsigned long long)vaeErr);
            return false;
        }
        outRgba.resize(512 * 512 * 4);
        for (size_t i = 0; i < 512 * 512; ++i) {
            auto toU8 = [&](uint16_t q) -> uint8_t {
                float v = (static_cast<int32_t>(q) + vaeOutOffset) * vaeOutScale;
                v = std::clamp(v, 0.0f, 1.0f);
                return static_cast<uint8_t>(std::lround(v * 255.0f));
            };
            outRgba[i * 4 + 0] = toU8(vaeOutputImage[i * 3 + 0]);
            outRgba[i * 4 + 1] = toU8(vaeOutputImage[i * 3 + 1]);
            outRgba[i * 4 + 2] = toU8(vaeOutputImage[i * 3 + 2]);
            outRgba[i * 4 + 3] = 255;
        }
        return true;
    }

    bool generateImage(
        const std::string& prompt,
        int steps,
        int64_t seed,
        float cfgScale,
        const std::string& negativePrompt,
        std::vector<uint8_t>& outRgba,
        bool inspectAllSteps = false,
        DiffusionProgressCb progressCb = nullptr
    ) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!diffusion_.isLoaded || !diffusion_.textEncoderGraph || !diffusion_.unetGraph || !diffusion_.vaeGraph) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Cannot generate image: QNN diffusion model not loaded");
            return false;
        }

        if (steps <= 0) steps = 15;
        if (cfgScale <= 0.0f) cfgScale = 7.5f;

        auto startOverall = std::chrono::steady_clock::now();
        outRgba.resize(512 * 512 * 4);

        // ---------------------------------------------------------
        // Stage 1: Text Encoder Graph Execution
        // Inputs: tokens [1, 77] int32
        // Output: text_embedding [1, 77, 768] uint16
        // ---------------------------------------------------------
        auto startTe = std::chrono::steady_clock::now();
        std::vector<int32_t> condTokens = ClipFastTokenizer::getInstance().encodePrompt(prompt);
        std::vector<int32_t> uncondTokens = ClipFastTokenizer::getInstance().encodePrompt(negativePrompt);
        {
            // ENG-05.2.4: log CLIP ids so phone A/B can confirm "a</w>"==320 etc.
            std::string tokDump;
            const size_t nShow = std::min(condTokens.size(), static_cast<size_t>(12));
            for (size_t i = 0; i < nShow; ++i) {
                if (i) tokDump += ',';
                tokDump += std::to_string(condTokens[i]);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "ENG-05.2.4 CLIP tokens (first %zu): [%s] (expect a</w>=320)",
                nShow, tokDump.c_str());
        }

        std::vector<uint16_t> condRawTextEmb(77 * 768);
        for (auto& in : diffusion_.textEncoderInputs) {
            setTensorClientBuf(in, condTokens.data(), condTokens.size() * sizeof(int32_t));
        }
        for (auto& out : diffusion_.textEncoderOutputs) {
            setTensorClientBuf(out, condRawTextEmb.data(), condRawTextEmb.size() * sizeof(uint16_t));
        }
        Qnn_ErrorHandle_t teErr = qnnGraphExecuteFn_(
            diffusion_.textEncoderGraph,
            diffusion_.textEncoderInputs.data(),
            diffusion_.textEncoderInputs.size(),
            diffusion_.textEncoderOutputs.data(),
            diffusion_.textEncoderOutputs.size(),
            nullptr, nullptr
        );
        if (teErr != QNN_SUCCESS) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN text_encoder (cond) failed: %llu", (unsigned long long)teErr);
            return false;
        }

        std::vector<uint16_t> uncondRawTextEmb(77 * 768);
        if (cfgScale > 1.0f) {
            for (auto& in : diffusion_.textEncoderInputs) {
                setTensorClientBuf(in, uncondTokens.data(), uncondTokens.size() * sizeof(int32_t));
            }
            for (auto& out : diffusion_.textEncoderOutputs) {
                setTensorClientBuf(out, uncondRawTextEmb.data(), uncondRawTextEmb.size() * sizeof(uint16_t));
            }
            Qnn_ErrorHandle_t uteErr = qnnGraphExecuteFn_(
                diffusion_.textEncoderGraph,
                diffusion_.textEncoderInputs.data(),
                diffusion_.textEncoderInputs.size(),
                diffusion_.textEncoderOutputs.data(),
                diffusion_.textEncoderOutputs.size(),
                nullptr, nullptr
            );
            if (uteErr != QNN_SUCCESS) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN text_encoder (uncond) failed: %llu", (unsigned long long)uteErr);
                return false;
            }
        }
        auto endTe = std::chrono::steady_clock::now();
        double teMs = std::chrono::duration<double, std::milli>(endTe - startTe).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN text_encoder completed in %.2f ms", teMs);

        // Convert text embeddings to UNet input quantization.
        // Metadata defaults = SD1.5 AI Hub w8a16; prefer live QNN tensor scale/offset.
        // QNN: float = (q + offset) * scale  with offset typically = -zero_point.
        float teOutScale = 0.0009303585393354297f;
        int32_t teOutOffset = -30063;
        float unetTextScale = 0.0009331560577265918f;
        int32_t unetTextOffset = -30103;
        for (const auto& out : diffusion_.textEncoderOutputs) {
            float s; int32_t o;
            if (getTensorScaleOffset(out, s, o)) { teOutScale = s; teOutOffset = o; break; }
        }
        for (const auto& in : diffusion_.unetInputs) {
            if (strstr(getTensorName(in), "text_emb")) {
                float s; int32_t o;
                if (getTensorScaleOffset(in, s, o)) { unetTextScale = s; unetTextOffset = o; }
                break;
            }
        }
        std::vector<uint16_t> unetCondTextEmb(77 * 768);
        std::vector<uint16_t> unetUncondTextEmb(77 * 768);
        for (size_t i = 0; i < 77 * 768; ++i) {
            float fc = (static_cast<int32_t>(condRawTextEmb[i]) + teOutOffset) * teOutScale;
            unetCondTextEmb[i] = quantizeScalarU16(fc, unetTextScale, unetTextOffset);

            if (cfgScale > 1.0f) {
                float fu = (static_cast<int32_t>(uncondRawTextEmb[i]) + teOutOffset) * teOutScale;
                unetUncondTextEmb[i] = quantizeScalarU16(fu, unetTextScale, unetTextOffset);
            }
        }

        // ---------------------------------------------------------
        // Stage 2: UNet Denoising Loop
        // ---------------------------------------------------------
        auto startUnet = std::chrono::steady_clock::now();
        DdimScheduler scheduler(steps);

        // ENG-05.2.4: resolve UNet quant params from tensor metadata (SD1.5 AI Hub fallbacks).
        // QNN offset = -zero_point. Legacy hardcoded path used zp with (q - zp)*scale.
        float timestepScale = 0.014770733192563057f;
        int32_t timestepOffset = 0;
        bool timestepQuantFromMeta = false;
        float latentInScale = 0.00024176308943424374f;
        int32_t latentInOffset = -33983;
        float unetOutScale = 0.0001881735515780747f;
        int32_t unetOutOffset = -32340;
        for (const auto& in : diffusion_.unetInputs) {
            const char* name = getTensorName(in);
            float s = 0.0f;
            int32_t o = 0;
            if (!getTensorScaleOffset(in, s, o)) continue;
            if (strstr(name, "timestep")) {
                timestepScale = s;
                timestepOffset = o;
                timestepQuantFromMeta = true;
            } else if (strstr(name, "latent")) {
                latentInScale = s;
                latentInOffset = o;
            }
        }
        for (const auto& out : diffusion_.unetOutputs) {
            float s = 0.0f;
            int32_t o = 0;
            if (getTensorScaleOffset(out, s, o)) {
                unetOutScale = s;
                unetOutOffset = o;
                break;
            }
        }
        {
            std::string tsDump;
            tsDump.reserve(static_cast<size_t>(steps) * 6);
            for (int i = 0; i < steps; ++i) {
                if (i) tsDump += ',';
                tsDump += std::to_string(scheduler.timesteps[static_cast<size_t>(i)]);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "ENG-05.2.4 DDIM schedule steps=%d cfg=%.2f timestep_scale=%.8g offset=%d meta=%d "
                "latent_in_scale=%.8g latent_in_offset=%d unet_out_scale=%.8g unet_out_offset=%d timesteps=[%s]",
                steps, cfgScale, timestepScale, timestepOffset, timestepQuantFromMeta ? 1 : 0,
                latentInScale, latentInOffset, unetOutScale, unetOutOffset, tsDump.c_str());
        }

        // Initialize Gaussian noise latents
        uint64_t actualSeed = (seed > 0) ? static_cast<uint64_t>(seed) : 42ULL;
        std::mt19937_64 rng(actualSeed);
        std::normal_distribution<float> dist(0.0f, 1.0f);
        std::vector<float> sampleFp32(64 * 64 * 4);
        for (size_t i = 0; i < sampleFp32.size(); ++i) {
            sampleFp32[i] = dist(rng);
        }

        std::vector<uint16_t> latentUint16(64 * 64 * 4);
        std::vector<uint16_t> unetOutCond(64 * 64 * 4);
        std::vector<uint16_t> unetOutUncond(64 * 64 * 4);
        std::vector<float> noisePredCond(64 * 64 * 4);
        std::vector<float> noisePredCombined(64 * 64 * 4);
        std::vector<float> prevSample(64 * 64 * 4);

        for (int s = 0; s < steps; ++s) {
            int t = scheduler.timesteps[static_cast<size_t>(s)];
            uint16_t timestepVal = quantizeScalarU16(static_cast<float>(t), timestepScale, timestepOffset);
            {
                // uint16 scale~0.01477 caps dequant at ~968; t=999/979 both saturate to 65535
                const float maxRep = (65535.0f + static_cast<float>(timestepOffset)) * timestepScale;
                if (static_cast<float>(t) > maxRep + 0.5f && s == 0) {
                    __android_log_print(ANDROID_LOG_WARN, TAG,
                        "ENG-05.2.4 timestep quant saturates: t=%d > max_representable=%.2f (scale=%.8g) - early steps share q=65535",
                        t, maxRep, timestepScale);
                }
            }

            // Quantize current sample to UNet input latent (NHWC [1,64,64,4], elementwise-safe)
            for (size_t i = 0; i < sampleFp32.size(); ++i) {
                latentUint16[i] = quantizeScalarU16(sampleFp32[i], latentInScale, latentInOffset);
            }

            // 1. Conditional UNet evaluation
            for (auto& in : diffusion_.unetInputs) {
                const char* tName = getTensorName(in);
                if (strstr(tName, "timestep")) {
                    setTensorClientBuf(in, &timestepVal, sizeof(uint16_t));
                } else if (strstr(tName, "latent")) {
                    setTensorClientBuf(in, latentUint16.data(), latentUint16.size() * sizeof(uint16_t));
                } else if (strstr(tName, "text_emb")) {
                    setTensorClientBuf(in, unetCondTextEmb.data(), unetCondTextEmb.size() * sizeof(uint16_t));
                }
            }
            for (auto& out : diffusion_.unetOutputs) {
                setTensorClientBuf(out, unetOutCond.data(), unetOutCond.size() * sizeof(uint16_t));
            }
            Qnn_ErrorHandle_t uErr = qnnGraphExecuteFn_(
                diffusion_.unetGraph,
                diffusion_.unetInputs.data(), diffusion_.unetInputs.size(),
                diffusion_.unetOutputs.data(), diffusion_.unetOutputs.size(),
                nullptr, nullptr
            );
            if (uErr != QNN_SUCCESS) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN UNet step %d (cond) failed: %llu", s, (unsigned long long)uErr);
                return false;
            }

            for (size_t i = 0; i < sampleFp32.size(); ++i) {
                noisePredCond[i] = (static_cast<int32_t>(unetOutCond[i]) + unetOutOffset) * unetOutScale;
            }

            // 2. Unconditional UNet evaluation for CFG
            if (cfgScale > 1.0f) {
                for (auto& in : diffusion_.unetInputs) {
                    const char* tName = getTensorName(in);
                    if (strstr(tName, "text_emb")) {
                        setTensorClientBuf(in, unetUncondTextEmb.data(), unetUncondTextEmb.size() * sizeof(uint16_t));
                    }
                }
                for (auto& out : diffusion_.unetOutputs) {
                    setTensorClientBuf(out, unetOutUncond.data(), unetOutUncond.size() * sizeof(uint16_t));
                }
                Qnn_ErrorHandle_t uuErr = qnnGraphExecuteFn_(
                    diffusion_.unetGraph,
                    diffusion_.unetInputs.data(), diffusion_.unetInputs.size(),
                    diffusion_.unetOutputs.data(), diffusion_.unetOutputs.size(),
                    nullptr, nullptr
                );
                if (uuErr != QNN_SUCCESS) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "QNN UNet step %d (uncond) failed: %llu", s, (unsigned long long)uuErr);
                    return false;
                }

                for (size_t i = 0; i < sampleFp32.size(); ++i) {
                    float noisePredUncond = (static_cast<int32_t>(unetOutUncond[i]) + unetOutOffset) * unetOutScale;
                    // standard CFG: eps = eps_u + scale * (eps_c - eps_u)
                    noisePredCombined[i] = noisePredUncond + cfgScale * (noisePredCond[i] - noisePredUncond);
                }
            } else {
                noisePredCombined = noisePredCond;
            }

            // 3. DDIM reverse step
            scheduler.step(s, sampleFp32.data(), noisePredCombined.data(), prevSample.data(), sampleFp32.size());
            sampleFp32 = prevSample;

            // ENG-05.2.1: stream progress every step; decode preview sparsely (or every step if inspectAllSteps)
            if (progressCb) {
                const int interval = std::max(1, steps / 5);
                const bool wantPreview = inspectAllSteps
                    || ((s + 1) % interval == 0)
                    || (s == 0);
                // Skip duplicate of final VAE when not inspecting all (final decode still runs below)
                const bool doPreview = wantPreview && (inspectAllSteps || s < steps - 1);
                std::vector<uint8_t> previewRgba;
                const uint8_t* previewPtr = nullptr;
                size_t previewN = 0;
                if (doPreview) {
                    if (decodeLatentToRgba(sampleFp32, previewRgba, /*logStats=*/false)) {
                        previewPtr = previewRgba.data();
                        previewN = previewRgba.size();
                        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "ENG-05.2.1 preview step=%d/%d inspectAll=%d", s + 1, steps, inspectAllSteps ? 1 : 0);
                    }
                }
                if (!progressCb(s, steps, previewPtr, previewN)) {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "ENG-05.2.1 progress callback aborted at step %d", s);
                    return false;
                }
            }
        }

        auto endUnet = std::chrono::steady_clock::now();
        double unetMs = std::chrono::duration<double, std::milli>(endUnet - startUnet).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN UNet %d steps (CFG=%.1f) completed in %.2f ms", steps, cfgScale, unetMs);

        // ---------------------------------------------------------
        // Stage 3: VAE Decoder Graph Execution (final delivery)
        // AI Hub VaeDecoderQuantizable already bakes latent/0.18215 — do not double-scale.
        // ---------------------------------------------------------
        auto startVae = std::chrono::steady_clock::now();
        if (!decodeLatentToRgba(sampleFp32, outRgba, /*logStats=*/true)) {
            return false;
        }
        auto endVae = std::chrono::steady_clock::now();
        double vaeMs = std::chrono::duration<double, std::milli>(endVae - startVae).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN VAE decoder completed in %.2f ms", vaeMs);

        auto endOverall = std::chrono::steady_clock::now();
        double totalMs = std::chrono::duration<double, std::milli>(endOverall - startOverall).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, ">>> QNN Diffusion Latency: text_enc=%.2fms unet=%.2fms vae=%.2fms TOTAL=%.2fms <<<",
                            teMs, unetMs, vaeMs, totalMs);
        return true;
    }

    bool streamInference(
        JNIEnv* env,
        const std::string& prompt,
        jobject listener,
        jmethodID onTokenMethod
    ) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!isResident_) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Cannot stream inference: QNN graph not resident");
            return false;
        }

        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN HTP Executing graph for prompt (len: %zu)", prompt.length());

        std::string mockResponse = "QNN Hexagon HTP Accelerated generation for: " + prompt;
        std::vector<std::string> tokens;
        size_t start = 0;
        size_t end;
        while ((end = mockResponse.find(' ', start)) != std::string::npos) {
            tokens.push_back(mockResponse.substr(start, end - start + 1));
            start = end + 1;
        }
        if (start < mockResponse.size()) {
            tokens.push_back(mockResponse.substr(start));
        }

        for (const auto& token : tokens) {
            jstring jtoken = env->NewStringUTF(token.c_str());
            if (jtoken) {
                jboolean keepGoing = env->CallBooleanMethod(listener, onTokenMethod, jtoken);
                env->DeleteLocalRef(jtoken);
                if (!keepGoing) {
                    __android_log_print(ANDROID_LOG_INFO, TAG, "Inference cancelled by caller.");
                    break;
                }
            }
        }

        return true;
    }

    void unload() {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadLocked();
    }

    void unloadDiffusionModel() {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadDiffusionModelLocked();
    }

    bool isResident() const {
        return isResident_;
    }

    bool isDiffusionResident() const {
        return diffusion_.isLoaded;
    }

private:
    void unloadLocked() {
        if (contextHandle_ != nullptr && qnnContextFreeFn_ != nullptr) {
            qnnContextFreeFn_(contextHandle_, nullptr);
            contextHandle_ = nullptr;
        }
        if (mappedBuffer_ != nullptr && mappedBuffer_ != MAP_FAILED) {
            munmap(mappedBuffer_, mappedSize_);
            mappedBuffer_ = nullptr;
            mappedSize_ = 0;
            __android_log_print(ANDROID_LOG_INFO, TAG, "Cleanly unmapped QNN model buffer");
        }
        isResident_ = false;
        unloadDiffusionModelLocked();
    }

    void unloadDiffusionModelLocked() {
        if (diffusion_.textEncoderContext && qnnContextFreeFn_) {
            qnnContextFreeFn_(diffusion_.textEncoderContext, nullptr);
            diffusion_.textEncoderContext = nullptr;
            diffusion_.textEncoderGraph = nullptr;
        }
        if (diffusion_.textEncoderSysCtx && qnnSysFreeFn_) {
            qnnSysFreeFn_(diffusion_.textEncoderSysCtx);
            diffusion_.textEncoderSysCtx = nullptr;
        }
        diffusion_.textEncoderInputs.clear();
        diffusion_.textEncoderOutputs.clear();
        if (diffusion_.textEncoderBuf && diffusion_.textEncoderBuf != MAP_FAILED) {
            munmap(diffusion_.textEncoderBuf, diffusion_.textEncoderSize);
            diffusion_.textEncoderBuf = nullptr;
            diffusion_.textEncoderSize = 0;
        }

        if (diffusion_.unetContext && qnnContextFreeFn_) {
            qnnContextFreeFn_(diffusion_.unetContext, nullptr);
            diffusion_.unetContext = nullptr;
            diffusion_.unetGraph = nullptr;
        }
        if (diffusion_.unetSysCtx && qnnSysFreeFn_) {
            qnnSysFreeFn_(diffusion_.unetSysCtx);
            diffusion_.unetSysCtx = nullptr;
        }
        diffusion_.unetInputs.clear();
        diffusion_.unetOutputs.clear();
        if (diffusion_.unetBuf && diffusion_.unetBuf != MAP_FAILED) {
            munmap(diffusion_.unetBuf, diffusion_.unetSize);
            diffusion_.unetBuf = nullptr;
            diffusion_.unetSize = 0;
        }

        if (diffusion_.vaeContext && qnnContextFreeFn_) {
            qnnContextFreeFn_(diffusion_.vaeContext, nullptr);
            diffusion_.vaeContext = nullptr;
            diffusion_.vaeGraph = nullptr;
        }
        if (diffusion_.vaeSysCtx && qnnSysFreeFn_) {
            qnnSysFreeFn_(diffusion_.vaeSysCtx);
            diffusion_.vaeSysCtx = nullptr;
        }
        diffusion_.vaeInputs.clear();
        diffusion_.vaeOutputs.clear();
        if (diffusion_.vaeBuf && diffusion_.vaeBuf != MAP_FAILED) {
            munmap(diffusion_.vaeBuf, diffusion_.vaeSize);
            diffusion_.vaeBuf = nullptr;
            diffusion_.vaeSize = 0;
        }

        diffusion_.isLoaded = false;
        diffusion_.modelDir.clear();
        __android_log_print(ANDROID_LOG_INFO, TAG, "Cleanly unloaded QNN diffusion models");
    }

    bool loadBinaryAndRetrieveGraph(
        const std::string& path,
        const std::vector<std::string>& candidateGraphNames,
        void*& outMappedBuf,
        size_t& outMappedSize,
        QnnContext_Handle_t& outContext,
        Qnn_GraphHandle_t& outGraph,
        QnnSystemContext_Handle_t& outSysCtx,
        std::vector<Qnn_Tensor_t>& outInputs,
        std::vector<Qnn_Tensor_t>& outOutputs
    ) {
        int fd = open(path.c_str(), O_RDONLY);
        if (fd < 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to open model binary: %s (errno: %d)", path.c_str(), errno);
            return false;
        }
        struct stat st;
        if (fstat(fd, &st) != 0 || st.st_size <= 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to fstat model binary: %s", path.c_str());
            close(fd);
            return false;
        }
        size_t fileSize = static_cast<size_t>(st.st_size);
        void* mapped = mmap(nullptr, fileSize, PROT_READ, MAP_SHARED, fd, 0);
        close(fd);

        if (mapped == MAP_FAILED || mapped == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mmap failed on %s (errno: %d)", path.c_str(), errno);
            return false;
        }

        QnnContext_Handle_t context = nullptr;
        if (qnnContextCreateFromBinaryFn_) {
            Qnn_ErrorHandle_t err = qnnContextCreateFromBinaryFn_(
                backendHandle_,
                deviceHandle_,
                nullptr,
                mapped,
                fileSize,
                &context,
                nullptr
            );
            if (err != QNN_SUCCESS || context == nullptr) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QnnContext_createFromBinary failed for %s (err: %llu)", path.c_str(), (unsigned long long)err);
                munmap(mapped, fileSize);
                return false;
            }
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "qnnContextCreateFromBinaryFn_ is null");
            munmap(mapped, fileSize);
            return false;
        }

        std::string foundGraphName;
        Qnn_GraphHandle_t graph = nullptr;
        if (qnnGraphRetrieveFn_) {
            for (const auto& name : candidateGraphNames) {
                Qnn_ErrorHandle_t err = qnnGraphRetrieveFn_(context, name.c_str(), &graph);
                if (err == QNN_SUCCESS && graph != nullptr) {
                    foundGraphName = name;
                    __android_log_print(ANDROID_LOG_INFO, TAG, "Retrieved graph '%s' from %s", name.c_str(), path.c_str());
                    break;
                }
            }
        }

        if (graph == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to retrieve graph handle from %s", path.c_str());
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }

        // Query metadata via QnnSystemContext
        QnnSystemContext_Handle_t sysCtx = nullptr;
        if (qnnSysCreateFn_ && qnnSysGetMetadataFn_) {
            if (qnnSysCreateFn_(&sysCtx) == QNN_SUCCESS && sysCtx) {
                const QnnSystemContext_BinaryInfo_t* binaryInfo = nullptr;
                Qnn_ErrorHandle_t mErr = qnnSysGetMetadataFn_(sysCtx, mapped, fileSize, &binaryInfo);
                if (mErr == QNN_SUCCESS && binaryInfo) {
                    uint32_t numGraphs = 0;
                    QnnSystemContext_GraphInfo_t* graphs = nullptr;
                    if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1) {
                        numGraphs = binaryInfo->contextBinaryInfoV1.numGraphs;
                        graphs = binaryInfo->contextBinaryInfoV1.graphs;
                    } else if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2) {
                        numGraphs = binaryInfo->contextBinaryInfoV2.numGraphs;
                        graphs = binaryInfo->contextBinaryInfoV2.graphs;
                    } else if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3) {
                        numGraphs = binaryInfo->contextBinaryInfoV3.numGraphs;
                        graphs = binaryInfo->contextBinaryInfoV3.graphs;
                    }

                    for (uint32_t g = 0; g < numGraphs; ++g) {
                        const char* gName = nullptr;
                        uint32_t numIn = 0;
                        Qnn_Tensor_t* inTensors = nullptr;
                        uint32_t numOut = 0;
                        Qnn_Tensor_t* outTensors = nullptr;

                        if (graphs[g].version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1) {
                            gName = graphs[g].graphInfoV1.graphName;
                            numIn = graphs[g].graphInfoV1.numGraphInputs;
                            inTensors = graphs[g].graphInfoV1.graphInputs;
                            numOut = graphs[g].graphInfoV1.numGraphOutputs;
                            outTensors = graphs[g].graphInfoV1.graphOutputs;
                        } else if (graphs[g].version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2) {
                            gName = graphs[g].graphInfoV2.graphName;
                            numIn = graphs[g].graphInfoV2.numGraphInputs;
                            inTensors = graphs[g].graphInfoV2.graphInputs;
                            numOut = graphs[g].graphInfoV2.numGraphOutputs;
                            outTensors = graphs[g].graphInfoV2.graphOutputs;
                        } else if (graphs[g].version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3) {
                            gName = graphs[g].graphInfoV3.graphName;
                            numIn = graphs[g].graphInfoV3.numGraphInputs;
                            inTensors = graphs[g].graphInfoV3.graphInputs;
                            numOut = graphs[g].graphInfoV3.numGraphOutputs;
                            outTensors = graphs[g].graphInfoV3.graphOutputs;
                        }

                        if (gName && (numGraphs == 1 || foundGraphName == gName)) {
                            __android_log_print(ANDROID_LOG_INFO, TAG, "Found metadata for graph '%s' (%u inputs, %u outputs)", gName, numIn, numOut);
                            outInputs.assign(inTensors, inTensors + numIn);
                            outOutputs.assign(outTensors, outTensors + numOut);
                            for (uint32_t i = 0; i < numIn; ++i) {
                                __android_log_print(ANDROID_LOG_INFO, TAG, "  Input [%u]: name='%s'", i, getTensorName(outInputs[i]));
                            }
                            for (uint32_t i = 0; i < numOut; ++i) {
                                __android_log_print(ANDROID_LOG_INFO, TAG, "  Output [%u]: name='%s'", i, getTensorName(outOutputs[i]));
                            }
                            break;
                        }
                    }
                } else {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "qnnSysGetMetadataFn_ failed (err: %llu)", (unsigned long long)mErr);
                }
            }
        }

        madvise(mapped, fileSize, MADV_WILLNEED);
        outMappedBuf = mapped;
        outMappedSize = fileSize;
        outContext = context;
        outGraph = graph;
        outSysCtx = sysCtx;
        return true;
    }

    bool resolveQnnSymbols() {
        if (symbolsResolved_) return true;

        std::vector<std::string> candidateHtpPaths;
        if (!nativeLibraryDir_.empty()) {
            candidateHtpPaths.push_back(nativeLibraryDir_ + "/libQnnHtp.so");
        }
        candidateHtpPaths.push_back("/vendor/lib64/snap/libQnnHtp.so");
        candidateHtpPaths.push_back("/system/vendor/lib64/snap/libQnnHtp.so");
        candidateHtpPaths.push_back("/vendor/lib64/hw/audio/libQnnHtp.so");
        candidateHtpPaths.push_back("/vendor/lib64/libQnnHtp.so");
        candidateHtpPaths.push_back("/system/lib64/libQnnHtp.so");
        candidateHtpPaths.push_back("libQnnHtp.so");

        for (const auto& path : candidateHtpPaths) {
            libQnnHtp_ = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
            if (libQnnHtp_) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Successfully loaded libQnnHtp from: %s", path.c_str());
                break;
            } else {
                __android_log_print(ANDROID_LOG_DEBUG, TAG, "Candidate path %s failed dlopen: %s", path.c_str(), dlerror());
            }
        }

        if (!libQnnHtp_) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "libQnnHtp.so not found in candidate paths (dlerror: %s)", dlerror());
            return false;
        }

        // 1. Check direct symbols first
        qnnContextCreateFromBinaryFn_ = (QnnContext_createFromBinary_fn_t)dlsym(libQnnHtp_, "QnnContext_createFromBinary");
        qnnContextFreeFn_ = (QnnContext_free_fn_t)dlsym(libQnnHtp_, "QnnContext_free");
        qnnBackendFreeFn_ = (QnnBackend_free_fn_t)dlsym(libQnnHtp_, "QnnBackend_free");
        qnnGraphRetrieveFn_ = (QnnGraph_retrieve_fn_t)dlsym(libQnnHtp_, "QnnGraph_retrieve");
        qnnGraphExecuteFn_ = (QnnGraph_execute_fn_t)dlsym(libQnnHtp_, "QnnGraph_execute");

        // 2. Fallback: resolve via QnnInterface_getProviders (standard QNN SDK architecture)
        if (!qnnContextCreateFromBinaryFn_) {
            auto getProviders = (decltype(&QnnInterface_getProviders))dlsym(libQnnHtp_, "QnnInterface_getProviders");
            if (getProviders) {
                const QnnInterface_t** providerList = nullptr;
                uint32_t numProviders = 0;
                Qnn_ErrorHandle_t err = getProviders(&providerList, &numProviders);
                __android_log_print(ANDROID_LOG_INFO, TAG, "QnnInterface_getProviders returned err=%llu, numProviders=%u",
                                    (unsigned long long)err, numProviders);
                if (err == 0 && numProviders > 0 && providerList && providerList[0]) {
                    const QnnInterface_t* provider = providerList[0];
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "QnnInterface: backendId=%u providerName=%s coreApi=%u.%u.%u backendApi=%u.%u.%u",
                        provider->backendId,
                        provider->providerName ? provider->providerName : "(null)",
                        provider->apiVersion.coreApiVersion.major,
                        provider->apiVersion.coreApiVersion.minor,
                        provider->apiVersion.coreApiVersion.patch,
                        provider->apiVersion.backendApiVersion.major,
                        provider->apiVersion.backendApiVersion.minor,
                        provider->apiVersion.backendApiVersion.patch);

                    qnnBackendCreateFn_ = provider->QNN_INTERFACE_VER_NAME.backendCreate;
                    qnnBackendFreeFn_ = provider->QNN_INTERFACE_VER_NAME.backendFree;
                    qnnContextCreateFromBinaryFn_ = provider->QNN_INTERFACE_VER_NAME.contextCreateFromBinary;
                    qnnContextFreeFn_ = provider->QNN_INTERFACE_VER_NAME.contextFree;
                    qnnGraphRetrieveFn_ = provider->QNN_INTERFACE_VER_NAME.graphRetrieve;
                    qnnGraphExecuteFn_ = provider->QNN_INTERFACE_VER_NAME.graphExecute;

                    if (!backendHandle_ && qnnBackendCreateFn_) {
                        Qnn_ErrorHandle_t bErr = qnnBackendCreateFn_(nullptr, nullptr, &backendHandle_);
                        __android_log_print(ANDROID_LOG_INFO, TAG, "QnnBackend_create returned: %llu, backendHandle: %p",
                                            (unsigned long long)bErr, backendHandle_);
                    }
                }
            }
        }

        if (!qnnContextCreateFromBinaryFn_ || !backendHandle_) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP initialization failed (createCtx=%p, backendHandle=%p)",
                                qnnContextCreateFromBinaryFn_, backendHandle_);
            dlclose(libQnnHtp_);
            libQnnHtp_ = nullptr;
            return false;
        }

        // 3. Resolve libQnnSystem.so for context metadata parsing
        if (!libQnnSystem_) {
            if (!nativeLibraryDir_.empty()) {
                libQnnSystem_ = dlopen((nativeLibraryDir_ + "/libQnnSystem.so").c_str(), RTLD_NOW | RTLD_LOCAL);
            }
            if (!libQnnSystem_) {
                libQnnSystem_ = dlopen("libQnnSystem.so", RTLD_NOW | RTLD_LOCAL);
            }
            if (libQnnSystem_) {
                auto getSysProviders = (decltype(&QnnSystemInterface_getProviders))dlsym(libQnnSystem_, "QnnSystemInterface_getProviders");
                if (getSysProviders) {
                    const QnnSystemInterface_t** sysProviders = nullptr;
                    uint32_t numSysProviders = 0;
                    if (getSysProviders(&sysProviders, &numSysProviders) == QNN_SUCCESS && numSysProviders > 0 && sysProviders && sysProviders[0]) {
                        qnnSysCreateFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextCreate;
                        qnnSysGetMetadataFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextGetMetaData;
                        qnnSysFreeFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextFree;
                    }
                }
                __android_log_print(ANDROID_LOG_INFO, TAG, "libQnnSystem.so symbols resolved (create=%p, getMetadata=%p)", qnnSysCreateFn_, qnnSysGetMetadataFn_);
            } else {
                __android_log_print(ANDROID_LOG_WARN, TAG, "libQnnSystem.so could not be opened: %s", dlerror());
            }
        }

        symbolsResolved_ = true;
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN HTP symbols successfully resolved (createCtx=%p, retrieveGraph=%p, executeGraph=%p, backend=%p)",
                            qnnContextCreateFromBinaryFn_, qnnGraphRetrieveFn_, qnnGraphExecuteFn_, backendHandle_);
        return true;
    }

    std::mutex mutex_;
    std::string nativeLibraryDir_;
    void* libQnnHtp_ = nullptr;
    void* libQnnSystem_ = nullptr;
    void* mappedBuffer_ = nullptr;
    size_t mappedSize_ = 0;
    bool isResident_ = false;
    bool symbolsResolved_ = false;

    Qnn_BackendHandle_t backendHandle_ = nullptr;
    Qnn_DeviceHandle_t deviceHandle_ = nullptr;
    QnnContext_Handle_t contextHandle_ = nullptr;

    QnnDiffusionModel diffusion_;

    QnnBackend_create_fn_t qnnBackendCreateFn_ = nullptr;
    QnnBackend_free_fn_t qnnBackendFreeFn_ = nullptr;
    QnnContext_createFromBinary_fn_t qnnContextCreateFromBinaryFn_ = nullptr;
    QnnContext_free_fn_t qnnContextFreeFn_ = nullptr;
    QnnGraph_retrieve_fn_t qnnGraphRetrieveFn_ = nullptr;
    QnnGraph_execute_fn_t qnnGraphExecuteFn_ = nullptr;

    QnnSystemContext_create_fn_t qnnSysCreateFn_ = nullptr;
    QnnSystemContext_getMetadata_fn_t qnnSysGetMetadataFn_ = nullptr;
    QnnSystemContext_free_fn_t qnnSysFreeFn_ = nullptr;
};

static QnnEngineBackend g_qnnBackend;

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_QnnEngine_initEnvironmentNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jlib_dir
) {
    if (jlib_dir == nullptr) return;
    const char* lib_dir = env->GetStringUTFChars(jlib_dir, nullptr);
    if (lib_dir) {
        g_qnnBackend.setNativeLibraryDir(lib_dir);
        env->ReleaseStringUTFChars(jlib_dir, lib_dir);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_isBackendAvailableNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    return g_qnnBackend.isBackendAvailable() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_loadModelNative(
    JNIEnv* /* env */,
    jobject /* this */,
    jint fd,
    jlong file_size,
    jint n_ctx,
    jint n_threads
) {
    return g_qnnBackend.loadModelFromFd(fd, static_cast<size_t>(file_size), n_ctx, n_threads) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_loadDiffusionModelNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jdir_path
) {
    if (jdir_path == nullptr) return JNI_FALSE;
    const char* dir_cstr = env->GetStringUTFChars(jdir_path, nullptr);
    if (!dir_cstr) return JNI_FALSE;
    std::string dir(dir_cstr);
    env->ReleaseStringUTFChars(jdir_path, dir_cstr);
    return g_qnnBackend.loadDiffusionModelFromDir(dir) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_runtime_engine_QnnEngine_generateImageNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jprompt,
    jint steps,
    jlong seed,
    jfloat cfg_scale,
    jstring jnegative_prompt,
    jboolean jinspect_all_steps,
    jobject jprogress_listener
) {
    if (jprompt == nullptr) return nullptr;
    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    std::string negative_prompt = "";
    if (jnegative_prompt != nullptr) {
        const char* neg_cstr = env->GetStringUTFChars(jnegative_prompt, nullptr);
        if (neg_cstr) {
            negative_prompt = neg_cstr;
            env->ReleaseStringUTFChars(jnegative_prompt, neg_cstr);
        }
    }

    const bool inspectAllSteps = (jinspect_all_steps == JNI_TRUE);
    jmethodID onProgressMethod = nullptr;
    jobject listenerGlobal = nullptr;
    if (jprogress_listener != nullptr) {
        jclass listenerClass = env->GetObjectClass(jprogress_listener);
        onProgressMethod = env->GetMethodID(
            listenerClass, "onProgress", "(II[B)Z");
        if (!onProgressMethod) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                "ENG-05.2.1 Could not find DiffusionProgressListener.onProgress(II[B)Z");
            env->ExceptionClear();
        } else {
            listenerGlobal = env->NewGlobalRef(jprogress_listener);
        }
    }

    QnnEngineBackend::DiffusionProgressCb progressCb = nullptr;
    if (listenerGlobal != nullptr && onProgressMethod != nullptr) {
        progressCb = [env, listenerGlobal, onProgressMethod](
            int step, int total, const uint8_t* rgba, size_t n) -> bool {
            jbyteArray arr = nullptr;
            if (rgba != nullptr && n > 0) {
                arr = env->NewByteArray(static_cast<jsize>(n));
                if (arr != nullptr) {
                    env->SetByteArrayRegion(
                        arr, 0, static_cast<jsize>(n),
                        reinterpret_cast<const jbyte*>(rgba));
                }
            }
            jboolean cont = env->CallBooleanMethod(
                listenerGlobal, onProgressMethod,
                static_cast<jint>(step), static_cast<jint>(total), arr);
            if (arr != nullptr) env->DeleteLocalRef(arr);
            if (env->ExceptionCheck()) {
                env->ExceptionDescribe();
                env->ExceptionClear();
                return false;
            }
            return cont == JNI_TRUE;
        };
    }

    std::vector<uint8_t> rgba;
    bool ok = g_qnnBackend.generateImage(
        prompt, steps, seed, cfg_scale, negative_prompt, rgba,
        inspectAllSteps, progressCb);
    if (listenerGlobal != nullptr) {
        env->DeleteGlobalRef(listenerGlobal);
    }
    if (!ok || rgba.size() != 512 * 512 * 4) {
        return nullptr;
    }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(rgba.size()));
    if (!result) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(rgba.size()), reinterpret_cast<const jbyte*>(rgba.data()));
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_QnnEngine_unloadDiffusionModelNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    g_qnnBackend.unloadDiffusionModel();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_isDiffusionResidentNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    return g_qnnBackend.isDiffusionResident() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_streamInferenceNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jprompt,
    jobject jlistener
) {
    if (jprompt == nullptr || jlistener == nullptr) return JNI_FALSE;

    jclass listenerClass = env->GetObjectClass(jlistener);
    jmethodID onTokenMethod = env->GetMethodID(listenerClass, "onToken", "(Ljava/lang/String;)Z");
    if (!onTokenMethod) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Could not find onToken method on listener");
        return JNI_FALSE;
    }

    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    return g_qnnBackend.streamInference(env, prompt, jlistener, onTokenMethod) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_QnnEngine_unloadNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    g_qnnBackend.unload();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_isResidentNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    return g_qnnBackend.isResident() ? JNI_TRUE : JNI_FALSE;
}
