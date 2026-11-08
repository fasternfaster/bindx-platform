// Part of llama_engine.cpp generateTokens. #included there so the engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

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

    if (mixed_audio_active && mixed_gen.valid()) {
        mixed_gen.flush();
        pull_mixed_audio();
        llama_set_embeddings(g_active.ctx, false);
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
