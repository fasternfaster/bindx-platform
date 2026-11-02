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

// The engine is one translation unit split over these parts (Sprint 26). Order matters.
#include "llama_engine_state.inc"
#include "llama_engine_load.inc"
#include "llama_speech_out.inc"
#include "llama_media.inc"
#include "llama_text_util.inc"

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
