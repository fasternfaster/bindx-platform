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
            if (n_cur == 0) {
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
                    if (thought_session) in_thinking = standardizer.thinking();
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
            call_turn_beat(env, thiz, beatMethod, context_base + htp_generated);
            return keep_going;
        };

        auto htp_t0 = std::chrono::steady_clock::now();
        // Emit the first token predicted by prefillWithTaps
        if (htp_anchor >= 0 && htp_generated < max_tokens) {
            htp_emit_id(static_cast<llama_token>(htp_anchor));
        }

        const uint32_t max_seq = g_active.lfm3_htp->maxSeqLen();
        while (keep_going && !htp_saw_eog && htp_generated < max_tokens &&
               static_cast<uint32_t>(htp_pos + 32) < max_seq) {
            pause_chat_for_live_asr();
            int32_t out_buf[32];
            int32_t n_acc = 0;
            double d_ms = 0.0, v_ms = 0.0, c_ms = 0.0;
            if (!g_active.lfm3_htp->specStep(
                    htp_anchor,
                    htp_pos,
                    24u,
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

            for (int32_t k = 0; k < n_acc && htp_generated < max_tokens && keep_going && !htp_saw_eog; ++k) {
                if (!htp_emit_id(static_cast<llama_token>(out_buf[k]))) {
                    break;
                }
            }
            htp_anchor = out_buf[n_acc - 1];
            htp_pos += n_acc;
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
