// Part of llama_engine.cpp generateTokens. #included there so the engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

    g_text_wants.store(true, std::memory_order_release);
    std::shared_lock<std::shared_mutex> weights_lock(g_weights_mutex);
    std::lock_guard<std::mutex> chat_lock(g_chat_mutex);
    struct TextWantsOff {
        ~TextWantsOff() {
            g_text_wants.store(false, std::memory_order_release);
        }
    } text_wants_off;

    const bool has_lfm3_htp =
#ifdef BINDX_LFM3_HTP
        (g_active.lfm3_htp != nullptr && g_active.lfm3_htp->isLoaded());
#else
        false;
#endif
    if (!g_active.model || (!g_active.ctx && !has_lfm3_htp) || !g_active.vocab) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Cannot generate: no active model resident.");
        return JNI_FALSE;
    }
    g_vulkan_fault_this_call = false;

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
    jmethodID audioChunkMethod = turn_method(env, engineClass, "nativeAudioChunk", "([BI)V");
    jmethodID toolMethod = turn_method(env, engineClass, "nativeToolCalls", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(engineClass);

    const char* prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt = prompt_cstr ? prompt_cstr : "";
    if (prompt_cstr) env->ReleaseStringUTFChars(jprompt, prompt_cstr);
    const std::string messages_json = jstr(env, jmessages);
    const std::string tools_json = jstr(env, jtools);
    const bool tools_requested = !tools_json.empty();

    std::string source = prompt;
    // Images first, then speech-in clips, in one bitmap list: libmtmd pairs the n-th marker with the n-th
    // bitmap and reads each as an image or audio by its own type.
    std::unique_ptr<VideoFeed> video_feed;  // declared first: outlives the lazy bitmap that points at it
    std::vector<mtmd::bitmap_ptr> frame_bitmaps;
    std::string media_lead;
    const bool has_images = jframes != nullptr && env->GetArrayLength(jframes) > 0;
    const bool is_video = has_images && jframes_are_video == JNI_TRUE;
    const bool has_audio = jaudio_clips != nullptr && env->GetArrayLength(jaudio_clips) > 0;
    // A tool continuation or audio turn re-prefills the whole prompt. A warm suffix wraps another user turn (with optional new images).
    const bool warm = jwarm_suffix == JNI_TRUE && !tools_requested && !has_audio;
    const bool should_apply = !warm && (japply_chat_template == JNI_TRUE);
    if (has_images || has_audio) {
        if (!ensure_media_locked(has_audio)) return JNI_FALSE;
        std::shared_lock<std::shared_mutex> mtmd_lock(g_mtmd_mutex);
        if (g_active.mtmd == nullptr) return JNI_FALSE;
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
        if (count_marker(source, marker) == 0) {
            if (should_apply) {
                // Attach media markers to the last (current) turn in format_with_template / legacy_apply_template
                // rather than prepending before historical User:/Assistant: turns.
                media_lead = lead;
            } else {
                // A leading "System: ...\n\n" block (EnginePrompt.join) must stay first, or fill_chat_messages
                // no longer sees it and the system prompt is read as user text after the media.
                size_t insert_at = 0;
                if (source.rfind("System: ", 0) == 0) {
                    const size_t sep = source.find("\n\n");
                    if (sep != std::string::npos) insert_at = sep + 2;
                }
                source.insert(insert_at, lead);
            }
        } else {
            media_lead.clear();
        }
        if (has_audio) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_GEMMA_SPEECH_IN_LLAMA clips=%zu images=%zu",
                                audio_count, image_count);
        }
    }

    if (source.empty()) return JNI_TRUE;

    // Set only for a plain-text turn whose draft-mtp speculator is resident. Media stays on llama_decode.
    bool mtp_active = false;
    bool lfm3_htp_active = false;
    int32_t lfm3_htp_anchor = -1;
    int32_t lfm3_htp_pos = 0;
    llama_token mtp_id_last = LLAMA_TOKEN_NULL;
    int mtp_n_past = 0;
    llama_tokens mtp_prompt;
    const bool incoming_known = g_thought_span_known;
    const llama_pos incoming_lo = g_thought_lo;
    const llama_pos incoming_hi = g_thought_hi;
    g_thought_span_known = false;
    g_thought_lo = -1;
    g_thought_hi = -1;

    // Native Mixed is hidden in TTS Options. Putting this voice sentence next to the
    // system prompt was buggy: the selected voice did not stick, and a warm follow-up
    // kept the first sentence. A warm follow-up still does not write the line again.
    std::string tts_line;
    if (jmixed_audio == JNI_TRUE && !warm) {
        const std::string voice = jmixed_voice != nullptr ? jstr(env, jmixed_voice) : std::string();
        tts_line = lfm3_tts_system_line(voice);
        inject_tts_system_line(source, tts_line);
        __android_log_print(ANDROID_LOG_INFO, TAG, "LFM3 mixed voice line: '%s'", tts_line.c_str());
    }

    // Apply chat template if client requested it. A warm suffix skips the prompt
    // render: the template already ran on the first turn, and turn N+1 is not a token prefix.
    // The session still parses generated tokens into the one <think> stream.
    if (g_active.templates && !g_active.template_can_think && max_thought_tokens != 0) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Template does not support thinking; clamping max_thought_tokens %d -> 0", max_thought_tokens);
        max_thought_tokens = 0;
    }
    std::string formatted_prompt;
    std::unique_ptr<common_chat_session> thought_session;
    bool template_closed_thinking = false;
    if (warm) {
        if (!incoming_known) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_MISS thought span unknown");
            return JNI_FALSE;
        }
        // Frame before the KV is touched, so a template that cannot frame leaves the context as it was.
        std::string framed;
        if (!build_warm_turn(source, max_thought_tokens, framed)) return JNI_FALSE;
        llama_memory_t mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
        if (incoming_lo >= 0 && incoming_hi > incoming_lo && mem) {
            ScopedGpuComputeLock gpu(LockRole::Chat);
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
            if (g_active.draft_ctx != nullptr) {
                llama_memory_t draft_mem = llama_get_memory(g_active.draft_ctx);
                if (draft_mem != nullptr && draft_mem != mem) {
                    if (!llama_memory_seq_rm(draft_mem, 0, incoming_lo, incoming_hi) ||
                        !llama_memory_can_shift(draft_mem)) {
                        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_RT_04_6_MISS draft shift failed");
                        return JNI_FALSE;
                    }
                    llama_memory_seq_add(draft_mem, 0, incoming_hi, -1, -span);
                }
            }
        }
        formatted_prompt = std::move(framed);
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_WARM chars=%zu", formatted_prompt.size());
    }
    if (should_apply) {
        FormattedPrompt formatted = format_with_template(source, max_thought_tokens, messages_json, tools_json, tts_line, media_lead);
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
    // A template that already wrote its own end tag gets nothing. A template whose
    // enable_thinking=false render differs from enable_thinking=true (Gemma 4 E2B/E4B stop
    // at <|turn>model) owns that render: an empty <|channel>thought block makes E2B write
    // the chain of thought as the answer (phone 2026-11-12).
    if (!warm && max_thought_tokens == 0 &&
        bindx::prefill_thought_skip(template_closed_thinking, g_active.template_owns_thinking_off)) {
        const std::string skip = thought_skip_suffix(thought_session.get(), formatted_prompt);
        formatted_prompt.append(skip);
        std::string shown = skip;
        for (char& c : shown) {
            if (c == '\n' || c == '\r') c = ' ';
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_THOUGHT_SKIP max_thought_tokens == 0: prefilled '%s' (template markers)", shown.c_str());
    } else if (!warm && max_thought_tokens == 0 && template_closed_thinking) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "max_thought_tokens == 0: template already closed thinking");
    } else if (!warm && max_thought_tokens == 0 && g_active.template_owns_thinking_off) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "max_thought_tokens == 0: template owns thinking-off, no channel prefill");
    }

    int n_tokens = 0;
    int context_base = 0;
    double prefill_ms = 0.0;
    MediaEvalStats media_stats;
    if (!frame_bitmaps.empty()) {
        g_kv_tokens.clear();
        std::shared_lock<std::shared_mutex> mtmd_lock(g_mtmd_mutex);
        if (g_active.mtmd == nullptr) return JNI_FALSE;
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
                               [&](int read) { call_turn_beat(env, thiz, beatMethod, read); },
                               warm, &context_base)) {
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

    // Tool stops are checked on the plain sample loop. MTP would skip that check.
    const bool use_mtp = g_active.spec != nullptr && jmixed_audio != JNI_TRUE && n_tokens > 0 && tools_json.empty();
    size_t lcp_reused = 0;

    // Reuse cached KV prefix when possible on non-warm structured/tool turns; otherwise clear KV.
    if (!warm) {
        ScopedGpuComputeLock gpu(LockRole::Chat);
        llama_memory_t mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
        if (!use_mtp && jmixed_audio != JNI_TRUE && !g_kv_tokens.empty() && mem != nullptr) {
            const size_t max_common = std::min(g_kv_tokens.size(), prompt_tokens.size());
            size_t lcp = 0;
            while (lcp < max_common && g_kv_tokens[lcp] == prompt_tokens[lcp]) {
                ++lcp;
            }
            // Must evaluate at least 1 suffix token so logits are produced for sampling.
            if (lcp == prompt_tokens.size() && lcp > 0) {
                --lcp;
            }
            const llama_pos pos_max = llama_memory_seq_pos_max(mem, 0);
            const bool kv_matches = pos_max + 1 == static_cast<llama_pos>(g_kv_tokens.size());
            if (lcp > 0 && kv_matches && llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
                bool draft_ok = true;
                if (g_active.draft_ctx != nullptr) {
                    llama_memory_t draft_mem = llama_get_memory(g_active.draft_ctx);
                    if (draft_mem != nullptr && draft_mem != mem) {
                        draft_ok = llama_memory_seq_rm(draft_mem, 0, static_cast<llama_pos>(lcp), -1);
                    }
                }
                if (draft_ok) {
                    lcp_reused = lcp;
                    context_base = static_cast<int>(lcp);
                    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_LCP_HIT reused=%zu suffix=%zu total=%d",
                                        lcp_reused, prompt_tokens.size() - lcp_reused, n_tokens);
                }
            }
        }
        if (lcp_reused == 0) {
            g_kv_tokens.clear();
            if (mem) {
                llama_memory_clear(mem, true);
            }
            // Gemma 4 MTP shares the target KV, so the clear above covers it. A separate draft cache is cleared too.
            if (g_active.draft_ctx != nullptr) {
                llama_memory_t draft_mem = llama_get_memory(g_active.draft_ctx);
                if (draft_mem != nullptr && draft_mem != mem) {
                    llama_memory_clear(draft_mem, true);
                }
            }
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_PREFILL");
        }
    } else {
        g_kv_tokens.clear();
        llama_memory_t mem = g_active.ctx ? llama_get_memory(g_active.ctx) : nullptr;
        if (mem) {
            llama_pos pos = llama_memory_seq_pos_max(mem, 0);
            if (pos >= 0) context_base = static_cast<int>(pos) + 1;
        }
    }

    // Process prompt in batches. draft-mtp holds the last prompt token out of the KV until the first verify.
    auto t_prefill_start = std::chrono::steady_clock::now();
    int evaluated = n_tokens;
#ifdef BINDX_LFM3_HTP
    if (g_active.lfm3_htp != nullptr && g_active.lfm3_htp->isLoaded() &&
        jmixed_audio != JNI_TRUE && n_tokens > 0) {
        int32_t start_p = 0;
        const int32_t * prefill_ptr = prompt_tokens.data();
        int32_t prefill_len = n_tokens;
        if (warm) {
            start_p = g_active.lfm3_htp_pos;
        } else {
            const int reused = g_active.lfm3_htp->matchResidentPrefix(prompt_tokens.data(), n_tokens);
            if (reused > 0) {
                start_p = reused;
                prefill_ptr = prompt_tokens.data() + reused;
                prefill_len = n_tokens - reused;
                __android_log_print(ANDROID_LOG_INFO, TAG,
                        "LFM3_HTP prefix reuse: skipped=%d/%d tokens, prefilling=%d",
                        reused, n_tokens, prefill_len);
            }
        }
        if (static_cast<uint32_t>(start_p + prefill_len + 64) < g_active.lfm3_htp->maxSeqLen()) {
            if (start_p == 0) {
                g_active.lfm3_htp->resetState();
                g_active.lfm3_htp_pos = 0;
            }
            double htp_pre_ms = 0.0;
            if (g_active.lfm3_htp->prefillWithTaps(prefill_ptr, prefill_len, start_p, lfm3_htp_anchor, htp_pre_ms)) {
                lfm3_htp_active = true;
                lfm3_htp_pos = start_p + prefill_len;
                g_active.lfm3_htp_pos = lfm3_htp_pos;
                evaluated = prefill_len;
                context_base = warm ? start_p : 0;
                call_turn_beat(env, thiz, beatMethod, lfm3_htp_pos);
            } else {
                __android_log_print(ANDROID_LOG_WARN, TAG, "LFM3_HTP prefillWithTaps failed; releasing VTCM and falling back");
                g_active.lfm3_htp->resetState();
                g_active.lfm3_htp_pos = 0;
            }
        } else {
            // Context exceeds dedicated HTP window: release VTCM cleanly before llama_decode fallback.
            g_active.lfm3_htp->resetState();
            g_active.lfm3_htp_pos = 0;
        }
    }
    if (lfm3_htp_active) {
        // Prefill already completed on Hexagon HTP0 with target taps injected into DFlash2.
    } else
#endif
    if (!ensure_llama_ctx_locked()) {
        return JNI_FALSE;
    } else if (use_mtp) {
        mtp_id_last = prompt_tokens.back();
        mtp_prompt.assign(prompt_tokens.begin(), prompt_tokens.end() - 1);
        mtp_n_past = context_base + n_tokens - 1;
        evaluated = static_cast<int>(mtp_prompt.size());
        common_batch prefill(g_active.ctx);
        const int n_batch = g_active.n_batch > 0 ? g_active.n_batch : 512;
        for (int i = 0; i < evaluated; i += n_batch) {
            pause_chat_for_live_asr();
            const int chunk_size = std::min(n_batch, evaluated - i);
            prefill.clear();
            for (int j = 0; j < chunk_size; ++j) {
                prefill.add(mtp_prompt[i + j], context_base + i + j, 0, false);
            }
            if (call_or_gpu_fault("mtp_prefill", [&] {
                    ScopedGpuComputeLock gpu(LockRole::Chat);
                    return llama_process(g_active.ctx, LLAMA_PROCESS_TYPE_DECODE, prefill.get());
                }) != 0) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP prefill llama_process failed");
                    return JNI_FALSE;
                }
                if (!common_speculative_process(g_active.spec, prefill)) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP prefill common_speculative_process failed");
                    return JNI_FALSE;
                }
            call_turn_beat(env, thiz, beatMethod, context_base + i + chunk_size);
        }
        common_speculative_begin(g_active.spec, 0, mtp_prompt);
        mtp_active = true;
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_ENG_01_6_MTP prefill held=%d n_past=%d", evaluated, mtp_n_past);
    } else {
        const int suffix_len = n_tokens - static_cast<int>(lcp_reused);
        const int n_batch = g_active.n_batch > 0 ? g_active.n_batch : 512;
        for (int i = 0; i < suffix_len; i += n_batch) {
            pause_chat_for_live_asr();
            int chunk_size = std::min(n_batch, suffix_len - i);
            llama_batch batch = llama_batch_get_one(prompt_tokens.data() + lcp_reused + i, chunk_size);
            if (call_or_gpu_fault("prefill", [&] {
                    ScopedGpuComputeLock gpu(LockRole::Chat);
                    return llama_decode(g_active.ctx, batch);
                }) != 0) {
                    g_kv_tokens.clear();
                    __android_log_print(ANDROID_LOG_ERROR, TAG, "llama_decode failed on prompt chunk");
                    return JNI_FALSE;
                }
            call_turn_beat(env, thiz, beatMethod, context_base + i + chunk_size);
        }
        n_tokens = suffix_len;
        evaluated = suffix_len;
        if (!warm && jmixed_audio != JNI_TRUE) {
            g_kv_tokens = prompt_tokens;
        }
    }
    auto t_prefill_end = std::chrono::steady_clock::now();
    prefill_ms = std::chrono::duration<double, std::milli>(t_prefill_end - t_prefill_start).count();
    double prefill_tps = prefill_ms > 0 ? (evaluated / (prefill_ms / 1000.0)) : 0.0;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Prompt prefill: %d tokens evaluated in %.1f ms (%.1f tok/s)",
                        evaluated, prefill_ms, prefill_tps);
    }

    const jlong published_prefill_ms = static_cast<jlong>(std::llround(prefill_ms));
    if (n_tokens > 0 || published_prefill_ms > 0) {
        call_turn_prefill(env, thiz, prefillMethod, n_tokens, published_prefill_ms);
    }
