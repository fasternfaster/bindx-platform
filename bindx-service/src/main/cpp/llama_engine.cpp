#include <jni.h>
#include <unistd.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>
#include <algorithm>
#include <chrono>
#include "llama.h"
#include "mtmd.h"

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
};

static ModelInstance g_active;
static std::mutex g_active_mutex;

JNIEXPORT jint JNI_OnLoad(JavaVM* /* vm */, void* /* reserved */) {
    llama_backend_init();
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
        std::string adsp_path = std::string(lib_dir) + ";/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp";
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

    __android_log_print(ANDROID_LOG_INFO, TAG, "Model successfully resident in memory! Size: %zu bytes", g_active.size);
    return JNI_TRUE;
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

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelFromFd(
    JNIEnv* env,
    jobject thiz,
    jint file_descriptor,
    jlong file_size
) {
    return Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(env, thiz, nullptr, file_descriptor, file_size, 4096, 4);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_generateTokens(
    JNIEnv* env,
    jobject /* this */,
    jstring jprompt,
    jint max_tokens,
    jfloat temperature,
    jint top_k,
    jfloat top_p,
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

    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    if (prompt.empty()) return JNI_TRUE;

    // Apply chat template if available, else raw prompt
    std::string formatted_prompt;
    const char* chat_tmpl = llama_model_chat_template(g_active.model, nullptr);
    if (chat_tmpl != nullptr) {
        std::vector<llama_chat_message> msgs;
        llama_chat_message user_msg = {"user", prompt.c_str()};
        msgs.push_back(user_msg);
        std::vector<char> tmpl_buf(prompt.length() * 4 + 256);
        int32_t applied = llama_chat_apply_template(chat_tmpl, msgs.data(), msgs.size(), true, tmpl_buf.data(), tmpl_buf.size());
        if (applied > 0) {
            formatted_prompt = std::string(tmpl_buf.data(), applied);
        } else {
            formatted_prompt = prompt;
        }
    } else {
        formatted_prompt = prompt;
    }

    __android_log_print(ANDROID_LOG_INFO, TAG, "Tokenizing prompt (length: %zu)", formatted_prompt.length());

    std::vector<llama_token> prompt_tokens(formatted_prompt.length() + 64);
    int n_tokens = llama_tokenize(
        g_active.vocab,
        formatted_prompt.c_str(),
        formatted_prompt.length(),
        prompt_tokens.data(),
        prompt_tokens.size(),
        true,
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
            true,
            true
        );
    }
    prompt_tokens.resize(n_tokens);

    __android_log_print(ANDROID_LOG_INFO, TAG, "Prompt tokenized into %d tokens.", n_tokens);

    // Clear KV memory before evaluating new prompt
    llama_memory_t mem = llama_get_memory(g_active.ctx);
    if (mem) {
        llama_memory_clear(mem, true);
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
    double prefill_ms = std::chrono::duration<double, std::milli>(t_prefill_end - t_prefill_start).count();
    double prefill_tps = prefill_ms > 0 ? (n_tokens / (prefill_ms / 1000.0)) : 0.0;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Prompt prefill: %d tokens evaluated in %.1f ms (%.1f tok/s)",
                        n_tokens, prefill_ms, prefill_tps);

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
    int max_steps = max_tokens > 0 ? max_tokens : 128;

    auto t_gen_start = std::chrono::steady_clock::now();

    for (int step = 0; step < max_steps; ++step) {
        llama_token new_token_id = llama_sampler_sample(smpl, g_active.ctx, -1);
        llama_sampler_accept(smpl, new_token_id);

        if (llama_vocab_is_eog(g_active.vocab, new_token_id)) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "EOG token reached at step %d", step);
            break;
        }

        char piece_buf[128];
        int n_chars = llama_token_to_piece(g_active.vocab, new_token_id, piece_buf, sizeof(piece_buf), 0, false);
        if (n_chars > 0) {
            std::string piece_str(piece_buf, n_chars);
            jstring jpiece = env->NewStringUTF(piece_str.c_str());
            if (jpiece != nullptr) {
                jboolean keep_going = env->CallBooleanMethod(jlistener, onTokenMethod, jpiece);
                env->DeleteLocalRef(jpiece);
                if (!keep_going) {
                    __android_log_print(ANDROID_LOG_INFO, TAG, "Generation cancelled by client at step %d", step);
                    break;
                }
            }
        }

        llama_batch single_batch = llama_batch_get_one(&new_token_id, 1);
        n_cur++;

        if (llama_decode(g_active.ctx, single_batch) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_decode failed during step %d", step);
            break;
        }
    }

    auto t_gen_end = std::chrono::steady_clock::now();
    llama_sampler_free(smpl);

    int gen_tokens = n_cur - n_tokens;
    double gen_ms = std::chrono::duration<double, std::milli>(t_gen_end - t_gen_start).count();
    double gen_tps = gen_ms > 0 ? (gen_tokens / (gen_ms / 1000.0)) : 0.0;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Llama inference completed: %d tokens in %.1f ms (%.2f tok/s)",
                        gen_tokens, gen_ms, gen_tps);
    return JNI_TRUE;
}
