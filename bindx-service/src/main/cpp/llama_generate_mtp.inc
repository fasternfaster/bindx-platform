// Plain-text draft-mtp loop for generateTokens. Included only when mtp_active.
// Position accounting follows llama.cpp examples/speculative-simple: the bonus token
// stays out of the KV until the next verify, or until this turn holds it on the way out.
// A thinking-budget close commits the whole verify batch first (at most n_max extra
// thought tokens), then writes the close tag. The last close token is the next id_last.

        llama_tokens prompt_tgt = mtp_prompt;
        llama_token id_last = mtp_id_last;
        llama_pos n_past = mtp_n_past;
        int generated = 0;
        int n_drafted = 0;
        int n_accepted = 0;
        int n_rounds = 0;
        double ms_draft = 0.0;
        double ms_verify = 0.0;
        double ms_inject = 0.0;
        bool saw_eog = false;
        bool stop_failed = false;
        bool id_last_in_kv = false;

        auto drop_tail = [&](llama_pos from) -> bool {
            ScopedGpuComputeLock gpu(LockRole::Chat);
            llama_memory_t mem = llama_get_memory(g_active.ctx);
            if (mem == nullptr || !llama_memory_seq_rm(mem, 0, from, -1)) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP seq_rm failed at pos %d", (int) from);
                return false;
            }
            if (g_active.draft_ctx != nullptr) {
                llama_memory_t draft_mem = llama_get_memory(g_active.draft_ctx);
                if (draft_mem != nullptr && draft_mem != mem && !llama_memory_seq_rm(draft_mem, 0, from, -1)) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft seq_rm failed at pos %d", (int) from);
                    return false;
                }
            }
            return true;
        };

        // Writes id into the KV at n_past and advances the speculator. Does not sample or sampler-accept.
        auto decode_hold = [&](llama_token id) -> bool {
            ScopedGpuComputeLock gpu(LockRole::Chat);
            common_batch held(g_active.ctx);
            held.add(id, n_past, 0, true);
            if (llama_process(g_active.ctx, LLAMA_PROCESS_TYPE_DECODE, held.get()) != 0) return false;
            if (!common_speculative_process(g_active.spec, held)) return false;
            common_speculative_accept(g_active.spec, 0, 0);
            prompt_tgt.push_back(id);
            n_past++;
            return true;
        };

        auto emit_id = [&](llama_token id) -> bool {
            std::string piece_str = common_token_to_piece(g_active.vocab, id, render_special);
            if (generated == 0) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "First generated token: id=%d piece='%s'", (int) id, piece_str.c_str());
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
                        if (!keep_going && !env->ExceptionCheck()) {
                            __android_log_print(ANDROID_LOG_INFO, TAG, "Generation cancelled by client");
                        }
                        n_cur++;
                        generated++;
                        return false;
                    }
                }
            }
            if (in_thinking) thought_tokens++;
            if (!thought_session && piece_str.find("</think>") != std::string::npos) {
                in_thinking = false;
            }
            note_think(piece_str);
            n_cur++;
            generated++;
            record_token_interval();
            call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
            return keep_going;
        };

        while (generated < max_steps && keep_going && !saw_eog && !stop_failed) {
            if (pause_chat_for_live_asr(&dual_yield_count)) t_prev_token = phase_clock::now();
            if (pause_chat_for_speech_pace(&dual_yield_count)) t_prev_token = phase_clock::now();
            if (n_past >= (llama_pos) llama_n_ctx(g_active.ctx)) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "MTP stopped: context full at n_past=%d", (int) n_past);
                break;
            }

            int n_draft_max = (int) llama_n_ctx(g_active.ctx) - (int) n_past - 2;
            int room = max_steps - generated - 1;
            if (room < 0) room = 0;
            if (n_draft_max > room) n_draft_max = room;
            if (n_draft_max < 0) n_draft_max = 0;

            llama_tokens draft;
            if (n_draft_max > 0) {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                common_speculative_draft_params& slot = common_speculative_get_draft_params(g_active.spec, 0);
                slot.drafting = true;
                slot.n_max = n_draft_max;
                slot.pos0 = n_past;
                slot.id_last = id_last;
                slot.prompt = &prompt_tgt;
                slot.result = &draft;
                slot.result_q = nullptr;
                const auto t_d0 = phase_clock::now();
                common_speculative_draft(g_active.spec);
                ms_draft += ms_since(t_d0);
                if ((int) draft.size() > n_draft_max) draft.resize(n_draft_max);
            }
            n_rounds++;

            const llama_pos start = n_past;
            // Gemma 4 drafts every candidate at pos0. Drop that cell before the target writes the real tokens.
            if (!drop_tail(start)) {
                stop_failed = true;
                hit_cap = false;
                break;
            }

            common_batch batch(g_active.ctx);
            batch.add(id_last, start, 0, true);
            for (size_t i = 0; i < draft.size(); ++i) {
                batch.add(draft[i], start + 1 + (llama_pos) i, 0, true);
            }
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                const auto t_v0 = phase_clock::now();
                if (llama_process(g_active.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP verify llama_process failed");
                    stop_failed = true;
                    hit_cap = false;
                    break;
                }
                ms_verify += ms_since(t_v0);
                const auto t_i0 = phase_clock::now();
                if (!common_speculative_process(g_active.spec, batch)) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP verify common_speculative_process failed");
                    stop_failed = true;
                    hit_cap = false;
                    break;
                }
                ms_inject += ms_since(t_i0);
            }

            llama_tokens ids;
            ids.reserve(draft.size() + 1);
            size_t di = 0;
            for (; di < draft.size(); ++di) {
                const llama_token id = llama_sampler_sample(smpl, g_active.ctx, (int32_t) di);
                llama_sampler_accept(smpl, id);
                ids.push_back(id);
                if (draft[di] != id || (llama_vocab_is_eog(g_active.vocab, id) && di + 1 < draft.size())) {
                    break;
                }
            }
            if (di == draft.size()) {
                const llama_token id = llama_sampler_sample(smpl, g_active.ctx, (int32_t) di);
                llama_sampler_accept(smpl, id);
                ids.push_back(id);
            }
            if (ids.empty()) {
                stop_failed = true;
                hit_cap = false;
                break;
            }

            common_speculative_accept(g_active.spec, 0, (uint16_t) (ids.size() - 1));
            n_past = start + (llama_pos) ids.size();
            n_drafted += (int) draft.size();
            n_accepted += (int) ids.size() - 1;
            if (!drop_tail(n_past)) {
                stop_failed = true;
                hit_cap = false;
                break;
            }

            for (size_t i = 0; i < ids.size(); ++i) {
                prompt_tgt.push_back(id_last);
                id_last = ids[i];
                const bool bonus = i + 1 == ids.size();
                if (llama_vocab_is_eog(g_active.vocab, id_last)) {
                    saw_eog = true;
                    hit_cap = false;
                    id_last_in_kv = false;
                    break;
                }
                if (!emit_id(id_last)) {
                    hit_cap = false;
                    id_last_in_kv = !bonus;
                    break;
                }
                id_last_in_kv = !bonus;
            }
            if (saw_eog || !keep_going || stop_failed) break;

            const bool thought_budget_reached = in_thinking && (thought_room_closed || (max_thought_tokens >= 0 && thought_tokens >= max_thought_tokens));
            const bool max_tokens_hit_in_thought = in_thinking && generated >= max_steps;
            if (thought_budget_reached || max_tokens_hit_in_thought) {
                if (max_tokens_hit_in_thought && !thought_budget_reached) {
                    thought_cut_by_max_tokens = true;
                    __android_log_print(ANDROID_LOG_INFO, TAG, "Max tokens reached during thinking. Force-closing thinking with 512 token answer allowance.");
                } else {
                    __android_log_print(ANDROID_LOG_INFO, TAG, "Thought budget reached (%d >= %d). Force-closing thinking block.", thought_tokens, max_thought_tokens);
                }
                in_thinking = false;
                raw_in_thinking = false;
                if (max_thought_tokens != 0 || max_tokens_hit_in_thought) {
                    max_steps = std::max(max_steps, generated + 512);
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
                    // The bonus that crossed the budget is not in the KV yet. Commit it, then every close
                    // token except the last. The last stays id_last so the next verify samples the answer from it.
                    if (!decode_hold(id_last)) {
                        stop_failed = true;
                        hit_cap = false;
                        break;
                    }
                    for (int c = 0; c < n_closure - 1; ++c) {
                        llama_sampler_accept(smpl, closure_tokens[c]);
                        if (!decode_hold(closure_tokens[c])) {
                            stop_failed = true;
                            hit_cap = false;
                            break;
                        }
                        n_cur++;
                    }
                    if (stop_failed) break;
                    const llama_token last_close = closure_tokens[n_closure - 1];
                    llama_sampler_accept(smpl, last_close);
                    id_last = last_close;
                    id_last_in_kv = false;
                    n_cur++;
                    const llama_pos think_hi_before = think_hi;
                    note_think(kv_close);
                    // note_think reads the last KV cell. The pending close token occupies n_past, so the span ends after it.
                    if (think_hi != think_hi_before) think_hi = n_past + 1;
                    if (!env->ExceptionCheck()) call_turn_beat(env, thiz, beatMethod, context_base + n_cur);
                }
                __android_log_print(ANDROID_LOG_INFO, TAG, "Force-closed thinking into KV (%d tokens, new max_steps=%d)", n_closure, max_steps);
                if (!keep_going || env->ExceptionCheck()) {
                    hit_cap = false;
                    break;
                }
            }
        }

        // Cap, cancel, or a one-token prompt leaves the last content token out of the KV. EOG stays out.
        if (!stop_failed && !saw_eog && !id_last_in_kv && id_last != LLAMA_TOKEN_NULL) {
            if (n_past >= (llama_pos) llama_n_ctx(g_active.ctx)) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "MTP hold skipped: context full at n_past=%d", (int) n_past);
            } else if (!decode_hold(id_last)) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP hold of the last token failed");
                hit_cap = false;
            }
        }
        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "TEST_ENG_01_6_MTP drafted=%d accepted=%d generated=%d rounds=%d draft_ms=%.1f verify_ms=%.1f inject_ms=%.1f",
                            n_drafted, n_accepted, generated, n_rounds, ms_draft, ms_verify, ms_inject);
