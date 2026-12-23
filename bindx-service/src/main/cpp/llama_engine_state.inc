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
    int vision_max_tokens = 0;
    bool vision_use_gpu = false;
    int n_threads = 4;
    int n_batch = 0;
    llama_context_params ctx_params = llama_context_default_params();
    size_t size = 0;
    bool use_gpu = false;
    bool use_npu = false;
    // Paired Gemma 4 MTP draft. The draft context's ctx_other is the target context, so its KV is the target KV.
    llama_model* draft_model = nullptr;
    llama_context* draft_ctx = nullptr;
    common_speculative* spec = nullptr;
#ifdef BINDX_LFM3_HTP
    std::unique_ptr<bindx::Lfm3HtpSession> lfm3_htp;
    int32_t lfm3_htp_pos = 0;
#endif
    common_chat_templates_ptr templates;
    bool template_can_think = false;
    // True when enable_thinking=false renders differently from enable_thinking=true.
    // That render is the thinking-off prompt. Gemma 4 E2B/E4B stop at <|turn>model.
    bool template_owns_thinking_off = false;
};

static ModelInstance g_active;
static std::string g_native_lib_dir;
// Lock hierarchy (outer -> inner; strictly acyclic):
//   1. g_weights_mutex (shared for active inference & queries; exclusive for load/unload/mmproj/draft register)
//   2. Per-context decode locks: g_chat_mutex, g_speech_mutex, g_live_mutex (independent peers; mixed-audio
//      chat nests g_chat_mutex -> g_speech_mutex only)
//   3. g_mtmd_mutex (shared for projector reads/streams; exclusive for lazy init/reload)
//   4. g_gpu_gate (leaf lock; active only when g_active.use_gpu == true to serialize ggml-opencl's
//      singleton cl_kernel/cl_command_queue per compute step, never held across turns or JNI callbacks)
static std::shared_mutex g_weights_mutex;
static std::mutex g_chat_mutex;
static std::mutex g_speech_mutex;
static std::mutex g_live_mutex;
static std::shared_mutex g_mtmd_mutex;
// Second context on the same weights. Speech-out uses it so a TTS turn does not clear the chat KV.
static llama_context * g_speech_ctx = nullptr;
// Third context on the same weights: the live speech-in session (SPEC STT-05.1). Declared beside the
// speech context so unload frees it with the weights it was made on.
static llama_context * g_live_ctx = nullptr;
// One sentence: system line, the text, and about four audio rows per text token.
// 512 fits that. 1024 only doubled the KV. The chat context is unchanged.
static constexpr int k_speech_n_ctx = 512;
static std::atomic<bool> g_text_wants{false};
static std::atomic<bool> g_speech_pending{false};
// Spoke reports unplayed WAV and ready speech text not yet sent.
static constexpr int k_pace_pause_below_ms = 2500;
static constexpr int k_pace_resume_above_ms = 4000;
static constexpr long long k_pace_fresh_ms = 500;
static std::atomic<int> g_pace_queued_ms{-1};
static std::atomic<int> g_pace_unsent{-1};
static std::atomic<long long> g_pace_at_ms{0};
static std::mutex g_speech_pace_mutex;
static std::condition_variable g_speech_pace_cv;
static std::atomic<bool> g_speech_blocked{false};
static std::atomic<bool> g_live_window_waiting{false};
static std::atomic<bool> g_live_active{false};
static std::mutex g_live_pause_mutex;
static std::condition_variable g_live_pause_cv;
static bool g_thought_span_known = true;
static llama_pos g_thought_lo = -1;
static llama_pos g_thought_hi = -1;
// Token IDs currently resident in g_active.ctx KV cache (sequence 0) for LCP prefix reuse across tool/structured turns.
static std::vector<llama_token> g_kv_tokens;

// Pauses chat decode while live ASR is active so both 4-thread CPU contexts do not saturate
// LPDDR5X bandwidth and cause LIVE_ASR_TAIL_LOST. Caller must NOT hold g_gpu_gate.
static bool pause_chat_for_live_asr(uint64_t* yield_counter = nullptr) {
    if (!g_live_active.load(std::memory_order_acquire)) return false;
    if (yield_counter != nullptr) ++(*yield_counter);
    __android_log_print(ANDROID_LOG_INFO, TAG, "DUAL_STREAM_CHAT_PAUSED reason=live_asr_active");
    std::unique_lock<std::mutex> lk(g_live_pause_mutex);
    g_live_pause_cv.wait(lk, [] {
        return !g_live_active.load(std::memory_order_acquire);
    });
    __android_log_print(ANDROID_LOG_INFO, TAG, "DUAL_STREAM_CHAT_RESUMED reason=live_asr_done");
    return true;
}

using phase_clock = std::chrono::steady_clock;

static double ms_since(phase_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(phase_clock::now() - t0).count();
}

static long long pace_now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

// False leaves [queued] and [unsent] at -1. A stale report is the same as no report.
static bool pace_fresh(int* queued, int* unsent) {
    *queued = -1;
    *unsent = -1;
    const int q = g_pace_queued_ms.load(std::memory_order_acquire);
    if (q < 0) return false;
    const long long at = g_pace_at_ms.load(std::memory_order_acquire);
    if (pace_now_ms() - at > k_pace_fresh_ms) return false;
    *queued = q;
    *unsent = g_pace_unsent.load(std::memory_order_acquire);
    return true;
}

static bool should_pause_chat_for_speech(bool currently_paused) {
    int queued = -1;
    int unsent = -1;
    if (!pace_fresh(&queued, &unsent)) return false;
    const bool tts_has_work = g_speech_pending.load(std::memory_order_acquire) || (unsent > 0);
    if (!tts_has_work) return false;
    const int threshold = currently_paused ? k_pace_resume_above_ms : k_pace_pause_below_ms;
    return queued < threshold;
}

static bool speech_out_urgent() {
    int queued = -1;
    int unsent = -1;
    return pace_fresh(&queued, &unsent) && queued < k_pace_pause_below_ms;
}

// Pauses chat decode when playback buffer is low and TTS has work to do, resuming once
// buffer reaches high-water mark, TTS runs out of ready text, or pace reports stop/go stale.
// Caller must NOT hold g_gpu_gate.
static bool pause_chat_for_speech_pace(uint64_t* yield_counter = nullptr) {
    if (!should_pause_chat_for_speech(false)) return false;
    if (yield_counter != nullptr) ++(*yield_counter);
    const auto t0 = phase_clock::now();
    int q0 = -1, u0 = -1;
    pace_fresh(&q0, &u0);
    __android_log_print(
        ANDROID_LOG_INFO,
        TAG,
        "DUAL_STREAM_CHAT_PAUSED reason=speech_pace queued_ms=%d unsent=%d pending=%d",
        q0,
        u0,
        g_speech_pending.load(std::memory_order_acquire) ? 1 : 0);
    {
        std::unique_lock<std::mutex> lk(g_speech_pace_mutex);
        while (should_pause_chat_for_speech(true)) {
            g_speech_pace_cv.wait_for(lk, std::chrono::milliseconds(100));
        }
    }
    int q1 = -1, u1 = -1;
    pace_fresh(&q1, &u1);
    __android_log_print(
        ANDROID_LOG_INFO,
        TAG,
        "DUAL_STREAM_CHAT_RESUMED reason=speech_pace wait_ms=%lld queued_ms=%d unsent=%d pending=%d",
        static_cast<long long>(std::llround(ms_since(t0))),
        q1,
        u1,
        g_speech_pending.load(std::memory_order_acquire) ? 1 : 0);
    return true;
}

// One structured line per phase: `adb logcat -s BindXLlama | grep "PHASE name="` is the whole
// cold-load / first-turn timeline. `detail` is extra key=value pairs.
static void log_phase(const char* name, double ms, const char* detail = "") {
    __android_log_print(ANDROID_LOG_INFO, TAG, "PHASE name=%s ms=%lld%s%s",
                        name, static_cast<long long>(std::llround(ms)), detail[0] != '\0' ? " " : "", detail);
}

static void read_proc_status_kb(long* vm_rss_kb, long* vm_hwm_kb) {
    long rss = 0;
    long hwm = 0;
    if (FILE* f = std::fopen("/proc/self/status", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f) != nullptr) {
            long v = 0;
            if (std::sscanf(line, "VmRSS: %ld kB", &v) == 1) {
                rss = v;
            } else if (std::sscanf(line, "VmHWM: %ld kB", &v) == 1) {
                hwm = v;
            }
        }
        std::fclose(f);
    }
    if (vm_rss_kb != nullptr) *vm_rss_kb = rss;
    if (vm_hwm_kb != nullptr) *vm_hwm_kb = hwm;
}

struct ResidentContextInfo {
    int n_ctx = 0;
    int n_threads = 0;
    size_t kv_bytes = 0;
    size_t compute_bytes = 0;
};

struct ResidentContextLedger {
    size_t model_bytes = 0;
    ResidentContextInfo chat;
    ResidentContextInfo speech_out;
    ResidentContextInfo live_asr;
    ResidentContextInfo draft;
};

static std::mutex g_ctx_ledger_mutex;
static ResidentContextLedger g_ctx_ledger;

static ResidentContextInfo measure_llama_context(
    const llama_context* ctx,
    int n_threads,
    bool shares_kv_with_chat = false
) {
    ResidentContextInfo info;
    if (ctx == nullptr) return info;
    info.n_ctx = static_cast<int>(llama_n_ctx(ctx));
    info.n_threads = n_threads;
    const std::vector<common_memory_breakdown_row> rows = common_memory_breakdown_rows(ctx);
    for (const auto& row : rows) {
        info.kv_bytes += row.context;
        info.compute_bytes += row.compute;
    }
    if (shares_kv_with_chat) {
        info.kv_bytes = 0;
    }
    return info;
}

static ResidentContextInfo* ledger_slot_for(ResidentContextLedger& ledger, const char* role) {
    if (role == nullptr) return nullptr;
    if (std::strcmp(role, "chat") == 0) return &ledger.chat;
    if (std::strcmp(role, "speech_out") == 0) return &ledger.speech_out;
    if (std::strcmp(role, "live_asr") == 0) return &ledger.live_asr;
    if (std::strcmp(role, "draft") == 0) return &ledger.draft;
    return nullptr;
}

static size_t ledger_total_bytes(const ResidentContextLedger& ledger) {
    auto slot_bytes = [](const ResidentContextInfo& s) -> size_t {
        return s.n_ctx > 0 ? (s.kv_bytes + s.compute_bytes) : 0;
    };
    return slot_bytes(ledger.chat) + slot_bytes(ledger.speech_out) +
        slot_bytes(ledger.live_asr) + slot_bytes(ledger.draft);
}

static void ledger_set_context(const char* role, const ResidentContextInfo& info, size_t model_bytes) {
    size_t total_ctx_bytes = 0;
    {
        std::lock_guard<std::mutex> lk(g_ctx_ledger_mutex);
        g_ctx_ledger.model_bytes = model_bytes;
        if (ResidentContextInfo* slot = ledger_slot_for(g_ctx_ledger, role)) {
            *slot = info;
        }
        total_ctx_bytes = ledger_total_bytes(g_ctx_ledger);
    }
    long rss_kb = 0;
    long hwm_kb = 0;
    read_proc_status_kb(&rss_kb, &hwm_kb);
    __android_log_print(
        ANDROID_LOG_INFO,
        TAG,
        "LLAMA_CTX_ALLOC role=%s n_ctx=%d n_threads=%d kv_bytes=%zu compute_bytes=%zu total_ctx_bytes=%zu vm_rss_kb=%ld vm_hwm_kb=%ld",
        role != nullptr ? role : "unknown",
        info.n_ctx,
        info.n_threads,
        info.kv_bytes,
        info.compute_bytes,
        total_ctx_bytes,
        rss_kb,
        hwm_kb);
}

static size_t ledger_clear_context(const char* role) {
    std::lock_guard<std::mutex> lk(g_ctx_ledger_mutex);
    ResidentContextInfo* slot = ledger_slot_for(g_ctx_ledger, role);
    if (slot == nullptr || slot->n_ctx <= 0) return 0;
    const size_t freed = slot->kv_bytes + slot->compute_bytes;
    *slot = ResidentContextInfo{};
    return freed;
}

static void ledger_clear_all() {
    std::lock_guard<std::mutex> lk(g_ctx_ledger_mutex);
    g_ctx_ledger = ResidentContextLedger{};
}

enum class LockRole : int {
    Chat = 0,
    SpeechOut,
    LiveAsrInit,
    LiveAsrPush,
    LiveAsrStep,
    Load,
    Other,
    Count,
};

static const char* lock_role_name(LockRole role) {
    switch (role) {
        case LockRole::Chat: return "chat";
        case LockRole::SpeechOut: return "speech_out";
        case LockRole::LiveAsrInit: return "live_asr_init";
        case LockRole::LiveAsrPush: return "live_asr_push";
        case LockRole::LiveAsrStep: return "live_asr_step";
        case LockRole::Load: return "load";
        case LockRole::Other: return "other";
        default: return "unknown";
    }
}

struct LockRoleStats {
    uint64_t acquires = 0;
    uint64_t contended = 0;
    uint64_t wait_us_total = 0;
    uint64_t wait_us_max = 0;
    uint64_t hold_us_total = 0;
    uint64_t hold_us_max = 0;
};

struct DualStreamStats {
    uint64_t text_solo_tokens = 0;
    double text_solo_ms_total = 0.0;
    double text_solo_ms_max = 0.0;
    uint64_t text_overlap_tokens = 0;
    double text_overlap_ms_total = 0.0;
    double text_overlap_ms_max = 0.0;
    uint64_t text_yield_count = 0;
    uint64_t asr_windows = 0;
    uint64_t asr_overlap_windows = 0;
    double asr_arrival_to_compute_ms_total = 0.0;
    double asr_arrival_to_compute_ms_max = 0.0;
    double asr_lock_wait_ms_max = 0.0;
    double asr_decode_ms_total = 0.0;
    double asr_decode_ms_max = 0.0;
};

static std::mutex g_lock_stats_mutex;
static LockRoleStats g_lock_stats[static_cast<size_t>(LockRole::Count)];
static DualStreamStats g_dual_stats;

static void record_lock_sample(LockRole role, uint64_t wait_us, uint64_t hold_us, bool contended) {
    const size_t idx = static_cast<size_t>(role);
    if (idx >= static_cast<size_t>(LockRole::Count)) return;
    std::lock_guard<std::mutex> lk(g_lock_stats_mutex);
    LockRoleStats& s = g_lock_stats[idx];
    s.acquires++;
    if (contended) s.contended++;
    s.wait_us_total += wait_us;
    if (wait_us > s.wait_us_max) s.wait_us_max = wait_us;
    s.hold_us_total += hold_us;
    if (hold_us > s.hold_us_max) s.hold_us_max = hold_us;
}

static void record_dual_text_turn(
    uint64_t solo_tok,
    double solo_ms,
    double solo_max,
    uint64_t ovl_tok,
    double ovl_ms,
    double ovl_max,
    uint64_t yields
) {
    std::lock_guard<std::mutex> lk(g_lock_stats_mutex);
    g_dual_stats.text_solo_tokens += solo_tok;
    g_dual_stats.text_solo_ms_total += solo_ms;
    if (solo_max > g_dual_stats.text_solo_ms_max) g_dual_stats.text_solo_ms_max = solo_max;
    g_dual_stats.text_overlap_tokens += ovl_tok;
    g_dual_stats.text_overlap_ms_total += ovl_ms;
    if (ovl_max > g_dual_stats.text_overlap_ms_max) g_dual_stats.text_overlap_ms_max = ovl_max;
    g_dual_stats.text_yield_count += yields;
}

static void record_dual_asr_window(bool overlap, double arrival_ms, double wait_ms, double decode_ms) {
    std::lock_guard<std::mutex> lk(g_lock_stats_mutex);
    g_dual_stats.asr_windows++;
    if (overlap) g_dual_stats.asr_overlap_windows++;
    g_dual_stats.asr_arrival_to_compute_ms_total += arrival_ms;
    if (arrival_ms > g_dual_stats.asr_arrival_to_compute_ms_max) g_dual_stats.asr_arrival_to_compute_ms_max = arrival_ms;
    if (wait_ms > g_dual_stats.asr_lock_wait_ms_max) g_dual_stats.asr_lock_wait_ms_max = wait_ms;
    g_dual_stats.asr_decode_ms_total += decode_ms;
    if (decode_ms > g_dual_stats.asr_decode_ms_max) g_dual_stats.asr_decode_ms_max = decode_ms;
}

// Exclusive weights/lifecycle lock (loadModel, unload, mmproj/draft register).
class ScopedWeightsWriteLock {
public:
    explicit ScopedWeightsWriteLock(LockRole role)
        : role_(role), lock_(g_weights_mutex, std::defer_lock) {
        if (lock_.try_lock()) {
            contended_ = false;
            wait_us_ = 0;
            t_hold_ = phase_clock::now();
        } else {
            contended_ = true;
            const auto t_req = phase_clock::now();
            lock_.lock();
            t_hold_ = phase_clock::now();
            wait_us_ = static_cast<uint64_t>(
                std::chrono::duration_cast<std::chrono::microseconds>(t_hold_ - t_req).count());
        }
    }

    ~ScopedWeightsWriteLock() {
        const auto t_end = phase_clock::now();
        const uint64_t hold_us = static_cast<uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(t_end - t_hold_).count());
        lock_.unlock();
        record_lock_sample(role_, wait_us_, hold_us, contended_);
    }

    ScopedWeightsWriteLock(const ScopedWeightsWriteLock&) = delete;
    ScopedWeightsWriteLock& operator=(const ScopedWeightsWriteLock&) = delete;

private:
    LockRole role_;
    std::unique_lock<std::shared_mutex> lock_;
    bool contended_ = false;
    uint64_t wait_us_ = 0;
    phase_clock::time_point t_hold_;
};

// Leaf GPU compute gate for ggml-opencl's process-wide singleton cl_kernel/cl_command_queue.
// Normal callers (Chat, SpeechOut) take FIFO tickets so concurrent turns strictly alternate step-by-step
// (~15-30 ms each) without starving one another. High-priority callers (LiveAsrInit, LiveAsrStep) jump
// ahead of normal tickets so live ASR windows never miss their 960 ms budget. On CPU-only models
// (g_active.use_gpu == false), ScopedGpuComputeLock is a no-op and contexts decode in true parallel.
struct GpuComputeGate {
    std::mutex m;
    std::condition_variable cv;
    bool busy = false;
    uint64_t prio_waiters = 0;
    uint64_t next_ticket = 0;
    uint64_t serving_ticket = 0;
};

static GpuComputeGate g_gpu_gate;

class ScopedGpuComputeLock {
public:
    explicit ScopedGpuComputeLock(LockRole role, bool high_priority = false, bool force = false)
        : role_(role), active_(force || g_active.use_gpu) {
        if (!active_) return;
        std::unique_lock<std::mutex> lk(g_gpu_gate.m);
        if (!g_gpu_gate.busy && (high_priority || g_gpu_gate.prio_waiters == 0) &&
            g_gpu_gate.next_ticket == g_gpu_gate.serving_ticket) {
            g_gpu_gate.busy = true;
            contended_ = false;
            wait_us_ = 0;
            t_hold_ = phase_clock::now();
            return;
        }
        contended_ = true;
        const auto t_req = phase_clock::now();
        if (high_priority) {
            g_gpu_gate.prio_waiters++;
            g_gpu_gate.cv.wait(lk, [] { return !g_gpu_gate.busy; });
            g_gpu_gate.prio_waiters--;
            g_gpu_gate.busy = true;
        } else {
            const uint64_t my_ticket = g_gpu_gate.next_ticket++;
            g_gpu_gate.cv.wait(lk, [my_ticket] {
                return !g_gpu_gate.busy && g_gpu_gate.prio_waiters == 0 &&
                       g_gpu_gate.serving_ticket == my_ticket;
            });
            g_gpu_gate.serving_ticket++;
            g_gpu_gate.busy = true;
        }
        t_hold_ = phase_clock::now();
        wait_us_ = static_cast<uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(t_hold_ - t_req).count());
    }

    ~ScopedGpuComputeLock() {
        if (!active_) return;
        const auto t_end = phase_clock::now();
        const uint64_t hold_us = static_cast<uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(t_end - t_hold_).count());
        {
            std::lock_guard<std::mutex> lk(g_gpu_gate.m);
            g_gpu_gate.busy = false;
        }
        g_gpu_gate.cv.notify_all();
        record_lock_sample(role_, wait_us_, hold_us, contended_);
    }

    ScopedGpuComputeLock(const ScopedGpuComputeLock&) = delete;
    ScopedGpuComputeLock& operator=(const ScopedGpuComputeLock&) = delete;

    uint64_t wait_us() const { return wait_us_; }

private:
    LockRole role_;
    bool active_ = false;
    bool contended_ = false;
    uint64_t wait_us_ = 0;
    phase_clock::time_point t_hold_;
};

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

// Joins the Lane 4 live worker. Defined in llama_live_asr.inc. Caller must not hold g_weights_mutex
// exclusively or g_live_mutex: the worker takes those locks per window, and joining while holding them deadlocks.
static void live_asr_join_worker();

static bool ensure_llama_ctx_locked() {
    if (g_active.ctx != nullptr) return true;
    if (g_active.model == nullptr) return false;
    g_active.ctx = llama_init_from_model(g_active.model, g_active.ctx_params);
    if (g_active.ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Lazy llama_init_from_model failed on fallback");
        return false;
    }
    ledger_set_context("chat", measure_llama_context(g_active.ctx, g_active.n_threads, false), g_active.size);
    __android_log_print(ANDROID_LOG_INFO, TAG, "Lazily recreated llama.cpp context (n_ctx=%u) for fallback",
                        (unsigned) llama_n_ctx(g_active.ctx));
    return true;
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
    g_active.vision_max_tokens = 0;
    g_active.vision_use_gpu = false;
    // The draft context points at the target context. Free the speculator and the draft first.
    if (g_active.spec != nullptr) {
        common_speculative_free(g_active.spec);
        g_active.spec = nullptr;
    }
#ifdef BINDX_LFM3_HTP
    g_active.lfm3_htp.reset();
    g_active.lfm3_htp_pos = 0;
#endif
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
    g_kv_tokens.clear();
    if (g_active.ctx != nullptr) {
        try {
            llama_free(g_active.ctx);
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_free after GPU fault: %s", e.what());
        }
        g_active.ctx = nullptr;
    }
    if (g_active.model != nullptr) {
        try {
            llama_model_free(g_active.model);
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_model_free after GPU fault: %s", e.what());
        }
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
    ledger_clear_all();
    __android_log_print(ANDROID_LOG_INFO, TAG, "Active llama model unloaded.");
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_unloadModel(
    JNIEnv* /* env */,
    jobject /* this */
) {
    live_asr_join_worker();
    ScopedWeightsWriteLock lock(LockRole::Other);
    unload_locked();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_isModelResident(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex);
    return g_active.model != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_getResidentSize(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex);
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
        g_native_lib_dir = lib_dir;
        std::string adsp_path = std::string(lib_dir) + ";/data/user/0/org.bindx.runtime/app_qnn_libs;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp";
        setenv("ADSP_LIBRARY_PATH", adsp_path.c_str(), 1);
        setenv("DSP_LIBRARY_PATH", adsp_path.c_str(), 1);
        __android_log_print(ANDROID_LOG_INFO, TAG, "ADSP_LIBRARY_PATH configured: %s", adsp_path.c_str());
        env->ReleaseStringUTFChars(jlib_dir, lib_dir);
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_residentContextsJsonNative(
    JNIEnv* env,
    jobject /* this */
) {
    ResidentContextLedger snap;
    {
        std::lock_guard<std::mutex> lk(g_ctx_ledger_mutex);
        snap = g_ctx_ledger;
    }
    long rss_kb = 0;
    long hwm_kb = 0;
    read_proc_status_kb(&rss_kb, &hwm_kb);

    struct Slot {
        const char* role;
        const ResidentContextInfo& info;
    };
    const Slot slots[4] = {
        {"chat", snap.chat},
        {"speech_out", snap.speech_out},
        {"live_asr", snap.live_asr},
        {"draft", snap.draft},
    };
    size_t total_kv = 0;
    size_t total_compute = 0;
    std::ostringstream arr;
    arr << "[";
    bool first = true;
    for (const auto& s : slots) {
        if (s.info.n_ctx <= 0) continue;
        total_kv += s.info.kv_bytes;
        total_compute += s.info.compute_bytes;
        if (!first) arr << ",";
        first = false;
        arr << "{\"role\":\"" << s.role << "\""
            << ",\"nCtx\":" << s.info.n_ctx
            << ",\"nThreads\":" << s.info.n_threads
            << ",\"kvBytes\":" << s.info.kv_bytes
            << ",\"computeBytes\":" << s.info.compute_bytes
            << "}";
    }
    arr << "]";

    std::ostringstream out;
    out << "{\"modelBytes\":" << snap.model_bytes
        << ",\"totalKvBytes\":" << total_kv
        << ",\"totalComputeBytes\":" << total_compute
        << ",\"totalContextBytes\":" << (total_kv + total_compute)
        << ",\"vmRssKb\":" << rss_kb
        << ",\"vmHwmKb\":" << hwm_kb
        << ",\"contexts\":" << arr.str()
        << "}";
    return env->NewStringUTF(out.str().c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_releaseAuxiliaryContextsNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    size_t freed = 0;
    {
        std::unique_lock<std::mutex> speech_lock(g_speech_mutex, std::try_to_lock);
        if (speech_lock.owns_lock() && g_speech_ctx != nullptr &&
            !g_speech_pending.load(std::memory_order_acquire) &&
            !g_speech_blocked.load(std::memory_order_acquire)) {
            ScopedGpuComputeLock gpu(LockRole::Other);
            llama_free(g_speech_ctx);
            g_speech_ctx = nullptr;
            freed += ledger_clear_context("speech_out");
        }
    }
    {
        std::unique_lock<std::mutex> live_lock(g_live_mutex, std::try_to_lock);
        if (live_lock.owns_lock() && g_live_ctx != nullptr &&
            !g_live_active.load(std::memory_order_acquire)) {
            ScopedGpuComputeLock gpu(LockRole::Other);
            llama_free(g_live_ctx);
            g_live_ctx = nullptr;
            freed += ledger_clear_context("live_asr");
        }
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "LLAMA_AUX_CTX_RELEASED freed_bytes=%zu", freed);
    return static_cast<jlong>(freed);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_lockTelemetryJsonNative(
    JNIEnv* env,
    jobject /* this */,
    jboolean jreset
) {
    LockRoleStats role_copy[static_cast<size_t>(LockRole::Count)];
    DualStreamStats dual_copy;
    {
        std::lock_guard<std::mutex> lk(g_lock_stats_mutex);
        std::memcpy(role_copy, g_lock_stats, sizeof(role_copy));
        dual_copy = g_dual_stats;
        if (jreset == JNI_TRUE) {
            std::memset(g_lock_stats, 0, sizeof(g_lock_stats));
            g_dual_stats = DualStreamStats{};
        }
    }
    long rss_kb = 0;
    long hwm_kb = 0;
    read_proc_status_kb(&rss_kb, &hwm_kb);

    auto fmt_d = [](double v) -> std::string {
        char buf[32];
        std::snprintf(buf, sizeof(buf), "%.2f", std::isfinite(v) ? v : 0.0);
        return std::string(buf);
    };

    std::ostringstream roles;
    roles << "{";
    for (size_t i = 0; i < static_cast<size_t>(LockRole::Count); ++i) {
        if (i > 0) roles << ",";
        const LockRoleStats& s = role_copy[i];
        roles << "\"" << lock_role_name(static_cast<LockRole>(i)) << "\":{"
              << "\"acquires\":" << s.acquires
              << ",\"contended\":" << s.contended
              << ",\"waitUsTotal\":" << s.wait_us_total
              << ",\"waitUsMax\":" << s.wait_us_max
              << ",\"holdUsTotal\":" << s.hold_us_total
              << ",\"holdUsMax\":" << s.hold_us_max
              << "}";
    }
    roles << "}";

    const double solo_avg = dual_copy.text_solo_tokens > 0
        ? dual_copy.text_solo_ms_total / static_cast<double>(dual_copy.text_solo_tokens) : 0.0;
    const double ovl_avg = dual_copy.text_overlap_tokens > 0
        ? dual_copy.text_overlap_ms_total / static_cast<double>(dual_copy.text_overlap_tokens) : 0.0;
    const double asr_arr_avg = dual_copy.asr_windows > 0
        ? dual_copy.asr_arrival_to_compute_ms_total / static_cast<double>(dual_copy.asr_windows) : 0.0;
    const double asr_dec_avg = dual_copy.asr_windows > 0
        ? dual_copy.asr_decode_ms_total / static_cast<double>(dual_copy.asr_windows) : 0.0;

    std::ostringstream out;
    out << "{\"vmRssKb\":" << rss_kb
        << ",\"vmHwmKb\":" << hwm_kb
        << ",\"lockRoles\":" << roles.str()
        << ",\"dualStream\":{"
        << "\"textSoloTokens\":" << dual_copy.text_solo_tokens
        << ",\"textSoloAvgMs\":" << fmt_d(solo_avg)
        << ",\"textSoloMaxMs\":" << fmt_d(dual_copy.text_solo_ms_max)
        << ",\"textOverlapTokens\":" << dual_copy.text_overlap_tokens
        << ",\"textOverlapAvgMs\":" << fmt_d(ovl_avg)
        << ",\"textOverlapMaxMs\":" << fmt_d(dual_copy.text_overlap_ms_max)
        << ",\"textYieldCount\":" << dual_copy.text_yield_count
        << ",\"asrWindows\":" << dual_copy.asr_windows
        << ",\"asrOverlapWindows\":" << dual_copy.asr_overlap_windows
        << ",\"asrArrivalToComputeAvgMs\":" << fmt_d(asr_arr_avg)
        << ",\"asrArrivalToComputeMaxMs\":" << fmt_d(dual_copy.asr_arrival_to_compute_ms_max)
        << ",\"asrLockWaitMaxMs\":" << fmt_d(dual_copy.asr_lock_wait_ms_max)
        << ",\"asrDecodeAvgMs\":" << fmt_d(asr_dec_avg)
        << ",\"asrDecodeMaxMs\":" << fmt_d(dual_copy.asr_decode_ms_max)
        << "}}";
    return env->NewStringUTF(out.str().c_str());
}
