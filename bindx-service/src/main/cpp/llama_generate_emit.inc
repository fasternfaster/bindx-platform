// Part of llama_engine.cpp generateTokens. #included there so the engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

    // Flush any remaining buffered bytes at generation completion (if not cancelled by client)
    if (keep_going && !utf8_stream_buf.empty() && !env->ExceptionCheck()) {
        size_t incomplete = get_trailing_incomplete_utf8_bytes(utf8_stream_buf.text);
        if (incomplete > 0) {
            utf8_stream_buf.truncate(utf8_stream_buf.size() - incomplete);
            utf8_stream_buf.append("\xEF\xBF\xBD", LLAMA_TOKEN_NULL);
        }
        if (!utf8_stream_buf.empty()) {
            common_chat_input pending = std::move(utf8_stream_buf);
            utf8_stream_buf = common_chat_input();
            std::string client = standardizer.active() ? standardizer.push(pending) : pending.text;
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

    if (mixed_audio_active && mixed_gen.valid()) {
        mixed_gen.flush();
        pull_mixed_audio();
        llama_set_embeddings(g_active.ctx, false);
    }

    // <|mixed_start|>, the other mixed markers, and audio embeddings share the chat sequence.
    // Drop them before the next warm turn, or a follow-up speaks the previous session.
    if (mixed_kv_unsafe) {
        g_kv_tokens.clear();
        mixed_span_invalid = true;
        __android_log_print(ANDROID_LOG_WARN, TAG, "LFM3 mixed KV left in place; next turn prefills clean");
    } else if (!mixed_drop.empty()) {
        g_kv_tokens.clear();
        llama_memory_t mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
        bool excised = mem != nullptr && llama_memory_can_shift(mem);
        if (excised) {
            ScopedGpuComputeLock gpu(LockRole::Chat);
            std::sort(mixed_drop.begin(), mixed_drop.end());
            mixed_drop.erase(std::unique(mixed_drop.begin(), mixed_drop.end()), mixed_drop.end());
            for (auto it = mixed_drop.rbegin(); it != mixed_drop.rend(); ++it) {
                const llama_pos p = *it;
                if (!llama_memory_seq_rm(mem, 0, p, p + 1)) {
                    excised = false;
                    break;
                }
                llama_memory_seq_add(mem, 0, p + 1, -1, -1);
            }
        }
        if (!excised) {
            mixed_span_invalid = true;
            __android_log_print(ANDROID_LOG_WARN, TAG, "LFM3 mixed KV excision failed; next turn prefills clean");
        } else {
            if (think_lo >= 0 && think_hi > think_lo) {
                bool inside = false;
                llama_pos below_lo = 0;
                llama_pos below_hi = 0;
                for (llama_pos p : mixed_drop) {
                    if (p >= think_lo && p < think_hi) inside = true;
                    if (p < think_lo) below_lo++;
                    if (p < think_hi) below_hi++;
                }
                if (inside) {
                    mixed_span_invalid = true;
                } else {
                    think_lo -= below_lo;
                    think_hi -= below_hi;
                }
            }
            const llama_pos end = llama_memory_seq_pos_max(mem, 0);
            n_cur = end >= 0 ? static_cast<int>(end) + 1 - context_base : 0;
            __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3 mixed KV excised drops=%zu n_cur=%d", mixed_drop.size(), n_cur);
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
    const size_t last_think_open = formatted_prompt.rfind("<think>");
    const size_t last_think_close = formatted_prompt.rfind("</think>");
    const bool prompt_think = last_think_open != std::string::npos &&
        (last_think_close == std::string::npos || last_think_open > last_think_close) &&
        (formatted_prompt.size() - last_think_open <= 32);
    if (mixed_span_invalid || prompt_think || (saw_think_open && !saw_think_close)) {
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
                        g_active.ctx ? (int)llama_n_ctx(g_active.ctx) : (int)g_active.ctx_params.n_ctx,
                        warm ? 1 : 0, frame_bitmaps.empty() ? 0 : 1,
                        (hit_cap || thought_cut_by_max_tokens) ? "LENGTH" : "STOP");
    if (tools_requested) {
        const std::string calls = standardizer.toolCallsJson();
        if (!calls.empty()) {
            call_tool_calls(env, thiz, toolMethod, calls);
        } else if (gen_tokens > 0 && !logged_client) {
            std::string raw = standardizer.rawFed();
            if (raw.size() > 240) raw.resize(240);
            for (char& c : raw) {
                if (c == '\n' || c == '\r') c = ' ';
            }
            __android_log_print(ANDROID_LOG_WARN, TAG,
                    "Empty client output with tools_requested=1 after %d tokens; raw='%s'",
                    gen_tokens, raw.c_str());
        }
    } else if (gen_tokens > 0 && !logged_client && thought_session) {
        std::string raw = standardizer.rawFed();
        if (raw.size() > 240) raw.resize(240);
        for (char& c : raw) {
            if (c == '\n' || c == '\r') c = ' ';
        }
        __android_log_print(ANDROID_LOG_WARN, TAG,
                "Empty client output after %d tokens; raw='%s'",
                gen_tokens, raw.c_str());
    }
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
    if (g_vulkan_fault_this_call) {
        g_kv_tokens.clear();
        __android_log_print(ANDROID_LOG_ERROR, TAG, "GPU_FAULT generate aborted; caller reloads without Vulkan");
        return JNI_FALSE;
    }
    return JNI_TRUE;
