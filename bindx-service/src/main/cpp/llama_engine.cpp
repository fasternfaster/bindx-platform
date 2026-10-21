#include <jni.h>
#include <unistd.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <exception>
#include <limits>
#include <memory>
#include "llama.h"
#include "chat.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "pipe_signal.h"

#define TAG "BindXLlama"

struct ModelInstance {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    mtmd_context* mtmd = nullptr;
    int fd = -1;
    int mmproj_fd = -1;
    int n_threads = 4;
    size_t size = 0;
    common_chat_templates_ptr templates;
    bool template_can_think = false;
};

static ModelInstance g_active;
static std::mutex g_active_mutex;
static bool g_thought_span_known = true;
static llama_pos g_thought_lo = -1;
static llama_pos g_thought_hi = -1;

static void llama_log_callback_android(ggml_log_level level, const char* text, void* /* user_data */) {
    if (!text || text[0] == '\0') return;
    std::string s(text);
    while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) {
        s.pop_back();
    }
    if (s.empty()) return;

    android_LogPriority prio = ANDROID_LOG_INFO;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default:                   prio = ANDROID_LOG_INFO;  break;
    }
    __android_log_print(prio, TAG, "%s", s.c_str());
}

JNIEXPORT jint JNI_OnLoad(JavaVM* /* vm */, void* /* reserved */) {
    llama_log_set(llama_log_callback_android, nullptr);
    llama_backend_init();
    bindx_ignore_sigpipe();
    __android_log_print(ANDROID_LOG_INFO, TAG, "llama_backend_init() completed successfully.");
    return JNI_VERSION_1_6;
}

static void unload_locked() {
    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
    }
    if (g_active.mmproj_fd >= 0) {
        close(g_active.mmproj_fd);
        g_active.mmproj_fd = -1;
    }
    if (g_active.ctx != nullptr) {
        llama_free(g_active.ctx);
        g_active.ctx = nullptr;
    }
    if (g_active.model != nullptr) {
        llama_model_free(g_active.model);
        g_active.model = nullptr;
    }
    g_active.vocab = nullptr;
    g_active.templates.reset();
    g_active.template_can_think = false;
    if (g_active.fd >= 0) {
        close(g_active.fd);
        g_active.fd = -1;
    }
    g_active.n_threads = 4;
    g_active.size = 0;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Active llama model unloaded.");
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_unloadModel(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    unload_locked();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_isModelResident(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    return g_active.model != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_getResidentSize(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    return static_cast<jlong>(g_active.size);
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_setNativeLibraryDirNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jlib_dir
) {
    if (jlib_dir == nullptr) return;
    const char* lib_dir = env->GetStringUTFChars(jlib_dir, nullptr);
    if (lib_dir) {
        std::string adsp_path = std::string(lib_dir) + ";/data/user/0/org.bindx.runtime/app_qnn_libs;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp";
        setenv("ADSP_LIBRARY_PATH", adsp_path.c_str(), 1);
        __android_log_print(ANDROID_LOG_INFO, TAG, "ADSP_LIBRARY_PATH configured: %s", adsp_path.c_str());
        env->ReleaseStringUTFChars(jlib_dir, lib_dir);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd,
    jlong file_size,
    jint n_ctx,
    jint n_threads
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    unload_locked();

    std::string path_str;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path_str = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }

    bool path_readable = false;
    if (!path_str.empty()) {
        if (access(path_str.c_str(), R_OK) == 0) {
            path_readable = true;
        } else {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Path %s not directly readable (errno: %d, %s). Checking FD...",
                                path_str.c_str(), errno, strerror(errno));
        }
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.check_tensors = true;
    mparams.n_gpu_layers = 0; // Pure CPU fallback on Android

    llama_model* model = nullptr;

    // Route 1: Direct file path if readable (app internal data or test runner)
    if (path_readable) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model directly from path: %s", path_str.c_str());
        model = llama_model_load_from_file(path_str.c_str(), mparams);
    }

    // Route 0 (Direct FD / mmap Ingestion): dup(fd) + fdopen to feed fileno(fp) into llama.cpp mmap
    if (!model && fd >= 0) {
        int dup_fd = dup(fd);
        if (dup_fd >= 0) {
            FILE* fp = fdopen(dup_fd, "rb");
            if (fp) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model via detached FD (orig_fd=%d, dup_fd=%d, size=%lld)",
                                    fd, dup_fd, static_cast<long long>(file_size));
                model = llama_model_load_from_file_ptr(fp, mparams);
                std::fclose(fp); // Closes dup_fd cleanly
            } else {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "fdopen failed on dup_fd=%d: %s", dup_fd, strerror(errno));
                close(dup_fd);
            }
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "dup(fd=%d) failed: %s", fd, strerror(errno));
        }
    }

    // Deterministically close original detached FD (from ParcelFileDescriptor.detachFd)
    if (fd >= 0) {
        close(fd);
    }

    if (!model) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to load llama model (path='%s', fd=%d)", path_str.c_str(), fd);
        return JNI_FALSE;
    }

    int ctx_size = n_ctx > 0 ? (int)n_ctx : 4096;
    if (ctx_size < 512) ctx_size = 512;
    if (ctx_size > 131072) ctx_size = 131072;
    int threads = n_threads > 0 ? (int)n_threads : 4;
    if (threads < 1) threads = 1;
    if (threads > 16) threads = 16;
    int batch = ctx_size < 512 ? ctx_size : 512;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = ctx_size;
    cparams.n_batch = batch;
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Context params: n_ctx=%d n_threads=%d n_batch=%d",
                        ctx_size, threads, batch);

    llama_context* ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to initialize llama_context from model");
        llama_model_free(model);
        return JNI_FALSE;
    }

    const llama_vocab* vocab = llama_model_get_vocab(model);

    g_active.model = model;
    g_active.ctx = ctx;
    g_active.vocab = vocab;
    g_active.fd = -1;
    g_active.n_threads = threads;
    g_active.size = file_size > 0 ? static_cast<size_t>(file_size) : static_cast<size_t>(llama_model_size(model));
    try {
        g_active.templates = common_chat_templates_init(model, "");
        g_active.template_can_think = common_chat_templates_support_enable_thinking(g_active.templates.get());
        __android_log_print(ANDROID_LOG_INFO, TAG, "Chat template ready. enable_thinking=%d",
                            g_active.template_can_think ? 1 : 0);
    } catch (const std::exception& e) {
        g_active.templates.reset();
        g_active.template_can_think = false;
        __android_log_print(ANDROID_LOG_WARN, TAG, "Chat template init failed: %s", e.what());
    }

    __android_log_print(ANDROID_LOG_INFO, TAG, "Model successfully resident in memory! Size: %zu bytes", g_active.size);
    return JNI_TRUE;
}

static bool vocab_has_token(const llama_vocab* vocab, const char* name) {
    if (vocab == nullptr || name == nullptr) return false;
    llama_token tok = LLAMA_TOKEN_NULL;
    int32_t n = llama_tokenize(vocab, name, (int32_t)strlen(name), &tok, 1, false, true);
    if (n == 1 && tok != LLAMA_TOKEN_NULL) {
        const char* text = llama_vocab_get_text(vocab, tok);
        if (text != nullptr && strcmp(text, name) == 0) {
            return true;
        }
    }
    return false;
}

static const char* resolve_chat_template(const llama_model* model, const llama_vocab* vocab) {
    if (model == nullptr) return nullptr;
    const char* chat_tmpl = llama_model_chat_template(model, nullptr);
    if (chat_tmpl != nullptr && chat_tmpl[0] != '\0') {
        return chat_tmpl;
    }
    if (vocab == nullptr) return nullptr;
    if (vocab_has_token(vocab, "<|turn>")) {
        return "gemma4";
    }
    if (vocab_has_token(vocab, "<start_of_turn>")) {
        return "gemma";
    }
    if (vocab_has_token(vocab, "<|start_header_id|>")) {
        return "llama3";
    }
    if (vocab_has_token(vocab, "<|im_start|>")) {
        return "chatml";
    }
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_getChatTemplateNative(
    JNIEnv* env,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.model) return nullptr;
    const char* chat_tmpl = resolve_chat_template(g_active.model, g_active.vocab);
    if (!chat_tmpl) return nullptr;
    return env->NewStringUTF(chat_tmpl);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadMmprojNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);

    std::string path_str;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path_str = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }

    std::string fname;
    int kept_fd = -1;
    if (!path_str.empty() && access(path_str.c_str(), R_OK) == 0) {
        fname = path_str;
    } else if (fd >= 0) {
        int dup_fd = dup(fd);
        if (dup_fd >= 0) {
            fname = std::string("/proc/self/fd/") + std::to_string(dup_fd);
            kept_fd = dup_fd;
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mmproj dup(fd=%d) failed: %s", fd, strerror(errno));
        }
    }
    if (fd >= 0) {
        close(fd);
    }

    if (g_active.model == nullptr || fname.empty()) {
        if (kept_fd >= 0) close(kept_fd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "mmproj load skipped: model resident=%d path='%s'",
                            g_active.model != nullptr, path_str.c_str());
        if (g_active.model != nullptr) unload_locked();
        return JNI_FALSE;
    }

    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
    }
    if (g_active.mmproj_fd >= 0) {
        close(g_active.mmproj_fd);
        g_active.mmproj_fd = -1;
    }

    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = false;
    params.warmup = false;
    params.print_timings = false;
    params.n_threads = g_active.n_threads;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Loading mmproj from %s", fname.c_str());
    mtmd_context* mtmd = mtmd_init_from_file(fname.c_str(), g_active.model, params);
    if (mtmd == nullptr) {
        if (kept_fd >= 0) close(kept_fd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "mtmd_init_from_file failed for '%s'", fname.c_str());
        unload_locked();
        return JNI_FALSE;
    }

    g_active.mtmd = mtmd;
    g_active.mmproj_fd = kept_fd;
    __android_log_print(ANDROID_LOG_INFO, TAG, "MMPROJ_LOADED vision=%d audio=%d",
                        mtmd_support_vision(mtmd) ? 1 : 0,
                        mtmd_support_audio(mtmd) ? 1 : 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_isMmprojResidentNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    return g_active.mtmd != nullptr ? JNI_TRUE : JNI_FALSE;
}

// Lane 3 pixels are tightly packed RGBA_8888. libmtmd wants RGB, and it copies
// that buffer into the bitmap, so the mapped SharedMemory is only read here.
static mtmd::bitmap_ptr bitmap_from_rgba(JNIEnv* env, jobject jframe, jint width, jint height) {
    mtmd::bitmap_ptr empty(nullptr);
    if (width <= 0 || height <= 0 || width > 3840 || height > 2160) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL size %dx%d", (int)width, (int)height);
        return empty;
    }
    void* address = env->GetDirectBufferAddress(jframe);
    if (address == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame is not a direct buffer");
        return empty;
    }
    jclass bufferClass = env->FindClass("java/nio/Buffer");
    if (bufferClass == nullptr) {
        env->ExceptionClear();
        return empty;
    }
    jmethodID positionId = env->GetMethodID(bufferClass, "position", "()I");
    jmethodID limitId = env->GetMethodID(bufferClass, "limit", "()I");
    if (positionId == nullptr || limitId == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(bufferClass);
        return empty;
    }
    jint position = env->CallIntMethod(jframe, positionId);
    jint limit = env->CallIntMethod(jframe, limitId);
    env->DeleteLocalRef(bufferClass);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return empty;
    }
    if (position < 0 || limit < position) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL truncated frame");
        return empty;
    }
    const size_t len = (size_t)(limit - position);
    const unsigned char* data = static_cast<const unsigned char*>(address) + position;

    // Auto-detect compressed image format (JPEG magic: 0xFF 0xD8 0xFF)
    if (len >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF) {
        auto wrapper = mtmd_helper_bitmap_init_from_buf(
            g_active.mtmd,
            data,
            len,
            false,
            mtmd_helper_init_opt_default()
        );
        if (wrapper.bitmap == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL jpeg decode");
            return empty;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_INGEST_JPEG %zu bytes", len);
        return mtmd::bitmap_ptr(wrapper.bitmap);
    }

    const size_t pixels = (size_t)width * (size_t)height;
    const size_t need = pixels * 4;
    if (len < need) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL truncated frame");
        return empty;
    }
    const unsigned char* rgba = data;
    std::vector<unsigned char> rgb(pixels * 3);
    for (size_t i = 0; i < pixels; ++i) {
        rgb[i * 3] = rgba[i * 4];
        rgb[i * 3 + 1] = rgba[i * 4 + 1];
        rgb[i * 3 + 2] = rgba[i * 4 + 2];
    }
    mtmd_bitmap* raw = mtmd_bitmap_init((uint32_t)width, (uint32_t)height, rgb.data());
    if (raw == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL bitmap init");
        return empty;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_INGEST %dx%d", (int)width, (int)height);
    return mtmd::bitmap_ptr(raw);
}

static bool eval_media_prompt(const std::string& formatted, mtmd_bitmap* bitmap, int* n_tokens_out) {
    const char* marker_c = mtmd_get_marker(g_active.mtmd);
    if (marker_c == nullptr || marker_c[0] == '\0') {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL empty media marker");
        return false;
    }
    const std::string marker(marker_c);
    size_t count = 0;
    for (size_t pos = 0; (pos = formatted.find(marker, pos)) != std::string::npos; pos += marker.size()) {
        count++;
    }
    if (count != 1) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL marker count %zu", count);
        return false;
    }

    mtmd::input_chunks_ptr chunks(mtmd_input_chunks_init());
    if (!chunks) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL chunks init");
        return false;
    }
    mtmd_input_text text;
    text.text = formatted.c_str();
    text.text_len = formatted.size();
    text.add_special = true;
    text.parse_special = true;
    const mtmd_bitmap* views[1] = { bitmap };
    int32_t tres = mtmd_tokenize(g_active.mtmd, chunks.get(), &text, views, 1);
    if (tres != 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL tokenize %d", (int)tres);
        return false;
    }

    llama_memory_t mem = llama_get_memory(g_active.ctx);
    if (mem) {
        llama_memory_clear(mem, true);
    }

    int32_t n_batch = (int32_t)llama_n_batch(g_active.ctx);
    if (n_batch <= 0) n_batch = 512;
    llama_pos new_n_past = 0;
    int32_t eres = mtmd_helper_eval_chunks(
        g_active.mtmd,
        g_active.ctx,
        chunks.get(),
        0,
        0,
        n_batch,
        true,
        &new_n_past
    );
    int n_tokens = (int)mtmd_helper_get_n_tokens(chunks.get());
    if (eres != 0 || n_tokens <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL eval %d tokens %d", (int)eres, n_tokens);
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_EVAL tokens=%d n_past=%d", n_tokens, (int)new_n_past);
    *n_tokens_out = n_tokens;
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelFromFd(
    JNIEnv* env,
    jobject thiz,
    jint file_descriptor,
    jlong file_size
) {
    return Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(env, thiz, nullptr, file_descriptor, file_size, 4096, 4);
}

// Safely converts arbitrary UTF-8 / byte data into a valid Java UTF-16 jstring, replacing
// invalid/stray bytes with U+FFFD to avoid Android CheckJNI Modified-UTF8 aborts.
static jstring create_safe_jstring(JNIEnv* env, const std::string& utf8) {
    std::vector<jchar> u16;
    u16.reserve(utf8.size());
    const uint8_t* p = reinterpret_cast<const uint8_t*>(utf8.data());
    const uint8_t* end = p + utf8.size();

    while (p < end) {
        uint8_t c = *p;
        if (c < 0x80) {
            u16.push_back(static_cast<jchar>(c));
            p += 1;
        } else if ((c & 0xE0) == 0xC0) {
            if (p + 1 < end && (p[1] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x1F) << 6) | (p[1] & 0x3F);
                if (cp >= 0x80) {
                    u16.push_back(static_cast<jchar>(cp));
                    p += 2;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else if ((c & 0xF0) == 0xE0) {
            if (p + 2 < end && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x0F) << 12) | ((p[1] & 0x3F) << 6) | (p[2] & 0x3F);
                if (cp >= 0x800 && (cp < 0xD800 || cp > 0xDFFF)) {
                    u16.push_back(static_cast<jchar>(cp));
                    p += 3;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else if ((c & 0xF8) == 0xF0) {
            if (p + 3 < end && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 && (p[3] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x07) << 18) | ((p[1] & 0x3F) << 12) | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    cp -= 0x10000;
                    u16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
                    u16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
                    p += 4;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else {
            u16.push_back(0xFFFD);
            p += 1;
        }
    }
    return env->NewString(u16.data(), static_cast<jsize>(u16.size()));
}

// Determines the number of trailing bytes at the end of `s` that form an incomplete multi-byte UTF-8 sequence.
// Returns 0 if `s` ends on a complete UTF-8 boundary (or contains trailing bytes that cannot form a valid sequence).
static size_t get_trailing_incomplete_utf8_bytes(const std::string& s) {
    if (s.empty()) return 0;

    size_t len = s.size();
    for (size_t i = 1; i <= 4 && i <= len; ++i) {
        unsigned char c = static_cast<unsigned char>(s[len - i]);
        if ((c & 0xC0) != 0x80) {
            // Found the lead byte of the trailing sequence
            size_t expected = 1;
            if ((c & 0x80) == 0x00) {
                expected = 1;
            } else if ((c & 0xE0) == 0xC0) {
                expected = 2;
            } else if ((c & 0xF0) == 0xE0) {
                expected = 3;
            } else if ((c & 0xF8) == 0xF0) {
                expected = 4;
            } else {
                return 0; // Invalid lead byte (>= 0xF8)
            }

            if (i < expected) {
                return i; // `i` bytes accumulated so far, `expected` needed
            } else {
                return 0; // Complete sequence
            }
        }
    }
    return 0;
}

static jmethodID turn_method(JNIEnv* env, jclass clazz, const char* name, const char* sig) {
    jmethodID method = env->GetMethodID(clazz, name, sig);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return method;
}

static void call_turn_beat(JNIEnv* env, jobject engine, jmethodID method, jint context_tokens) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, context_tokens);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_turn_prefill(JNIEnv* env, jobject engine, jmethodID method, jint prompt_tokens, jlong prefill_ms) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, prompt_tokens, prefill_ms);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_turn_counts(
    JNIEnv* env,
    jobject engine,
    jmethodID method,
    jint prompt_tokens,
    jint completion_tokens,
    jint context_tokens,
    jlong prefill_ms
) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, prompt_tokens, completion_tokens, context_tokens, prefill_ms);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// True when the formatted prompt already starts with the BOS piece.
// llama_tokenize(add_special=true) would add a second one.
static bool starts_with_bos_piece(const std::string& text) {
    if (!g_active.vocab || text.empty()) return false;
    const llama_token bos = llama_vocab_bos(g_active.vocab);
    if (bos == LLAMA_TOKEN_NULL) return false;
    const std::string piece = common_token_to_piece(g_active.vocab, bos, true);
    return !piece.empty() && text.size() >= piece.size() && text.compare(0, piece.size(), piece) == 0;
}

static int tokenize_count(const std::string& formatted) {
    if (!g_active.vocab) return -1;
    const bool add_special = !starts_with_bos_piece(formatted);
    std::vector<llama_token> tokens(formatted.size() + 64);
    int n_tokens = llama_tokenize(
        g_active.vocab,
        formatted.c_str(),
        (int32_t)formatted.length(),
        tokens.data(),
        (int32_t)tokens.size(),
        add_special,
        true);
    if (n_tokens < 0) {
        tokens.resize((size_t)(-n_tokens));
        n_tokens = llama_tokenize(
            g_active.vocab,
            formatted.c_str(),
            (int32_t)formatted.length(),
            tokens.data(),
            (int32_t)tokens.size(),
            add_special,
            true);
    }
    return n_tokens;
}

static void fill_chat_messages(const std::string& source, std::vector<common_chat_msg>& msgs) {
    if (source.rfind("System: ", 0) == 0) {
        size_t sep = source.find("\n\n");
        if (sep != std::string::npos) {
            common_chat_msg sys;
            sys.role = "system";
            sys.content = source.substr(8, sep - 8);
            common_chat_msg user;
            user.role = "user";
            user.content = source.substr(sep + 2);
            msgs.push_back(std::move(sys));
            msgs.push_back(std::move(user));
            return;
        }
    }
    common_chat_msg user;
    user.role = "user";
    user.content = source;
    msgs.push_back(std::move(user));
}

static bool legacy_apply_template(const std::string& source, std::string& out) {
    const char* chat_tmpl = resolve_chat_template(g_active.model, g_active.vocab);
    if (chat_tmpl == nullptr) return false;
    std::vector<llama_chat_message> msgs;
    std::string sys_content;
    std::string user_content;
    if (source.rfind("System: ", 0) == 0) {
        size_t sep = source.find("\n\n");
        if (sep != std::string::npos) {
            sys_content = source.substr(8, sep - 8);
            user_content = source.substr(sep + 2);
            msgs.push_back({"system", sys_content.c_str()});
            msgs.push_back({"user", user_content.c_str()});
        } else {
            msgs.push_back({"user", source.c_str()});
        }
    } else {
        msgs.push_back({"user", source.c_str()});
    }
    std::vector<char> tmpl_buf(source.length() * 4 + 256);
    int32_t applied = llama_chat_apply_template(
        chat_tmpl, msgs.data(), msgs.size(), true, tmpl_buf.data(), (int32_t)tmpl_buf.size());
    if (applied > (int32_t)tmpl_buf.size()) {
        tmpl_buf.resize((size_t)applied);
        applied = llama_chat_apply_template(
            chat_tmpl, msgs.data(), msgs.size(), true, tmpl_buf.data(), (int32_t)tmpl_buf.size());
    }
    if (applied <= 0 || applied > (int32_t)tmpl_buf.size()) return false;
    out.assign(tmpl_buf.data(), (size_t)applied);
    return true;
}

struct FormattedPrompt {
    std::string text;
    std::unique_ptr<common_chat_session> session;
    // The model's template already closed thinking, so the caller must not append <think></think>.
    bool template_closed_thinking = false;
};

// Runs the GGUF's embedded template. enable_thinking follows the thought budget.
// The session parses model output into reasoning vs answer. Spoke only sees <think>.
static FormattedPrompt format_with_template(const std::string& source, int max_thought_tokens) {
    FormattedPrompt out;
    if (g_active.templates) {
        try {
            common_chat_templates_inputs inputs;
            fill_chat_messages(source, inputs.messages);
            inputs.use_jinja = true;
            inputs.add_generation_prompt = true;
            inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
            inputs.enable_thinking = max_thought_tokens != 0;
            out.session = std::make_unique<common_chat_session>(
                g_active.templates.get(), g_active.vocab, inputs);
            out.text = out.session->prompt();
            if (max_thought_tokens == 0) {
                for (const auto& end : out.session->thinking_end_tags()) {
                    if (!end.empty() && out.text.find(end) != std::string::npos) {
                        out.template_closed_thinking = true;
                        break;
                    }
                }
            }
            const char* end = out.session->thinking_end_tags().empty()
                ? ""
                : out.session->thinking_end_tags().front().c_str();
            __android_log_print(
                ANDROID_LOG_INFO,
                TAG,
                "Jinja chat template enable_thinking=%d start='%s' end='%s'",
                inputs.enable_thinking ? 1 : 0,
                out.session->thinking_start_tag().c_str(),
                end);
            return out;
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Jinja chat template failed: %s", e.what());
            out.session.reset();
            out.text.clear();
        }
    }
    if (!legacy_apply_template(source, out.text)) {
        out.text.clear();
    }
    return out;
}

// Drops a standard think tag the parser already left in a reasoning delta.
static std::string without_standard_think_tags(std::string text) {
    const char* opens[] = {"<think>\n", "<think>", "<thinking>\n", "<thinking>", "<think\n"};
    for (const char* open : opens) {
        size_t n = std::strlen(open);
        if (text.size() >= n && text.compare(0, n, open) == 0) {
            text.erase(0, n);
            break;
        }
    }
    const char* closes[] = {"\n</think>", "</think>", "\n</thinking>", "</thinking>"};
    for (const char* close : closes) {
        size_t n = std::strlen(close);
        if (text.size() >= n && text.compare(text.size() - n, n, close) == 0) {
            text.erase(text.size() - n);
            break;
        }
    }
    return text;
}

// Turns the template's reasoning/answer split into the one <think> stream Spoke reads.
class ThoughtStandardizer {
public:
    explicit ThoughtStandardizer(common_chat_session* session) : session(session) {}

    bool active() const { return session != nullptr && alive; }
    bool thinking() const { return open; }
    bool opened() const { return ever_opened; }

    std::string push(const std::string& raw) {
        if (raw.empty()) return "";
        if (!session || !alive) {
            if (open) {
                open = false;
                return "\n</think>\n" + raw;
            }
            return raw;
        }
        try {
            common_chat_msg prev = session->msg();
            session->feed(common_chat_input(raw));
            return render(common_chat_msg_diff::compute_diffs(prev, session->msg()));
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Thought parse failed, forwarding raw: %s", e.what());
            alive = false;
            std::string out = raw;
            if (open) {
                open = false;
                out = "\n</think>\n" + raw;
            }
            return out;
        }
    }

    std::string finish() {
        if (!session || !alive) {
            if (!open) return "";
            open = false;
            return "\n</think>\n";
        }
        try {
            common_chat_msg prev = session->msg();
            session->finish();
            std::string out = render(common_chat_msg_diff::compute_diffs(prev, session->msg()));
            if (open) {
                open = false;
                out += "\n</think>\n";
            }
            return out;
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Thought finish failed: %s", e.what());
            alive = false;
            if (!open) return "";
            open = false;
            return "\n</think>\n";
        }
    }

    // Client close for a budget force-stop. The model's own end tag is kv_end_tag().
    std::string force_close() {
        if (session && alive) {
            try {
                session->feed(common_chat_input(kv_end_tag()));
            } catch (const std::exception& e) {
                __android_log_print(ANDROID_LOG_WARN, TAG, "Thought force-close parse failed: %s", e.what());
                alive = false;
            }
        }
        if (!open) return "";
        open = false;
        return "\n</think>\n";
    }

    std::string kv_end_tag() const {
        if (session) {
            const auto& ends = session->thinking_end_tags();
            if (!ends.empty() && !ends.front().empty()) return ends.front();
        }
        return "</think>\n";
    }

private:
    std::string render(const std::vector<common_chat_msg_diff>& diffs) {
        std::string out;
        for (const auto& diff : diffs) {
            if (!diff.reasoning_content_delta.empty()) {
                if (!open) {
                    out += "<think>\n";
                    open = true;
                    ever_opened = true;
                }
                out += without_standard_think_tags(diff.reasoning_content_delta);
            }
            if (!diff.content_delta.empty()) {
                if (open) {
                    out += "\n</think>\n";
                    open = false;
                }
                out += diff.content_delta;
            }
        }
        return out;
    }

    common_chat_session* session = nullptr;
    bool open = false;
    bool ever_opened = false;
    bool alive = true;
};

// Same chat-template split as a cold prefill, then llama_tokenize. Does not touch KV.
static int count_prefill_tokens(const std::string& source) {
    if (!g_active.model || !g_active.vocab) return -1;
    if (source.empty()) return 0;
    FormattedPrompt formatted = format_with_template(source, -1);
    if (formatted.text.empty()) return -1;
    return tokenize_count(formatted.text);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeCountTokens(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jtext
) {
    std::unique_lock<std::mutex> lock(g_active_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return -1;
    if (jtext == nullptr) return -1;
    const char* chars = env->GetStringUTFChars(jtext, nullptr);
    if (chars == nullptr) return -1;
    std::string source(chars);
    env->ReleaseStringUTFChars(jtext, chars);
    return count_prefill_tokens(source);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_generateTokens(
    JNIEnv* env,
    jobject thiz,
    jstring jprompt,
    jint max_tokens,
    jfloat temperature,
    jint top_k,
    jfloat top_p,
    jobject jframe,
    jint frame_width,
    jint frame_height,
    jboolean japply_chat_template,
    jint max_thought_tokens,
    jboolean jwarm_suffix,
    jobject jlistener
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);

    if (!g_active.model || !g_active.ctx || !g_active.vocab) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Cannot generate: no active model resident.");
        return JNI_FALSE;
    }

    jclass listenerClass = env->GetObjectClass(jlistener);
    jmethodID onTokenMethod = env->GetMethodID(listenerClass, "onToken", "(Ljava/lang/String;)Z");
    if (!onTokenMethod) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Could not find onToken method on listener.");
        return JNI_FALSE;
    }
    jclass engineClass = env->GetObjectClass(thiz);
    jmethodID beatMethod = turn_method(env, engineClass, "nativeTurnBeat", "(I)V");
    jmethodID prefillMethod = turn_method(env, engineClass, "nativeTurnPrefill", "(IJ)V");
    jmethodID countsMethod = turn_method(env, engineClass, "nativeTurnCounts", "(IIIJ)V");
    env->DeleteLocalRef(engineClass);

    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    std::string source = prompt;
    mtmd::bitmap_ptr frame_bitmap(nullptr);
    if (jframe != nullptr) {
        if (g_active.mtmd == nullptr || !mtmd_support_vision(g_active.mtmd)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_NO_PROJECTOR");
            return JNI_FALSE;
        }
        frame_bitmap = bitmap_from_rgba(env, jframe, frame_width, frame_height);
        if (!frame_bitmap) return JNI_FALSE;
        const char* marker = mtmd_get_marker(g_active.mtmd);
        if (marker == nullptr || marker[0] == '\0') {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL empty media marker");
            return JNI_FALSE;
        }
        if (source.find(marker) == std::string::npos) {
            source = std::string(marker) + source;
        }
    }

    if (source.empty()) return JNI_TRUE;

    const bool warm = jwarm_suffix == JNI_TRUE && frame_bitmap == nullptr;
    const bool incoming_known = g_thought_span_known;
    const llama_pos incoming_lo = g_thought_lo;
    const llama_pos incoming_hi = g_thought_hi;
    g_thought_span_known = false;
    g_thought_lo = -1;
    g_thought_hi = -1;

    // Apply chat template if client requested it. A warm suffix skips the prompt
    // render: the template already ran on the first turn, and turn N+1 is not a token prefix.
    // The session still parses generated tokens into the one <think> stream.
    std::string formatted_prompt;
    std::unique_ptr<common_chat_session> thought_session;
    bool template_closed_thinking = false;
    bool should_apply = !warm && (japply_chat_template == JNI_TRUE);
    if (warm) {
        if (!incoming_known) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_MISS thought span unknown");
            return JNI_FALSE;
        }
        llama_memory_t mem = llama_get_memory(g_active.ctx);
        if (incoming_lo >= 0 && incoming_hi > incoming_lo && mem) {
            if (!llama_memory_seq_rm(mem, 0, incoming_lo, incoming_hi)) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_RT_04_6_MISS seq_rm failed");
                return JNI_FALSE;
            }
            llama_pos span = incoming_hi - incoming_lo;
            if (!llama_memory_can_shift(mem)) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_RT_04_6_MISS cannot shift");
                return JNI_FALSE;
            }
            llama_memory_seq_add(mem, 0, incoming_hi, -1, -span);
        }
        formatted_prompt = source;
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_WARM chars=%zu", formatted_prompt.size());
    }
    if (should_apply) {
        FormattedPrompt formatted = format_with_template(source, max_thought_tokens);
        if (formatted.text.empty()) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Chat template failed");
            return JNI_FALSE;
        }
        formatted_prompt = std::move(formatted.text);
        thought_session = std::move(formatted.session);
        template_closed_thinking = formatted.template_closed_thinking;
        std::string suffix = formatted_prompt.size() > 160
            ? formatted_prompt.substr(formatted_prompt.size() - 160)
            : formatted_prompt;
        for (char& c : suffix) {
            if (c == '\n' || c == '\r') c = ' ';
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "Chat template suffix: '%s'", suffix.c_str());
    } else if (!warm) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Client requested applyChatTemplate=false; using raw prompt");
        formatted_prompt = source;
    }
    if (warm && !thought_session && g_active.templates) {
        FormattedPrompt parsed = format_with_template(source, max_thought_tokens);
        thought_session = std::move(parsed.session);
    }

    // Templates that ignore enable_thinking still need the spec skip. A template that
    // already wrote its own end tag must not also get a hardcoded <think> pair.
    if (!warm && max_thought_tokens == 0 && !template_closed_thinking &&
        formatted_prompt.find("</think>") == std::string::npos) {
        formatted_prompt.append("<think>\n</think>\n");
        __android_log_print(ANDROID_LOG_INFO, TAG, "max_thought_tokens == 0: prefilled <think>\\n</think>\\n to bypass reasoning");
    } else if (!warm && max_thought_tokens == 0 && template_closed_thinking) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "max_thought_tokens == 0: template already closed thinking");
    }

    int n_tokens = 0;
    int context_base = 0;
    double prefill_ms = 0.0;
    if (frame_bitmap) {
        const char* marker = mtmd_get_marker(g_active.mtmd);
        if (marker != nullptr) {
            const std::string marker_str(marker);
            if (formatted_prompt.size() >= marker_str.size() &&
                formatted_prompt.compare(formatted_prompt.size() - marker_str.size(), marker_str.size(), marker_str) == 0) {
                formatted_prompt.push_back('\n');
            }
        }
        auto t_media_start = std::chrono::steady_clock::now();
        if (!eval_media_prompt(formatted_prompt, frame_bitmap.get(), &n_tokens)) {
            return JNI_FALSE;
        }
        prefill_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - t_media_start).count();
        frame_bitmap.reset();
    } else {
    __android_log_print(ANDROID_LOG_INFO, TAG, "Tokenizing prompt (length: %zu)", formatted_prompt.length());

    std::vector<llama_token> prompt_tokens(formatted_prompt.length() + 64);
    const bool add_special = !warm && !starts_with_bos_piece(formatted_prompt);
    n_tokens = llama_tokenize(
        g_active.vocab,
        formatted_prompt.c_str(),
        formatted_prompt.length(),
        prompt_tokens.data(),
        prompt_tokens.size(),
        add_special,
        true
    );

    if (n_tokens < 0) {
        prompt_tokens.resize(-n_tokens);
        n_tokens = llama_tokenize(
            g_active.vocab,
            formatted_prompt.c_str(),
            formatted_prompt.length(),
            prompt_tokens.data(),
            prompt_tokens.size(),
            add_special,
            true
        );
    }
    prompt_tokens.resize(n_tokens);

    std::string token_ids_str;
    for (int i = 0; i < std::min(n_tokens, 10); ++i) {
        if (!token_ids_str.empty()) token_ids_str += ", ";
        token_ids_str += std::to_string(prompt_tokens[i]);
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "Prompt tokenized into %d tokens. First tokens: [%s]", n_tokens, token_ids_str.c_str());
    __android_log_print(ANDROID_LOG_INFO, TAG, "Formatted prompt prefix (first 120 chars): '%s'", formatted_prompt.substr(0, 120).c_str());

    // Clear KV memory before evaluating a new prompt. A warm suffix keeps the cache.
    if (!warm) {
        llama_memory_t mem = llama_get_memory(g_active.ctx);
        if (mem) {
            llama_memory_clear(mem, true);
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_PREFILL");
    } else {
        llama_memory_t mem = llama_get_memory(g_active.ctx);
        if (mem) {
            llama_pos pos = llama_memory_seq_pos_max(mem, 0);
            if (pos >= 0) context_base = static_cast<int>(pos) + 1;
        }
    }

    // Process prompt in batches
    auto t_prefill_start = std::chrono::steady_clock::now();
    int n_batch = 512;
    for (int i = 0; i < n_tokens; i += n_batch) {
        int chunk_size = std::min(n_batch, n_tokens - i);
        llama_batch batch = llama_batch_get_one(prompt_tokens.data() + i, chunk_size);
        if (llama_decode(g_active.ctx, batch) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_decode failed on prompt chunk");
            return JNI_FALSE;
        }
    }
    auto t_prefill_end = std::chrono::steady_clock::now();
    prefill_ms = std::chrono::duration<double, std::milli>(t_prefill_end - t_prefill_start).count();
    double prefill_tps = prefill_ms > 0 ? (n_tokens / (prefill_ms / 1000.0)) : 0.0;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Prompt prefill: %d tokens evaluated in %.1f ms (%.1f tok/s)",
                        n_tokens, prefill_ms, prefill_tps);
    }

    const jlong published_prefill_ms = static_cast<jlong>(std::llround(prefill_ms));
    if (n_tokens > 0 || published_prefill_ms > 0) {
        call_turn_prefill(env, thiz, prefillMethod, n_tokens, published_prefill_ms);
    }

    // Setup sampler chain
    float temp = temperature;
    if (temp < 0.0f) temp = 0.0f;
    if (temp > 2.0f) temp = 2.0f;
    int32_t k = top_k > 0 ? top_k : 40;
    if (k > 100) k = 100;
    float p = top_p;
    if (p < 0.0f) p = 0.0f;
    if (p > 1.0f) p = 1.0f;

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    int32_t n_vocab = llama_vocab_n_tokens(g_active.vocab);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(k));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(n_vocab, 64, 1.15f, 0.1f, 0.1f));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    int n_cur = n_tokens;
    call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
    int max_steps = max_tokens > 0 ? max_tokens : 128;
    bool saw_think_open = false;
    bool saw_think_close = false;
    llama_pos think_lo = -1;
    llama_pos think_hi = -1;
    auto note_think = [&](const std::string& piece) {
        llama_memory_t thought_mem = llama_get_memory(g_active.ctx);
        if (!thought_mem) return;
        llama_pos pos = llama_memory_seq_pos_max(thought_mem, 0);
        if (piece.find("<think>") != std::string::npos || piece.find("<think\n") != std::string::npos) {
            saw_think_open = true;
            if (think_lo < 0) think_lo = pos;
        }
        if (piece.find("</think>") != std::string::npos) {
            saw_think_close = true;
            think_hi = pos + 1;
        }
    };

    ThoughtStandardizer standardizer(thought_session.get());
    auto t_gen_start = std::chrono::steady_clock::now();

    std::string utf8_stream_buf;
    bool keep_going = true;
    bool logged_client = false;
    bool in_thinking = (formatted_prompt.rfind("<think>") != std::string::npos &&
                        formatted_prompt.rfind("</think>") == std::string::npos);
    int thought_tokens = 0;

    // Sends one client chunk. Empty text is held by the parser and is not a token.
    auto emit = [&](const std::string& text) -> bool {
        if (!keep_going || env->ExceptionCheck()) return false;
        if (text.empty()) return true;
        if (thought_session && !logged_client) {
            logged_client = true;
            std::string preview = text.size() > 80 ? text.substr(0, 80) : text;
            for (char& c : preview) {
                if (c == '\n' || c == '\r') c = ' ';
            }
            __android_log_print(ANDROID_LOG_INFO, TAG, "Standardized first piece: '%s'", preview.c_str());
        }
        jstring jpiece = create_safe_jstring(env, text);
        if (env->ExceptionCheck()) {
            keep_going = false;
            __android_log_print(ANDROID_LOG_WARN, TAG, "Token listener setup threw; stopping generation");
            return false;
        }
        if (jpiece == nullptr) return keep_going;
        keep_going = env->CallBooleanMethod(jlistener, onTokenMethod, jpiece) == JNI_TRUE;
        env->DeleteLocalRef(jpiece);
        if (env->ExceptionCheck()) {
            // Leave the exception pending so the Java caller sees EPIPE.
            keep_going = false;
            __android_log_print(ANDROID_LOG_WARN, TAG, "Token listener threw; stopping generation");
            return false;
        }
        return keep_going;
    };

    for (int step = 0; step < max_steps; ++step) {
        llama_token new_token_id = llama_sampler_sample(smpl, g_active.ctx, -1);
        llama_sampler_accept(smpl, new_token_id);

        if (llama_vocab_is_eog(g_active.vocab, new_token_id)) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "EOG token reached at step %d", step);
            break;
        }

        // A live template parser needs the control tokens. Spoke never sees them raw.
        const bool render_special = standardizer.active();
        std::string piece_str = common_token_to_piece(g_active.vocab, new_token_id, render_special);

        if (step == 0) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "First generated token: id=%d piece='%s'", (int)new_token_id, piece_str.c_str());
        }

        if (!thought_session &&
            (piece_str.find("<think>") != std::string::npos || piece_str.find("<think\n") != std::string::npos)) {
            in_thinking = true;
        }

        if (!piece_str.empty()) {
            utf8_stream_buf.append(piece_str);
            size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8_stream_buf);
            if (utf8_stream_buf.size() > incomplete) {
                std::string ready_str = utf8_stream_buf.substr(0, utf8_stream_buf.size() - incomplete);
                utf8_stream_buf.erase(0, ready_str.size());
                std::string client = render_special ? standardizer.push(ready_str) : ready_str;
                if (thought_session) in_thinking = standardizer.thinking();
                if (!emit(client)) {
                    if (!keep_going && !env->ExceptionCheck()) {
                        __android_log_print(ANDROID_LOG_INFO, TAG, "Generation cancelled by client at step %d", step);
                    }
                    break;
                }
            }
        }

        if (in_thinking) {
            thought_tokens++;
        }

        if (!thought_session && piece_str.find("</think>") != std::string::npos) {
            in_thinking = false;
        }

        llama_batch single_batch = llama_batch_get_one(&new_token_id, 1);
        n_cur++;

        if (llama_decode(g_active.ctx, single_batch) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_decode failed during step %d", step);
            break;
        }
        call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
        note_think(piece_str);

        // Positive budget only. -1 is unlimited and must not force-close.
        if (in_thinking && max_thought_tokens > 0 && thought_tokens >= max_thought_tokens) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "Thought budget reached (%d >= %d). Force-closing thinking block.", thought_tokens, max_thought_tokens);
            in_thinking = false;
            max_steps = std::max(max_steps, step + 512);

            if (!utf8_stream_buf.empty() && !env->ExceptionCheck()) {
                std::string pending = std::move(utf8_stream_buf);
                utf8_stream_buf.clear();
                std::string client = standardizer.active() ? standardizer.push(pending) : pending;
                emit(client);
            }

            std::string client_close = "\n</think>\n";
            std::string kv_close = "</think>\n";
            if (thought_session) {
                client_close = standardizer.force_close();
                kv_close = standardizer.kv_end_tag();
            }
            if (!env->ExceptionCheck()) emit(client_close);

            std::vector<llama_token> closure_tokens(kv_close.size() + 8);
            int n_closure = llama_tokenize(
                g_active.vocab,
                kv_close.c_str(),
                kv_close.length(),
                closure_tokens.data(),
                closure_tokens.size(),
                false,
                true
            );
            if (n_closure < 0) {
                closure_tokens.resize(-n_closure);
                n_closure = llama_tokenize(
                    g_active.vocab,
                    kv_close.c_str(),
                    kv_close.length(),
                    closure_tokens.data(),
                    closure_tokens.size(),
                    false,
                    true
                );
            }
            if (n_closure > 0) {
                closure_tokens.resize(n_closure);
                for (int c = 0; c < n_closure; ++c) {
                    llama_batch close_batch = llama_batch_get_one(&closure_tokens[c], 1);
                    if (llama_decode(g_active.ctx, close_batch) == 0) {
                        n_cur++;
                        llama_sampler_accept(smpl, closure_tokens[c]);
                    }
                }
                if (!env->ExceptionCheck()) {
                    call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
                }
                note_think(kv_close);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG, "Force-closed thinking into KV (%d tokens, new max_steps=%d)", n_closure, max_steps);
            if (!keep_going || env->ExceptionCheck()) break;
        }
    }

    // Flush any remaining buffered bytes at generation completion (if not cancelled by client)
    if (keep_going && !utf8_stream_buf.empty() && !env->ExceptionCheck()) {
        size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8_stream_buf);
        if (incomplete > 0) {
            utf8_stream_buf.resize(utf8_stream_buf.size() - incomplete);
            utf8_stream_buf.append("\xEF\xBF\xBD");
        }
        if (!utf8_stream_buf.empty()) {
            std::string pending = std::move(utf8_stream_buf);
            utf8_stream_buf.clear();
            std::string client = standardizer.active() ? standardizer.push(pending) : pending;
            if (!emit(client) && env->ExceptionCheck()) {
                __android_log_print(ANDROID_LOG_WARN, TAG, "Token listener threw while flushing; stopping");
            }
        }
    }
    if (keep_going && thought_session && !env->ExceptionCheck()) {
        if (!emit(standardizer.finish()) && env->ExceptionCheck()) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Token listener threw while finishing thought; stopping");
        }
    }

    auto t_gen_end = std::chrono::steady_clock::now();
    llama_sampler_free(smpl);
    if (env->ExceptionCheck()) {
        return JNI_FALSE;
    }

    int gen_tokens = n_cur - n_tokens;
    double gen_ms = std::chrono::duration<double, std::milli>(t_gen_end - t_gen_start).count();
    double gen_tps = gen_ms > 0 ? (gen_tokens / (gen_ms / 1000.0)) : 0.0;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Llama inference completed: %d tokens in %.1f ms (%.2f tok/s)",
                        gen_tokens, gen_ms, gen_tps);
    const bool prompt_think = formatted_prompt.find("<think>") != std::string::npos;
    if (prompt_think || (saw_think_open && !saw_think_close)) {
        g_thought_span_known = false;
        g_thought_lo = -1;
        g_thought_hi = -1;
    } else if (saw_think_open && saw_think_close && think_hi > think_lo) {
        g_thought_span_known = true;
        g_thought_lo = think_lo;
        g_thought_hi = think_hi;
    } else {
        g_thought_span_known = true;
        g_thought_lo = -1;
        g_thought_hi = -1;
    }
    // Channel markers that are not <think> are not in the tracked span. A warm
    // suffix would keep those thought tokens, so the next turn prefills clean.
    if (standardizer.opened() && thought_session) {
        const std::string& start = thought_session->thinking_start_tag();
        if (!start.empty() && start.find("<think") == std::string::npos) {
            g_thought_span_known = false;
            g_thought_lo = -1;
            g_thought_hi = -1;
        }
    }
    call_turn_counts(
        env,
        thiz,
        countsMethod,
        n_tokens,
        gen_tokens,
        context_base + n_cur,
        static_cast<jlong>(std::llround(prefill_ms)));
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_clearKvNative(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.ctx) return;
    llama_memory_t mem = llama_get_memory(g_active.ctx);
    if (mem) llama_memory_clear(mem, true);
    g_thought_span_known = true;
    g_thought_lo = -1;
    g_thought_hi = -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_thoughtSpanKnownNative(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    return g_thought_span_known ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_stateSizeNative(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.ctx) return 0;
    return (jlong)llama_state_get_size(g_active.ctx);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_captureStateNative(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.ctx) return nullptr;
    size_t n = llama_state_get_size(g_active.ctx);
    if (n == 0 || n > static_cast<size_t>(std::numeric_limits<jsize>::max())) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(n));
    if (arr == nullptr) return nullptr;
    std::vector<uint8_t> buf(n);
    size_t copied = llama_state_get_data(g_active.ctx, buf.data(), n);
    if (copied == 0) return nullptr;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(copied), reinterpret_cast<const jbyte*>(buf.data()));
    return arr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_restoreStateNative(JNIEnv* env, jobject, jbyteArray bytes) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.ctx || bytes == nullptr) return JNI_FALSE;
    jsize n = env->GetArrayLength(bytes);
    if (n <= 0) return JNI_FALSE;
    std::vector<uint8_t> buf(static_cast<size_t>(n));
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(buf.data()));
    size_t read = llama_state_set_data(g_active.ctx, buf.data(), static_cast<size_t>(n));
    return read > 0 ? JNI_TRUE : JNI_FALSE;
}
