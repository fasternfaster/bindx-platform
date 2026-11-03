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
