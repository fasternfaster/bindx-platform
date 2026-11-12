// Live speech-in: one LFM3 session that transcribes while the microphone is still open.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one translation unit
// and its file-static state stays private. Not compiled on its own.
//
// SPEC STT-05.1 puts this on Lane 4, behind the same admission and the same ring as Sherpa; SPEC STT-05.2
// makes it available when the pack's projector carries a streaming audio encoder. The encoder is upstream and
// unmodified: mtmd_audio_stream (SPEC STT-04 finding, "Measured on host"). This file only owns the session -
// the opening prompt, the row decode, the sampled token fed back, the context restart, and one thread.
//
// The protocol, from mtmd.h and server_slot::handle_last_sampled_token: push PCM, then step with the token
// sampled from the previous rows; a step hands back n_rows embedding rows, the last of which predicts the
// next text token. Rows and text interleave, which is why a step is only possible once enough audio arrived
// (a 12-row, 960 ms window on both LFM3 packs) - and why the first partial cannot exist before ~1 s of speech.

#include <atomic>
#include <condition_variable>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

// The system line that turns the interleaved stream into a recognizer (LFM3-Audio's own asr template).
constexpr const char* k_live_asr_system_line = "Perform live ASR.";

// One Lane 4 session. The hub admits one at a time, so a single instance is enough - a second start() while
// one runs is refused rather than queued, because queueing audio behind a live session is not a thing a
// microphone wants.
struct LiveAsrSession {
    std::thread worker;
    std::mutex m;
    std::condition_variable cv;

    std::vector<float> pcm;   // PCM handed in by the runtime, consumed by the worker
    bool running = false;     // a session owns the slot
    bool cancel = false;      // drop the utterance
    bool finish = false;      // no more audio: flush the tail and end
    std::string text;         // transcript so far, polled by the runtime
    std::string error;        // set once, ends the session
    int n_chunks = 0;         // steps decoded (one per 960 ms of audio)
};

LiveAsrSession g_live;

// The session's own sampler and the token it last sampled, which is the token the next step is told about.
// Greedy on purpose: dictation wants the same words twice, not a creative reading of them.
llama_sampler* g_live_sampler = nullptr;
llama_token g_live_sampled = LLAMA_TOKEN_NULL;

// A context of its own on the resident weights, beside speech-out's. Not the chat context, and not a sequence
// inside it: that context is built with n_seq_max 1, is cleared by every new prompt and every media turn, and
// its position bookkeeping assumes it owns sequence 0 - so a recognizer that restarts its own sequence every
// 15 s of audio would erase the conversation it lives next to. Same lesson speech-out already learned, and
// g_speech_ctx is not reusable either: it clears per sentence, which would cut an utterance in half. Sized for
// one restart of the stream (12 rows per 960 ms, a 15 s window) plus the opening prompt rows, not for the chat
// window. Kept between sessions and cleared, as g_speech_ctx is; freed in unload_locked with the weights.
constexpr int k_live_asr_n_ctx = 1024;

// About 4 s of 16 kHz audio may sit undecoded. Past that the session is not catching up and the ring
// behind it has overrun anyway; the failure is reported rather than absorbed (SPEC STT-05.1).
constexpr size_t k_live_asr_max_backlog = 16000 * 4;

llama_context* ensure_live_ctx_locked() {
    if (g_live_ctx != nullptr) {
        return g_live_ctx;
    }
    if (g_active.model == nullptr) {
        return nullptr;
    }
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = k_live_asr_n_ctx;
    cparams.n_batch = k_live_asr_n_ctx;
    cparams.n_ubatch = k_live_asr_n_ctx;
    cparams.n_threads = g_active.n_threads;
    cparams.n_threads_batch = g_active.n_threads;
    cparams.embeddings = true;
    g_live_ctx = llama_init_from_model(g_active.model, cparams);
    if (g_live_ctx == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "LIVE_ASR_CTX alloc failed n_ctx=%d", k_live_asr_n_ctx);
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "LIVE_ASR_CTX n_ctx=%d threads=%d", k_live_asr_n_ctx,
                            g_active.n_threads);
    }
    return g_live_ctx;
}

// The tokens that open the stream.
//
// A pack with a named asr template (LFM3-Audio) already spells the whole turn there, and upstream renders it
// and never thinks again. A pack without one (LFM3-Omni, which ships only `tts`) still carries the encoder and
// still transcribes - measured on host on a 334 s fixture - so the turn is supplied from the same shape. The
// measured difference is not small: the bare line "Perform live ASR." degenerates into a repeating token, the
// rendered turn does not (SPEC STT-04 finding, "Measured on host").
std::vector<llama_token> live_asr_open_prompt() {
    const char* named = g_active.model ? llama_model_chat_template(g_active.model, "asr") : nullptr;
    // A named asr template is template *source*, not a rendered turn. LFM3-Audio's is Jinja: handed to the
    // model as a prompt it completes its own template, and the "transcript" comes back as ' -}}{%- endif -%}'.
    // So the pack's own text is used only when it already spells the chat turn; otherwise the turn is written
    // the way that template would render it. Both shapes are measured (Sprint 32, "Measured on host"): this
    // turn transcribes on both LFM3 packs, while the bare system line degenerates into a repeating token.
    const std::string tpl = named != nullptr ? named : "";
    const bool already_rendered = tpl.find("<|im_start|>") != std::string::npos && tpl.find("{%") == std::string::npos;
    const std::string turn = already_rendered
                                 ? tpl
                                 : std::string("<|im_start|>system\n") + k_live_asr_system_line +
                                       "<|im_end|>\n<|im_start|>assistant\n";
    __android_log_print(ANDROID_LOG_INFO, TAG, "LIVE_ASR_PROMPT source=%s chars=%zu",
                        already_rendered ? "pack-template" : "runtime-turn", turn.size());

    std::vector<llama_token> tokens(turn.size() + 64);
    const int32_t n = llama_tokenize(g_active.vocab, turn.c_str(), (int32_t) turn.size(), tokens.data(),
                                     (int32_t) tokens.size(), /* add_special */ true, /* parse_special */ true);
    if (n <= 0) {
        return {};
    }
    tokens.resize((size_t) n);
    return tokens;
}

// Decode the rows one step produced and sample the text token they predict.
//
// Positions are read back from the memory instead of counted here: rows carry audio and the text sampled after
// them, and the interleaving is the stream's business, so asking the KV cache where it got to is the only
// answer that cannot drift from it. Logits come from the last row, which is the one that predicts.
bool live_asr_decode_rows(const float* rows, int32_t n_rows, size_t n_embd, llama_token* out) {
    llama_memory_t mem = llama_get_memory(g_live_ctx);
    llama_pos next = mem ? llama_memory_seq_pos_max(mem, 0) : -1;
    next = next < 0 ? 0 : next + 1;

    common_batch batch(g_live_ctx);
    for (int32_t i = 0; i < n_rows; i++) {
        llama_embd embd{ rows + (size_t) i * n_embd, 1, n_embd };
        llama_pos pos = next + i;
        if (batch.add_embd(embd, &pos, 0, i == n_rows - 1) < 0) {
            return false;
        }
    }
    if (llama_process(g_live_ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
        return false;
    }
    *out = llama_sampler_sample(g_live_sampler, g_live_ctx, batch.size() - 1);
    return true;
}

// Append a sampled token to the transcript. Specials never reach the composer: the stream uses them for its
// own punctuation (<|text_end|> closes a chunk) and an end-of-generation token ends the utterance.
void live_asr_append(llama_token id, std::string& utf8) {
    if (id == LLAMA_TOKEN_NULL || llama_vocab_is_eog(g_active.vocab, id)) {
        return;
    }
    std::string piece = common_token_to_piece(g_active.vocab, id, /* special */ true);
    if (piece.empty() || piece.find("<|") != std::string::npos) {
        return;
    }
    utf8.append(piece);
    // A token can end mid-glyph; hold the fragment back so the composer never sees half a character.
    const size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8);
    std::string ready = incomplete < utf8.size()
                            ? utf8.substr(0, utf8.size() - incomplete)
                            : std::string();
    if (incomplete < utf8.size()) {
        utf8.erase(0, utf8.size() - incomplete);
    }
    if (!ready.empty()) {
        std::lock_guard<std::mutex> lk(g_live.m);
        g_live.text.append(ready);
    }
}

// The session thread: audio in, rows out, text into g_live.text. Holds g_active_mutex only while it touches
// the context, never while it waits for the microphone.
void live_asr_worker(std::vector<llama_token> open_prompt) {
    std::string utf8;
    bool eos = false;
    bool flushed = false;

    std::unique_lock<std::mutex> lk(g_live.m);
    {
        // Scoped: the engine mutex is taken per window below, never for the life of the session.
        std::lock_guard<std::mutex> engine_init(g_active_mutex);
        if (ensure_live_ctx_locked() == nullptr) {
            g_live.error = "no context for the live session";
            g_live.running = false;
            g_live.cv.notify_all();
            return;
        }
        if (llama_memory_t fresh = llama_get_memory(g_live_ctx)) {
            llama_memory_clear(fresh, false); // the previous utterance is not this utterance's context
        }
    }
    mtmd_audio_stream_params params = mtmd_audio_stream_params_default();
    params.prompt = open_prompt.data();
    params.n_prompt = open_prompt.size();
    mtmd::audio_stream_ptr stream(mtmd_audio_stream_init(g_active.mtmd, params));
    if (!stream) {
        g_live.error = "mtmd_audio_stream_init failed";
        g_live.running = false;
        g_live.cv.notify_all();
        return;
    }

    const size_t n_embd = (size_t) llama_model_n_embd_inp(g_active.model);
    g_live_sampler = llama_sampler_init_greedy();
    // Everything the loop below needs is local now. The session mutex is taken in short critical sections:
    // holding it across the loop deadlocks this thread against itself, because the loop locks it too.
    lk.unlock();

    while (!g_live.cancel && !eos) {
        // Wait for the next slice. The timeout is how a cancelled or finished session notices without a
        // second signal path.
        std::vector<float> pcm;
        bool ending = false;
        {
            std::unique_lock<std::mutex> lk(g_live.m);
            g_live.cv.wait_for(lk, std::chrono::milliseconds(40), [] {
                return !g_live.pcm.empty() || g_live.finish || g_live.cancel;
            });
            if (g_live.cancel) {
                break;
            }
            pcm.swap(g_live.pcm);
            ending = g_live.finish;
        }

        {
            std::lock_guard<std::mutex> engine(g_active_mutex);
            if (!pcm.empty() && mtmd_audio_stream_push(stream.get(), pcm.data(), pcm.size()) != 0) {
                g_live.error = "audio stream rejected the PCM";
                break;
            }
            if (ending && !flushed) {
                mtmd_audio_stream_flush(stream.get(), /* end */ true);
                flushed = true;
            }
        }

        // From here the session has work the GPU must take; text yields until the window is decoded.
        g_live_window_waiting.store(true, std::memory_order_release);

        // Drain one window at a time, releasing the engine mutex between windows. A step costs about 200 ms of
        // compute, which generation absorbs between tokens; several queued windows under one lock would shut
        // text out for hundreds of ms and overrun the 2 s ring.
        bool stop = false;
        while (!stop && !g_live.cancel) {
            llama_token sampled = LLAMA_TOKEN_NULL;
            int32_t n_rows;
            {
                std::lock_guard<std::mutex> engine(g_active_mutex);
                n_rows = mtmd_audio_stream_step(stream.get(), g_live_sampled);
                if (n_rows > 0 && mtmd_audio_stream_is_seq_start(stream.get())) {
                    // The stream's own restart (about 15 s of audio, 30 s of conversation). Legal here because
                    // this context has one tenant.
                    llama_memory_t mem = llama_get_memory(g_live_ctx);
                    if (mem) {
                        llama_memory_seq_rm(mem, 0, 0, -1);
                    }
                }
                if (n_rows > 0) {
                    if (!live_asr_decode_rows(mtmd_audio_stream_get_output_embd(stream.get()), n_rows, n_embd,
                                              &sampled)) {
                        g_live.error = "row decode failed";
                        stop = true;
                    } else {
                        g_live_sampled = sampled;
                    }
                }
            }
            if (g_live.error.empty() && n_rows > 0 && sampled != LLAMA_TOKEN_NULL) {
                live_asr_append(sampled, utf8);
                std::lock_guard<std::mutex> lk(g_live.m);
                g_live.n_chunks++;
            }
            if (n_rows > 0) {
                if (llama_vocab_is_eog(g_active.vocab, sampled)) {
                    eos = true;
                }
                continue;
            }
            if (n_rows == 0) {
                // Nothing left to decode and nothing queued: text may take the lock. Reading g_live.pcm under
                // its own lock keeps the signal from clearing while the runtime is mid-push.
                bool queued;
                {
                    std::lock_guard<std::mutex> lk(g_live.m);
                    queued = !g_live.pcm.empty() || g_live.finish;
                }
                g_live_window_waiting.store(queued, std::memory_order_release);
                break; // needs more audio
            }
            if (n_rows == -2) {
                g_live.error = "audio stream error";
            }
            eos = true; // -1: end of stream
            stop = true;
        }
        if (!g_live.error.empty() || (flushed && eos)) {
            break;
        }
    }

    // Anything held back as a partial glyph goes out at the end, and the sampler goes with it.
    if (!utf8.empty()) {
        std::lock_guard<std::mutex> text_lk(g_live.m);
        g_live.text.append(utf8);
    }
    g_live_window_waiting.store(false, std::memory_order_release);
    llama_sampler_free(g_live_sampler);
    g_live_sampler = nullptr;
    g_live_sampled = LLAMA_TOKEN_NULL;
    g_live.running = false;
    g_live.cancel = false;
    g_live.cv.notify_all();
}

} // namespace

// Lane 4 entry points for the live engine (SPEC STT-05.1). The runtime owns the ring and the admission; this
// side owns the stream. Exactly one session at a time - a live microphone that queues behind another one is
// not a microphone.

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrStart(
    JNIEnv * env, jclass clazz, jstring j_system_line) {

    const char* line = j_system_line ? env->GetStringUTFChars(j_system_line, nullptr) : nullptr;
    std::string system_line = line ? line : k_live_asr_system_line;

    std::lock_guard<std::mutex> lk(g_live.m);
    g_live.pcm.clear();
    g_live.text.clear();
    g_live.error.clear();
    g_live.n_chunks = 0;
    g_live.finish = false;
    g_live.cancel = false;
    if (g_live.running) {
        if (line) {
            env->ReleaseStringUTFChars(j_system_line, line);
        }
        return JNI_FALSE; // Lane 4 admits one session; a second start is refused, not queued
    }
    {
        std::lock_guard<std::mutex> engine(g_active_mutex);
        if (g_active.ctx == nullptr) {
            g_live.error = "no model is loaded on this slot";
        } else if (g_active.mmproj_path.empty()) {
            g_live.error = "the pack has no paired projector";
        } else if (!ensure_media_locked(true)) {
            // Builds the audio encoder now, during warm-up rather than inside the first window, so the first
            // partial does not pay for it on top of the model's own 960 ms floor (SPEC STT-05.1).
            g_live.error = "the audio encoder would not build from this projector";
        } else if (!mtmd_support_audio_stream(g_active.mtmd)) {
            g_live.error = "this projector has a hearing encoder but not a streaming one";
        } else {
            const int rate = mtmd_get_audio_sample_rate(g_active.mtmd);
            if (rate != 16000) {
                g_live.error = "the pack wants " + std::to_string(rate) + " Hz and the lane delivers 16000 Hz";
            }
        }
        if (!g_live.error.empty()) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "LIVE_ASR_REFUSED %s", g_live.error.c_str());
        }
    }
    const bool refused = !g_live.error.empty();
    if (line) {
        env->ReleaseStringUTFChars(j_system_line, line);
    }
    if (refused) {
        g_live.running = false;
        return JNI_FALSE;
    }

    const std::vector<llama_token> open_prompt = live_asr_open_prompt();
    if (open_prompt.empty()) {
        return JNI_FALSE;
    }

    g_live.running = true;
    g_live_sampled = LLAMA_TOKEN_NULL;
    g_live.worker = std::thread(live_asr_worker, open_prompt);
    __android_log_print(ANDROID_LOG_INFO, TAG, "LIVE_ASR_START prompt_tokens=%zu", open_prompt.size());
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrPush(JNIEnv * env, jclass clazz, jfloatArray pcm) {
    const jsize n = env->GetArrayLength(pcm);
    if (n <= 0) {
        return;
    }
    jfloat* data = env->GetFloatArrayElements(pcm, nullptr);
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        if (!g_live.running || g_live.cancel) {
            env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
            return;
        }
        // Append, never overwrite. The worker may still be holding the previous slice, and a skipped 100 ms
        // is a hole in the encoder's audio: the transcript goes wrong rather than merely late, and
        // mtmd_audio_stream has no resync (SPEC STT-05.1).
        g_live.pcm.insert(g_live.pcm.end(), data, data + n);
        if (g_live.pcm.size() > k_live_asr_max_backlog) {
            // Recognition is losing to the microphone. Say so instead of drifting: the words already delivered
            // stay, and this session ends with a reason.
            g_live.error = "the recognizer fell behind the microphone";
            g_live.pcm.clear();
        }
    }
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    g_live.cv.notify_all();
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrPoll(JNIEnv * env, jclass clazz) {
    // The error never clears the text. Once a partial has reached the composer it is the user's draft, and a
    // failure that loses only the tail must not take the words with it.
    std::string text;
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        text = g_live.text;
    }
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrError(JNIEnv * env, jclass clazz) {
    std::string error;
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        error = g_live.error;
    }
    return env->NewStringUTF(error.c_str());
}

// No more audio: flush the tail, wait for the session to drain it, and hand back the whole utterance. The
// wait is what lets the runtime read one final transcript the same way it reads Sherpa's.
extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrFinish(JNIEnv * env, jclass clazz) {
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        if (!g_live.running) {
            return env->NewStringUTF(g_live.text.c_str());
        }
        g_live.finish = true;
    }
    g_live.cv.notify_all();

    std::unique_lock<std::mutex> lk(g_live.m);
    g_live.cv.wait_for(lk, std::chrono::seconds(30), [] { return !g_live.running; });
    bool hung = g_live.running;
    lk.unlock();
    if (hung) {
        {
            std::lock_guard<std::mutex> force(g_live.m);
            g_live.cancel = true;
        }
        g_live.cv.notify_all();
        __android_log_print(ANDROID_LOG_ERROR, TAG, "LIVE_ASR_FINISH_TIMEOUT 30s");
    }
    if (g_live.worker.joinable()) {
        g_live.worker.join();
    }
    std::lock_guard<std::mutex> done(g_live.m);
    __android_log_print(ANDROID_LOG_INFO, TAG, "LIVE_ASR_DONE chars=%zu chunks=%d error=%s",
                        g_live.text.size(), g_live.n_chunks, g_live.error.c_str());
    // Whatever was recognised is returned even when the tail failed; nativeLfm3LiveAsrError carries the reason.
    return env->NewStringUTF(g_live.text.c_str());
}

// Drop the utterance: the microphone closed or the caller went away, and nothing about it should reach the
// transcript or the next session's context.
extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrCancel(JNIEnv * env, jclass clazz) {
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        if (!g_live.running) {
            return;
        }
        g_live.cancel = true;
        g_live.pcm.clear();
    }
    g_live.cv.notify_all();
    if (g_live.worker.joinable()) {
        g_live.worker.join();
    }
    {
        std::lock_guard<std::mutex> engine(g_active_mutex);
        llama_memory_t mem = g_live_ctx ? llama_get_memory(g_live_ctx) : nullptr;
        if (mem) {
            llama_memory_seq_rm(mem, 0, 0, -1);
        }
    }
    std::lock_guard<std::mutex> lk(g_live.m);
    __android_log_print(ANDROID_LOG_INFO, TAG, "LIVE_ASR_CANCEL chars=%zu chunks=%d", g_live.text.size(),
                        g_live.n_chunks);
    g_live.text.clear();
    g_live.error.clear();
}
