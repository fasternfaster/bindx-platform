#include <android/log.h>
#include <cstdio>
#include <cstdlib>
#include <dlfcn.h>
#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <mutex>
#include <vector>

#define LOG_TAG "TensorFoldJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using TfCallback = void (*)(void* opaque, const uint8_t* bytes, size_t len);
using FnGenerateMessages = int (*)(const char* modelDir, const uint8_t* messages, size_t len, TfCallback cb, void* ctx);
using FnGenerateRaw = int (*)(const char* modelDir, const uint8_t* prompt, size_t len, TfCallback cb, void* ctx);
using FnStop = void (*)();

namespace {
std::mutex g_lib_mutex;
void* g_lib_handle = nullptr;
FnGenerateMessages g_vk_generate_messages = nullptr;
FnGenerateRaw g_generate_raw = nullptr;
FnStop g_vk_stop = nullptr;
bool g_init_attempted = false;

bool ensureLoaded() {
    std::lock_guard<std::mutex> lock(g_lib_mutex);
    if (g_init_attempted) {
        return g_vk_generate_messages != nullptr && g_vk_stop != nullptr;
    }
    g_init_attempted = true;
    g_lib_handle = dlopen("libtensorfold_vulkan.so", RTLD_NOW);
    if (!g_lib_handle) {
        LOGE("dlopen(libtensorfold_vulkan.so) failed: %s", dlerror());
        return false;
    }
    g_vk_generate_messages = reinterpret_cast<FnGenerateMessages>(dlsym(g_lib_handle, "tf_vk_chat_generate_messages"));
    g_generate_raw = reinterpret_cast<FnGenerateRaw>(dlsym(g_lib_handle, "tf_chat_generate"));
    g_vk_stop = reinterpret_cast<FnStop>(dlsym(g_lib_handle, "tf_vk_chat_stop"));
    if (!g_vk_generate_messages || !g_vk_stop) {
        LOGE("Required TensorFold symbols missing: gen=%p stop=%p", g_vk_generate_messages, g_vk_stop);
        return false;
    }
    LOGI("libtensorfold_vulkan.so loaded successfully.");
    return true;
}

struct StreamCtx {
    JNIEnv* env;
    jobject bridge;
    jmethodID onDeltaMethod;
    size_t prevLen;
    bool cancelled;
    std::vector<uint8_t> pendingTail;
};

void applyTensorFoldEnv(
    jint jMaxTokens,
    jboolean jFastMode,
    jint jExpBits,
    jint jCacheMib,
    jboolean jMtpEnabled,
    jint jPrefillChunk
) {
    char buf[16];
    if (jMaxTokens > 0) {
        int clamped = jMaxTokens > 1024 ? 1024 : static_cast<int>(jMaxTokens);
        std::snprintf(buf, sizeof(buf), "%d", clamped);
        setenv("TF_VK_CHAT_MAX_TOKENS", buf, 1);
    }
    setenv("TF_VK_Q4", jFastMode ? "1" : "0", 1);
    int bits = jExpBits < 2 ? 2 : (jExpBits > 4 ? 4 : static_cast<int>(jExpBits));
    std::snprintf(buf, sizeof(buf), "%d", bits);
    setenv("TF_VK_EXP_BITS", buf, 1);
    if (jCacheMib > 0) {
        int mb = jCacheMib < 256 ? 256 : (jCacheMib > 4608 ? 4608 : static_cast<int>(jCacheMib));
        std::snprintf(buf, sizeof(buf), "%d", mb);
        setenv("TF_VK_CACHE_MB", buf, 1);
    } else {
        unsetenv("TF_VK_CACHE_MB");
    }
    setenv("TF_VK_MTP", jMtpEnabled ? "1" : "0", 1);
    if (jPrefillChunk >= 2) {
        int chunk = jPrefillChunk > 512 ? 512 : static_cast<int>(jPrefillChunk);
        std::snprintf(buf, sizeof(buf), "%d", chunk);
        setenv("TF_VK_PREFILL_CHUNK", buf, 1);
    } else {
        setenv("TF_VK_PREFILL_CHUNK", "0", 1);
    }
}

void flushPendingTail(StreamCtx& ctx) {
    if (ctx.cancelled || ctx.pendingTail.empty()) return;
    jbyteArray arr = ctx.env->NewByteArray(static_cast<jsize>(ctx.pendingTail.size()));
    if (!arr) return;
    ctx.env->SetByteArrayRegion(
        arr,
        0,
        static_cast<jsize>(ctx.pendingTail.size()),
        reinterpret_cast<const jbyte*>(ctx.pendingTail.data())
    );
    ctx.env->CallBooleanMethod(ctx.bridge, ctx.onDeltaMethod, arr);
    ctx.env->DeleteLocalRef(arr);
    if (ctx.env->ExceptionCheck()) {
        ctx.env->ExceptionClear();
    }
    ctx.pendingTail.clear();
}

void onTokenCallback(void* opaque, const uint8_t* bytes, size_t len) {
    auto* ctx = static_cast<StreamCtx*>(opaque);
    if (!ctx || ctx->cancelled || !bytes) {
        return;
    }
    // TensorFold's tokenizer.decode(..., true) emits U+FFFD (0xEF 0xBF 0xBD) when a
    // multi-byte UTF-8 sequence (e.g. a 4-byte emoji) is split across two BPE tokens.
    // Hold back any trailing 0xEF 0xBF 0xBD until the next token completes the codepoint.
    size_t safeLen = len;
    while (safeLen >= 3 &&
           bytes[safeLen - 3] == 0xEF &&
           bytes[safeLen - 2] == 0xBF &&
           bytes[safeLen - 1] == 0xBD) {
        safeLen -= 3;
    }
    ctx->pendingTail.assign(bytes + safeLen, bytes + len);

    if (safeLen <= ctx->prevLen) {
        return;
    }
    size_t deltaLen = safeLen - ctx->prevLen;
    const uint8_t* deltaPtr = bytes + ctx->prevLen;
    ctx->prevLen = safeLen;

    jbyteArray arr = ctx->env->NewByteArray(static_cast<jsize>(deltaLen));
    if (!arr) {
        ctx->cancelled = true;
        if (g_vk_stop) g_vk_stop();
        return;
    }
    ctx->env->SetByteArrayRegion(arr, 0, static_cast<jsize>(deltaLen), reinterpret_cast<const jbyte*>(deltaPtr));
    jboolean keepGoing = ctx->env->CallBooleanMethod(ctx->bridge, ctx->onDeltaMethod, arr);
    ctx->env->DeleteLocalRef(arr);

    if (ctx->env->ExceptionCheck()) {
        ctx->env->ExceptionClear();
        ctx->cancelled = true;
        if (g_vk_stop) g_vk_stop();
        return;
    }
    if (!keepGoing) {
        ctx->cancelled = true;
        if (g_vk_stop) g_vk_stop();
    }
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_TensorFoldEngine_nativeIsAvailable(JNIEnv*, jobject) {
    return ensureLoaded() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_TensorFoldEngine_nativeGenerateMessages(
    JNIEnv* env,
    jobject,
    jstring jModelDir,
    jbyteArray jMessagesUtf8,
    jobject jBridge,
    jint jMaxTokens,
    jboolean jFastMode,
    jint jExpBits,
    jint jCacheMib,
    jboolean jMtpEnabled,
    jint jPrefillChunk
) {
    if (!ensureLoaded()) return -10;
    const char* modelDir = env->GetStringUTFChars(jModelDir, nullptr);
    if (!modelDir) return -11;
    jsize msgLen = env->GetArrayLength(jMessagesUtf8);
    jbyte* msgBytes = env->GetByteArrayElements(jMessagesUtf8, nullptr);
    if (!msgBytes) {
        env->ReleaseStringUTFChars(jModelDir, modelDir);
        return -11;
    }

    jclass bridgeCls = env->GetObjectClass(jBridge);
    jmethodID onDelta = env->GetMethodID(bridgeCls, "onDeltaBytes", "([B)Z");
    env->DeleteLocalRef(bridgeCls);
    if (!onDelta) {
        env->ReleaseByteArrayElements(jMessagesUtf8, msgBytes, JNI_ABORT);
        env->ReleaseStringUTFChars(jModelDir, modelDir);
        return -12;
    }

    applyTensorFoldEnv(jMaxTokens, jFastMode, jExpBits, jCacheMib, jMtpEnabled, jPrefillChunk);
    StreamCtx ctx{env, jBridge, onDelta, 0, false, {}};
    int rc = g_vk_generate_messages(
        modelDir,
        reinterpret_cast<const uint8_t*>(msgBytes),
        static_cast<size_t>(msgLen),
        onTokenCallback,
        &ctx
    );
    flushPendingTail(ctx);

    env->ReleaseByteArrayElements(jMessagesUtf8, msgBytes, JNI_ABORT);
    env->ReleaseStringUTFChars(jModelDir, modelDir);
    return rc;
}

JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_TensorFoldEngine_nativeGenerateRaw(
    JNIEnv* env,
    jobject,
    jstring jModelDir,
    jbyteArray jPromptUtf8,
    jobject jBridge,
    jint jMaxTokens,
    jboolean jFastMode,
    jint jExpBits,
    jint jCacheMib,
    jboolean jMtpEnabled,
    jint jPrefillChunk
) {
    if (!ensureLoaded() || !g_generate_raw) return -10;
    const char* modelDir = env->GetStringUTFChars(jModelDir, nullptr);
    if (!modelDir) return -11;
    jsize promptLen = env->GetArrayLength(jPromptUtf8);
    jbyte* promptBytes = env->GetByteArrayElements(jPromptUtf8, nullptr);
    if (!promptBytes) {
        env->ReleaseStringUTFChars(jModelDir, modelDir);
        return -11;
    }

    jclass bridgeCls = env->GetObjectClass(jBridge);
    jmethodID onDelta = env->GetMethodID(bridgeCls, "onDeltaBytes", "([B)Z");
    env->DeleteLocalRef(bridgeCls);
    if (!onDelta) {
        env->ReleaseByteArrayElements(jPromptUtf8, promptBytes, JNI_ABORT);
        env->ReleaseStringUTFChars(jModelDir, modelDir);
        return -12;
    }

    applyTensorFoldEnv(jMaxTokens, jFastMode, jExpBits, jCacheMib, jMtpEnabled, jPrefillChunk);
    StreamCtx ctx{env, jBridge, onDelta, 0, false, {}};
    int rc = g_generate_raw(
        modelDir,
        reinterpret_cast<const uint8_t*>(promptBytes),
        static_cast<size_t>(promptLen),
        onTokenCallback,
        &ctx
    );
    flushPendingTail(ctx);

    env->ReleaseByteArrayElements(jPromptUtf8, promptBytes, JNI_ABORT);
    env->ReleaseStringUTFChars(jModelDir, modelDir);
    return rc;
}

JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_TensorFoldEngine_nativeStop(JNIEnv*, jobject) {
    if (ensureLoaded() && g_vk_stop) {
        g_vk_stop();
    }
}

} // extern "C"
