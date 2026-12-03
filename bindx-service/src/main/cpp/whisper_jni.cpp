#include <jni.h>
#include <unistd.h>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <sys/mman.h>
#include <sys/stat.h>
#include <android/log.h>
#include <string>
#include "whisper.h"

#define TAG "BindXWhisper"

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_WhisperEngine_nativeInit(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd
) {
    std::string path;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }
    if (path.empty() && fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "nativeInit: no path or fd");
        return 0;
    }

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = false;

    struct whisper_context* ctx = nullptr;
    if (!path.empty()) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "whisper_init %s", path.c_str());
        ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
        if (!ctx) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_init failed for %s", path.c_str());
            return 0;
        }
    } else {
        struct stat st{};
        if (fstat(fd, &st) != 0 || st.st_size <= 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_init fstat failed for fd=%d: %s", fd, strerror(errno));
            return 0;
        }
        const size_t size = static_cast<size_t>(st.st_size);
        void* mapped = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
        if (mapped == MAP_FAILED) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_init mmap failed for fd=%d: %s", fd, strerror(errno));
            return 0;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "whisper_init zero-copy mmap fd=%d size=%zu", fd, size);
        ctx = whisper_init_from_buffer_with_params(mapped, size, cparams);
        munmap(mapped, size);
        if (!ctx) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_init_from_buffer failed for fd=%d", fd);
            return 0;
        }
    }
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_WhisperEngine_nativeFree(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong ctx_ptr
) {
    auto* ctx = reinterpret_cast<struct whisper_context*>(ctx_ptr);
    if (ctx) whisper_free(ctx);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_WhisperEngine_nativeTranscribe(
    JNIEnv* env,
    jobject /* this */,
    jlong ctx_ptr,
    jfloatArray jaudio,
    jint n_threads
) {
    auto* ctx = reinterpret_cast<struct whisper_context*>(ctx_ptr);
    if (!ctx || jaudio == nullptr) return nullptr;

    const jsize n = env->GetArrayLength(jaudio);
    if (n <= 0) return nullptr;
    jfloat* pcm = env->GetFloatArrayElements(jaudio, nullptr);
    if (!pcm) return nullptr;

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = "en";
    params.n_threads = n_threads > 0 ? (int)n_threads : 4;
    params.no_context = true;
    params.single_segment = true;
    params.no_timestamps = true;
    // Default encoder window is ~30s (audio_ctx=1500). Short clips still pay that
    // unless we scale ctx to the actual audio — this is why tiny.en felt slower than platform STT.
    const float sec = (float)n / 16000.0f;
    int audio_ctx = (int)((sec / 30.0f) * 1500.0f) + 64;
    if (audio_ctx < 128) audio_ctx = 128;
    if (audio_ctx > 1500) audio_ctx = 1500;
    params.audio_ctx = audio_ctx;

    __android_log_print(ANDROID_LOG_INFO, TAG, "whisper_full samples=%d threads=%d audio_ctx=%d (%.2fs)",
        (int)n, params.n_threads, audio_ctx, (double)sec);
    const int rc = whisper_full(ctx, params, pcm, (int)n);
    env->ReleaseFloatArrayElements(jaudio, pcm, JNI_ABORT);
    if (rc != 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_full failed rc=%d", rc);
        return nullptr;
    }

    std::string text;
    const int n_seg = whisper_full_n_segments(ctx);
    for (int i = 0; i < n_seg; i++) {
        const char* seg = whisper_full_get_segment_text(ctx, i);
        if (seg) text += seg;
    }
    if (text.empty()) return nullptr;
    return env->NewStringUTF(text.c_str());
}
