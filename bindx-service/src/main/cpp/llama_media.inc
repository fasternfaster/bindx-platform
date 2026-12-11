// Image, video and audio bitmaps, media prompt evaluation and loadModelFromFd.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

// Lane 3 pixels are tightly packed RGBA_8888. libmtmd wants RGB, and it copies
// that buffer into the bitmap, so the mapped SharedMemory is only read here.
static mtmd::bitmap_ptr bitmap_from_rgba(JNIEnv* env, jobject jframe, jint width, jint height) {
    mtmd::bitmap_ptr empty(nullptr);
    static constexpr jint kMaxFrameEdge = 16384;
    static constexpr int64_t kMaxFramePixels = 16777216LL; // 4096x4096 (~16.78 MP)
    if (width <= 0 || height <= 0 || width > kMaxFrameEdge || height > kMaxFrameEdge ||
        static_cast<int64_t>(width) * static_cast<int64_t>(height) > kMaxFramePixels) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL size %dx%d", (int)width, (int)height);
        return empty;
    }
    void* address = env->GetDirectBufferAddress(jframe);
    if (address == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame is not a direct buffer");
        return empty;
    }
    jclass bufferClass = env->FindClass("java/nio/Buffer");
    if (bufferClass == nullptr) {
        env->ExceptionClear();
        return empty;
    }
    jmethodID positionId = env->GetMethodID(bufferClass, "position", "()I");
    jmethodID limitId = env->GetMethodID(bufferClass, "limit", "()I");
    if (positionId == nullptr || limitId == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(bufferClass);
        return empty;
    }
    jint position = env->CallIntMethod(jframe, positionId);
    jint limit = env->CallIntMethod(jframe, limitId);
    env->DeleteLocalRef(bufferClass);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return empty;
    }
    if (position < 0 || limit < position) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL truncated frame");
        return empty;
    }
    const size_t len = (size_t)(limit - position);
    const unsigned char* data = static_cast<const unsigned char*>(address) + position;

    // Auto-detect compressed image format (JPEG magic: 0xFF 0xD8 0xFF)
    if (len >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF) {
        auto wrapper = mtmd_helper_bitmap_init_from_buf(
            g_active.mtmd,
            data,
            len,
            false,
            mtmd_helper_init_opt_default()
        );
        if (wrapper.bitmap == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL jpeg decode");
            return empty;
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_INGEST_JPEG %zu bytes", len);
        return mtmd::bitmap_ptr(wrapper.bitmap);
    }

    const size_t pixels = (size_t)width * (size_t)height;
    const size_t need = pixels * 4;
    if (len < need) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL truncated frame");
        return empty;
    }
    const unsigned char* rgba = data;
    std::vector<unsigned char> rgb(pixels * 3);
    for (size_t i = 0; i < pixels; ++i) {
        rgb[i * 3] = rgba[i * 4];
        rgb[i * 3 + 1] = rgba[i * 4 + 1];
        rgb[i * 3 + 2] = rgba[i * 4 + 2];
    }
    mtmd_bitmap* raw = mtmd_bitmap_init((uint32_t)width, (uint32_t)height, rgb.data());
    if (raw == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL bitmap init");
        return empty;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_INGEST %dx%d", (int)width, (int)height);
    return mtmd::bitmap_ptr(raw);
}

// Decodes every Lane 3 frame of the turn, in order. Fails the whole turn if any one frame is bad:
// a vision turn never runs with fewer images than the user attached.
static bool bitmaps_from_frames(
    JNIEnv* env,
    jobjectArray jframes,
    jintArray jwidths,
    jintArray jheights,
    std::vector<mtmd::bitmap_ptr>* out
) {
    const jsize count = env->GetArrayLength(jframes);
    if (count <= 0 || env->GetArrayLength(jwidths) != count || env->GetArrayLength(jheights) != count) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame arrays (%d)", (int)count);
        return false;
    }
    std::vector<jint> widths((size_t)count);
    std::vector<jint> heights((size_t)count);
    env->GetIntArrayRegion(jwidths, 0, count, widths.data());
    env->GetIntArrayRegion(jheights, 0, count, heights.data());
    for (jsize i = 0; i < count; ++i) {
        jobject frame = env->GetObjectArrayElement(jframes, i);
        if (frame == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL null frame %d", (int)i);
            return false;
        }
        mtmd::bitmap_ptr bitmap = bitmap_from_rgba(env, frame, widths[(size_t)i], heights[(size_t)i]);
        env->DeleteLocalRef(frame);
        if (!bitmap) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL frame %d of %d", (int)i, (int)count);
            return false;
        }
        out->push_back(std::move(bitmap));
    }
    return true;
}

// LFM3 video (VL / Omni): the frames of one clip, sampled at kVideoFps in playback order. libmtmd gets them as
// one lazy bitmap marked is_video, so it wraps the clip in the model's video begin/end tokens and merges each
// pair of frames (temporal patch 2). A "<X.X seconds>" stamp, the pair's midpoint as Lfm3VlVideoProcessor and
// mtmd-helper write it, leads every pair. The feed owns each frame until libmtmd takes it.
static constexpr float kVideoFps = 2.0f;
static constexpr size_t kVideoGroup = 2;

struct VideoFeed {
    std::vector<mtmd_bitmap*> frames;
    size_t next = 0;
    bool stamp_due = true;
    ~VideoFeed() {
        for (size_t i = next; i < frames.size(); ++i) mtmd_bitmap_free(frames[i]);
    }
};

static int video_feed_next(size_t /*chunk_idx*/, void* user_data, mtmd_bitmap** out_bitmap, char** out_text) {
    auto* feed = static_cast<VideoFeed*>(user_data);
    if (feed->next >= feed->frames.size()) return -1;
    if (feed->next % kVideoGroup == 0 && feed->stamp_due) {
        feed->stamp_due = false;
        char stamp[64];
        const double seconds = ((double)feed->next + 0.5 * (double)(kVideoGroup - 1)) / (double)kVideoFps;
        snprintf(stamp, sizeof(stamp), "<%.1f seconds>", seconds);
        *out_text = strdup(stamp);  // libmtmd frees it with free()
        return *out_text ? 0 : -2;
    }
    *out_bitmap = feed->frames[feed->next++];
    feed->stamp_due = true;
    return 0;
}

// Turns the decoded frames of a video turn into the one lazy video bitmap. Fails the turn (no fallback to
// separate images) when the projector has no video path or the frames differ in size.
static bool wrap_video_frames(std::vector<mtmd::bitmap_ptr>* bitmaps, std::unique_ptr<VideoFeed>* feed_out) {
    if (bitmaps->empty()) return false;
    const uint32_t nx = mtmd_bitmap_get_nx((*bitmaps)[0].get());
    const uint32_t ny = mtmd_bitmap_get_ny((*bitmaps)[0].get());
    for (size_t i = 1; i < bitmaps->size(); ++i) {
        if (mtmd_bitmap_get_nx((*bitmaps)[i].get()) != nx || mtmd_bitmap_get_ny((*bitmaps)[i].get()) != ny) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_VIDEO_FAIL frame %zu is %ux%u, frame 0 is %ux%u",
                                i, mtmd_bitmap_get_nx((*bitmaps)[i].get()), mtmd_bitmap_get_ny((*bitmaps)[i].get()), nx, ny);
            return false;
        }
    }
    const mtmd_video_config cfg = mtmd_get_video_config(g_active.mtmd, (int32_t)nx, (int32_t)ny,
                                                        (int32_t)bitmaps->size(), kVideoFps);
    if (cfg.tmpl != MTMD_VIDEO_TEMPLATE_LFM3 && cfg.tmpl != MTMD_VIDEO_TEMPLATE_LFM3_OMNI) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_LFM3_VIDEO_FAIL the loaded projector has no video path");
        return false;
    }
    auto feed = std::make_unique<VideoFeed>();
    for (auto& bitmap : *bitmaps) {
        mtmd_bitmap_set_mergeable(bitmap.get(), true);
        mtmd_bitmap_set_is_video(bitmap.get(), true);
        feed->frames.push_back(bitmap.release());
    }
    bitmaps->clear();
    // A short last pair repeats its last frame, as mtmd-helper does.
    const bool padded = feed->frames.size() % kVideoGroup != 0;
    if (padded) {
        mtmd_bitmap* pad = mtmd_bitmap_init(nx, ny, mtmd_bitmap_get_data(feed->frames.back()));
        if (pad == nullptr) return false;
        mtmd_bitmap_set_mergeable(pad, true);
        mtmd_bitmap_set_is_video(pad, true);
        feed->frames.push_back(pad);
    }
    mtmd_bitmap* lazy = mtmd_bitmap_init_lazy(g_active.mtmd, "bindx-video", feed.get(), video_feed_next);
    if (lazy == nullptr) return false;
    mtmd_bitmap_set_is_video(lazy, true);
    bitmaps->emplace_back(lazy);
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "TEST_LFM3_VIDEO frames=%zu padded=%d size=%ux%u tmpl=%s fps=%.1f model_frame=%dx%d",
                        feed->frames.size(), padded ? 1 : 0, nx, ny,
                        cfg.tmpl == MTMD_VIDEO_TEMPLATE_LFM3_OMNI ? "LFM3_OMNI" : "LFM3", (double)kVideoFps,
                        (int)cfg.frame_width, (int)cfg.frame_height);
    *feed_out = std::move(feed);
    return true;
}

// Speech-in clips: direct buffers of 16 kHz mono float32 (little-endian, the arm64 byte order), at most
// 30 s each. libmtmd copies the samples into each bitmap, so the mapped regions are only read here.
static constexpr jint kMaxAudioSamples = 16000 * 30;

static bool bitmaps_from_audio(
    JNIEnv* env,
    jobjectArray jclips,
    jintArray jcounts,
    std::vector<mtmd::bitmap_ptr>* out
) {
    const jsize count = env->GetArrayLength(jclips);
    if (count <= 0 || jcounts == nullptr || env->GetArrayLength(jcounts) != count) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip arrays (%d)", (int)count);
        return false;
    }
    std::vector<jint> counts((size_t)count);
    env->GetIntArrayRegion(jcounts, 0, count, counts.data());
    for (jsize i = 0; i < count; ++i) {
        const jint n = counts[(size_t)i];
        if (n <= 0 || n > kMaxAudioSamples) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d has %d samples", (int)i, (int)n);
            return false;
        }
        jobject clip = env->GetObjectArrayElement(jclips, i);
        if (clip == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL null clip %d", (int)i);
            return false;
        }
        void* address = env->GetDirectBufferAddress(clip);
        const jlong capacity = env->GetDirectBufferCapacity(clip);
        env->DeleteLocalRef(clip);
        if (address == nullptr || capacity < (jlong)n * 4) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d is not a direct buffer of %d floats",
                                (int)i, (int)n);
            return false;
        }
        mtmd::bitmap_ptr bitmap(mtmd_bitmap_init_from_audio((size_t)n, static_cast<const float*>(address)));
        if (!bitmap) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL clip %d of %d", (int)i, (int)count);
            return false;
        }
        out->push_back(std::move(bitmap));
    }
    return true;
}

static size_t count_marker(const std::string& text, const std::string& marker) {
    size_t count = 0;
    for (size_t pos = 0; (pos = text.find(marker, pos)) != std::string::npos; pos += marker.size()) {
        count++;
    }
    return count;
}

// One marker per image, in order. libmtmd pairs the n-th marker with the n-th bitmap.
// on_progress gets the number of prompt tokens read so far after every chunk, so the context gauge moves while a
// long prompt is still being read.
// What eval_media_prompt could time apart inside one read. preprocess_ms (resize, patchify) and encode_ms (vision
// encoder) are parts of the prefill wall time the caller measures, never added to it.
struct MediaEvalStats {
    int image_count = 0;
    int image_tokens = 0;
    int audio_count = 0;
    int audio_tokens = 0;
    double audio_encode_ms = 0.0;
    double preprocess_ms = 0.0;
    double encode_ms = 0.0;
};

static bool eval_media_prompt(const std::string& formatted, const std::vector<mtmd::bitmap_ptr>& bitmaps, int* n_tokens_out,
                              MediaEvalStats* media_out, const std::function<void(int)>& on_progress,
                              bool warm_append = false, int* context_base_out = nullptr) {
    const char* marker_c = mtmd_get_marker(g_active.mtmd);
    if (marker_c == nullptr || marker_c[0] == '\0') {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL empty media marker");
        return false;
    }
    const std::string marker(marker_c);
    const size_t count = count_marker(formatted, marker);
    if (count != bitmaps.size()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL marker count %zu for %zu images", count, bitmaps.size());
        return false;
    }

    mtmd::input_chunks_ptr chunks(mtmd_input_chunks_init());
    if (!chunks) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL chunks init");
        return false;
    }
    mtmd_input_text text;
    text.text = formatted.c_str();
    text.text_len = formatted.size();
    text.add_special = !warm_append;
    text.parse_special = true;
    std::vector<const mtmd_bitmap*> views;
    views.reserve(bitmaps.size());
    for (const auto& bitmap : bitmaps) views.push_back(bitmap.get());
    const auto t_tokenize_start = phase_clock::now();
    int32_t tres = mtmd_tokenize(g_active.mtmd, chunks.get(), &text, views.data(), views.size());
    // Includes the CPU image preprocess (resize / patchify) for every bitmap.
    const double preprocess_ms = ms_since(t_tokenize_start);
    log_phase("mm_tokenize", preprocess_ms);
    if (tres != 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL tokenize %d", (int)tres);
        return false;
    }

    llama_pos new_n_past = 0;
    {
        ScopedGpuComputeLock gpu(LockRole::Chat);
        llama_memory_t mem = llama_get_memory(g_active.ctx);
        if (warm_append) {
            if (mem) {
                llama_pos pos = llama_memory_seq_pos_max(mem, 0);
                if (pos >= 0) new_n_past = pos + 1;
            }
            if (context_base_out != nullptr) *context_base_out = static_cast<int>(new_n_past);
            __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_04_LLAMA_WARM_APPEND base=%d images=%zu",
                                static_cast<int>(new_n_past), bitmaps.size());
        } else {
            if (mem) {
                llama_memory_clear(mem, true);
            }
            if (context_base_out != nullptr) *context_base_out = 0;
        }
    }
    const int base_tokens = context_base_out != nullptr ? *context_base_out : 0;

    int32_t n_batch = (int32_t)llama_n_batch(g_active.ctx);
    if (n_batch <= 0) n_batch = 512;
    // Same steps as mtmd_helper_eval_chunks, split so image encode and text decode are timed apart.
    int32_t eres = 0;
    double image_encode_ms = 0.0;
    double image_decode_ms = 0.0;
    double text_decode_ms = 0.0;
    int image_index = 0;
    int image_tokens = 0;
    int audio_index = 0;
    int audio_tokens = 0;
    double audio_encode_ms = 0.0;
    int tokens_read = 0;
    const auto t_eval_start = phase_clock::now();
    const size_t n_chunks = mtmd_input_chunks_size(chunks.get());
    for (size_t i = 0; i < n_chunks && eres == 0; ++i) {
        const mtmd_input_chunk* chunk = mtmd_input_chunks_get(chunks.get(), i);
        const bool last_chunk = (i + 1 == n_chunks);
        const enum mtmd_input_chunk_type chunk_type = mtmd_input_chunk_get_type(chunk);
        if (chunk_type == MTMD_INPUT_CHUNK_TYPE_IMAGE) {
            char detail[64];
            snprintf(detail, sizeof(detail), "index=%d tokens=%zu", image_index, mtmd_input_chunk_get_n_tokens(chunk));
            const auto t_encode = phase_clock::now();
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                eres = mtmd_encode_chunk(g_active.mtmd, chunk);
            }
            const double encode_ms = ms_since(t_encode);
            image_encode_ms += encode_ms;
            image_tokens += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            log_phase("image_encode", encode_ms, detail);
            if (eres != 0) break;
            const auto t_decode = phase_clock::now();
            double submit_ms = 0.0;
            double gpu_wait_ms = 0.0;
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                eres = mtmd_helper_decode_image_chunk(g_active.mtmd, g_active.ctx, chunk,
                                                      mtmd_get_output_embd(g_active.mtmd),
                                                      new_n_past, 0, n_batch, &new_n_past, nullptr, nullptr);
                submit_ms = ms_since(t_decode);
                // llama_decode only queues the GPU work. Without this wait the prefill compute of the image
                // tokens was billed to the next text chunk (an 8-token chunk "took" 0.7-1.1 s) because the
                // following blocking input upload waits on the in-order OpenCL queue. Waiting here bills it
                // to the image; total eval time is unchanged. decode_ms = submit_ms + gpu_wait_ms.
                const auto t_sync = phase_clock::now();
                llama_synchronize(g_active.ctx);
                gpu_wait_ms = ms_since(t_sync);
            }
            const double decode_ms = ms_since(t_decode);
            image_decode_ms += decode_ms;
            char decode_detail[128];
            snprintf(decode_detail, sizeof(decode_detail), "%s submit_ms=%lld gpu_wait_ms=%lld",
                     detail, static_cast<long long>(std::llround(submit_ms)),
                     static_cast<long long>(std::llround(gpu_wait_ms)));
            log_phase("image_embd_decode", decode_ms, decode_detail);
            ++image_index;
            tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            if (on_progress) on_progress(base_tokens + tokens_read);
        } else if (chunk_type == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t n_text = 0;
            mtmd_input_chunk_get_tokens_text(chunk, &n_text);
            char detail[64];
            snprintf(detail, sizeof(detail), "chunk=%zu tokens=%zu", i, n_text);
            const auto t_text = phase_clock::now();
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                eres = mtmd_helper_eval_chunk_single(g_active.mtmd, g_active.ctx, chunk, new_n_past, 0, n_batch,
                                                     last_chunk, &new_n_past);
            }
            const double text_ms = ms_since(t_text);
            text_decode_ms += text_ms;
            log_phase("text_decode", text_ms, detail);
            if (eres == 0) {
                tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
                if (on_progress) on_progress(base_tokens + tokens_read);
            }
        } else if (chunk_type == MTMD_INPUT_CHUNK_TYPE_AUDIO) {
            if (!g_active.mtmd_has_audio) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL audio chunk without the audio encoder");
                return false;
            }
            char detail[64];
            snprintf(detail, sizeof(detail), "index=%d tokens=%zu", audio_index, mtmd_input_chunk_get_n_tokens(chunk));
            const auto t_encode = phase_clock::now();
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                eres = mtmd_encode_chunk(g_active.mtmd, chunk);
            }
            const double encode_ms = ms_since(t_encode);
            audio_encode_ms += encode_ms;
            audio_tokens += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            log_phase("audio_encode", encode_ms, detail);
            if (eres != 0) break;
            // Fail fast on an encoder that ran but produced nothing usable (NaN/Inf or all zeros, e.g. a
            // backend kernel that does not support an audio op): the model would answer "no audio provided".
            {
                const float* embd = mtmd_get_output_embd(g_active.mtmd);
                const size_t n_vals = mtmd_input_chunk_get_n_tokens(chunk) *
                                      static_cast<size_t>(llama_model_n_embd_inp(g_active.model));
                size_t non_finite = 0;
                double sum_sq = 0.0;
                double max_abs = 0.0;
                for (size_t k = 0; embd != nullptr && k < n_vals; ++k) {
                    const float v = embd[k];
                    if (!std::isfinite(v)) { ++non_finite; continue; }
                    sum_sq += static_cast<double>(v) * v;
                    max_abs = std::max(max_abs, static_cast<double>(std::fabs(v)));
                }
                const double rms = n_vals > 0 ? std::sqrt(sum_sq / static_cast<double>(n_vals)) : 0.0;
                __android_log_print(ANDROID_LOG_INFO, TAG,
                                    "TEST_SPEECH_IN_EMBD index=%d values=%zu non_finite=%zu rms=%.5f max_abs=%.5f gpu=%d",
                                    audio_index, n_vals, non_finite, rms, max_abs, g_active.use_gpu ? 1 : 0);
                if (embd == nullptr || n_vals == 0 || non_finite > 0 || max_abs < 1e-6) {
                    __android_log_print(ANDROID_LOG_ERROR, TAG,
                                        "TEST_GEMMA_SPEECH_IN_FAIL audio encoder output is unusable (values=%zu non_finite=%zu max_abs=%.6f)",
                                        n_vals, non_finite, max_abs);
                    return false;
                }
            }
            const auto t_decode = phase_clock::now();
            {
                ScopedGpuComputeLock gpu(LockRole::Chat);
                eres = mtmd_helper_decode_image_chunk(g_active.mtmd, g_active.ctx, chunk,
                                                      mtmd_get_output_embd(g_active.mtmd),
                                                      new_n_past, 0, n_batch, &new_n_past, nullptr, nullptr);
                llama_synchronize(g_active.ctx);
            }
            log_phase("audio_embd_decode", ms_since(t_decode), detail);
            ++audio_index;
            tokens_read += static_cast<int>(mtmd_input_chunk_get_n_tokens(chunk));
            if (on_progress) on_progress(base_tokens + tokens_read);
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL unsupported chunk type %d",
                                static_cast<int>(chunk_type));
            return false;
        }
    }
    {
        char detail[128];
        snprintf(detail, sizeof(detail),
                 "images=%d image_encode_ms=%lld image_embd_decode_ms=%lld text_decode_ms=%lld audio=%d audio_encode_ms=%lld",
                 image_index, static_cast<long long>(std::llround(image_encode_ms)),
                 static_cast<long long>(std::llround(image_decode_ms)),
                 static_cast<long long>(std::llround(text_decode_ms)),
                 audio_index, static_cast<long long>(std::llround(audio_encode_ms)));
        log_phase("eval_media_total", ms_since(t_eval_start), detail);
    }
    log_cl_kernel_phase("eval_media_prompt");
    if (eres == 0) {
        int expected_audio = 0;
        for (const auto& bitmap : bitmaps) {
            if (mtmd_bitmap_is_audio(bitmap.get())) ++expected_audio;
        }
        if (audio_index != expected_audio) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "TEST_GEMMA_SPEECH_IN_FAIL %d audio clips sent, %d reached the model", expected_audio, audio_index);
            return false;
        }
    }
    int n_tokens = (int)mtmd_helper_get_n_tokens(chunks.get());
    if (eres != 0 || n_tokens <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL eval %d tokens %d", (int)eres, n_tokens);
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_VIS_01_4_EVAL tokens=%d n_past=%d", n_tokens, (int)new_n_past);
    *n_tokens_out = n_tokens;
    if (media_out != nullptr) {
        media_out->image_count = image_index;
        media_out->image_tokens = image_tokens;
        media_out->preprocess_ms = preprocess_ms;
        media_out->encode_ms = image_encode_ms;
        media_out->audio_count = audio_index;
        media_out->audio_tokens = audio_tokens;
        media_out->audio_encode_ms = audio_encode_ms;
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelFromFd(
    JNIEnv* env,
    jobject thiz,
    jint file_descriptor,
    jlong file_size
) {
    return Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(env, thiz, nullptr, file_descriptor, file_size, 4096, 4, JNI_FALSE, JNI_FALSE, nullptr);
}
