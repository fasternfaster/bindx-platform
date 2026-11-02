#include <jni.h>
#include <unistd.h>
#include <sys/auxv.h>
#include <android/log.h>
#include <functional>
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
#include <atomic>
#include <condition_variable>
#include <thread>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <dirent.h>
#include <sys/stat.h>
#include "llama.h"
#include "chat.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "pipe_signal.h"
#include "warm_frame.h"

#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1 << 13)
#endif

#define TAG "BindXLlama"

struct ModelInstance {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    mtmd_context* mtmd = nullptr;
    // True when [mtmd] was built with the mmproj's audio encoder (first speech-in turn).
    bool mtmd_has_audio = false;
    int fd = -1;
    int mmproj_fd = -1;
    std::string mmproj_path;
    int n_threads = 4;
    size_t size = 0;
    bool use_gpu = false;
    common_chat_templates_ptr templates;
    bool template_can_think = false;
};

static ModelInstance g_active;
static std::mutex g_active_mutex;
// Second context on the same weights. Speech-out uses it so a TTS turn does not clear the chat KV.
// Text and speech take turns on this mutex: one GPU, one sentence at a time.
static llama_context * g_speech_ctx = nullptr;
static constexpr int k_speech_n_ctx = 1024;
static std::condition_variable g_turn_cv;
static std::atomic<bool> g_text_wants{false};
static std::atomic<bool> g_speech_pending{false};
static int g_text_grant = 0;
static int g_speech_consumed = 0;
static bool g_thought_span_known = true;
static llama_pos g_thought_lo = -1;
static llama_pos g_thought_hi = -1;

using phase_clock = std::chrono::steady_clock;

static double ms_since(phase_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(phase_clock::now() - t0).count();
}

// One structured line per phase: `adb logcat -s BindXLlama | grep "PHASE name="` is the whole
// cold-load / first-turn timeline. `detail` is extra key=value pairs.
static void log_phase(const char* name, double ms, const char* detail = "") {
    __android_log_print(ANDROID_LOG_INFO, TAG, "PHASE name=%s ms=%lld%s%s",
                        name, static_cast<long long>(std::llround(ms)), detail[0] != '\0' ? " " : "", detail);
}

// ggml-opencl's program-binary cache reports HIT/MISS/SAVE only on stderr
// (GGML_OPENCL_KERNEL_CACHE_DEBUG=1), and Android discards stderr. This tap reads that pipe,
// counts the events and forwards every other stderr line to logcat.
struct ClCacheTally {
    std::atomic<int> hits{0};
    std::atomic<int> misses{0};
    std::atomic<int> saves{0};
    std::atomic<long long> first_ns{0};
    std::atomic<long long> last_ns{0};
    // Flash-attention programs (ggml-opencl "fa_cache" lines). They are also counted in
    // hits/misses/saves above because they use the same cache; this is the FA-only subset.
    std::atomic<int> fa_hits{0};
    std::atomic<int> fa_misses{0};
    std::atomic<long long> fa_us{0};
};
static ClCacheTally g_cl_tally;
static std::atomic<bool> g_cl_tap_installed{false};

static void cl_tap_line(const std::string& line) {
    static const char kFaPrefix[] = "ggml_opencl: fa_cache ";
    if (line.compare(0, sizeof(kFaPrefix) - 1, kFaPrefix) == 0) {
        const char* kind = line.c_str() + sizeof(kFaPrefix) - 1;
        const bool is_hit = strncmp(kind, "HIT", 3) == 0;
        (is_hit ? g_cl_tally.fa_hits : g_cl_tally.fa_misses).fetch_add(1);
        const char* ms = strstr(kind, "ms=");
        if (ms != nullptr) g_cl_tally.fa_us.fetch_add(static_cast<long long>(atof(ms + 3) * 1000.0));
        // Keep the per-program line (tag, ms, ok) in logcat: it names the shape that was compiled.
        __android_log_print(ANDROID_LOG_INFO, TAG, "FA_PROGRAM %s", kind);
        return;
    }
    static const char kPrefix[] = "ggml_opencl: cache ";
    const size_t prefix_len = sizeof(kPrefix) - 1;
    if (line.compare(0, prefix_len, kPrefix) == 0) {
        const char* kind = line.c_str() + prefix_len;
        std::atomic<int>* counter = nullptr;
        if (strncmp(kind, "HIT", 3) == 0) counter = &g_cl_tally.hits;
        else if (strncmp(kind, "MISS", 4) == 0) counter = &g_cl_tally.misses;
        else if (strncmp(kind, "SAVE", 4) == 0) counter = &g_cl_tally.saves;
        if (counter != nullptr) {
            counter->fetch_add(1);
            const long long now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                phase_clock::now().time_since_epoch()).count();
            long long expected = 0;
            g_cl_tally.first_ns.compare_exchange_strong(expected, now);
            g_cl_tally.last_ns.store(now);
            return;
        }
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "stderr: %s", line.c_str());
}

static bool install_stderr_tap() {
    bool expected = false;
    if (!g_cl_tap_installed.compare_exchange_strong(expected, true)) return true;
    int fds[2];
    if (pipe(fds) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "KERNEL_CACHE stderr tap: pipe failed: %s", strerror(errno));
        g_cl_tap_installed = false;
        return false;
    }
    if (dup2(fds[1], STDERR_FILENO) < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "KERNEL_CACHE stderr tap: dup2 failed: %s", strerror(errno));
        close(fds[0]);
        close(fds[1]);
        g_cl_tap_installed = false;
        return false;
    }
    close(fds[1]);
    const int read_fd = fds[0];
    std::thread([read_fd]() {
        std::string pending;
        char buf[1024];
        for (;;) {
            const ssize_t n = read(read_fd, buf, sizeof(buf));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) break;
            pending.append(buf, static_cast<size_t>(n));
            size_t nl;
            while ((nl = pending.find('\n')) != std::string::npos) {
                const std::string line = pending.substr(0, nl);
                pending.erase(0, nl + 1);
                if (!line.empty()) cl_tap_line(line);
            }
        }
        close(read_fd);
    }).detach();
    return true;
}

// Logs and resets the program-cache tally. `during` names the phase the programs were built in.
// ms is first-to-last cache event, so it covers compile time for misses and binary load for hits.
static void log_cl_kernel_phase(const char* during) {
    const int hits = g_cl_tally.hits.exchange(0);
    const int misses = g_cl_tally.misses.exchange(0);
    const int saves = g_cl_tally.saves.exchange(0);
    const long long first = g_cl_tally.first_ns.exchange(0);
    const long long last = g_cl_tally.last_ns.exchange(0);
    const int fa_hits = g_cl_tally.fa_hits.exchange(0);
    const int fa_misses = g_cl_tally.fa_misses.exchange(0);
    const long long fa_us = g_cl_tally.fa_us.exchange(0);
    if (fa_hits + fa_misses > 0) {
        // Sum of per-program time (compile on a miss, binary load on a hit), not first-to-last.
        char fa_detail[96];
        snprintf(fa_detail, sizeof(fa_detail), "hits=%d misses=%d during=%s", fa_hits, fa_misses, during);
        log_phase("gpu_fa_programs", static_cast<double>(fa_us) / 1e3, fa_detail);
    }
    if (hits + misses + saves == 0) return;
    char detail[128];
    snprintf(detail, sizeof(detail), "hits=%d misses=%d saves=%d during=%s", hits, misses, saves, during);
    log_phase("gpu_kernel_programs", static_cast<double>(last - first) / 1e6, detail);
}

// Progress of llama_model_load_from_file: the first call comes after metadata, file open and
// buffer allocation, the last (1.0) after every tensor is uploaded.
struct ModelLoadProgress {
    phase_clock::time_point t_first;
    phase_clock::time_point t_done;
    bool seen_first = false;
    bool seen_done = false;
};

static bool on_model_load_progress(float progress, void* user_data) {
    auto* p = static_cast<ModelLoadProgress*>(user_data);
    if (!p->seen_first) {
        p->seen_first = true;
        p->t_first = phase_clock::now();
    }
    if (progress >= 1.0f && !p->seen_done) {
        p->seen_done = true;
        p->t_done = phase_clock::now();
    }
    return true;
}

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
    mtmd_log_set(llama_log_callback_android, nullptr);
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
    g_active.mtmd_has_audio = false;
    if (g_active.mmproj_fd >= 0) {
        close(g_active.mmproj_fd);
        g_active.mmproj_fd = -1;
    }
    g_active.mmproj_path.clear();
    if (g_speech_ctx != nullptr) {
        llama_free(g_speech_ctx);
        g_speech_ctx = nullptr;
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
    g_active.use_gpu = false;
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

// Durable OpenCL program-binary cache. ggml-opencl reads GGML_OPENCL_KERNEL_CACHE_DIR when it
// first allocates a device buffer (model load), so this must run before the first GPU load.
// The default cache dir is under the temp dir, which Android can wipe; the caller passes a
// filesDir path. DEBUG=1 makes the backend report each HIT/MISS/SAVE, which the tap counts.
extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_setKernelCacheDirNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jdir
) {
    if (jdir == nullptr) return;
    const char* dir_c = env->GetStringUTFChars(jdir, nullptr);
    if (dir_c == nullptr) return;
    const std::string dir(dir_c);
    env->ReleaseStringUTFChars(jdir, dir_c);

    setenv("GGML_OPENCL_KERNEL_CACHE_DIR", dir.c_str(), 1);
    setenv("GGML_OPENCL_KERNEL_CACHE_DEBUG", "1", 1);
    const bool counting = install_stderr_tap();

    int entries = 0;
    long long bytes = 0;
    if (DIR* d = opendir(dir.c_str())) {
        while (dirent* e = readdir(d)) {
            const std::string name(e->d_name);
            if (name.size() > 6 && name.compare(name.size() - 6, 6, ".clbin") == 0) {
                struct stat st;
                if (stat((dir + "/" + name).c_str(), &st) == 0) bytes += st.st_size;
                ++entries;
            }
        }
        closedir(d);
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "KERNEL_CACHE dir=%s entries=%d bytes=%lld counting=%d",
                        dir.c_str(), entries, bytes, counting ? 1 : 0);
}

static ggml_backend_dev_t find_gpu_device() {
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_GPU) {
            return dev;
        }
    }
    return nullptr;
}

// "Name (description)" of the first GPU device ggml registered, or null when there is none.
// On Android this is the Adreno OpenCL device. Cheap: no kernel compile, no context.
extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_gpuDeviceNameNative(
    JNIEnv* env,
    jobject /* this */
) {
    ggml_backend_dev_t dev = find_gpu_device();
    if (dev == nullptr) return nullptr;
    std::string label = std::string(ggml_backend_dev_name(dev)) + " (" + ggml_backend_dev_description(dev) + ")";
    return env->NewStringUTF(label.c_str());
}

// The arm64 build is compiled for armv8.6-a+dotprod+i8mm (CMakeLists.txt). Refuse to load on a
// CPU without them instead of dying with SIGILL inside a matmul kernel.
static bool cpu_has_required_isa() {
#if defined(__aarch64__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
    const unsigned long hwcap2 = getauxval(AT_HWCAP2);
    return (hwcap & HWCAP_ASIMDDP) != 0 && (hwcap2 & HWCAP2_I8MM) != 0;
#else
    return true;
#endif
}
extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd,
    jlong file_size,
    jint n_ctx,
    jint n_threads,
    jboolean use_gpu
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    unload_locked();

    if (!cpu_has_required_isa()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG,
                            "CPU lacks dotprod/i8mm required by this build (hwcap=0x%lx hwcap2=0x%lx)",
                            getauxval(AT_HWCAP), getauxval(AT_HWCAP2));
        if (fd >= 0) close(fd);
        return JNI_FALSE;
    }

    // GPU is an explicit choice. A GPU request with no GPU device fails the load.
    ggml_backend_dev_t gpu_dev = nullptr;
    if (use_gpu == JNI_TRUE) {
        gpu_dev = find_gpu_device();
        if (gpu_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "GPU_OFFLOAD unavailable: GPU requested but ggml registered no GPU device "
                                "(vendor libOpenCL.so missing or not an Adreno).");
            if (fd >= 0) close(fd);
            return JNI_FALSE;
        }
    }
    // NULL-terminated device list. {nullptr} means CPU only: without it llama.cpp would offload
    // to any registered GPU device, including for batch ops when the user chose CPU.
    ggml_backend_dev_t devices[2] = { gpu_dev, nullptr };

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
    mparams.devices = devices;
    mparams.n_gpu_layers = gpu_dev != nullptr ? -1 : 0; // -1 = every layer
    if (gpu_dev != nullptr) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU_OFFLOAD requested device=%s (%s) n_gpu_layers=all",
                            ggml_backend_dev_name(gpu_dev), ggml_backend_dev_description(gpu_dev));
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU_OFFLOAD off (CPU only)");
    }

    const auto t_load_start = phase_clock::now();
    ModelLoadProgress load_progress;
    mparams.progress_callback = on_model_load_progress;
    mparams.progress_callback_user_data = &load_progress;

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
    const auto t_model_done = phase_clock::now();
    if (load_progress.seen_first && load_progress.seen_done) {
        // open + GGUF metadata + vocab + device buffer allocation (OpenCL kernels build here)
        log_phase("model_open_metadata_alloc",
                  std::chrono::duration<double, std::milli>(load_progress.t_first - t_load_start).count());
        // read tensors from storage + upload to the device (Adreno weight repack on GPU)
        log_phase("tensor_load_upload",
                  std::chrono::duration<double, std::milli>(load_progress.t_done - load_progress.t_first).count());
        log_phase("model_finalize",
                  std::chrono::duration<double, std::milli>(t_model_done - load_progress.t_done).count());
    }
    log_phase("model_load", std::chrono::duration<double, std::milli>(t_model_done - t_load_start).count());
    log_cl_kernel_phase("model_load");

    int ctx_size = n_ctx > 0 ? (int)n_ctx : 4096;
    if (ctx_size < 512) ctx_size = 512;
    if (ctx_size > 262144) ctx_size = 262144;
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

    const auto t_ctx_start = phase_clock::now();
    llama_context* ctx = llama_init_from_model(model, cparams);
    if (ctx) {
        log_phase("context_alloc", ms_since(t_ctx_start));
        log_cl_kernel_phase("context_alloc");
    }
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
    g_active.use_gpu = gpu_dev != nullptr;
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

    log_phase("load_total", ms_since(t_load_start), g_active.use_gpu ? "backend=gpu_opencl" : "backend=cpu");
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

// The loaded template's own ASR preset (llama.cpp common_chat_get_asr_prompt): {system, user}, or null when
// the template has none and only the generic default would come back (the caller keeps its own prompt).
// LFM2: "Perform ASR." / ""; LFM3: "Perform ASR in <language>." / "".
extern "C" JNIEXPORT jobjectArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_asrPresetNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jlanguage
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.model || !g_active.templates) return nullptr;
    const char* lang_c = jlanguage ? env->GetStringUTFChars(jlanguage, nullptr) : nullptr;
    const std::string language = lang_c ? lang_c : "";
    if (lang_c) env->ReleaseStringUTFChars(jlanguage, lang_c);
    const common_chat_prompt_preset preset = common_chat_get_asr_prompt(g_active.templates.get(), language);
    if (preset.system.empty()) return nullptr;
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(2, string_class, nullptr);
    env->SetObjectArrayElement(out, 0, env->NewStringUTF(preset.system.c_str()));
    env->SetObjectArrayElement(out, 1, env->NewStringUTF(preset.user.c_str()));
    return out;
}

// Remembers the paired mmproj and builds nothing. The vision encoder costs seconds of load time and
// hundreds of MB of RAM that a text-only chat never uses, so ensure_media_locked() builds it when the
// first image turn arrives, and adds the audio encoder (Gemma 4 gemma4a) only on the first speech-in turn.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_registerMmprojNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    const auto t_register_start = phase_clock::now();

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
        __android_log_print(ANDROID_LOG_ERROR, TAG, "mmproj register skipped: model resident=%d path='%s'",
                            g_active.model != nullptr, path_str.c_str());
        if (g_active.model != nullptr) unload_locked();
        return JNI_FALSE;
    }

    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
    }
    g_active.mtmd_has_audio = false;
    if (g_active.mmproj_fd >= 0) {
        close(g_active.mmproj_fd);
        g_active.mmproj_fd = -1;
    }
    g_active.mmproj_path = fname;
    g_active.mmproj_fd = kept_fd;

    log_phase("mmproj_register", ms_since(t_register_start), "encoders=deferred");
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "MMPROJ_REGISTERED path=%s vision=deferred_to_first_image_turn audio=deferred_to_first_audio_turn",
                        fname.c_str());
    return JNI_TRUE;
}

// Builds the mmproj encoders. Caller holds g_active_mutex.
// An image turn needs the vision encoder; a speech-in turn also needs the audio encoder. A context built
// for vision only (skip_audio) is rebuilt with audio on the first speech-in turn and then kept, so image
// turns that follow reuse it. Fails fast: the model stays resident and the turn errors.
static bool ensure_media_locked(bool need_audio) {
    if (g_active.mtmd != nullptr && (!need_audio || g_active.mtmd_has_audio)) return true;
    if (g_active.model == nullptr || g_active.mmproj_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, need_audio ? "TEST_GEMMA_SPEECH_IN_FAIL no projector" : "TEST_VIS_01_4_NO_PROJECTOR");
        return false;
    }
    // Free the vision-only context before building the one with audio, so both are never resident at once.
    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
        g_active.mtmd_has_audio = false;
    }

    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = g_active.use_gpu;
    params.warmup = false;
    params.print_timings = false;
    params.n_threads = g_active.n_threads;
    // The gemma4a audio encoder is built only for a speech-in turn.
    params.skip_audio = !need_audio;
    // Speech-out weights stay on CPU even when this load was a speech-in turn. The 2B context is separate.
    params.gen_audio_use_gpu = false;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Loading %s encoder from %s",
                        need_audio ? "media + audio (first speech-in turn)" : "vision (first image turn)",
                        g_active.mmproj_path.c_str());
    const auto t_start = phase_clock::now();
    mtmd_context* mtmd = mtmd_init_from_file(g_active.mmproj_path.c_str(), g_active.model, params);
    if (mtmd == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "%s lazy encoder load failed for '%s'",
                            need_audio ? "TEST_GEMMA_SPEECH_IN_FAIL" : "TEST_VIS_01_4_FAIL",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (need_audio && !mtmd_support_audio(mtmd)) {
        mtmd_free(mtmd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL mmproj '%s' has no audio encoder",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (!need_audio && !mtmd_support_vision(mtmd)) {
        mtmd_free(mtmd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL mmproj '%s' has no vision encoder",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (need_audio) {
        const int rate = mtmd_get_audio_sample_rate(mtmd);
        if (rate != 16000) {
            mtmd_free(mtmd);
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL audio encoder wants %d Hz, clips are 16000 Hz", rate);
            return false;
        }
    }

    log_phase(need_audio ? "mmproj_audio_lazy_load" : "mmproj_vision_lazy_load", ms_since(t_start),
              need_audio ? "trigger=first_audio_turn" : "trigger=first_image_turn audio=not_loaded");
    log_cl_kernel_phase(need_audio ? "mmproj_audio_lazy_load" : "mmproj_vision_lazy_load");
    g_active.mtmd = mtmd;
    g_active.mtmd_has_audio = need_audio;
    __android_log_print(ANDROID_LOG_INFO, TAG, "MMPROJ_LOADED vision=%d audio=%d lazy=1 gpu=%d",
                        mtmd_support_vision(mtmd) ? 1 : 0,
                        mtmd_support_audio(mtmd) ? 1 : 0,
                        params.use_gpu ? 1 : 0);
    return true;
}

// Sprint 23 Task 7: LFM3-Audio / LFM3-Omni speech-out. The mmproj speech-out decoder (codec + feedback
// embedding, and the depthformer unless the NPU file owns it) is built by mtmd_init_from_file. A
// speech-out turn on a model with no media context yet builds one without the audio encoder when it can.
// Caller holds g_active_mutex. [skip_depth] leaves the depthformer blocks in the file.
static std::string g_speech_out_error;
// The last successful speech-out's phases in ms: the text prompt read, and the frame loop with the audio
// decoder (flush included). Setup (mmproj, NPU graph, context) is in neither. Read right after the call.
static double g_speech_out_prompt_ms = 0;
static double g_speech_out_gen_ms = 0;

static bool ensure_speech_out_locked(bool skip_depth) {
    bool keep_audio = false;
    if (g_active.mtmd != nullptr) {
        if (mtmd_gen_audio_get_info(g_active.mtmd).type != MTMD_GEN_AUDIO_TYPE_LFM3A) {
            g_speech_out_error = "the loaded mmproj has no LFM3 speech-out decoder";
            return false;
        }
        if (mtmd_gen_depth_external(g_active.mtmd) == skip_depth) return true;
        keep_audio = g_active.mtmd_has_audio;
        __android_log_print(ANDROID_LOG_INFO, TAG, "MMPROJ_RELOAD speech_out skip_depth=%d", skip_depth ? 1 : 0);
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
        g_active.mtmd_has_audio = false;
    }
    if (g_active.model == nullptr || g_active.mmproj_path.empty()) {
        g_speech_out_error = "no mmproj is paired with this model, so it has no speech-out decoder";
        return false;
    }
    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = g_active.use_gpu;
    params.warmup = false;
    params.print_timings = false;
    params.n_threads = g_active.n_threads;
    params.skip_audio = !keep_audio;
    // Codec and the feedback embedding share this context and stay on the GPU.
    // When skip_depth is set, the depthformer blocks stay in the file. The NPU graph owns them.
    params.gen_audio_use_gpu = true;
    params.skip_gen_depthformer = skip_depth;
    const auto t_start = phase_clock::now();
    mtmd_context* mtmd = mtmd_init_from_file(g_active.mmproj_path.c_str(), g_active.model, params);
    bool with_audio_in = keep_audio;
    if (mtmd == nullptr && !keep_audio) {
        // An audio-only mmproj (LFM3-Audio) has no vision encoder, so skipping the audio encoder leaves mtmd
        // nothing to init with: load it whole (the speech-in encoder then serves later speech-in turns too).
        params.skip_audio = false;
        mtmd = mtmd_init_from_file(g_active.mmproj_path.c_str(), g_active.model, params);
        with_audio_in = mtmd != nullptr;
    }
    if (mtmd == nullptr) {
        g_speech_out_error = "the mmproj failed to load: " + g_active.mmproj_path;
        return false;
    }
    if (mtmd_gen_audio_get_info(mtmd).type != MTMD_GEN_AUDIO_TYPE_LFM3A) {
        mtmd_free(mtmd);
        g_speech_out_error = "the mmproj has no LFM3 speech-out decoder";
        return false;
    }
    log_phase("mmproj_speech_out_lazy_load", ms_since(t_start), "trigger=first_speech_out_turn");
    g_active.mtmd = mtmd;
    g_active.mtmd_has_audio = with_audio_in;
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "MMPROJ_LOADED vision=%d audio=%d speech_out=1 lazy=1 gpu=%d gen_gpu=%d threads=%d depth_skipped_bytes=%lld",
                        mtmd_support_vision(mtmd) ? 1 : 0, with_audio_in ? 1 : 0, params.use_gpu ? 1 : 0,
                        params.gen_audio_use_gpu ? 1 : 0, params.n_threads,
                        (long long) mtmd_gen_depth_skipped_bytes(mtmd));
    return true;
}

static std::string jstr(JNIEnv* env, jstring s) {
    if (s == nullptr) return "";
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

struct HtpDepthJni {
    JNIEnv* env = nullptr;
    jobject thiz = nullptr;
    jmethodID depth = nullptr;
    jmethodID close = nullptr;
};
static HtpDepthJni g_htp;

static bool htp_depth_cb(const float* hidden, int n_hidden, const int32_t* codes, int n_codes,
                          float* logits, int n_logits, void*) {
    JNIEnv* env = g_htp.env;
    if (env == nullptr || g_htp.depth == nullptr || hidden == nullptr || codes == nullptr || logits == nullptr) return false;
    if (n_hidden <= 0 || n_codes <= 0 || n_logits <= 0) return false;
    if (env->PushLocalFrame(8) < 0) return false;
    jfloatArray jh = env->NewFloatArray(n_hidden);
    jlongArray jc = env->NewLongArray(n_codes);
    jbyteArray jm = env->NewByteArray(n_codes);
    if (jh == nullptr || jc == nullptr || jm == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->PopLocalFrame(nullptr);
        return false;
    }
    env->SetFloatArrayRegion(jh, 0, n_hidden, hidden);
    std::vector<jlong> cv(static_cast<size_t>(n_codes));
    std::vector<jbyte> mv(static_cast<size_t>(n_codes));
    for (int i = 0; i < n_codes; i++) {
        if (codes[i] < 0) {
            cv[static_cast<size_t>(i)] = 0;
            mv[static_cast<size_t>(i)] = 1;
        } else {
            cv[static_cast<size_t>(i)] = codes[i];
            mv[static_cast<size_t>(i)] = 0;
        }
    }
    env->SetLongArrayRegion(jc, 0, n_codes, cv.data());
    env->SetByteArrayRegion(jm, 0, n_codes, mv.data());
    jobject result = env->CallObjectMethod(g_htp.thiz, g_htp.depth, jh, jc, jm);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        env->PopLocalFrame(nullptr);
        return false;
    }
    auto* out = static_cast<jfloatArray>(result);
    if (out == nullptr || env->GetArrayLength(out) != n_logits) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "LFM3_DEPTH_HTP logits %d != %d",
                            out == nullptr ? -1 : (int) env->GetArrayLength(out), n_logits);
        env->PopLocalFrame(nullptr);
        return false;
    }
    env->GetFloatArrayRegion(out, 0, n_logits, logits);
    const bool bad = env->ExceptionCheck();
    if (bad) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
    env->PopLocalFrame(nullptr);
    return !bad;
}

// Opens the Hexagon depthformer for this call and installs the MaskGIT callback. The destructor
// drops the callback and closes the session, including on an early return.
struct HtpDepthGuard {
    JNIEnv* env = nullptr;
    jobject thiz = nullptr;
    bool on = false;
    ~HtpDepthGuard() {
        if (!on || env == nullptr) return;
        mtmd_lfm3_set_depth_fn(nullptr, nullptr);
        jthrowable pending = nullptr;
        if (env->ExceptionCheck()) {
            pending = env->ExceptionOccurred();
            env->ExceptionClear();
        }
        if (g_htp.close != nullptr && thiz != nullptr) {
            env->CallVoidMethod(thiz, g_htp.close);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        g_htp = {};
        if (pending != nullptr) env->Throw(pending);
    }
};

// Htp: the bundled graph is open and the callback is installed.
// Gguf: the mmproj depthformer runs. Not a failure.
// Failed: [err] is why the turn stops.
enum class DepthOpen { Htp, Gguf, Failed };

// Decides the speech graph before the mmproj load. Does not open the NPU session.
static DepthOpen speech_depth_plan(JNIEnv* env, jobject thiz, std::string& err) {
    jclass cls = env->GetObjectClass(thiz);
    if (cls == nullptr) {
        err = "TTS graph choice is missing";
        return DepthOpen::Failed;
    }
    jmethodID plan = env->GetMethodID(cls, "speechDepthPlan", "()Ljava/lang/String;");
    env->DeleteLocalRef(cls);
    if (plan == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        err = "TTS graph choice is missing";
        return DepthOpen::Failed;
    }
    jstring js = static_cast<jstring>(env->CallObjectMethod(thiz, plan));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        err = "TTS graph choice failed";
        return DepthOpen::Failed;
    }
    if (js == nullptr) {
        err = "TTS graph choice failed";
        return DepthOpen::Failed;
    }
    err = jstr(env, js);
    env->DeleteLocalRef(js);
    if (err == "npu") {
        err.clear();
        return DepthOpen::Htp;
    }
    if (err == "gguf") {
        err.clear();
        return DepthOpen::Gguf;
    }
    if (err.empty()) err = "TTS graph failed to open";
    return DepthOpen::Failed;
}

static DepthOpen htp_depth_open(JNIEnv* env, jobject thiz, std::string& err) {
    jclass cls = env->GetObjectClass(thiz);
    if (cls == nullptr) {
        err = "Hexagon depthformer failed to open";
        return DepthOpen::Failed;
    }
    jmethodID open = env->GetMethodID(cls, "htpDepthOpen", "()Ljava/lang/String;");
    jmethodID depth = env->GetMethodID(cls, "htpDepth", "([F[J[B)[F");
    jmethodID close = env->GetMethodID(cls, "htpDepthClose", "()V");
    env->DeleteLocalRef(cls);
    if (open == nullptr || depth == nullptr || close == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        err = "Hexagon depthformer hook is missing";
        return DepthOpen::Failed;
    }
    jstring js = static_cast<jstring>(env->CallObjectMethod(thiz, open));
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        err = "Hexagon depthformer failed to open";
        return DepthOpen::Failed;
    }
    if (js != nullptr) {
        err = jstr(env, js);
        env->DeleteLocalRef(js);
        if (err == "gguf") {
            err.clear();
            return DepthOpen::Gguf;
        }
        if (err.empty()) err = "Hexagon depthformer failed to open";
        return DepthOpen::Failed;
    }
    g_htp.env = env;
    g_htp.thiz = thiz;
    g_htp.depth = depth;
    g_htp.close = close;
    mtmd_lfm3_set_depth_fn(htp_depth_cb, nullptr);
    return DepthOpen::Htp;
}

static bool lfm3_space(unsigned char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\v';
}

static std::string lfm3_trim(const std::string & s) {
    size_t a = 0, b = s.size();
    while (a < b && lfm3_space(static_cast<unsigned char>(s[a]))) a++;
    while (b > a && lfm3_space(static_cast<unsigned char>(s[b - 1]))) b--;
    return s.substr(a, b - a);
}

// If [i] sits on a UTF-8 continuation byte, move back to the lead byte so a cut stays on a character.
static size_t lfm3_utf8_floor(const std::string & s, size_t i) {
    if (i > s.size()) i = s.size();
    while (i > 0 && (static_cast<unsigned char>(s[i]) & 0xC0) == 0x80) i--;
    return i;
}

// One sentence can still be longer than the 1024-token speech context. Split it on a clause, then a
// word, then a character, so each set_input leaves room to speak. [max_chars] is bytes.
static void lfm3_limit_piece_length(std::vector<std::string> & pieces, size_t max_chars) {
    if (max_chars < 32) max_chars = 32;
    std::vector<std::string> out;
    for (const std::string & raw : pieces) {
        const std::string text = lfm3_trim(raw);
        const size_t n = text.size();
        size_t pos = 0;
        if (n == 0) continue;
        while (pos < n) {
            while (pos < n && lfm3_space(static_cast<unsigned char>(text[pos]))) pos++;
            if (pos >= n) break;
            if (n - pos <= max_chars) {
                const std::string tail = lfm3_trim(text.substr(pos));
                if (!tail.empty()) out.push_back(tail);
                break;
            }
            const size_t window = pos + max_chars;
            size_t split = std::string::npos;
            if (window > pos + 20) {
                for (size_t i = window; i-- > pos + 20; ) {
                    const unsigned char c = static_cast<unsigned char>(text[i]);
                    const bool emdash = c == 0xE2 && i + 2 < n
                        && static_cast<unsigned char>(text[i + 1]) == 0x80
                        && static_cast<unsigned char>(text[i + 2]) == 0x94;
                    if (emdash) {
                        split = i + 3;
                        break;
                    }
                    if (c != '\n' && c != ',' && c != ';' && c != ':' && c != '.' && c != '!' && c != '?') continue;
                    const bool decimal = (c == '.' || c == ',') && i > pos && i + 1 < n
                        && text[i - 1] >= '0' && text[i - 1] <= '9'
                        && text[i + 1] >= '0' && text[i + 1] <= '9';
                    if (decimal) continue;
                    split = i + 1;
                    break;
                }
            }
            if (split == std::string::npos) {
                const size_t space = text.rfind(' ', window);
                if (space != std::string::npos && space > pos + 20) split = space;
            }
            if (split == std::string::npos || split <= pos) {
                split = lfm3_utf8_floor(text, window);
                if (split <= pos) split = window;
            }
            if (split > n) split = n;
            const std::string chunk = lfm3_trim(text.substr(pos, split - pos));
            if (!chunk.empty()) out.push_back(chunk);
            if (split <= pos) break;
            pos = split;
        }
    }
    pieces.swap(out);
}

// Halve a piece that still does not fit after the character split (a dense script, or a long template).
static bool lfm3_split_oversize(std::vector<std::string> & pieces, size_t ci) {
    const std::string piece = pieces[ci];
    if (piece.size() < 2) return false;
    const size_t mid = piece.size() / 2;
    size_t split = piece.rfind(' ', mid);
    if (split == std::string::npos || split == 0 || split + 1 >= piece.size()) split = lfm3_utf8_floor(piece, mid);
    if (split == 0 || split >= piece.size()) return false;
    const std::string left = lfm3_trim(piece.substr(0, split));
    const std::string right = lfm3_trim(piece.substr(split));
    if (left.empty() || right.empty() || left.size() >= piece.size()) return false;
    pieces[ci] = left;
    pieces.insert(pieces.begin() + static_cast<std::ptrdiff_t>(ci) + 1, right);
    return true;
}

// The model ends a TTS turn when it samples the end-of-audio frame, often at a sentence
// boundary, and leaves the rest of the prompt unspoken. Each piece is spoken as its own turn.
static std::vector<std::string> lfm3_tts_chunks(const std::string & text) {
    std::vector<std::string> out;
    std::string cur;
    auto flush_cur = [&]() {
        size_t a = 0, b = cur.size();
        auto space = [](unsigned char c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\v';
        };
        while (a < b && space(static_cast<unsigned char>(cur[a]))) a++;
        while (b > a && space(static_cast<unsigned char>(cur[b - 1]))) b--;
        if (b > a) out.push_back(cur.substr(a, b - a));
        cur.clear();
    };
    const size_t n = text.size();
    for (size_t i = 0; i < n; ) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c == '\n' || c == '\r') {
            while (i < n && (text[i] == '\n' || text[i] == '\r')) i++;
            flush_cur();
            continue;
        }
        if (c == '.' || c == '!' || c == '?') {
            const bool decimal = c == '.' && i > 0 && i + 1 < n
                && text[i - 1] >= '0' && text[i - 1] <= '9'
                && text[i + 1] >= '0' && text[i + 1] <= '9';
            if (!decimal) {
                size_t j = i;
                while (j < n) {
                    const unsigned char d = static_cast<unsigned char>(text[j]);
                    if (d != '.' && d != '!' && d != '?') break;
                    j++;
                }
                const bool boundary = j >= n || text[j] == ' ' || text[j] == '\t'
                    || text[j] == '\n' || text[j] == '\r' || text[j] == '\f' || text[j] == '\v';
                if (boundary) {
                    cur.append(text, i, j - i);
                    i = j;
                    flush_cur();
                    continue;
                }
            }
        }
        cur.push_back(static_cast<char>(c));
        i++;
    }
    flush_cur();
    return out;
}

// A sentence boundary in one emitted piece: '.' '!' '?' followed by whitespace or the end of the piece,
// or a newline. digit.digit is a decimal, not a boundary.
static bool sentence_piece_boundary(const std::string & text) {
    for (size_t i = 0; i < text.size(); ++i) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c == '\n' || c == '\r') return true;
        if (c != '.' && c != '!' && c != '?') continue;
        const bool decimal = c == '.' && i > 0 && i + 1 < text.size()
            && text[i - 1] >= '0' && text[i - 1] <= '9'
            && text[i + 1] >= '0' && text[i + 1] <= '9';
        if (decimal) continue;
        if (i + 1 >= text.size()) return true;
        const unsigned char n = static_cast<unsigned char>(text[i + 1]);
        if (n == ' ' || n == '\t' || n == '\n' || n == '\r' || n == '\f' || n == '\v') return true;
    }
    return false;
}

// Text holds the mutex for a reply. At a sentence boundary, if speech is waiting, drop it so one
// LFM sentence can run on g_speech_ctx, then take it back.
static void yield_to_speech_locked(std::unique_lock<std::mutex> & lock) {
    if (!g_speech_pending.load(std::memory_order_acquire)) return;
    ++g_text_grant;
    __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_TURN text yields grant=%d", g_text_grant);
    const int grant = g_text_grant;
    g_turn_cv.notify_all();
    g_turn_cv.wait(lock, [&] {
        return !g_speech_pending.load(std::memory_order_acquire) || g_speech_consumed >= grant;
    });
}

// Lazy 1024-token context on the resident weights. Same thread count as text: only one side runs at a time.
static llama_context * ensure_speech_ctx_locked() {
    if (g_speech_ctx != nullptr) return g_speech_ctx;
    if (g_active.model == nullptr) return nullptr;
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = k_speech_n_ctx;
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = g_active.n_threads;
    cparams.n_threads_batch = g_active.n_threads;
    cparams.embeddings = true;
    g_speech_ctx = llama_init_from_model(g_active.model, cparams);
    if (g_speech_ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SPEECH_CTX alloc failed n_ctx=%d", k_speech_n_ctx);
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "SPEECH_CTX n_ctx=%d threads=%d", k_speech_n_ctx, g_active.n_threads);
    }
    return g_speech_ctx;
}

// Speaks [text] with the model's "tts" chat template (language, voice female|male) and returns a 16-bit mono
// WAV at the decoder's rate (24 kHz), or null with speechOutErrorNative() set. Each sentence runs on
// g_speech_ctx, which shares the weights and keeps its own KV, so the chat KV is not cleared. When a text
// reply is in flight the two calls take turns at a sentence boundary. Sentences are separate turns because
// the model stops at the end-of-audio frame; their PCM is one stream and the NPU session stays open.
// [max_frames] is a per-piece ceiling (0 means the piece formula only). It is not a cap on the whole prompt:
// a long prompt keeps streaming. Each piece also stops at (chars*3+40) frames, clamped to 80..2250, and at
// the context left after its prompt, then the next piece starts. Hitting that budget does not fail the turn.
// progress.onFrame(frames) returning false cancels. When the progress object has onPcm([BI)Z, each gen_audio
// chunk is delivered as it is decoded (WAV header once, then PCM16). The returned array is that stream with
// concrete RIFF sizes.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_speechOutNative(
    JNIEnv* env, jobject thiz, jstring jtext, jstring jlang, jstring jvoice, jint max_frames, jint seed, jobject progress
) {
    // Published before the lock so a text reply can yield at its next sentence instead of running to the end.
    g_speech_pending.store(true, std::memory_order_release);
    std::unique_lock<std::mutex> lock(g_active_mutex);
    struct SpeechPendingOff {
        ~SpeechPendingOff() {
            g_speech_pending.store(false, std::memory_order_release);
            g_speech_consumed = g_text_grant;
            g_turn_cv.notify_all();
        }
    } speech_pending_off;
    g_speech_out_error.clear();
    g_speech_out_prompt_ms = 0;
    g_speech_out_gen_ms = 0;
    const std::string text = jstr(env, jtext), lang = jstr(env, jlang), voice = jstr(env, jvoice);
    if (g_active.model == nullptr || g_active.ctx == nullptr) { g_speech_out_error = "no model is resident"; return nullptr; }
    if (text.empty()) { g_speech_out_error = "nothing to speak"; return nullptr; }
    std::string plan_err;
    const DepthOpen plan = speech_depth_plan(env, thiz, plan_err);
    if (plan == DepthOpen::Failed) {
        g_speech_out_error = plan_err;
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    // Load the mmproj before the NPU file so the depthformer blocks are never allocated beside it.
    if (!ensure_speech_out_locked(plan == DepthOpen::Htp)) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    std::string htp_err;
    const DepthOpen depth = plan == DepthOpen::Htp ? htp_depth_open(env, thiz, htp_err) : DepthOpen::Gguf;
    if (depth != plan) {
        g_speech_out_error = htp_err.empty() ? "TTS graph did not open" : htp_err;
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    HtpDepthGuard htp_guard;
    if (depth == DepthOpen::Htp) {
        htp_guard.env = env;
        htp_guard.thiz = thiz;
        htp_guard.on = true;
        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "LFM3_DEPTH_HTP depthformer=htp threads=%d backbone=%s mmproj_depth_skipped_bytes=%lld",
                            g_active.n_threads, g_active.use_gpu ? "opencl" : "cpu",
                            (long long) mtmd_gen_depth_skipped_bytes(g_active.mtmd));
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_DEPTH depthformer=gguf threads=%d backbone=%s",
                            g_active.n_threads, g_active.use_gpu ? "opencl" : "cpu");
    }
    std::vector<std::string> pieces = lfm3_tts_chunks(text);
    // 180 bytes leaves a 1024-token speech context room to decode the prompt and the frames that follow.
    lfm3_limit_piece_length(pieces, 180);
    if (pieces.empty()) { g_speech_out_error = "nothing to speak"; return nullptr; }
    if (common_chat_get_tts_prompt(g_active.templates.get(), pieces[0], lang, voice).empty()) {
        g_speech_out_error = "the model has no \"tts\" chat template";
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    jmethodID on_frame = nullptr;
    jmethodID on_pcm = nullptr;
    if (progress != nullptr) {
        jclass cls = env->GetObjectClass(progress);
        on_frame = env->GetMethodID(cls, "onFrame", "(I)Z");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            on_frame = nullptr;
        }
        on_pcm = env->GetMethodID(cls, "onPcm", "([BI)Z");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            on_pcm = nullptr;
        }
        env->DeleteLocalRef(cls);
    }
    llama_context* ctx = ensure_speech_ctx_locked();
    if (ctx == nullptr) {
        g_speech_out_error = "speech context failed to allocate";
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    llama_set_embeddings(ctx, true);
    struct EmbeddingsOff {
        llama_context* c;
        ~EmbeddingsOff() {
            llama_set_embeddings(c, false);
            if (llama_memory_t m = llama_get_memory(c)) llama_memory_clear(m, true);
        }
    } emb_off{ctx};

    mtmd_helper::gen_audio gen;
    gen.init(ctx, g_active.mtmd);
    if (!gen.valid()) { g_speech_out_error = "speech-out pipeline init failed"; return nullptr; }
    const uint32_t gen_seed = seed < 0 ? UINT32_MAX : static_cast<uint32_t>(seed);
    double prompt_ms = 0;
    double gen_ms = 0;
    int frames = 0;
    int pieces_capped = 0;
    bool cancelled = false;
    std::vector<char> streamed;
    int32_t rate = 0;
    // A later sentence's get_output starts with another 44-byte RIFF header. Drop that once.
    bool drop_header = false;
    // 1 = ok (including an empty window), 0 = caller cancelled, -1 = error, -2 = a Java exception is pending.
    // get_output reuses its buffer, so the bytes are copied before the callback returns.
    auto pull = [&]() -> int {
        const char* data = nullptr;
        size_t len = 0;
        int64_t n_new = 0;
        int32_t chunk_rate = 0;
        if (gen.get_output(&chunk_rate, &data, &len, &n_new) != 0) {
            g_speech_out_error = "speech-out output failed";
            return -1;
        }
        if (chunk_rate > 0) rate = chunk_rate;
        if (len == 0) return 1;
        if (data == nullptr) {
            g_speech_out_error = "speech-out output failed";
            return -1;
        }
        if (drop_header && len >= 44 && std::memcmp(data, "RIFF", 4) == 0 && std::memcmp(data + 8, "WAVE", 4) == 0) {
            data += 44;
            len -= 44;
            drop_header = false;
        }
        if (len == 0) return 1;
        streamed.insert(streamed.end(), data, data + len);
        if (on_pcm == nullptr || progress == nullptr) return 1;
        if (len > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
            g_speech_out_error = "speech-out frame is too large";
            return -1;
        }
        jbyteArray bytes = env->NewByteArray(static_cast<jsize>(len));
        if (bytes == nullptr || env->ExceptionCheck()) return -2;
        env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(bytes);
            return -2;
        }
        const jboolean keep = env->CallBooleanMethod(progress, on_pcm, bytes, rate);
        env->DeleteLocalRef(bytes);
        if (env->ExceptionCheck()) return -2;
        if (!keep) {
            g_speech_out_error = "cancelled";
            return 0;
        }
        return 1;
    };
    // ISTFT overlap of the sentence just spoken. Must run before the next set_input, which clears the PCM.
    auto drain = [&]() -> bool {
        if (gen.flush() != 0) {
            g_speech_out_error = "speech-out flush failed";
            return false;
        }
        const int pulled = pull();
        if (pulled == -2) return false;
        if (pulled < 0) return false;
        if (pulled == 0) {
            cancelled = true;
            return false;
        }
        return true;
    };
    // Between sentences, let a waiting text reply use the GPU. The ISTFT tail is flushed first.
    auto handoff_if_text_waiting = [&]() {
        if (!g_text_wants.load(std::memory_order_acquire)) return;
        g_speech_consumed = g_text_grant;
        const int seen = g_text_grant;
        __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_TURN speech yields grant=%d", seen);
        g_turn_cv.notify_all();
        g_turn_cv.wait(lock, [&] {
            return !g_text_wants.load(std::memory_order_acquire) || g_text_grant > seen;
        });
    };
    // Same count set_input uses (add_special false). A negative llama_tokenize result is the size.
    auto prompt_token_count = [](const std::string & prompt) -> int {
        if (!g_active.vocab || prompt.empty()) return -1;
        const int n = llama_tokenize(
            g_active.vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, false, true);
        return n < 0 ? -n : n;
    };
    bool need_drain = false;
    for (size_t ci = 0; ci < pieces.size(); ++ci) {
        const std::string prompt = common_chat_get_tts_prompt(g_active.templates.get(), pieces[ci], lang, voice);
        if (prompt.empty()) {
            g_speech_out_error = "the model has no \"tts\" chat template";
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
            return nullptr;
        }
        const int n_prompt = prompt_token_count(prompt);
        const int n_ctx = (int) llama_n_ctx(ctx);
        const int room = n_ctx - n_prompt - 8;
        // Prompt plus the frames that follow have to fit. Split and retry this piece before touching KV.
        if (n_prompt <= 0 || room < 16) {
            if (lfm3_split_oversize(pieces, ci)) {
                --ci;
                continue;
            }
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                "LFM3_TTS_CHUNK skip chars=%zu tokens=%d room=%d", pieces[ci].size(), n_prompt, room);
            if (!need_drain && ci + 1 >= pieces.size()) {
                g_speech_out_error = "speech-out prompt does not fit in the speech context";
                return nullptr;
            }
            continue;
        }
        int budget = pieces[ci].size() > 1000000 ? 2250 : (int) pieces[ci].size() * 3 + 40;
        if (budget < 80) budget = 80;
        if (budget > 2250) budget = 2250;
        if (max_frames > 0 && budget > max_frames) budget = max_frames;
        if (budget > room) budget = room;
        if (need_drain) {
            const auto t_tail = phase_clock::now();
            if (!drain()) {
                if (cancelled) g_speech_out_error = "cancelled";
                return nullptr;
            }
            gen_ms += ms_since(t_tail);
            drop_header = true;
            handoff_if_text_waiting();
        }
        if (llama_memory_t mem = llama_get_memory(ctx)) llama_memory_clear(mem, true);
        mtmd_helper_gen_audio_inp inp = mtmd_helper_gen_audio_inp_default();
        inp.seq_id = 0;
        inp.prompt = prompt.c_str();
        inp.prompt_len = prompt.size();
        inp.lang = lang.empty() ? nullptr : lang.c_str();
        inp.voice = voice.empty() ? nullptr : voice.c_str();
        inp.seed = gen_seed;
        inp.out_type = MTMD_HELPER_GEN_AUDIO_OUTTYPE_WAV;
        inp.stream = true;
        const auto t_prompt = phase_clock::now();
        if (gen.set_input(&inp) != 0) { g_speech_out_error = "speech-out input was rejected"; return nullptr; }
        for (;;) {
            const int32_t left = gen.step_prompt(512);
            if (left < 0) { g_speech_out_error = "speech-out prompt decode failed"; return nullptr; }
            if (left == 0) break;
        }
        prompt_ms += ms_since(t_prompt);
        const float* h_state = llama_get_embeddings_ith(ctx, -1);
        if (h_state == nullptr) { g_speech_out_error = "no hidden state after the prompt"; return nullptr; }
        bool stop = false;
        const int frames_at = frames;
        int piece_frames = 0;
        const auto t_piece = phase_clock::now();
        while (!stop && piece_frames < budget) {
            if (gen.next_is_text()) { g_speech_out_error = "the model switched to text during speech-out"; return nullptr; }
            const float* h_next = nullptr;
            if (gen.step_gen(LLAMA_TOKEN_NULL, h_state, &h_next, &stop) != 0) {
                g_speech_out_error = "speech-out failed at frame " + std::to_string(frames);
                return nullptr;
            }
            if (h_next == nullptr) break;
            frames++;
            piece_frames++;
            h_state = h_next;
            const int pulled = pull();
            if (pulled == -2) return nullptr;
            if (pulled < 0) return nullptr;
            if (pulled == 0) { cancelled = true; break; }
            if (on_frame != nullptr && !env->CallBooleanMethod(progress, on_frame, frames)) { cancelled = true; }
            if (env->ExceptionCheck()) return nullptr;
            if (cancelled) break;
        }
        gen_ms += ms_since(t_piece);
        const bool hit_cap = !stop && !cancelled && piece_frames >= budget;
        if (hit_cap) pieces_capped++;
        __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_TTS_CHUNK %d/%d chars=%zu frames=%d eos=%d cap=%d",
            (int) ci + 1, (int) pieces.size(), pieces[ci].size(), frames - frames_at, stop ? 1 : 0, budget);
        if (cancelled) break;
        need_drain = true;
    }
    if (cancelled) { g_speech_out_error = "cancelled"; return nullptr; }
    {
        const auto t_tail = phase_clock::now();
        if (!drain()) {
            if (cancelled) g_speech_out_error = "cancelled";
            else if (g_speech_out_error.empty()) g_speech_out_error = "speech-out output failed";
            return nullptr;
        }
        gen_ms += ms_since(t_tail);
    }
    if (streamed.size() <= 44 || rate <= 0) {
        g_speech_out_error = "speech-out produced no audio";
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s frames=%d", g_speech_out_error.c_str(), frames);
        return nullptr;
    }
    // Fail fast on silence: a 16-bit WAV body whose RMS is ~0 is a broken decoder, not speech.
    const int16_t* pcm = reinterpret_cast<const int16_t*>(streamed.data() + 44);
    const size_t n_pcm = (streamed.size() - 44) / 2;
    double sq = 0.0; int peak = 0;
    for (size_t i = 0; i < n_pcm; i++) { sq += double(pcm[i]) * pcm[i]; peak = std::max(peak, std::abs(int(pcm[i]))); }
    const double rms = n_pcm ? std::sqrt(sq / n_pcm) / 32768.0 : 0.0;
    const double audio_s = rate > 0 ? double(n_pcm) / rate : 0.0;
    __android_log_print(ANDROID_LOG_INFO, TAG,
        "TEST_LFM3_TTS_NATIVE frames=%d samples=%lld rate=%d audio_s=%.2f rms=%.4f peak=%d prompt_ms=%.0f gen_ms=%.0f rtf=%.2f truncated=%d chunks=%d lang=%s voice=%s gpu=%d",
        frames, (long long) n_pcm, rate, audio_s, rms, peak, prompt_ms, gen_ms,
        audio_s > 0 ? (prompt_ms + gen_ms) / 1000.0 / audio_s : 0.0, pieces_capped, (int) pieces.size(),
        lang.c_str(), voice.c_str(), g_active.use_gpu ? 1 : 0);
    if (rms < 1e-4) {
        g_speech_out_error = "speech-out produced silence (rms " + std::to_string(rms) + ")";
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_TTS_FAIL %s", g_speech_out_error.c_str());
        return nullptr;
    }
    std::vector<char> finished = streamed;
    if (finished.size() >= 44 && std::memcmp(finished.data() + 36, "data", 4) == 0) {
        uint32_t declared = 0;
        std::memcpy(&declared, finished.data() + 40, 4);
        const uint32_t data_sz = static_cast<uint32_t>(finished.size() - 44);
        if (declared == UINT32_MAX || declared > data_sz) {
            const uint32_t riff_sz = data_sz + 36;
            std::memcpy(finished.data() + 4, &riff_sz, 4);
            std::memcpy(finished.data() + 40, &data_sz, 4);
        }
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(finished.size()));
    if (out == nullptr) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(finished.size()), reinterpret_cast<const jbyte*>(finished.data()));
    g_speech_out_prompt_ms = prompt_ms;
    g_speech_out_gen_ms = gen_ms;
    return out;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_speechOutTimingsNative(JNIEnv* env, jobject) {
    jlongArray out = env->NewLongArray(2);
    if (out == nullptr) return nullptr;
    const jlong v[2] = { (jlong) std::llround(g_speech_out_prompt_ms), (jlong) std::llround(g_speech_out_gen_ms) };
    env->SetLongArrayRegion(out, 0, 2, v);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_speechOutErrorNative(JNIEnv* env, jobject) {
    return g_speech_out_error.empty() ? nullptr : env->NewStringUTF(g_speech_out_error.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_hasVisionProjectorNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    const bool can_see = g_active.model != nullptr &&
        (g_active.mtmd != nullptr || !g_active.mmproj_path.empty());
    return can_see ? JNI_TRUE : JNI_FALSE;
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

// Decodes every Lane 3 frame of the turn, in order. Fails the whole turn if any one frame is bad:
// a vision turn never runs with fewer images than the user attached.
static bool bitmaps_from_frames(
    JNIEnv* env,
    jobjectArray jframes,
    jintArray jwidths,
    jintArray jheights,
    std::vector<mtmd::bitmap_ptr>* out
) {
    const jsize count = env->GetArrayLength(jframes);
    if (count <= 0 || env->GetArrayLength(jwidths) != count || env->GetArrayLength(jheights) != count) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame arrays (%d)", (int)count);
        return false;
    }
    std::vector<jint> widths((size_t)count);
    std::vector<jint> heights((size_t)count);
    env->GetIntArrayRegion(jwidths, 0, count, widths.data());
    env->GetIntArrayRegion(jheights, 0, count, heights.data());
    for (jsize i = 0; i < count; ++i) {
        jobject frame = env->GetObjectArrayElement(jframes, i);
        if (frame == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL null frame %d", (int)i);
            return false;
        }
        mtmd::bitmap_ptr bitmap = bitmap_from_rgba(env, frame, widths[(size_t)i], heights[(size_t)i]);
        env->DeleteLocalRef(frame);
        if (!bitmap) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame %d of %d", (int)i, (int)count);
            return false;
        }
        out->push_back(std::move(bitmap));
    }
    return true;
}

// LFM3 video (VL / Omni): the frames of one clip, sampled at kVideoFps in playback order. libmtmd gets them as
// one lazy bitmap marked is_video, so it wraps the clip in the model's video begin/end tokens and merges each
// pair of frames (temporal patch 2). A "<X.X seconds>" stamp, the pair's midpoint as Lfm3VlVideoProcessor and
// mtmd-helper write it, leads every pair. The feed owns each frame until libmtmd takes it.
static constexpr float kVideoFps = 2.0f;
static constexpr size_t kVideoGroup = 2;

struct VideoFeed {
    std::vector<mtmd_bitmap*> frames;
    size_t next = 0;
    bool stamp_due = true;
    ~VideoFeed() {
        for (size_t i = next; i < frames.size(); ++i) mtmd_bitmap_free(frames[i]);
    }
};

static int video_feed_next(size_t /*chunk_idx*/, void* user_data, mtmd_bitmap** out_bitmap, char** out_text) {
    auto* feed = static_cast<VideoFeed*>(user_data);
    if (feed->next >= feed->frames.size()) return -1;
    if (feed->next % kVideoGroup == 0 && feed->stamp_due) {
        feed->stamp_due = false;
        char stamp[64];
        const double seconds = ((double)feed->next + 0.5 * (double)(kVideoGroup - 1)) / (double)kVideoFps;
        snprintf(stamp, sizeof(stamp), "<%.1f seconds>", seconds);
        *out_text = strdup(stamp);  // libmtmd frees it with free()
        return *out_text ? 0 : -2;
    }
    *out_bitmap = feed->frames[feed->next++];
    feed->stamp_due = true;
    return 0;
}

// Turns the decoded frames of a video turn into the one lazy video bitmap. Fails the turn (no fallback to
// separate images) when the projector has no video path or the frames differ in size.
static bool wrap_video_frames(std::vector<mtmd::bitmap_ptr>* bitmaps, std::unique_ptr<VideoFeed>* feed_out) {
    if (bitmaps->empty()) return false;
    const uint32_t nx = mtmd_bitmap_get_nx((*bitmaps)[0].get());
    const uint32_t ny = mtmd_bitmap_get_ny((*bitmaps)[0].get());
    for (size_t i = 1; i < bitmaps->size(); ++i) {
        if (mtmd_bitmap_get_nx((*bitmaps)[i].get()) != nx || mtmd_bitmap_get_ny((*bitmaps)[i].get()) != ny) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_VIDEO_FAIL frame %zu is %ux%u, frame 0 is %ux%u",
                                i, mtmd_bitmap_get_nx((*bitmaps)[i].get()), mtmd_bitmap_get_ny((*bitmaps)[i].get()), nx, ny);
            return false;
        }
    }
    const mtmd_video_config cfg = mtmd_get_video_config(g_active.mtmd, (int32_t)nx, (int32_t)ny,
                                                        (int32_t)bitmaps->size(), kVideoFps);
    if (cfg.tmpl != MTMD_VIDEO_TEMPLATE_LFM3 && cfg.tmpl != MTMD_VIDEO_TEMPLATE_LFM3_OMNI) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_VIDEO_FAIL the loaded projector has no video path");
        return false;
    }
    auto feed = std::make_unique<VideoFeed>();
    for (auto& bitmap : *bitmaps) {
        mtmd_bitmap_set_mergeable(bitmap.get(), true);
        mtmd_bitmap_set_is_video(bitmap.get(), true);
        feed->frames.push_back(bitmap.release());
    }
    bitmaps->clear();
    // A short last pair repeats its last frame, as mtmd-helper does.
    const bool padded = feed->frames.size() % kVideoGroup != 0;
    if (padded) {
        mtmd_bitmap* pad = mtmd_bitmap_init(nx, ny, mtmd_bitmap_get_data(feed->frames.back()));
        if (pad == nullptr) return false;
        mtmd_bitmap_set_mergeable(pad, true);
        mtmd_bitmap_set_is_video(pad, true);
        feed->frames.push_back(pad);
    }
    mtmd_bitmap* lazy = mtmd_bitmap_init_lazy(g_active.mtmd, "bindx-video", feed.get(), video_feed_next);
    if (lazy == nullptr) return false;
    mtmd_bitmap_set_is_video(lazy, true);
    bitmaps->emplace_back(lazy);
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "TEST_LFM3_VIDEO frames=%zu padded=%d size=%ux%u tmpl=%s fps=%.1f model_frame=%dx%d",
                        feed->frames.size(), padded ? 1 : 0, nx, ny,
                        cfg.tmpl == MTMD_VIDEO_TEMPLATE_LFM3_OMNI ? "LFM3_OMNI" : "LFM3", (double)kVideoFps,
                        (int)cfg.frame_width, (int)cfg.frame_height);
    *feed_out = std::move(feed);
    return true;
}

// Speech-in clips: direct buffers of 16 kHz mono float32 (little-endian, the arm64 byte order), at most
// 30 s each. libmtmd copies the samples into each bitmap, so the mapped regions are only read here.
static constexpr jint kMaxAudioSamples = 16000 * 30;

static bool bitmaps_from_audio(
    JNIEnv* env,
    jobjectArray jclips,
    jintArray jcounts,
    std::vector<mtmd::bitmap_ptr>* out
) {
    const jsize count = env->GetArrayLength(jclips);
    if (count <= 0 || jcounts == nullptr || env->GetArrayLength(jcounts) != count) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip arrays (%d)", (int)count);
        return false;
    }
    std::vector<jint> counts((size_t)count);
    env->GetIntArrayRegion(jcounts, 0, count, counts.data());
    for (jsize i = 0; i < count; ++i) {
        const jint n = counts[(size_t)i];
        if (n <= 0 || n > kMaxAudioSamples) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d has %d samples", (int)i, (int)n);
            return false;
        }
        jobject clip = env->GetObjectArrayElement(jclips, i);
        if (clip == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL null clip %d", (int)i);
            return false;
        }
        void* address = env->GetDirectBufferAddress(clip);
        const jlong capacity = env->GetDirectBufferCapacity(clip);
        env->DeleteLocalRef(clip);
        if (address == nullptr || capacity < (jlong)n * 4) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d is not a direct buffer of %d floats",
                                (int)i, (int)n);
            return false;
        }
        mtmd::bitmap_ptr bitmap(mtmd_bitmap_init_from_audio((size_t)n, static_cast<const float*>(address)));
        if (!bitmap) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d of %d", (int)i, (int)count);
            return false;
        }
        out->push_back(std::move(bitmap));
    }
    return true;
}

static size_t count_marker(const std::string& text, const std::string& marker) {
    size_t count = 0;
    for (size_t pos = 0; (pos = text.find(marker, pos)) != std::string::npos; pos += marker.size()) {
        count++;
    }
    return count;
}

// One marker per image, in order. libmtmd pairs the n-th marker with the n-th bitmap.
// on_progress gets the number of prompt tokens read so far after every chunk, so the context gauge moves while a
// long prompt is still being read.
// What eval_media_prompt could time apart inside one read. preprocess_ms (resize, patchify) and encode_ms (vision
// encoder) are parts of the prefill wall time the caller measures, never added to it.
struct MediaEvalStats {
    int image_count = 0;
    int image_tokens = 0;
    int audio_count = 0;
    int audio_tokens = 0;
    double audio_encode_ms = 0.0;
    double preprocess_ms = 0.0;
    double encode_ms = 0.0;
};

static bool eval_media_prompt(const std::string& formatted, const std::vector<mtmd::bitmap_ptr>& bitmaps, int* n_tokens_out,
                              MediaEvalStats* media_out, const std::function<void(int)>& on_progress) {
    const char* marker_c = mtmd_get_marker(g_active.mtmd);
    if (marker_c == nullptr || marker_c[0] == '\0') {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL empty media marker");
        return false;
    }
    const std::string marker(marker_c);
    const size_t count = count_marker(formatted, marker);
    if (count != bitmaps.size()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL marker count %zu for %zu images", count, bitmaps.size());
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
    std::vector<const mtmd_bitmap*> views;
    views.reserve(bitmaps.size());
    for (const auto& bitmap : bitmaps) views.push_back(bitmap.get());
    const auto t_tokenize_start = phase_clock::now();
    int32_t tres = mtmd_tokenize(g_active.mtmd, chunks.get(), &text, views.data(), views.size());
    // Includes the CPU image preprocess (resize / patchify) for every bitmap.
    const double preprocess_ms = ms_since(t_tokenize_start);
    log_phase("mm_tokenize", preprocess_ms);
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
    // Same steps as mtmd_helper_eval_chunks, split so image encode and text decode are timed apart.
    int32_t eres = 0;
    double image_encode_ms = 0.0;
    double image_decode_ms = 0.0;
    double text_decode_ms = 0.0;
    int image_index = 0;
    int image_tokens = 0;
    int audio_index = 0;
    int audio_tokens = 0;
    double audio_encode_ms = 0.0;
    int tokens_read = 0;
    const auto t_eval_start = phase_clock::now();
    const size_t n_chunks = mtmd_input_chunks_size(chunks.get());
    for (size_t i = 0; i < n_chunks && eres == 0; ++i) {
        const mtmd_input_chunk* chunk = mtmd_input_chunks_get(chunks.get(), i);
        const bool last_chunk = (i + 1 == n_chunks);
        const enum mtmd_input_chunk_type chunk_type = mtmd_input_chunk_get_type(chunk);
        if (chunk_type == MTMD_INPUT_CHUNK_TYPE_IMAGE) {
            char detail[64];
            snprintf(detail, sizeof(detail), "index=%d tokens=%zu", image_index, mtmd_input_chunk_get_n_tokens(chunk));
            const auto t_encode = phase_clock::now();
            eres = mtmd_encode_chunk(g_active.mtmd, chunk);
            const double encode_ms = ms_since(t_encode);
            image_encode_ms += encode_ms;
            image_tokens += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            log_phase("image_encode", encode_ms, detail);
            if (eres != 0) break;
            const auto t_decode = phase_clock::now();
            eres = mtmd_helper_decode_image_chunk(g_active.mtmd, g_active.ctx, chunk,
                                                  mtmd_get_output_embd(g_active.mtmd),
                                                  new_n_past, 0, n_batch, &new_n_past, nullptr, nullptr);
            const double submit_ms = ms_since(t_decode);
            // llama_decode only queues the GPU work. Without this wait the prefill compute of the image
            // tokens was billed to the next text chunk (an 8-token chunk "took" 0.7-1.1 s) because the
            // following blocking input upload waits on the in-order OpenCL queue. Waiting here bills it
            // to the image; total eval time is unchanged. decode_ms = submit_ms + gpu_wait_ms.
            const auto t_sync = phase_clock::now();
            llama_synchronize(g_active.ctx);
            const double gpu_wait_ms = ms_since(t_sync);
            const double decode_ms = ms_since(t_decode);
            image_decode_ms += decode_ms;
            char decode_detail[128];
            snprintf(decode_detail, sizeof(decode_detail), "%s submit_ms=%lld gpu_wait_ms=%lld",
                     detail, static_cast<long long>(std::llround(submit_ms)),
                     static_cast<long long>(std::llround(gpu_wait_ms)));
            log_phase("image_embd_decode", decode_ms, decode_detail);
            ++image_index;
            tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            if (on_progress) on_progress(tokens_read);
        } else if (chunk_type == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t n_text = 0;
            mtmd_input_chunk_get_tokens_text(chunk, &n_text);
            char detail[64];
            snprintf(detail, sizeof(detail), "chunk=%zu tokens=%zu", i, n_text);
            const auto t_text = phase_clock::now();
            eres = mtmd_helper_eval_chunk_single(g_active.mtmd, g_active.ctx, chunk, new_n_past, 0, n_batch,
                                                 last_chunk, &new_n_past);
            const double text_ms = ms_since(t_text);
            text_decode_ms += text_ms;
            log_phase("text_decode", text_ms, detail);
            if (eres == 0) {
                tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
                if (on_progress) on_progress(tokens_read);
            }
        } else if (chunk_type == MTMD_INPUT_CHUNK_TYPE_AUDIO) {
            if (!g_active.mtmd_has_audio) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL audio chunk without the audio encoder");
                return false;
            }
            char detail[64];
            snprintf(detail, sizeof(detail), "index=%d tokens=%zu", audio_index, mtmd_input_chunk_get_n_tokens(chunk));
            const auto t_encode = phase_clock::now();
            eres = mtmd_encode_chunk(g_active.mtmd, chunk);
            const double encode_ms = ms_since(t_encode);
            audio_encode_ms += encode_ms;
            audio_tokens += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            log_phase("audio_encode", encode_ms, detail);
            if (eres != 0) break;
            // Fail fast on an encoder that ran but produced nothing usable (NaN/Inf or all zeros, e.g. a
            // backend kernel that does not support an audio op): the model would answer "no audio provided".
            {
                const float* embd = mtmd_get_output_embd(g_active.mtmd);
                const size_t n_vals = mtmd_input_chunk_get_n_tokens(chunk) *
                                      static_cast<size_t>(llama_model_n_embd_inp(g_active.model));
                size_t non_finite = 0;
                double sum_sq = 0.0;
                double max_abs = 0.0;
                for (size_t k = 0; embd != nullptr && k < n_vals; ++k) {
                    const float v = embd[k];
                    if (!std::isfinite(v)) { ++non_finite; continue; }
                    sum_sq += static_cast<double>(v) * v;
                    max_abs = std::max(max_abs, static_cast<double>(std::fabs(v)));
                }
                const double rms = n_vals > 0 ? std::sqrt(sum_sq / static_cast<double>(n_vals)) : 0.0;
                __android_log_print(ANDROID_LOG_INFO, TAG,
                                    "TEST_SPEECH_IN_EMBD index=%d values=%zu non_finite=%zu rms=%.5f max_abs=%.5f gpu=%d",
                                    audio_index, n_vals, non_finite, rms, max_abs, g_active.use_gpu ? 1 : 0);
                if (embd == nullptr || n_vals == 0 || non_finite > 0 || max_abs < 1e-6) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG,
                                        "TEST_GEMMA_SPEECH_IN_FAIL audio encoder output is unusable (values=%zu non_finite=%zu max_abs=%.6f)",
                                        n_vals, non_finite, max_abs);
                    return false;
                }
            }
            const auto t_decode = phase_clock::now();
            eres = mtmd_helper_decode_image_chunk(g_active.mtmd, g_active.ctx, chunk,
                                                  mtmd_get_output_embd(g_active.mtmd),
                                                  new_n_past, 0, n_batch, &new_n_past, nullptr, nullptr);
            llama_synchronize(g_active.ctx);
            log_phase("audio_embd_decode", ms_since(t_decode), detail);
            ++audio_index;
            tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            if (on_progress) on_progress(tokens_read);
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL unsupported chunk type %d",
                                static_cast<int>(chunk_type));
            return false;
        }
    }
    {
        char detail[128];
        snprintf(detail, sizeof(detail),
                 "images=%d image_encode_ms=%lld image_embd_decode_ms=%lld text_decode_ms=%lld audio=%d audio_encode_ms=%lld",
                 image_index, static_cast<long long>(std::llround(image_encode_ms)),
                 static_cast<long long>(std::llround(image_decode_ms)),
                 static_cast<long long>(std::llround(text_decode_ms)),
                 audio_index, static_cast<long long>(std::llround(audio_encode_ms)));
        log_phase("eval_media_total", ms_since(t_eval_start), detail);
    }
    log_cl_kernel_phase("eval_media_prompt");
    if (eres == 0) {
        int expected_audio = 0;
        for (const auto& bitmap : bitmaps) {
            if (mtmd_bitmap_is_audio(bitmap.get())) ++expected_audio;
        }
        if (audio_index != expected_audio) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "TEST_GEMMA_SPEECH_IN_FAIL %d audio clips sent, %d reached the model", expected_audio, audio_index);
            return false;
        }
    }
    int n_tokens = (int)mtmd_helper_get_n_tokens(chunks.get());
    if (eres != 0 || n_tokens <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL eval %d tokens %d", (int)eres, n_tokens);
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_EVAL tokens=%d n_past=%d", n_tokens, (int)new_n_past);
    *n_tokens_out = n_tokens;
    if (media_out != nullptr) {
        media_out->image_count = image_index;
        media_out->image_tokens = image_tokens;
        media_out->preprocess_ms = preprocess_ms;
        media_out->encode_ms = image_encode_ms;
        media_out->audio_count = audio_index;
        media_out->audio_tokens = audio_tokens;
        media_out->audio_encode_ms = audio_encode_ms;
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelFromFd(
    JNIEnv* env,
    jobject thiz,
    jint file_descriptor,
    jlong file_size
) {
    return Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(env, thiz, nullptr, file_descriptor, file_size, 4096, 4, JNI_FALSE);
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
    jlong prefill_ms,
    jint finish_code,
    const MediaEvalStats& media
) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, prompt_tokens, completion_tokens, context_tokens, prefill_ms, finish_code,
                        static_cast<jint>(media.image_count), static_cast<jint>(media.image_tokens),
                        static_cast<jlong>(std::llround(media.preprocess_ms)), static_cast<jlong>(std::llround(media.encode_ms)),
                        static_cast<jint>(media.audio_tokens), static_cast<jlong>(std::llround(media.audio_encode_ms)));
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
            // Upstream now returns prompt parts (template vs input); the engine tokenizes the joined text as before.
            out.text = out.session->prompt().str();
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

// The empty thought block that skips reasoning when the thought budget is 0, written in the template's
// own markers (Gemma 4: <|channel>thought ... <channel|>; Qwen/DeepSeek: <think> ... </think>). A template
// without thought markers gets nothing: a foreign <think></think> is plain text to such a model, and the
// model echoed its tail ("</think>") into the reply (Sprint 22 Task 15, phone 2026-10-27 19:25).
// Null session = the legacy llama_chat_apply_template path, which only knows <think>.
// Returns "" when the prompt already closed (or never needs) the thought.
static std::string thought_skip_suffix(const common_chat_session* session, const std::string& prompt) {
    std::string start = "<think>";
    std::string end = "</think>";
    if (session != nullptr) {
        if (session->thinking_start_tag().empty() || session->thinking_end_tags().empty() ||
            session->thinking_end_tags().front().empty()) {
            return "";
        }
        start = session->thinking_start_tag();
        end = session->thinking_end_tags().front();
    }
    if (prompt.find(end) != std::string::npos) return "";
    // <think> templates put a newline after the close; Gemma 4 runs the answer on after <channel|>.
    const std::string tail = end == "</think>" ? "\n" : "";
    size_t last = prompt.find_last_not_of(" \n\r\t");
    std::string trimmed = last == std::string::npos ? "" : prompt.substr(0, last + 1);
    if (trimmed.size() >= start.size() &&
        trimmed.compare(trimmed.size() - start.size(), start.size(), start) == 0) {
        // The template opened the thought itself; only close it.
        return "\n" + end + tail;
    }
    return start + "\n" + end + tail;
}

// Wraps a follow-up user turn for a warm context: the template's end of the previous reply,
// the new user turn and the generation prompt. False when the template cannot frame it.
static bool build_warm_turn(const std::string& user_text, int max_thought_tokens, std::string& out) {
    if (!g_active.templates) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame needs a Jinja chat template");
        return false;
    }
    try {
        common_chat_templates_inputs inputs;
        const struct { const char* role; const char* content; } probe[] = {
            {"user", bindx::kWarmProbeUser1},
            {"assistant", bindx::kWarmProbeAssistant},
            {"user", bindx::kWarmProbeUser2},
        };
        for (const auto& p : probe) {
            common_chat_msg msg;
            msg.role = p.role;
            msg.content = p.content;
            inputs.messages.push_back(std::move(msg));
        }
        inputs.use_jinja = true;
        inputs.add_generation_prompt = true;
        inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
        inputs.enable_thinking = max_thought_tokens != 0;
        common_chat_session session(g_active.templates.get(), g_active.vocab, inputs);
        bindx::WarmFrame frame;
        if (!bindx::split_warm_frame(session.prompt().str(), frame)) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame not found in template render");
            return false;
        }
        out = frame.before + user_text + frame.after;
        if (max_thought_tokens == 0) {
            bool closed = false;
            for (const auto& end : session.thinking_end_tags()) {
                if (!end.empty() && frame.after.find(end) != std::string::npos) {
                    closed = true;
                    break;
                }
            }
            if (!closed) out.append(thought_skip_suffix(&session, out));
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_FRAME before=%zu after=%zu", frame.before.size(), frame.after.size());
        return true;
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame failed: %s", e.what());
        return false;
    }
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
    jobject jlistener
) {
    g_text_wants.store(true, std::memory_order_release);
    std::unique_lock<std::mutex> lock(g_active_mutex);
    struct TextWantsOff {
        ~TextWantsOff() {
            g_text_wants.store(false, std::memory_order_release);
            g_turn_cv.notify_all();
        }
    } text_wants_off;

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
    jmethodID countsMethod = turn_method(env, engineClass, "nativeTurnCounts", "(IIIJIIIJJIJ)V");
    env->DeleteLocalRef(engineClass);

    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    std::string source = prompt;
    // Images first, then speech-in clips, in one bitmap list: libmtmd pairs the n-th marker with the n-th
    // bitmap and reads each as an image or audio by its own type.
    std::unique_ptr<VideoFeed> video_feed;  // declared first: outlives the lazy bitmap that points at it
    std::vector<mtmd::bitmap_ptr> frame_bitmaps;
    const bool has_images = jframes != nullptr && env->GetArrayLength(jframes) > 0;
    const bool is_video = has_images && jframes_are_video == JNI_TRUE;
    const bool has_audio = jaudio_clips != nullptr && env->GetArrayLength(jaudio_clips) > 0;
    if (has_images || has_audio) {
        if (!ensure_media_locked(has_audio)) return JNI_FALSE;
        if (has_images && !bitmaps_from_frames(env, jframes, jframe_widths, jframe_heights, &frame_bitmaps)) return JNI_FALSE;
        if (is_video && !wrap_video_frames(&frame_bitmaps, &video_feed)) return JNI_FALSE;
        const size_t image_count = frame_bitmaps.size();
        if (has_audio && !bitmaps_from_audio(env, jaudio_clips, jaudio_counts, &frame_bitmaps)) return JNI_FALSE;
        const size_t audio_count = frame_bitmaps.size() - image_count;
        const char* marker = mtmd_get_marker(g_active.mtmd);
        if (marker == nullptr || marker[0] == '\0') {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL empty media marker");
            return JNI_FALSE;
        }
        // A caller that placed its own markers must place exactly one per image and clip. Otherwise every
        // image, then every clip, goes in front of the text, in the order the user attached them.
        if (count_marker(source, marker) == 0) {
            const bool label = frame_bitmaps.size() > 1;
            std::string lead;
            for (size_t i = 0; i < image_count; ++i) {
                if (label) lead += is_video ? std::string("Video: ") : "Image " + std::to_string(i + 1) + ": ";
                lead += marker;
                if (label) lead += "\n";
            }
            for (size_t i = 0; i < audio_count; ++i) {
                if (label) lead += "Audio " + std::to_string(i + 1) + ": ";
                lead += marker;
                if (label) lead += "\n";
            }
            // A leading "System: ...\n\n" block (EnginePrompt.join) must stay first, or fill_chat_messages
            // no longer sees it and the system prompt is read as user text after the media.
            size_t insert_at = 0;
            if (source.rfind("System: ", 0) == 0) {
                const size_t sep = source.find("\n\n");
                if (sep != std::string::npos) insert_at = sep + 2;
            }
            source.insert(insert_at, lead);
        }
        if (has_audio) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_GEMMA_SPEECH_IN_LLAMA clips=%zu images=%zu",
                                audio_count, image_count);
        }
    }

    if (source.empty()) return JNI_TRUE;

    const bool warm = jwarm_suffix == JNI_TRUE && frame_bitmaps.empty();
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
        // Frame before the KV is touched, so a template that cannot frame leaves the context as it was.
        std::string framed;
        if (!build_warm_turn(source, max_thought_tokens, framed)) return JNI_FALSE;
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
        formatted_prompt = std::move(framed);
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

    // Templates that ignore enable_thinking still need the spec skip, in the template's own markers.
    // A template that already wrote its own end tag gets nothing.
    if (!warm && max_thought_tokens == 0 && !template_closed_thinking) {
        const std::string skip = thought_skip_suffix(thought_session.get(), formatted_prompt);
        formatted_prompt.append(skip);
        std::string shown = skip;
        for (char& c : shown) {
            if (c == '\n' || c == '\r') c = ' ';
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_THOUGHT_SKIP max_thought_tokens == 0: prefilled '%s' (template markers)", shown.c_str());
    } else if (!warm && max_thought_tokens == 0 && template_closed_thinking) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "max_thought_tokens == 0: template already closed thinking");
    }

    int n_tokens = 0;
    int context_base = 0;
    double prefill_ms = 0.0;
    MediaEvalStats media_stats;
    if (!frame_bitmaps.empty()) {
        const char* marker = mtmd_get_marker(g_active.mtmd);
        if (marker != nullptr) {
            const std::string marker_str(marker);
            if (formatted_prompt.size() >= marker_str.size() &&
                formatted_prompt.compare(formatted_prompt.size() - marker_str.size(), marker_str.size(), marker_str) == 0) {
                formatted_prompt.push_back('\n');
            }
        }
        auto t_media_start = std::chrono::steady_clock::now();
        if (!eval_media_prompt(formatted_prompt, frame_bitmaps, &n_tokens, &media_stats,
                               [&](int read) { call_turn_beat(env, thiz, beatMethod, read); })) {
            return JNI_FALSE;
        }
        prefill_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - t_media_start).count();
        frame_bitmaps.clear();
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
        call_turn_beat(env, thiz, beatMethod, context_base + i + chunk_size);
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
    // A model that declares its own repeat penalty (GGUF general.sampling.penalty_repeat, e.g. LFM3: 1.0 for
    // Omni/Audio, 1.1 for VL/1.7B) gets exactly that and no frequency/presence penalty; others keep the hub default.
    float penalty_repeat = 1.15f;
    float penalty_freq = 0.1f;
    float penalty_present = 0.1f;
    {
        char buf[32] = {0};
        if (llama_model_meta_val_str(g_active.model, "general.sampling.penalty_repeat", buf, sizeof(buf)) > 0) {
            char* end = nullptr;
            float v = std::strtof(buf, &end);
            if (end != buf && v > 0.0f && v <= 2.0f) {
                penalty_repeat = v;
                penalty_freq = 0.0f;
                penalty_present = 0.0f;
            }
        }
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "SAMPLER temp=%.2f top_k=%d top_p=%.2f penalty_repeat=%.2f freq=%.2f present=%.2f",
         temp, k, p, penalty_repeat, penalty_freq, penalty_present);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(n_vocab, 64, penalty_repeat, penalty_freq, penalty_present));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    int n_cur = n_tokens;
    call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
    int max_steps = max_tokens > 0 ? max_tokens : 128;
    // The sheet's tier budget is already capped. Once the prompt is known, leave the answer reserve and headroom.
    bool thought_room_closed = false;
    if (max_thought_tokens > 0 && thought_context_reserve > 0) {
        const int n_ctx = llama_n_ctx(g_active.ctx);
        const int occupied = context_base + n_tokens;
        int room = n_ctx - occupied - thought_context_reserve;
        if (room < 0) room = 0;
        if (max_thought_tokens > room) {
            __android_log_print(
                ANDROID_LOG_INFO,
                TAG,
                "TEST_THOUGHT_ROOM max_thought_tokens %d -> %d (n_ctx=%d occupied=%d reserve=%d)",
                max_thought_tokens,
                room,
                n_ctx,
                occupied,
                thought_context_reserve
            );
            max_thought_tokens = room;
            thought_room_closed = room == 0;
        }
    }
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
        if (keep_going && sentence_piece_boundary(text)) yield_to_speech_locked(lock);
        return keep_going;
    };

    // 1 = the loop ran to max_steps (the reply was cut at the cap). Every other exit clears it.
    bool hit_cap = true;
    bool thought_cut_by_max_tokens = false;
    for (int step = 0; step < max_steps; ++step) {
        llama_token new_token_id = llama_sampler_sample(smpl, g_active.ctx, -1);
        llama_sampler_accept(smpl, new_token_id);

        if (llama_vocab_is_eog(g_active.vocab, new_token_id)) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "EOG token reached at step %d", step);
            hit_cap = false;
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
                    hit_cap = false;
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
            hit_cap = false;
            break;
        }
        call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
        note_think(piece_str);

        // Positive budget only. -1 is unlimited and must not force-close.
        // A budget that the prompt clamp reduced to zero still closes, so thinking cannot fill the window.
        bool thought_budget_reached = in_thinking && (thought_room_closed || (max_thought_tokens > 0 && thought_tokens >= max_thought_tokens));
        bool max_tokens_hit_in_thought = in_thinking && (step + 1 >= max_steps);
        if (thought_budget_reached || max_tokens_hit_in_thought) {
            if (max_tokens_hit_in_thought && !thought_budget_reached) {
                thought_cut_by_max_tokens = true;
                __android_log_print(ANDROID_LOG_INFO, TAG, "Max tokens reached during thinking at step %d. Force-closing thinking with 512 token answer allowance.", step);
            } else {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Thought budget reached (%d >= %d). Force-closing thinking block.", thought_tokens, max_thought_tokens);
            }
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
            if (!keep_going || env->ExceptionCheck()) {
                hit_cap = false;
                break;
            }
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
    log_cl_kernel_phase("generate");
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
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "CONTEXT_TURN_NATIVE prompt_tokens=%d completion_tokens=%d context_base=%d n_cur=%d context_total=%d n_ctx=%d warm=%d media=%d finish=%s",
                        n_tokens, gen_tokens, context_base, n_cur, context_base + n_cur,
                        (int)llama_n_ctx(g_active.ctx), warm ? 1 : 0, frame_bitmaps.empty() ? 0 : 1,
                        (hit_cap || thought_cut_by_max_tokens) ? "LENGTH" : "STOP");
    call_turn_counts(
        env,
        thiz,
        countsMethod,
        n_tokens,
        gen_tokens,
        context_base + n_cur,
        static_cast<jlong>(std::llround(prefill_ms)),
        (hit_cap || thought_cut_by_max_tokens) ? 1 : 0,
        media_stats);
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
