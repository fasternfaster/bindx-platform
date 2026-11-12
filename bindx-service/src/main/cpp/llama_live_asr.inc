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

// The tokens that open the stream.
//
// A pack with a named asr template (LFM3-Audio) already spells the whole turn there, and upstream renders it
// and never thinks again. A pack without one (LFM3-Omni, which ships only `tts`) still carries the encoder and
// still transcribes - measured on host on a 334 s fixture - so the turn is supplied from the same shape. The
// measured difference is not small: the bare line "Perform live ASR." degenerates into a repeating token, the
// rendered turn does not (SPEC STT-04 finding, "Measured on host").
std::vector<llama_token> live_asr_open_prompt() {
    const char* named = g_active.model ? llama_model_chat_template(g_active.model, "asr") : nullptr;
    std::string turn = (named != nullptr && named[0] != '\0')
                           ? std::string(named)
                           : std::string("<|im_start|>system\n") + k_live_asr_system_line + "<|im_end|>\n<|im_start|>assistant\n";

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
    llama_memory_t mem = llama_get_memory(g_active.ctx);
    llama_pos next = mem ? llama_memory_seq_pos_max(mem, 0) : -1;
    next = next < 0 ? 0 : next + 1;

    common_batch batch(g_active.ctx);
    for (int32_t i = 0; i < n_rows; i++) {
        llama_embd embd{ rows + (size_t) i * n_embd, 1, n_embd };
        llama_pos pos = next + i;
        if (batch.add_embd(embd, &pos, 0, i == n_rows - 1) < 0) {
            return false;
        }
    }
    if (llama_process(g_active.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
        return false;
    }
    *out = llama_sampler_sample(g_live_sampler, g_active.ctx, batch.size() - 1);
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

    std::unique_lock<std::mutex> lk(g_live.m);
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

    while (!g_live.cancel && !eos) {
        // Wait for the next slice. The timeout is how a cancelled or finished session notices without a
        // second signal path.
        g_live.cv.wait_for(lk, std::chrono::milliseconds(40), [] {
            return !g_live.pcm.empty() || g_live.finish || g_live.cancel;
        });
        if (g_live.cancel) {
            break;
        }
        std::vector<float> pcm;
        pcm.swap(g_live.pcm);
        const bool ending = g_live.finish;
        lk.unlock();

        {
            std::lock_guard<std::mutex> engine(g_active_mutex);
            if (!pcm.empty() && mtmd_audio_stream_push(stream.get(), pcm.data(), pcm.size()) != 0) {
                g_live.error = "audio stream rejected the PCM";
                lk.lock();
                g_live.finish = false;
                break;
            }
            if (ending) {
                mtmd_audio_stream_flush(stream.get(), /* end */ true);
            }

            // Drain every step that has enough audio; a step with no rows is the stream asking for more.
            bool more = true;
            while (more && !g_live.cancel) {
                llama_token sampled = LLAMA_TOKEN_NULL;
                const int32_t n_rows = mtmd_audio_stream_step(stream.get(), g_live_sampled);
                if (n_rows > 0) {
                    // A new sequence is the stream's own context restart (it keeps ~15 s of audio and ~30 s of
                    // conversation): drop the KV, keep talking, and let the runtime see a fresh sentence.
                    if (mtmd_audio_stream_is_seq_start(stream.get())) {
                        llama_memory_t mem = llama_get_memory(g_active.ctx);
                        if (mem) {
                            llama_memory_seq_rm(mem, 0, 0, -1);
                        }
                        live_asr_append(g_live_sampled, utf8);
                    }
                    if (!live_asr_decode_rows(mtmd_audio_stream_get_output_embd(stream.get()), n_rows, n_embd,
                                              &sampled)) {
                        g_live.error = "row decode failed";
                        break;
                    }
                    g_live_sampled = sampled;
                    live_asr_append(sampled, utf8);
                    lk.lock();
                    g_live.n_chunks++;
                    lk.unlock();
                    if (llama_vocab_is_eog(g_active.vocab, sampled)) {
                        eos = true;
                    }
                } else if (n_rows == 0) {
                    more = false; // needs audio
                } else if (n_rows == -2) {
                    g_live.error = "audio stream error";
                    break;
                } else {
                    eos = true; // end of stream
                }
                if (ending || eos) {
                    // After a flush, one more step is what proves the tail is out; keep stepping until asked.
                    more = n_rows > 0;
                }
            }
            lk.lock();
            if (ending) {
                g_live.finish = false;
                if (!more && g_live.error.empty()) {
                    eos = g_live.cancel; // flushed and drained: the utterance is over
                }
            }
            lk.unlock();
        }
        lk.lock();
    }

    // Anything held back as a partial glyph goes out at the end, and the sampler goes with it.
    if (!utf8.empty()) {
        std::lock_guard<std::mutex> text_lk(g_live.m);
        g_live.text.append(utf8);
    }
    llama_sampler_free(g_live_sampler);
    g_live_sampler = nullptr;
    g_live_sampled = LLAMA_TOKEN_NULL;
    g_live.running = false;
    g_live.cancel = false;
    g_live.cv.notify_all();
    lk.unlock();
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
    if (g_live.running) {
        if (line) {
            env->ReleaseStringUTFChars(j_system_line, line);
        }
        return JNI_FALSE; // Lane 4 admits one session; a second start is refused, not queued
    }
    {
        std::lock_guard<std::mutex> engine(g_active_mutex);
        if (g_active.ctx == nullptr || g_active.mtmd == nullptr) {
            if (line) {
                env->ReleaseStringUTFChars(j_system_line, line);
            }
            return JNI_FALSE; // no weights with a projector on this slot
        }
        if (!mtmd_support_audio_stream(g_active.mtmd)) {
            if (line) {
                env->ReleaseStringUTFChars(j_system_line, line);
            }
            return JNI_FALSE; // the projector hears but cannot stream (SPEC STT-05.2)
        }
        const int rate = mtmd_get_audio_sample_rate(g_active.mtmd);
        if (rate != 16000) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "LIVE_ASR_RATE pack wants %d Hz, Lane 4 delivers 16000 Hz", rate);
            if (line) {
                env->ReleaseStringUTFChars(j_system_line, line);
            }
            return JNI_FALSE;
        }
    }
    if (line) {
        env->ReleaseStringUTFChars(j_system_line, line);
    }

    const std::vector<llama_token> open_prompt = live_asr_open_prompt();
    if (open_prompt.empty()) {
        return JNI_FALSE;
    }

    g_live.pcm.clear();
    g_live.text.clear();
    g_live.error.clear();
    g_live.n_chunks = 0;
    g_live.finish = false;
    g_live.cancel = false;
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
        // A live session must not fall behind the microphone and must not grow without bound: if the worker
        // has not consumed the last slice, this one waits, and the runtime caps how long it may (STT-05.1).
        g_live.pcm.assign(data, data + n);
    }
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    g_live.cv.notify_all();
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeLfm3LiveAsrPoll(JNIEnv * env, jclass clazz) {
    std::string text;
    std::string error;
    {
        std::lock_guard<std::mutex> lk(g_live.m);
        text = g_live.text;
        error = g_live.error;
    }
    if (!error.empty()) {
        text.clear();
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
    return env->NewStringUTF(g_live.error.empty() ? g_live.text.c_str() : "");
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
        llama_memory_t mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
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
