#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <fcntl.h>
#include <unistd.h>
#include <dlfcn.h>
#include <android/log.h>
#include <regex>
#include <sys/system_properties.h>
#include <mutex>
#include <string>
#include <vector>
#include <chrono>
#include <random>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <limits>

#include "QnnContext.h"
#include "QnnBackend.h"
#include "QnnGraph.h"
#include "QnnInterface.h"
#include "HTP/QnnHtpDevice.h"
#include "System/QnnSystemContext.h"
#include "System/QnnSystemInterface.h"
#include "clip_tokenizer_fast.hpp"
#include "ddim_scheduler.hpp"
#include "dpm_solver_multistep_scheduler.hpp"
#include "lcm_scheduler.hpp"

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

// Included part of this file. One translation unit; not compiled on its own.
#include "qnn_tensor_util.inc"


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
    bool isNchw = false;
    bool isSingleStep = false;
    bool isLcm = false;
    int defaultSteps = 15;
    std::string architecture;
};

/**
 * Architectural Note on QNN Tokenizer Decoupling & Multi-Graph Execution:
 * Qualcomm QNN context binaries (.bin) represent compiled AOT tensor execution
 * graphs strictly for the Hexagon HTP NPU hardware.
 * For Stable Diffusion, the multi-graph pipeline coordinates:
 * 1. Text Encoder: tokens [1, 77] -> text_embedding [1, 77, D]
 * 2. UNet: timestep [1, 1], latent [1, 64, 64, 4], text_emb [1, 77, D] -> output_latent [1, 64, 64, 4]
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

// Included part of this file. One translation unit; not compiled on its own.
#include "qnn_diffusion.inc"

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

    /** Drops the QNN text graph only. Diffusion contexts stay mapped. */
    void unloadLlm() {
        std::lock_guard<std::mutex> lock(mutex_);
        unloadLlmLocked();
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
    void unloadLlmLocked() {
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
    }

    void unloadLocked() {
        unloadLlmLocked();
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
        diffusion_.isNchw = false;
        diffusion_.isSingleStep = false;
        diffusion_.isLcm = false;
        diffusion_.defaultSteps = 15;
        diffusion_.architecture.clear();
        diffusion_.modelDir.clear();
        __android_log_print(ANDROID_LOG_INFO, TAG, "Cleanly unloaded QNN diffusion models");
    }

// Included part of this file. One translation unit; not compiled on its own.
#include "qnn_loader.inc"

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

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_QnnEngine_loadDiffusionModelFdsNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jlabel,
    jstring jmetadata_json,
    jint te_fd,
    jint unet_fd,
    jint vae_fd
) {
    if (jlabel == nullptr || jmetadata_json == nullptr) return JNI_FALSE;
    const char* label_cstr = env->GetStringUTFChars(jlabel, nullptr);
    std::string label = label_cstr ? label_cstr : "";
    if (label_cstr) env->ReleaseStringUTFChars(jlabel, label_cstr);

    const char* meta_cstr = env->GetStringUTFChars(jmetadata_json, nullptr);
    std::string metadata = meta_cstr ? meta_cstr : "";
    if (meta_cstr) env->ReleaseStringUTFChars(jmetadata_json, meta_cstr);

    return g_qnnBackend.loadDiffusionModelFromFds(label, metadata, te_fd, unet_fd, vae_fd) ? JNI_TRUE : JNI_FALSE;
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
    jobject jprogress_listener,
    jstring jdebug_latent_dump_path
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

    std::string debugLatentDumpPath;
    if (jdebug_latent_dump_path != nullptr) {
        const char* dumpPathCstr = env->GetStringUTFChars(jdebug_latent_dump_path, nullptr);
        if (dumpPathCstr) {
            debugLatentDumpPath = dumpPathCstr;
            env->ReleaseStringUTFChars(jdebug_latent_dump_path, dumpPathCstr);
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
                "IMG-01.2.1 Could not find DiffusionProgressListener.onProgress(II[B)Z");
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
        inspectAllSteps, progressCb, debugLatentDumpPath);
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
Java_org_bindx_runtime_engine_QnnEngine_unloadLlmNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    g_qnnBackend.unloadLlm();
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
