// LFM3 speech-out: decoder setup, HTP depth callbacks, TTS text chunking, the speech context and speechOutNative.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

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

// One sentence can still be longer than the speech context. Split it on a clause, then a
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

static long long pace_now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

// False leaves [queued] and [unsent] at -1. A stale report is the same as no report.
static bool pace_fresh(int * queued, int * unsent) {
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

// Speech waiting on the mutex yields immediately. A fresh thin buffer yields now so playback
// does not underrun. A full buffer keeps the GPU on text. Unknown pace stays on a sentence boundary.
static bool text_should_yield(const std::string & text) {
    // A live recognizer with a window waiting yields text immediately, ahead of the speech-out pace test: the
    // Lane 4 ring holds about 2 s and a skipped slice is a hole in the transcript with no resync.
    if (g_live_window_waiting.load(std::memory_order_acquire)) return true;
    if (!g_speech_pending.load(std::memory_order_acquire)) return false;
    if (g_speech_blocked.load(std::memory_order_acquire)) return true;
    int queued = -1, unsent = -1;
    if (!pace_fresh(&queued, &unsent)) return sentence_piece_boundary(text);
    // unsent is logged on the yield. The middle band stays on a sentence boundary so a
    // full-enough buffer is not handed back on every token.
    (void) unsent;
    if (queued >= k_pace_speech_yield_ms) return false;
    if (queued < k_pace_text_yield_ms) return true;
    return sentence_piece_boundary(text);
}

// Text holds the mutex for a reply. When speech is blocked on that mutex, drop it on the next
// piece. After speech has the mutex, further yields follow the playback buffer.
static void yield_to_speech_locked(TimedUniqueActiveLock& lock, uint64_t* yield_counter = nullptr) {
    if (!g_speech_pending.load(std::memory_order_acquire)) return;
    ++g_text_grant;
    if (yield_counter != nullptr) ++(*yield_counter);
    int queued = -1, unsent = -1;
    pace_fresh(&queued, &unsent);
    __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_TURN text yields grant=%d queued_ms=%d unsent=%d",
                        g_text_grant, queued, unsent);
    const int grant = g_text_grant;
    g_turn_cv.notify_all();
    lock.wait_cv(g_turn_cv, [&] {
        return !g_speech_pending.load(std::memory_order_acquire) || g_speech_consumed >= grant;
    });
}

// Lazy context on the resident weights. Same thread count as text: only one side runs at a time.
static llama_context * ensure_speech_ctx_locked() {
    if (g_speech_ctx != nullptr) return g_speech_ctx;
    if (g_active.model == nullptr) return nullptr;
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = k_speech_n_ctx;
    cparams.n_batch = k_speech_n_ctx;
    cparams.n_ubatch = k_speech_n_ctx;
    cparams.n_threads = g_active.n_threads;
    cparams.n_threads_batch = g_active.n_threads;
    cparams.embeddings = true;
    g_speech_ctx = llama_init_from_model(g_active.model, cparams);
    if (g_speech_ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "SPEECH_CTX alloc failed n_ctx=%d", k_speech_n_ctx);
    } else {
        ledger_set_context("speech_out", measure_llama_context(g_speech_ctx, g_active.n_threads, false), g_active.size);
        __android_log_print(ANDROID_LOG_INFO, TAG, "SPEECH_CTX n_ctx=%d threads=%d", k_speech_n_ctx, g_active.n_threads);
    }
    return g_speech_ctx;
}

// Kotlin arms this before pipe setup so a live text reply yields and stays inside generateTokens.
// Clearing takes the mutex only while the flag is still set, then wakes a yielded text reply.
extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_setSpeechPendingNative(
    JNIEnv* /* env */, jobject /* thiz */, jboolean pending
) {
    if (pending == JNI_TRUE) {
        g_speech_pending.store(true, std::memory_order_release);
        g_speech_blocked.store(true, std::memory_order_release);
        return;
    }
    if (!g_speech_pending.load(std::memory_order_acquire) &&
        !g_speech_blocked.load(std::memory_order_acquire)) {
        return;
    }
    std::lock_guard<std::mutex> lock(g_active_mutex);
    g_speech_pending.store(false, std::memory_order_release);
    g_speech_blocked.store(false, std::memory_order_release);
    g_speech_consumed = g_text_grant;
    g_turn_cv.notify_all();
}

// Stores the client's playback backlog. Does not take the generation mutex.
extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_setSpeechPaceNative(
    JNIEnv* /* env */, jobject /* thiz */, jint queued_ms, jint unsent_chars
) {
    g_pace_queued_ms.store(queued_ms, std::memory_order_release);
    g_pace_unsent.store(unsent_chars, std::memory_order_release);
    g_pace_at_ms.store(queued_ms < 0 ? 0 : pace_now_ms(), std::memory_order_release);
}

// Speaks [text] with the model's "tts" chat template (language, voice female|male) and returns a 16-bit mono
// WAV at the decoder's rate (24 kHz), or null with speechOutErrorNative() set. Each sentence runs on
// g_speech_ctx, which shares the weights and keeps its own KV, so the chat KV is not cleared. When a text
// reply is in flight the two calls take turns from the playback buffer, or at a sentence boundary when
// the client has not reported a pace. Sentences are separate turns because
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
    // Published before the lock so a text reply can yield on its next piece instead of running to the end.
    g_speech_pending.store(true, std::memory_order_release);
    g_speech_blocked.store(true, std::memory_order_release);
    TimedUniqueActiveLock lock(LockRole::SpeechOut);
    g_speech_blocked.store(false, std::memory_order_release);
    struct SpeechPendingOff {
        ~SpeechPendingOff() {
            g_speech_pending.store(false, std::memory_order_release);
            g_speech_blocked.store(false, std::memory_order_release);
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
    // 180 bytes leaves the 512-token speech context room to decode the prompt and the frames that follow.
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
    // Let a waiting text reply use the GPU. The caller has already flushed any ISTFT tail
    // that had to finish first. cv.wait releases the mutex while text runs.
    auto handoff_if_text_waiting = [&]() {
        if (!g_text_wants.load(std::memory_order_acquire)) return;
        g_speech_consumed = g_text_grant;
        const int seen = g_text_grant;
        int queued = -1, unsent = -1;
        pace_fresh(&queued, &unsent);
        __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3_TURN speech yields grant=%d queued_ms=%d unsent=%d",
                            seen, queued, unsent);
        g_turn_cv.notify_all();
        lock.wait_cv(g_turn_cv, [&] {
            return !g_text_wants.load(std::memory_order_acquire) || g_text_grant > seen;
        });
    };
    // Known pace: keep synthesizing while the playback buffer is under 2s.
    // Unknown pace: hand off between pieces, which is the old sentence turn.
    auto handoff_for_pace = [&](bool between_pieces) {
        int queued = -1, unsent = -1;
        const bool fresh = pace_fresh(&queued, &unsent);
        (void) unsent;
        if (fresh) {
            if (queued >= k_pace_speech_yield_ms) handoff_if_text_waiting();
            return;
        }
        if (between_pieces) handoff_if_text_waiting();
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
            handoff_for_pace(true);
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
            const int32_t left = gen.step_prompt(k_speech_n_ctx);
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
            // The buffer is ahead of playback. Give the text reply the GPU until it runs low.
            handoff_for_pace(false);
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
