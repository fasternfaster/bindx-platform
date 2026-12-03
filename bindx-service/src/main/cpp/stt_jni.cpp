#include <jni.h>
#include <android/log.h>
#include <cerrno>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <elf.h>
#include <link.h>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include "c-api.h"
#include "onnxruntime_c_api.h"

#define TAG "BindXSherpaStt"

namespace {

const OrtApi* g_real_ort_api = nullptr;
OrtApi g_wrapped_ort_api{};
std::once_flag g_ort_api_once;
std::once_flag g_ort_hook_once;
bool g_ort_hook_installed = false;

bool parseProcSelfFd(const char* path, int* out_fd) {
    static constexpr const char kPrefix[] = "/proc/self/fd/";
    static constexpr size_t kPrefixLen = sizeof(kPrefix) - 1;
    if (!path || std::strncmp(path, kPrefix, kPrefixLen) != 0) {
        return false;
    }
    const char* num = path + kPrefixLen;
    if (*num == '\0') return false;
    errno = 0;
    char* end = nullptr;
    long parsed = std::strtol(num, &end, 10);
    if (errno != 0 || end == num || *end != '\0' || parsed < 0 || parsed > INT_MAX) {
        return false;
    }
    *out_fd = static_cast<int>(parsed);
    return true;
}

OrtStatus* ORT_API_CALL bindxCreateSession(
    const OrtEnv* env,
    const ORTCHAR_T* model_path,
    const OrtSessionOptions* options,
    OrtSession** out
) NO_EXCEPTION {
    int fd = -1;
    if (parseProcSelfFd(model_path, &fd)) {
        struct stat st{};
        if (fstat(fd, &st) != 0 || st.st_size <= 0) {
            std::string msg = std::string("fstat failed for ") + model_path + ": " + std::strerror(errno);
            return g_real_ort_api->CreateStatus(ORT_NO_SUCHFILE, msg.c_str());
        }
        const size_t size = static_cast<size_t>(st.st_size);
        void* mapped = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
        if (mapped == MAP_FAILED) {
            std::string msg = std::string("mmap failed for ") + model_path + ": " + std::strerror(errno);
            return g_real_ort_api->CreateStatus(ORT_FAIL, msg.c_str());
        }
        OrtStatus* status = g_real_ort_api->CreateSessionFromArray(env, mapped, size, options, out);
        munmap(mapped, size);
        return status;
    }
    return g_real_ort_api->CreateSession(env, model_path, options, out);
}

const OrtApi* ORT_API_CALL bindxOrtGetApi(uint32_t version) NO_EXCEPTION {
    std::call_once(g_ort_api_once, [version]() {
        const OrtApiBase* real_base = ::OrtGetApiBase();
        const OrtApi* real_api = real_base ? real_base->GetApi(version) : nullptr;
        if (real_api) {
            g_real_ort_api = real_api;
            std::memcpy(&g_wrapped_ort_api, real_api, sizeof(OrtApi));
            g_wrapped_ort_api.CreateSession = &bindxCreateSession;
        }
    });
    return g_real_ort_api ? &g_wrapped_ort_api : nullptr;
}

const char* ORT_API_CALL bindxOrtGetVersionString() NO_EXCEPTION {
    const OrtApiBase* real_base = ::OrtGetApiBase();
    return real_base ? real_base->GetVersionString() : "";
}

const OrtApiBase* ORT_API_CALL bindxOrtGetApiBase() NO_EXCEPTION {
    static const OrtApiBase kWrappedBase = {
        &bindxOrtGetApi,
        &bindxOrtGetVersionString,
    };
    return &kWrappedBase;
}

uintptr_t relocateDynamicAddr(ElfW(Addr) base, ElfW(Addr) val) {
    return static_cast<uintptr_t>(val < base ? base + val : val);
}

int hookSherpaPhdrCallback(struct dl_phdr_info* info, size_t /* size */, void* /* data */) {
    if (!info->dlpi_name || std::strstr(info->dlpi_name, "libsherpa-onnx-c-api.so") == nullptr) {
        return 0;
    }

    const ElfW(Dyn)* dyn = nullptr;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const ElfW(Dyn)*>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return 0;

    const ElfW(Sym)* symtab = nullptr;
    const char* strtab = nullptr;
    const ElfW(Rela)* jmprel = nullptr;
    size_t pltrelsz = 0;
    ElfW(Sword) pltrel_type = 0;

    for (const ElfW(Dyn)* d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB:
                symtab = reinterpret_cast<const ElfW(Sym)*>(relocateDynamicAddr(info->dlpi_addr, d->d_un.d_ptr));
                break;
            case DT_STRTAB:
                strtab = reinterpret_cast<const char*>(relocateDynamicAddr(info->dlpi_addr, d->d_un.d_ptr));
                break;
            case DT_JMPREL:
                jmprel = reinterpret_cast<const ElfW(Rela)*>(relocateDynamicAddr(info->dlpi_addr, d->d_un.d_ptr));
                break;
            case DT_PLTRELSZ:
                pltrelsz = static_cast<size_t>(d->d_un.d_val);
                break;
            case DT_PLTREL:
                pltrel_type = static_cast<ElfW(Sword)>(d->d_un.d_val);
                break;
            default:
                break;
        }
    }

    if (!symtab || !strtab || !jmprel || pltrelsz == 0 || pltrel_type != DT_RELA) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Incomplete dynamic info in libsherpa-onnx-c-api.so");
        return 1;
    }

    const size_t count = pltrelsz / sizeof(ElfW(Rela));
    for (size_t i = 0; i < count; ++i) {
#if defined(__LP64__)
        const size_t sym_idx = ELF64_R_SYM(jmprel[i].r_info);
#else
        const size_t sym_idx = ELF32_R_SYM(jmprel[i].r_info);
#endif
        const char* sym_name = strtab + symtab[sym_idx].st_name;
        if (std::strcmp(sym_name, "OrtGetApiBase") != 0) {
            continue;
        }

        void** got_slot = reinterpret_cast<void**>(info->dlpi_addr + jmprel[i].r_offset);
        const long page_size = sysconf(_SC_PAGESIZE);
        if (page_size <= 0) return 1;
        const uintptr_t page_mask = ~(static_cast<uintptr_t>(page_size) - 1);
        void* page_start = reinterpret_cast<void*>(reinterpret_cast<uintptr_t>(got_slot) & page_mask);
        if (mprotect(page_start, static_cast<size_t>(page_size), PROT_READ | PROT_WRITE) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mprotect(RW) failed on GOT: %s", std::strerror(errno));
            return 1;
        }
        *got_slot = reinterpret_cast<void*>(&bindxOrtGetApiBase);
        mprotect(page_start, static_cast<size_t>(page_size), PROT_READ);
        g_ort_hook_installed = true;
        __android_log_print(ANDROID_LOG_INFO, TAG, "Installed zero-copy SAF OrtGetApiBase hook");
        return 1;
    }

    __android_log_print(ANDROID_LOG_ERROR, TAG, "OrtGetApiBase GOT entry not found in libsherpa-onnx-c-api.so");
    return 1;
}

void installOrtFdSessionHook() {
    std::call_once(g_ort_hook_once, []() {
        dl_iterate_phdr(&hookSherpaPhdrCallback, nullptr);
    });
}

bool probeReadableMmapFd(int fd, const char* label) {
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Invalid fd=%d for %s", fd, label);
        return false;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "fstat failed for %s (fd=%d): %s", label, fd, std::strerror(errno));
        return false;
    }
    void* probe = mmap(nullptr, 1, PROT_READ, MAP_SHARED, fd, 0);
    if (probe == MAP_FAILED) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "mmap probe failed for %s (fd=%d): %s", label, fd, std::strerror(errno));
        return false;
    }
    munmap(probe, 1);
    return true;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* /* vm */, void* /* reserved */) {
    installOrtFdSessionHook();
    return JNI_VERSION_1_6;
}

struct SherpaSttContext {
    const SherpaOnnxOnlineRecognizer* recognizer = nullptr;
    const SherpaOnnxOnlineStream* stream = nullptr;
};

static std::string jstringToStdString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    std::string str = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(jstr, chars);
    return str;
}

static jlong initInternal(
    const std::string& encoder,
    const std::string& decoder,
    const std::string& joiner,
    const std::string& tokens,
    int numThreads,
    const std::string& provider,
    const std::string& modelType = ""
) {
    if (encoder.empty() || decoder.empty() || joiner.empty() || tokens.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "initInternal: missing model components: enc=%s dec=%s join=%s tok=%s",
            encoder.c_str(), decoder.c_str(), joiner.c_str(), tokens.c_str());
        return 0;
    }

    for (const auto* path : {&encoder, &decoder, &joiner, &tokens}) {
        if (access(path->c_str(), R_OK) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "initInternal: cannot read %s: %s",
                path->c_str(), strerror(errno));
            return 0;
        }
    }

    SherpaOnnxOnlineRecognizerConfig config;
    std::memset(&config, 0, sizeof(config));

    // 16 kHz 80-dim filterbank
    config.feat_config.sample_rate = 16000;
    config.feat_config.feature_dim = 80;

    // Transducer / Zipformer
    config.model_config.transducer.encoder = encoder.c_str();
    config.model_config.transducer.decoder = decoder.c_str();
    config.model_config.transducer.joiner = joiner.c_str();
    config.model_config.tokens = tokens.c_str();
    config.model_config.num_threads = numThreads > 0 ? numThreads : 2;
    config.model_config.provider = provider.empty() ? "cpu" : provider.c_str();
    if (!modelType.empty()) {
        config.model_config.model_type = modelType.c_str();
    } else {
        config.model_config.model_type = nullptr; // Auto-detect from model metadata
    }

    config.decoding_method = "greedy_search";
    config.enable_endpoint = 1;
    config.rule1_min_trailing_silence = 2.4f;
    config.rule2_min_trailing_silence = 1.2f;
    config.rule3_min_utterance_length = 30.0f;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Initializing SherpaOnnxOnlineRecognizer: enc=%s threads=%d",
        encoder.c_str(), config.model_config.num_threads);

    const SherpaOnnxOnlineRecognizer* recognizer = SherpaOnnxCreateOnlineRecognizer(&config);
    if (!recognizer) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineRecognizer returned null");
        return 0;
    }

    const SherpaOnnxOnlineStream* stream = SherpaOnnxCreateOnlineStream(recognizer);
    if (!stream) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineStream returned null");
        SherpaOnnxDestroyOnlineRecognizer(recognizer);
        return 0;
    }

    auto* ctx = new SherpaSttContext{recognizer, stream};
    __android_log_print(ANDROID_LOG_INFO, TAG, "SherpaSttEngine initialized successfully (ctx=%p)", ctx);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeInit(
    JNIEnv* env,
    jobject /* this */,
    jstring jencoder,
    jstring jdecoder,
    jstring jjoiner,
    jstring jtokens,
    jint num_threads,
    jstring jprovider
) {
    std::string enc = jstringToStdString(env, jencoder);
    std::string dec = jstringToStdString(env, jdecoder);
    std::string join = jstringToStdString(env, jjoiner);
    std::string tok = jstringToStdString(env, jtokens);
    std::string prov = jstringToStdString(env, jprovider);

    return initInternal(enc, dec, join, tok, num_threads, prov);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeInitFromFds(
    JNIEnv* env,
    jobject /* this */,
    jint enc_fd,
    jint dec_fd,
    jint join_fd,
    jbyteArray jtokens_bytes,
    jint num_threads,
    jstring jprovider
) {
    installOrtFdSessionHook();
    if (!g_ort_hook_installed) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "nativeInitFromFds aborted: OrtGetApiBase hook not installed");
        return 0;
    }
    if (!jtokens_bytes) return 0;
    if (!probeReadableMmapFd(enc_fd, "encoder") ||
        !probeReadableMmapFd(dec_fd, "decoder") ||
        !probeReadableMmapFd(join_fd, "joiner")) {
        return 0;
    }

    const jsize tokensLen = env->GetArrayLength(jtokens_bytes);
    jbyte* tokensData = env->GetByteArrayElements(jtokens_bytes, nullptr);
    if (!tokensData || tokensLen <= 0) {
        if (tokensData) env->ReleaseByteArrayElements(jtokens_bytes, tokensData, JNI_ABORT);
        return 0;
    }

    std::string encPath = "/proc/self/fd/" + std::to_string(enc_fd);
    std::string decPath = "/proc/self/fd/" + std::to_string(dec_fd);
    std::string joinPath = "/proc/self/fd/" + std::to_string(join_fd);
    std::string prov = jstringToStdString(env, jprovider);

    SherpaOnnxOnlineRecognizerConfig config;
    std::memset(&config, 0, sizeof(config));
    config.feat_config.sample_rate = 16000;
    config.feat_config.feature_dim = 80;
    config.model_config.transducer.encoder = encPath.c_str();
    config.model_config.transducer.decoder = decPath.c_str();
    config.model_config.transducer.joiner = joinPath.c_str();
    config.model_config.tokens = "";
    config.model_config.tokens_buf = reinterpret_cast<const char*>(tokensData);
    config.model_config.tokens_buf_size = static_cast<int32_t>(tokensLen);
    config.model_config.num_threads = num_threads > 0 ? num_threads : 2;
    config.model_config.provider = prov.empty() ? "cpu" : prov.c_str();
    config.model_config.model_type = nullptr;
    config.decoding_method = "greedy_search";
    config.enable_endpoint = 1;
    config.rule1_min_trailing_silence = 2.4f;
    config.rule2_min_trailing_silence = 1.2f;
    config.rule3_min_utterance_length = 30.0f;

    const SherpaOnnxOnlineRecognizer* recognizer = SherpaOnnxCreateOnlineRecognizer(&config);
    env->ReleaseByteArrayElements(jtokens_bytes, tokensData, JNI_ABORT);

    if (!recognizer) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineRecognizer(zero-copy fd) returned null");
        return 0;
    }

    const SherpaOnnxOnlineStream* stream = SherpaOnnxCreateOnlineStream(recognizer);
    if (!stream) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineStream(zero-copy fd) returned null");
        SherpaOnnxDestroyOnlineRecognizer(recognizer);
        return 0;
    }

    auto* ctx = new SherpaSttContext{recognizer, stream};
    __android_log_print(ANDROID_LOG_INFO, TAG, "SherpaSttEngine initialized via zero-copy SAF mmap (ctx=%p)", ctx);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeFeedPcm(
    JNIEnv* env,
    jobject /* this */,
    jlong ctx_ptr,
    jfloatArray jaudio
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (!ctx || !ctx->recognizer || !ctx->stream || !jaudio) return -1;

    const jsize n = env->GetArrayLength(jaudio);
    if (n <= 0) return 0;
    jfloat* pcm = env->GetFloatArrayElements(jaudio, nullptr);
    if (!pcm) return -1;

    auto t0 = std::chrono::steady_clock::now();

    SherpaOnnxOnlineStreamAcceptWaveform(ctx->stream, 16000, pcm, n);
    while (SherpaOnnxIsOnlineStreamReady(ctx->recognizer, ctx->stream)) {
        SherpaOnnxDecodeOnlineStream(ctx->recognizer, ctx->stream);
    }

    auto t1 = std::chrono::steady_clock::now();
    env->ReleaseFloatArrayElements(jaudio, pcm, JNI_ABORT);

    int64_t elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
    return static_cast<jlong>(elapsed_ms);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeGetPartial(
    JNIEnv* env,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (!ctx || !ctx->recognizer || !ctx->stream) return nullptr;

    const SherpaOnnxOnlineRecognizerResult* r = SherpaOnnxGetOnlineStreamResult(ctx->recognizer, ctx->stream);
    if (!r) return nullptr;

    std::string text = r->text ? r->text : "";
    SherpaOnnxDestroyOnlineRecognizerResult(r);

    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeIsEndpoint(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (!ctx || !ctx->recognizer || !ctx->stream) return JNI_FALSE;

    int is_endpoint = SherpaOnnxOnlineStreamIsEndpoint(ctx->recognizer, ctx->stream);
    return is_endpoint ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeInputFinished(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (!ctx || !ctx->recognizer || !ctx->stream) return;

    SherpaOnnxOnlineStreamInputFinished(ctx->stream);
    while (SherpaOnnxIsOnlineStreamReady(ctx->recognizer, ctx->stream)) {
        SherpaOnnxDecodeOnlineStream(ctx->recognizer, ctx->stream);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeReset(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (!ctx || !ctx->recognizer) return;

    if (ctx->stream) {
        SherpaOnnxDestroyOnlineStream(ctx->stream);
        ctx->stream = nullptr;
    }
    ctx->stream = SherpaOnnxCreateOnlineStream(ctx->recognizer);
    if (!ctx->stream) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "nativeReset: failed to recreate online stream");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeFree(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<SherpaSttContext*>(ctx_ptr);
    if (ctx) {
        if (ctx->stream) {
            SherpaOnnxDestroyOnlineStream(ctx->stream);
        }
        if (ctx->recognizer) {
            SherpaOnnxDestroyOnlineRecognizer(ctx->recognizer);
        }
        delete ctx;
        __android_log_print(ANDROID_LOG_INFO, TAG, "SherpaSttEngine nativeFree complete");
    }
}
