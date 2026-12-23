// Dedicated Hexagon HTP LFM3 + DFlash2 32-node tree-verify generation loop.
// Included inside generateTokens (llama_generate_sample.inc) only when lfm3_htp_active.

        int32_t htp_anchor = lfm3_htp_anchor;
        int32_t htp_pos = lfm3_htp_pos;
        int32_t htp_generated = 0;
        int htp_rounds = 0;
        double htp_sum_draft_ms = 0.0;
        double htp_sum_verify_ms = 0.0;
        double htp_sum_commit_ms = 0.0;
        bool htp_saw_eog = false;
        uint64_t htp_rng = 0x9E3779B97F4A7C15ULL ^ static_cast<uint64_t>(std::chrono::steady_clock::now().time_since_epoch().count());

        auto htp_emit_id = [&](llama_token id) -> bool {
            if (llama_vocab_is_eog(g_active.vocab, id)) {
                htp_saw_eog = true;
                hit_cap = false;
                return false;
            }
            std::string piece_str = common_token_to_piece(g_active.vocab, id, render_special);
            if (htp_generated == 0) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "First generated token (LFM3-HTP): id=%d piece='%s'", (int) id, piece_str.c_str());
            }
            if (!thought_session &&
                (piece_str.find("<think>") != std::string::npos || piece_str.find("<think\n") != std::string::npos)) {
                in_thinking = true;
            }
            if (!piece_str.empty()) {
                utf8_stream_buf.append(piece_str, id);
                size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8_stream_buf.text);
                if (utf8_stream_buf.size() > incomplete) {
                    const size_t ready_len = utf8_stream_buf.size() - incomplete;
                    common_chat_input ready = utf8_stream_buf.substr(0, ready_len);
                    utf8_stream_buf = utf8_stream_buf.substr(ready_len);
                    std::string client = render_special ? standardizer.push(ready) : ready.text;
                    update_raw_thinking(client, raw_in_thinking);
                    in_thinking = (thought_session && standardizer.thinking()) || raw_in_thinking;
                    if (!emit(client)) {
                        n_cur++;
                        return false;
                    }
                }
            }
            if (in_thinking) thought_tokens++;
            if (!thought_session && piece_str.find("</think>") != std::string::npos) {
                in_thinking = false;
            }
            note_think(piece_str);
            htp_generated++;
            n_cur++;
            record_token_interval();
            if (tools_requested && standardizer.sawToolStop()) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Tool call stop (LFM3-HTP) at token %d", htp_generated);
                htp_saw_eog = true;
                hit_cap = false;
                return false;
            }
            return keep_going;
        };

        const uint32_t max_seq = g_active.lfm3_htp->maxSeqLen();
        const int htp_usable_seq = max_seq > 32 ? static_cast<int>(max_seq) - 32 : 0;
        const int htp_answer_reserve = 512;
        int htp_force_closes = 0;
        bool htp_force_close_failed = false;

        auto htp_maybe_force_close = [&]() -> bool {
            while (keep_going && !htp_saw_eog && !htp_force_close_failed && htp_anchor >= 0 && htp_force_closes < 2) {
                const bool thought_budget_reached = in_thinking &&
                    (thought_room_closed || (max_thought_tokens >= 0 && thought_tokens >= max_thought_tokens));
                const bool seq_reserve_hit_in_thought = in_thinking &&
                    (htp_pos + htp_answer_reserve >= htp_usable_seq);
                const bool max_tokens_hit_in_thought = in_thinking && (htp_generated >= max_steps);
                if (!thought_budget_reached && !seq_reserve_hit_in_thought && !max_tokens_hit_in_thought) {
                    break;
                }
                if (max_tokens_hit_in_thought && !thought_budget_reached && !seq_reserve_hit_in_thought) {
                    thought_cut_by_max_tokens = true;
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                            "Max tokens reached during thinking (LFM3-HTP). Force-closing thinking with 512 token answer allowance.");
                } else if (seq_reserve_hit_in_thought && !thought_budget_reached) {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                            "HTP sequence reserve reached during thinking (pos=%d usable=%d reserve=%d). Force-closing thinking block.",
                            htp_pos, htp_usable_seq, htp_answer_reserve);
                } else {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                            "Thought budget reached (LFM3-HTP, %d >= %d). Force-closing thinking block.",
                            thought_tokens, max_thought_tokens);
                }
                htp_force_closes++;
                in_thinking = false;
                raw_in_thinking = false;
                if (max_thought_tokens != 0 || max_tokens_hit_in_thought) {
                    max_steps = std::max(max_steps, htp_generated + 512);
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
                    g_active.vocab, kv_close.c_str(), kv_close.length(),
                    closure_tokens.data(), closure_tokens.size(), false, true);
                if (n_closure < 0) {
                    closure_tokens.resize(-n_closure);
                    n_closure = llama_tokenize(
                        g_active.vocab, kv_close.c_str(), kv_close.length(),
                        closure_tokens.data(), closure_tokens.size(), false, true);
                }
                if (n_closure > 0) {
                    closure_tokens.resize(n_closure);
                    std::vector<int32_t> inject;
                    inject.reserve(1 + static_cast<size_t>(n_closure));
                    inject.push_back(htp_anchor);
                    for (int c = 0; c < n_closure; ++c) {
                        inject.push_back(static_cast<int32_t>(closure_tokens[c]));
                    }
                    if (static_cast<uint32_t>(htp_pos + static_cast<int32_t>(inject.size())) >= max_seq) {
                        __android_log_print(ANDROID_LOG_INFO, TAG,
                                "LFM3_HTP force-close skipped: max_seq reached at pos=%d", htp_pos);
                        break;
                    }
                    int32_t next_anchor = -1;
                    double inject_ms = 0.0;
                    if (!g_active.lfm3_htp->prefillWithTaps(
                            inject.data(), static_cast<int>(inject.size()), htp_pos, next_anchor, inject_ms)) {
                        __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "LFM3_HTP force-close prefillWithTaps failed at pos=%d", htp_pos);
                        htp_force_close_failed = true;
                        hit_cap = false;
                        return false;
                    }
                    htp_pos += static_cast<int32_t>(inject.size());
                    n_cur += n_closure;
                    note_think(kv_close);
                    if (!env->ExceptionCheck()) {
                        call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
                    }
                    htp_anchor = next_anchor;
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                            "Force-closed thinking into LFM3-HTP (%d tokens, pos=%d, new max_steps=%d)",
                            n_closure, htp_pos, max_steps);
                    if (!keep_going || env->ExceptionCheck()) {
                        hit_cap = false;
                        return false;
                    }
                    if (htp_anchor >= 0 && htp_generated < max_steps && keep_going && !htp_saw_eog) {
                        htp_emit_id(static_cast<llama_token>(htp_anchor));
                    }
                }
            }
            return keep_going && !htp_saw_eog && !htp_force_close_failed;
        };

        auto htp_t0 = std::chrono::steady_clock::now();
        // Emit the first token predicted by prefillWithTaps
        if (htp_anchor >= 0 && htp_generated < max_steps) {
            htp_emit_id(static_cast<llama_token>(htp_anchor));
            call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
            htp_maybe_force_close();
        }

        while (keep_going && !htp_saw_eog && !htp_force_close_failed && htp_generated < max_steps &&
               static_cast<uint32_t>(htp_pos + 32) < max_seq) {
            pause_chat_for_live_asr();
            int32_t out_buf[32];
            int32_t n_acc = 0;
            double d_ms = 0.0, v_ms = 0.0, c_ms = 0.0;
            if (!g_active.lfm3_htp->specStep(
                    htp_anchor,
                    htp_pos,
                    16u,
                    temperature,
                    top_k,
                    htp_rng,
                    out_buf,
                    32,
                    n_acc,
                    d_ms,
                    v_ms,
                    c_ms) || n_acc <= 0) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "LFM3_HTP specStep failed at pos=%d", htp_pos);
                break;
            }
            htp_sum_draft_ms  += d_ms;
            htp_sum_verify_ms += v_ms;
            htp_sum_commit_ms += c_ms;
            htp_rounds++;
            htp_rng ^= static_cast<uint64_t>(htp_rounds) * 0x2545F4914F6CDD1DULL;

            for (int32_t k = 0; k < n_acc && (htp_generated < max_steps || in_thinking) && keep_going && !htp_saw_eog; ++k) {
                if (!htp_emit_id(static_cast<llama_token>(out_buf[k]))) {
                    break;
                }
            }
            if (!env->ExceptionCheck()) {
                call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
            }
            htp_anchor = out_buf[n_acc - 1];
            htp_pos += n_acc;
            if (!htp_maybe_force_close()) {
                break;
            }
        }
        auto htp_t1 = std::chrono::steady_clock::now();
        double htp_wall_s = std::chrono::duration<double>(htp_t1 - htp_t0).count();
        double htp_tps = htp_wall_s > 0.0 ? (static_cast<double>(htp_generated) / htp_wall_s) : 0.0;
        double mean_acc = htp_rounds > 0 ? (static_cast<double>(std::max<int32_t>(0, htp_generated - 1)) / htp_rounds) : 0.0;
        __android_log_print(ANDROID_LOG_INFO, TAG,
                "TEST_ENG_01_6_LFM3_HTP_DONE rounds=%d tokens=%d mean_acc=%.2f draft=%.1fms verify=%.1fms commit=%.1fms tps=%.2f",
                htp_rounds, htp_generated, mean_acc,
                htp_rounds > 0 ? htp_sum_draft_ms / htp_rounds : 0.0,
                htp_rounds > 0 ? htp_sum_verify_ms / htp_rounds : 0.0,
                htp_rounds > 0 ? htp_sum_commit_ms / htp_rounds : 0.0,
                htp_tps);
        g_active.lfm3_htp_pos = htp_pos;
        if (htp_saw_eog || !keep_going) {
            hit_cap = false;
        }
