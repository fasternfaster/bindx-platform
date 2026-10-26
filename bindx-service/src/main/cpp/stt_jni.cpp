#include <jni.h>
#include <android/log.h>
#include <chrono>
#include <filesystem>
#include <string>
#include <vector>
#include <cstring>
#include "c-api.h"

#define TAG "BindXSherpaStt"

namespace fs = std::filesystem;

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

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_SherpaSttEngine_nativeInitFromDir(
    JNIEnv* env,
    jobject /* this */,
    jstring jmodel_dir,
    jint num_threads,
    jstring jprovider
) {
    std::string dir_path = jstringToStdString(env, jmodel_dir);
    if (dir_path.empty() || !fs::exists(dir_path) || !fs::is_directory(dir_path)) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "nativeInitFromDir: invalid dir: %s", dir_path.c_str());
        return 0;
    }

    std::string encoder, decoder, joiner, tokens;
    std::string encoder_int8, joiner_int8;

    std::error_code ec;
    for (const auto& entry : fs::directory_iterator(dir_path, ec)) {
        if (!entry.is_regular_file()) continue;
        std::string filename = entry.path().filename().string();
        std::string fullpath = entry.path().string();

        if (filename == "tokens.txt") {
            tokens = fullpath;
        } else if (filename.find("encoder") != std::string::npos && filename.find(".onnx") != std::string::npos) {
            if (filename.find(".int8.onnx") != std::string::npos) {
                encoder_int8 = fullpath;
            } else {
                encoder = fullpath;
            }
        } else if (filename.find("decoder") != std::string::npos && filename.find(".onnx") != std::string::npos) {
            decoder = fullpath;
        } else if (filename.find("joiner") != std::string::npos && filename.find(".onnx") != std::string::npos) {
            if (filename.find(".int8.onnx") != std::string::npos) {
                joiner_int8 = fullpath;
            } else {
                joiner = fullpath;
            }
        }
    }

    // Prefer int8 quantized models if available for fast mobile execution
    std::string final_encoder = !encoder_int8.empty() ? encoder_int8 : encoder;
    std::string final_joiner = !joiner_int8.empty() ? joiner_int8 : joiner;

    std::string prov = jstringToStdString(env, jprovider);
    return initInternal(final_encoder, decoder, final_joiner, tokens, num_threads, prov);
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
