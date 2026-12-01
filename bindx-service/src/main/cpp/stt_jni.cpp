#include <jni.h>
#include <android/log.h>
#include <cerrno>
#include <chrono>
#include <cstring>
#include <fcntl.h>
#include <linux/memfd.h>
#include <string>
#include <sys/syscall.h>
#include <unistd.h>
#include <vector>
#include "c-api.h"

#define TAG "BindXSherpaStt"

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

static int copyFdToMemfd(int srcFd, const char* name) {
    if (srcFd < 0) return -1;
    int mfd = static_cast<int>(syscall(__NR_memfd_create, name, MFD_CLOEXEC));
    if (mfd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "memfd_create(%s) failed: %s", name, strerror(errno));
        return -1;
    }
    if (lseek(srcFd, 0, SEEK_SET) < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "lseek(%s, srcFd=%d) failed: %s", name, srcFd, strerror(errno));
        close(mfd);
        return -1;
    }
    std::vector<char> buf(256 * 1024);
    while (true) {
        ssize_t n = read(srcFd, buf.data(), buf.size());
        if (n < 0) {
            if (errno == EINTR) continue;
            __android_log_print(ANDROID_LOG_ERROR, TAG, "read(%s, srcFd=%d) failed: %s", name, srcFd, strerror(errno));
            close(mfd);
            return -1;
        }
        if (n == 0) break;
        ssize_t off = 0;
        while (off < n) {
            ssize_t w = write(mfd, buf.data() + off, static_cast<size_t>(n - off));
            if (w < 0) {
                if (errno == EINTR) continue;
                __android_log_print(ANDROID_LOG_ERROR, TAG, "write(%s, mfd=%d) failed: %s", name, mfd, strerror(errno));
                close(mfd);
                return -1;
            }
            off += w;
        }
    }
    if (lseek(mfd, 0, SEEK_SET) < 0) {
        close(mfd);
        return -1;
    }
    return mfd;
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
    if (!jtokens_bytes) return 0;
    int enc_mfd = copyFdToMemfd(enc_fd, "sherpa_enc.onnx");
    int dec_mfd = copyFdToMemfd(dec_fd, "sherpa_dec.onnx");
    int join_mfd = copyFdToMemfd(join_fd, "sherpa_join.onnx");
    if (enc_mfd < 0 || dec_mfd < 0 || join_mfd < 0) {
        if (enc_mfd >= 0) close(enc_mfd);
        if (dec_mfd >= 0) close(dec_mfd);
        if (join_mfd >= 0) close(join_mfd);
        return 0;
    }

    std::string encPath = "/proc/self/fd/" + std::to_string(enc_mfd);
    std::string decPath = "/proc/self/fd/" + std::to_string(dec_mfd);
    std::string joinPath = "/proc/self/fd/" + std::to_string(join_mfd);
    std::string prov = jstringToStdString(env, jprovider);

    const jsize tokensLen = env->GetArrayLength(jtokens_bytes);
    jbyte* tokensData = env->GetByteArrayElements(jtokens_bytes, nullptr);
    if (!tokensData || tokensLen <= 0) {
        if (tokensData) env->ReleaseByteArrayElements(jtokens_bytes, tokensData, JNI_ABORT);
        close(enc_mfd);
        close(dec_mfd);
        close(join_mfd);
        return 0;
    }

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
    close(enc_mfd);
    close(dec_mfd);
    close(join_mfd);

    if (!recognizer) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineRecognizer(memfd) returned null");
        return 0;
    }

    const SherpaOnnxOnlineStream* stream = SherpaOnnxCreateOnlineStream(recognizer);
    if (!stream) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SherpaOnnxCreateOnlineStream(memfd) returned null");
        SherpaOnnxDestroyOnlineRecognizer(recognizer);
        return 0;
    }

    auto* ctx = new SherpaSttContext{recognizer, stream};
    __android_log_print(ANDROID_LOG_INFO, TAG, "SherpaSttEngine initialized via RAM memfd (ctx=%p)", ctx);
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
