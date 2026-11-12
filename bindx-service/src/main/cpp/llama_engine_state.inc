// ModelInstance, the shared file-static state, the OpenCL kernel-cache stderr tap, unload and the resident-model JNI.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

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
    int n_batch = 0;
    size_t size = 0;
    bool use_gpu = false;
    // Paired Gemma 4 MTP draft. The draft context's ctx_other is the target context, so its KV is the target KV.
    llama_model* draft_model = nullptr;
    llama_context* draft_ctx = nullptr;
    common_speculative* spec = nullptr;
    common_chat_templates_ptr templates;
    bool template_can_think = false;
    // True when enable_thinking=false renders differently from enable_thinking=true.
    // That render is the thinking-off prompt. Gemma 4 E2B/E4B stop at <|turn>model.
    bool template_owns_thinking_off = false;
};

static ModelInstance g_active;
static std::mutex g_active_mutex;
// Second context on the same weights. Speech-out uses it so a TTS turn does not clear the chat KV.
// Text and speech take turns on this mutex: one GPU, one sentence at a time.
static llama_context * g_speech_ctx = nullptr;
// Third context on the same weights: the live speech-in session (SPEC STT-05.1). Declared beside the
// speech context so unload frees it with the weights it was made on.
static llama_context * g_live_ctx = nullptr;
// One sentence: system line, the text, and about four audio rows per text token.
// 512 fits that. 1024 only doubled the KV. The chat context is unchanged.
static constexpr int k_speech_n_ctx = 512;
static std::condition_variable g_turn_cv;
static std::atomic<bool> g_text_wants{false};
static std::atomic<bool> g_speech_pending{false};
// Spoke reports unplayed WAV and speech text not yet sent. At or above 2s of
// queued audio, speech yields the GPU. Under 0.8s, text yields. A negative
// report, or one older than 500ms, keeps the sentence-boundary yield.
static constexpr int k_pace_speech_yield_ms = 2000;
static constexpr int k_pace_text_yield_ms = 800;
static constexpr long long k_pace_fresh_ms = 500;
static std::atomic<int> g_pace_queued_ms{-1};
static std::atomic<int> g_pace_unsent{-1};
static std::atomic<long long> g_pace_at_ms{0};
// True from the moment speech wants the GPU until speechOutNative holds g_active_mutex.
// Text yields on the next piece while this is set, then only at a sentence boundary.
static std::atomic<bool> g_speech_blocked{false};
// True while the live speech-in session has a 960 ms window to decode. Text yields on it the way it yields to
// speech waiting on the mutex, with one difference: a recognizer has no playback buffer to absorb a stall, so
// it yields now rather than at a sentence boundary (SPEC STT-05.1).
static std::atomic<bool> g_live_window_waiting{false};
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

// Joins the Lane 4 live worker. Defined in llama_live_asr.inc. Caller must not hold g_active_mutex:
// the worker takes that lock per window, and joining while holding it deadlocks.
static void live_asr_join_worker();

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
    // The draft context points at the target context. Free the speculator and the draft first.
    if (g_active.spec != nullptr) {
        common_speculative_free(g_active.spec);
        g_active.spec = nullptr;
    }
    if (g_active.draft_ctx != nullptr) {
        llama_free(g_active.draft_ctx);
        g_active.draft_ctx = nullptr;
    }
    if (g_active.draft_model != nullptr) {
        llama_model_free(g_active.draft_model);
        g_active.draft_model = nullptr;
    }
    if (g_speech_ctx != nullptr) {
        llama_free(g_speech_ctx);
        g_speech_ctx = nullptr;
    }
    // The live context is not speech-out's. A dictation that never opened speech-out still owns one,
    // and freeing it without clearing the pointer makes the next session decode on a dangling context.
    if (g_live_ctx != nullptr) {
        llama_free(g_live_ctx);
        g_live_ctx = nullptr;
    }
    // The chat KV is gone with the weights. A warm suffix into this slot would decode only the new
    // turn into an empty cache; refuse that until a turn establishes the span again.
    g_thought_span_known = false;
    g_thought_lo = -1;
    g_thought_hi = -1;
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
    g_active.template_owns_thinking_off = false;
    if (g_active.fd >= 0) {
        close(g_active.fd);
        g_active.fd = -1;
    }
    g_active.n_threads = 4;
    g_active.n_batch = 0;
    g_active.size = 0;
    g_active.use_gpu = false;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Active llama model unloaded.");
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_unloadModel(
    JNIEnv* /* env */,
    jobject /* this */
) {
    live_asr_join_worker();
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
