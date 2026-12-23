// Part of llama_engine.cpp generateTokens. #included there so the engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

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
        const int n_ctx = g_active.ctx ? (int)llama_n_ctx(g_active.ctx) : (int)g_active.ctx_params.n_ctx;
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
        llama_memory_t thought_mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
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

    ThoughtStandardizer standardizer(thought_session.get(), tools_requested);
    auto t_gen_start = std::chrono::steady_clock::now();
    auto t_prev_token = phase_clock::now();
    uint64_t dual_solo_tokens = 0;
    double dual_solo_ms_total = 0.0;
    double dual_solo_ms_max = 0.0;
    uint64_t dual_overlap_tokens = 0;
    double dual_overlap_ms_total = 0.0;
    double dual_overlap_ms_max = 0.0;
    uint64_t dual_yield_count = 0;
    auto record_token_interval = [&]() {
        const auto now = phase_clock::now();
        const double dt_ms = std::chrono::duration<double, std::milli>(now - t_prev_token).count();
        t_prev_token = now;
        const bool overlapping = g_speech_pending.load(std::memory_order_acquire) ||
            g_live_window_waiting.load(std::memory_order_acquire) ||
            g_live_active.load(std::memory_order_acquire);
        if (overlapping) {
            dual_overlap_tokens++;
            dual_overlap_ms_total += dt_ms;
            if (dt_ms > dual_overlap_ms_max) dual_overlap_ms_max = dt_ms;
        } else {
            dual_solo_tokens++;
            dual_solo_ms_total += dt_ms;
            if (dt_ms > dual_solo_ms_max) dual_solo_ms_max = dt_ms;
        }
    };
    struct DualTextTurnFlush {
        uint64_t& solo_tokens;
        double& solo_ms_total;
        double& solo_ms_max;
        uint64_t& overlap_tokens;
        double& overlap_ms_total;
        double& overlap_ms_max;
        uint64_t& yield_count;
        ~DualTextTurnFlush() {
            if (solo_tokens == 0 && overlap_tokens == 0 && yield_count == 0) return;
            record_dual_text_turn(
                solo_tokens, solo_ms_total, solo_ms_max,
                overlap_tokens, overlap_ms_total, overlap_ms_max,
                yield_count);
            const double solo_avg = solo_tokens > 0 ? solo_ms_total / static_cast<double>(solo_tokens) : 0.0;
            const double ovl_avg = overlap_tokens > 0 ? overlap_ms_total / static_cast<double>(overlap_tokens) : 0.0;
            __android_log_print(
                ANDROID_LOG_INFO,
                TAG,
                "DUAL_STREAM_TEXT_SUMMARY solo_tokens=%llu solo_avg_ms=%.1f solo_max_ms=%.1f overlap_tokens=%llu overlap_avg_ms=%.1f overlap_max_ms=%.1f yields=%llu",
                static_cast<unsigned long long>(solo_tokens),
                solo_avg,
                solo_ms_max,
                static_cast<unsigned long long>(overlap_tokens),
                ovl_avg,
                overlap_ms_max,
                static_cast<unsigned long long>(yield_count));
        }
    } dual_turn_flush{
        dual_solo_tokens, dual_solo_ms_total, dual_solo_ms_max,
        dual_overlap_tokens, dual_overlap_ms_total, dual_overlap_ms_max,
        dual_yield_count
    };

    common_chat_input utf8_stream_buf;
    bool keep_going = true;
    bool logged_client = false;
    bool in_thinking = (formatted_prompt.rfind("<think>") != std::string::npos &&
                        formatted_prompt.rfind("</think>") == std::string::npos);
    bool raw_in_thinking = in_thinking;
    int thought_tokens = 0;

    // Tracks literal <think>/<thinking> blocks in emitted text (including when enable_thinking=false
    // causes common_chat_session to pass <think> through as content_delta rather than reasoning).
    auto update_raw_thinking = [](const std::string& text, bool& state) {
        size_t pos = 0;
        while (pos < text.size()) {
            const size_t open1 = text.find("<think>", pos);
            const size_t open2 = text.find("<thinking>", pos);
            const size_t open3 = text.find("<think\n", pos);
            const size_t close1 = text.find("</think>", pos);
            const size_t close2 = text.find("</thinking>", pos);
            const size_t next_open = std::min(open1, std::min(open2, open3));
            const size_t next_close = std::min(close1, close2);
            if (next_open == std::string::npos && next_close == std::string::npos) break;
            if (next_open < next_close) {
                state = true;
                pos = next_open + 1;
            } else {
                state = false;
                pos = next_close + 1;
            }
        }
    };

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

    // LFM3 Mixed Audio setup if enabled
    bool mixed_audio_active = (jmixed_audio == JNI_TRUE);
    mtmd_helper::gen_audio mixed_gen;
    std::vector<float> mixed_h_state;
    DepthOpen mixed_depth = DepthOpen::Gguf;
    HtpDepthGuard mixed_htp_guard;
    bool drop_first_wav_header = true;
    llama_token mixed_tok_text_end = LLAMA_TOKEN_NULL;
    llama_token mixed_tok_mixed_start = LLAMA_TOKEN_NULL;
    llama_token mixed_tok_mixed_end = LLAMA_TOKEN_NULL;
    llama_token mixed_tok_audio_start = LLAMA_TOKEN_NULL;
    std::vector<llama_pos> mixed_drop;
    bool mixed_kv_unsafe = false;
    bool mixed_span_invalid = false;
    auto mixed_marker = [&](llama_token id) {
        return id != LLAMA_TOKEN_NULL && (
            id == mixed_tok_text_end || id == mixed_tok_mixed_start ||
            id == mixed_tok_mixed_end || id == mixed_tok_audio_start);
    };
    auto strip_mixed_markers = [](std::string& piece) {
        static const char* markers[] = {
            "<|text_end|>", "<|mixed_start|>", "<|mixed_end|>", "<|audio_start|>",
        };
        for (const char* marker : markers) {
            const std::string needle(marker);
            for (;;) {
                const size_t at = piece.find(needle);
                if (at == std::string::npos) break;
                piece.erase(at, needle.size());
            }
        }
    };

    auto pull_mixed_audio = [&]() {
        if (!mixed_audio_active || !mixed_gen.valid()) return;
        int32_t chunk_rate = 0;
        const char* chunk_data = nullptr;
        size_t chunk_len = 0;
        if (mixed_gen.get_output(&chunk_rate, &chunk_data, &chunk_len) == 0 && chunk_len > 0 && chunk_data != nullptr) {
            if (drop_first_wav_header && chunk_len >= 44 &&
                std::memcmp(chunk_data, "RIFF", 4) == 0 &&
                std::memcmp(chunk_data + 8, "WAVE", 4) == 0) {
                chunk_data += 44;
                chunk_len -= 44;
                drop_first_wav_header = false;
            }
            if (chunk_len > 0) {
                call_audio_chunk(env, thiz, audioChunkMethod, chunk_data, chunk_len, chunk_rate);
            }
        }
    };

    std::unique_lock<std::mutex> mixed_speech_lock(g_speech_mutex, std::defer_lock);
    std::shared_lock<std::shared_mutex> mixed_mtmd_lock(g_mtmd_mutex, std::defer_lock);
    if (mixed_audio_active) {
        mixed_speech_lock.lock();
        std::string plan_err;
        DepthOpen plan = speech_depth_plan(env, thiz, plan_err);
        bool effective_skip_depth = (plan == DepthOpen::Htp);
        if (plan == DepthOpen::Failed || !ensure_speech_out_locked(plan == DepthOpen::Htp, &effective_skip_depth)) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: speech out init failed (%s)", plan_err.c_str());
            mixed_audio_active = false;
            mixed_speech_lock.unlock();
        } else {
            if (!effective_skip_depth && plan == DepthOpen::Htp) {
                plan = DepthOpen::Gguf;
            }
            mixed_mtmd_lock.lock();
            std::string htp_err;
            mixed_depth = plan == DepthOpen::Htp ? htp_depth_open(env, thiz, htp_err) : DepthOpen::Gguf;
            if (mixed_depth == DepthOpen::Htp) {
                mixed_htp_guard.env = env;
                mixed_htp_guard.thiz = thiz;
                mixed_htp_guard.on = true;
            }
            llama_set_embeddings(g_active.ctx, true);
            mixed_gen.init(g_active.ctx, g_active.mtmd);
            if (!mixed_gen.valid()) {
                __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: gen_audio init failed");
                mixed_audio_active = false;
            } else {
                const int kv_end = context_base + n_tokens;
                mtmd_helper_gen_audio_inp inp = mtmd_helper_gen_audio_inp_default();
                inp.seq_id = 0;
                inp.prompt = "";
                inp.prompt_len = 0;
                inp.n_past = kv_end;
                // The mtmd helper no longer accepts an empty continued prompt. set_input
                // fails and mixed audio turns itself off. The option is hidden in TTS Options.
                inp.out_mode = MTMD_HELPER_GEN_AUDIO_OUT_MIXED;
                inp.stream = true;
                inp.out_type = MTMD_HELPER_GEN_AUDIO_OUTTYPE_WAV;
                inp.seed = LLAMA_DEFAULT_SEED;
                // LFM3 set_input ignores voice and lang. The voice is the system sentence already in the KV.
                __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3 mixed continue at n_past=%d", kv_end);
                int set_ret = -1;
                if (kv_end > 0) {
                    ScopedGpuComputeLock gpu(LockRole::Chat);
                    set_ret = mixed_gen.set_input(&inp);
                }
                if (kv_end <= 0) {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: KV end is %d", kv_end);
                    mixed_audio_active = false;
                    mixed_gen.reset();
                } else if (set_ret != 0) {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: set_input failed");
                    mixed_audio_active = false;
                    mixed_gen.reset();
                } else {
                    int32_t prompt_ret = 0;
                    {
                        ScopedGpuComputeLock gpu(LockRole::Chat);
                        while ((prompt_ret = mixed_gen.step_prompt(512)) > 0) {}
                    }
                    if (prompt_ret < 0) {
                        __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: step_prompt failed");
                        mixed_audio_active = false;
                        mixed_kv_unsafe = true;
                        mixed_gen.reset();
                    } else {
                        mixed_drop.push_back(kv_end);
                        const float* h_embd = llama_get_embeddings_ith(g_active.ctx, -1);
                        if (h_embd != nullptr) {
                            mixed_h_state.assign(h_embd, h_embd + llama_model_n_embd(g_active.model));
                            const int n_vocab_tok = llama_vocab_n_tokens(g_active.vocab);
                            for (llama_token t = 0; t < n_vocab_tok; ++t) {
                                const char* text = llama_vocab_get_text(g_active.vocab, t);
                                if (text == nullptr) continue;
                                if (mixed_tok_text_end < 0 && std::strcmp(text, "<|text_end|>") == 0) mixed_tok_text_end = t;
                                else if (mixed_tok_mixed_start < 0 && std::strcmp(text, "<|mixed_start|>") == 0) mixed_tok_mixed_start = t;
                                else if (mixed_tok_mixed_end < 0 && std::strcmp(text, "<|mixed_end|>") == 0) mixed_tok_mixed_end = t;
                                else if (mixed_tok_audio_start < 0 && std::strcmp(text, "<|audio_start|>") == 0) mixed_tok_audio_start = t;
                            }
                            __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3 Mixed audio enabled successfully (tok_text_end=%d)", (int)mixed_tok_text_end);
                        } else {
                            __android_log_print(ANDROID_LOG_WARN, TAG, "Mixed audio disabled: initial hidden state is null");
                            mixed_audio_active = false;
                            mixed_gen.reset();
                        }
                    }
                }
            }
        }
    }

    // 1 = the loop ran to max_steps (the reply was cut at the cap). Every other exit clears it.
    bool hit_cap = true;
    bool thought_cut_by_max_tokens = false;
    const bool render_special = standardizer.active();
    // Plain text with a resident draft. Image, audio, and mixed-audio turns keep the loop below.
#ifdef BINDX_LFM3_HTP
    if (lfm3_htp_active) {
#include "llama_generate_lfm3_htp.inc"
    } else
#endif
    if (mtp_active) {
#include "llama_generate_mtp.inc"
    } else for (int step = 0; step < max_steps; ++step) {
        if (pause_chat_for_live_asr(&dual_yield_count)) t_prev_token = phase_clock::now();
        if (!mixed_audio_active && pause_chat_for_speech_pace(&dual_yield_count)) t_prev_token = phase_clock::now();
        llama_token new_token_id = LLAMA_TOKEN_NULL;
        const bool sampling_text = !mixed_audio_active || in_thinking || mixed_gen.next_is_text();

        if (sampling_text) {
            new_token_id = llama_sampler_sample(smpl, g_active.ctx, -1);
            llama_sampler_accept(smpl, new_token_id);

            if (llama_vocab_is_eog(g_active.vocab, new_token_id)) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "EOG token reached at step %d", step);
                hit_cap = false;
                break;
            }
        }

        std::string piece_str = "";
        bool stop_gen = false;

        if (mixed_audio_active && !in_thinking) {
            const float* h_next = nullptr;
            int step_res = 0;
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                step_res = mixed_gen.step_gen(new_token_id, mixed_h_state.data(), &h_next, &stop_gen);
            }
            if (step_res != 0) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "mixed_gen.step_gen failed during step %d", step);
                mixed_kv_unsafe = true;
                hit_cap = false;
                break;
            }
            if (h_next != nullptr) {
                mixed_h_state.assign(h_next, h_next + llama_model_n_embd(g_active.model));
                // The mtmd continue-position helpers were removed with Native Mixed.
                // The last written KV slot is the sequence end.
                llama_memory_t mem = llama_get_memory(g_active.ctx);
                const llama_pos written = mem ? llama_memory_seq_pos_max(mem, 0) : -1;
                if (written >= 0 && (!sampling_text || mixed_marker(new_token_id))) {
                    mixed_drop.push_back(written);
                }
            }
            pull_mixed_audio();
            n_cur++;
            record_token_interval();
            call_turn_beat(env, thiz, beatMethod, context_base + n_cur);

            if (new_token_id != LLAMA_TOKEN_NULL && !stop_gen) {
                const bool is_mixed_ctrl = (new_token_id == mixed_tok_text_end || llama_vocab_is_control(g_active.vocab, new_token_id));
                if (!is_mixed_ctrl) {
                    piece_str = common_token_to_piece(g_active.vocab, new_token_id, render_special);
                }
            }
        } else {
            piece_str = common_token_to_piece(g_active.vocab, new_token_id, render_special);

            llama_batch single_batch = llama_batch_get_one(&new_token_id, 1);
            n_cur++;

            const int decode_res = call_or_gpu_fault("decode", [&] {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                return llama_decode(g_active.ctx, single_batch);
            });
            if (decode_res != 0) {
                g_kv_tokens.clear();
                __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_decode failed during step %d", step);
                if (mixed_audio_active) mixed_kv_unsafe = true;
                hit_cap = false;
                break;
            }
            if (!warm && !mixed_audio_active && !mtp_active) {
                g_kv_tokens.push_back(new_token_id);
            }
            record_token_interval();
            call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
            if (mixed_audio_active) {
                if (mixed_marker(new_token_id)) {
                    llama_memory_t mem = llama_get_memory(g_active.ctx);
                    const llama_pos written = mem ? llama_memory_seq_pos_max(mem, 0) : -1;
                    if (written >= 0) mixed_drop.push_back(written);
                }
                const float* h_embd = llama_get_embeddings_ith(g_active.ctx, -1);
                if (h_embd != nullptr) {
                    mixed_h_state.assign(h_embd, h_embd + llama_model_n_embd(g_active.model));
                }
            }
        }

        if (mixed_audio_active) strip_mixed_markers(piece_str);

        if (step == 0) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "First generated token: id=%d piece='%s'", (int)new_token_id, piece_str.c_str());
        }

        if (!thought_session &&
            (piece_str.find("<think>") != std::string::npos || piece_str.find("<think\n") != std::string::npos)) {
            in_thinking = true;
        }

        if (!piece_str.empty()) {
            utf8_stream_buf.append(piece_str, new_token_id);
            size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8_stream_buf.text);
            if (utf8_stream_buf.size() > incomplete) {
                const size_t ready_len = utf8_stream_buf.size() - incomplete;
                common_chat_input ready = utf8_stream_buf.substr(0, ready_len);
                utf8_stream_buf = utf8_stream_buf.substr(ready_len);
                std::string client = render_special ? standardizer.push(ready) : ready.text;
                update_raw_thinking(client, raw_in_thinking);
                in_thinking = (thought_session && standardizer.thinking()) || raw_in_thinking;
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

        if (stop_gen) {
            hit_cap = false;
            break;
        }

        // A template stop ends the call. The parser exports it in finish(); the call is not answer text.
        if (tools_requested && standardizer.sawToolStop()) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "Tool call stop at step %d", step);
            hit_cap = false;
            break;
        }

        note_think(piece_str);

        // -1 is unlimited and must not force-close.
        // 0 (thinking off or prompt clamp reduced to zero) closes immediately if the model
        // ignores the template's closed-thinking suffix and opens a thought block anyway.
        bool thought_budget_reached = in_thinking && (thought_room_closed || (max_thought_tokens >= 0 && thought_tokens >= max_thought_tokens));
        bool max_tokens_hit_in_thought = in_thinking && (step + 1 >= max_steps);
        if (thought_budget_reached || max_tokens_hit_in_thought) {
            if (max_tokens_hit_in_thought && !thought_budget_reached) {
                thought_cut_by_max_tokens = true;
                __android_log_print(ANDROID_LOG_INFO, TAG, "Max tokens reached during thinking at step %d. Force-closing thinking with 512 token answer allowance.", step);
            } else {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Thought budget reached (%d >= %d). Force-closing thinking block.", thought_tokens, max_thought_tokens);
            }
            in_thinking = false;
            raw_in_thinking = false;
            if (max_thought_tokens != 0 || max_tokens_hit_in_thought) {
                max_steps = std::max(max_steps, step + 512);
            }

            if (!utf8_stream_buf.empty() && !env->ExceptionCheck()) {
                common_chat_input pending = std::move(utf8_stream_buf);
                utf8_stream_buf = common_chat_input();
                std::string client = standardizer.active() ? standardizer.push(pending) : pending.text;
                emit(client);
            }

            std::string client_close = "\n</think>\n";
            std::string kv_close = "</think>\n";
            if (thought_session) {
                client_close = standardizer.force_close();
                if (client_close.empty()) client_close = "\n</think>\n";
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
                    const int close_res = call_or_gpu_fault("think_close", [&] {
                        ScopedGpuComputeLock gpu(LockRole::Chat);
                        return llama_decode(g_active.ctx, close_batch);
                    });
                    if (close_res == 0) {
                        n_cur++;
                        llama_sampler_accept(smpl, closure_tokens[c]);
                        if (!warm && !mixed_audio_active && !mtp_active) {
                            g_kv_tokens.push_back(closure_tokens[c]);
                        }
                    } else {
                        g_kv_tokens.clear();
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
