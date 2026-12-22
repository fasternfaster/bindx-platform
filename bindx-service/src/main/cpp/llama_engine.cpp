#include <jni.h>
#include <unistd.h>
#include <sys/auxv.h>
#include <sys/system_properties.h>
#include <android/log.h>
#include <functional>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <vector>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <exception>
#include <limits>
#include <memory>
#include <atomic>
#include <condition_variable>
#include <thread>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <dirent.h>
#include <sys/stat.h>
#include <sstream>
#include "llama.h"
#include "chat.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "fit.h"
#include "pipe_signal.h"
#include "warm_frame.h"
#include "thought_skip.h"
#include "chat_turns.h"
#include "speculative.h"
#ifdef BINDX_LFM3_HTP
#include "lfm3_htp_session.h"
#endif

#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1 << 13)
#endif

#define TAG "BindXLlama"

// The engine is one translation unit split over these parts (Sprint 26). Order matters.
#include "llama_engine_state.inc"
#include "llama_engine_load.inc"
#include "llama_speech_out.inc"
#include "llama_media.inc"
#include "llama_text_util.inc"
// Needs the text helpers above: it trims a partial glyph out of the live transcript.
#include "llama_live_asr.inc"

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_generateTokens(
    JNIEnv* env,
    jobject thiz,
    jstring jprompt,
    jint max_tokens,
    jfloat temperature,
    jint top_k,
    jfloat top_p,
    jobjectArray jframes,
    jintArray jframe_widths,
    jintArray jframe_heights,
    jobjectArray jaudio_clips,
    jintArray jaudio_counts,
    jboolean japply_chat_template,
    jint max_thought_tokens,
    jint thought_context_reserve,
    jboolean jwarm_suffix,
    jboolean jframes_are_video,
    jobject jlistener,
    jboolean jmixed_audio,
    jstring jmixed_voice,
    jstring jmessages,
    jstring jtools
) {
// Included part of generateTokens. One translation unit; not compiled on its own.
#include "llama_generate_prompt.inc"

// Included part of generateTokens. One translation unit; not compiled on its own.
#include "llama_generate_sample.inc"

// Included part of generateTokens. One translation unit; not compiled on its own.
#include "llama_generate_emit.inc"
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_clearKvNative(JNIEnv*, jobject) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    if (!g_active.ctx) return;
    {
        ScopedGpuComputeLock gpu(LockRole::Other);
        llama_memory_t mem = llama_get_memory(g_active.ctx);
        if (mem) llama_memory_clear(mem, true);
    }
    g_thought_span_known = true;
    g_thought_lo = -1;
    g_thought_hi = -1;
    g_kv_tokens.clear();
#ifdef BINDX_LFM3_HTP
    if (g_active.lfm3_htp != nullptr) {
        g_active.lfm3_htp->resetState();
        g_active.lfm3_htp_pos = 0;
    }
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_thoughtSpanKnownNative(JNIEnv*, jobject) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    return g_thought_span_known ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_stateSizeNative(JNIEnv*, jobject) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    if (!g_active.ctx) return 0;
    return (jlong)llama_state_get_size(g_active.ctx);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_captureStateNative(JNIEnv* env, jobject) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    if (!g_active.ctx) return nullptr;
    size_t n = llama_state_get_size(g_active.ctx);
    if (n == 0 || n > static_cast<size_t>(std::numeric_limits<jsize>::max())) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(n));
    if (arr == nullptr) return nullptr;
    std::vector<uint8_t> buf(n);
    size_t copied = 0;
    {
        ScopedGpuComputeLock gpu(LockRole::Other);
        copied = llama_state_get_data(g_active.ctx, buf.data(), n);
    }
    if (copied == 0) return nullptr;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(copied), reinterpret_cast<const jbyte*>(buf.data()));
    return arr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_restoreStateNative(JNIEnv* env, jobject, jbyteArray bytes) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    if (!g_active.ctx || bytes == nullptr) return JNI_FALSE;
    jsize n = env->GetArrayLength(bytes);
    if (n <= 0) return JNI_FALSE;
    std::vector<uint8_t> buf(static_cast<size_t>(n));
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(buf.data()));
    size_t read = 0;
    {
        ScopedGpuComputeLock gpu(LockRole::Other);
        read = llama_state_set_data(g_active.ctx, buf.data(), static_cast<size_t>(n));
    }
    if (read > 0) {
        g_kv_tokens.clear();
        return JNI_TRUE;
    }
    return JNI_FALSE;
}
