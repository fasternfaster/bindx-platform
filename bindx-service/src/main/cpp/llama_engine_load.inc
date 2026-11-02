// Kernel cache dir, GPU device, model load, chat template, ASR preset, mmproj registration and the media context.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

// Durable OpenCL program-binary cache. ggml-opencl reads GGML_OPENCL_KERNEL_CACHE_DIR when it
// first allocates a device buffer (model load), so this must run before the first GPU load.
// The default cache dir is under the temp dir, which Android can wipe; the caller passes a
// filesDir path. DEBUG=1 makes the backend report each HIT/MISS/SAVE, which the tap counts.
extern "C" JNIEXPORT void JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_setKernelCacheDirNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jdir
) {
    if (jdir == nullptr) return;
    const char* dir_c = env->GetStringUTFChars(jdir, nullptr);
    if (dir_c == nullptr) return;
    const std::string dir(dir_c);
    env->ReleaseStringUTFChars(jdir, dir_c);

    setenv("GGML_OPENCL_KERNEL_CACHE_DIR", dir.c_str(), 1);
    setenv("GGML_OPENCL_KERNEL_CACHE_DEBUG", "1", 1);
    const bool counting = install_stderr_tap();

    int entries = 0;
    long long bytes = 0;
    if (DIR* d = opendir(dir.c_str())) {
        while (dirent* e = readdir(d)) {
            const std::string name(e->d_name);
            if (name.size() > 6 && name.compare(name.size() - 6, 6, ".clbin") == 0) {
                struct stat st;
                if (stat((dir + "/" + name).c_str(), &st) == 0) bytes += st.st_size;
                ++entries;
            }
        }
        closedir(d);
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "KERNEL_CACHE dir=%s entries=%d bytes=%lld counting=%d",
                        dir.c_str(), entries, bytes, counting ? 1 : 0);
}

static ggml_backend_dev_t find_gpu_device() {
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_GPU) {
            return dev;
        }
    }
    return nullptr;
}

// "Name (description)" of the first GPU device ggml registered, or null when there is none.
// On Android this is the Adreno OpenCL device. Cheap: no kernel compile, no context.
extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_gpuDeviceNameNative(
    JNIEnv* env,
    jobject /* this */
) {
    ggml_backend_dev_t dev = find_gpu_device();
    if (dev == nullptr) return nullptr;
    std::string label = std::string(ggml_backend_dev_name(dev)) + " (" + ggml_backend_dev_description(dev) + ")";
    return env->NewStringUTF(label.c_str());
}

// The arm64 build is compiled for armv8.6-a+dotprod+i8mm (CMakeLists.txt). Refuse to load on a
// CPU without them instead of dying with SIGILL inside a matmul kernel.
static bool cpu_has_required_isa() {
#if defined(__aarch64__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
    const unsigned long hwcap2 = getauxval(AT_HWCAP2);
    return (hwcap & HWCAP_ASIMDDP) != 0 && (hwcap2 & HWCAP2_I8MM) != 0;
#else
    return true;
#endif
}
extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_loadModelNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd,
    jlong file_size,
    jint n_ctx,
    jint n_threads,
    jboolean use_gpu
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    unload_locked();

    if (!cpu_has_required_isa()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG,
                            "CPU lacks dotprod/i8mm required by this build (hwcap=0x%lx hwcap2=0x%lx)",
                            getauxval(AT_HWCAP), getauxval(AT_HWCAP2));
        if (fd >= 0) close(fd);
        return JNI_FALSE;
    }

    // GPU is an explicit choice. A GPU request with no GPU device fails the load.
    ggml_backend_dev_t gpu_dev = nullptr;
    if (use_gpu == JNI_TRUE) {
        gpu_dev = find_gpu_device();
        if (gpu_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "GPU_OFFLOAD unavailable: GPU requested but ggml registered no GPU device "
                                "(vendor libOpenCL.so missing or not an Adreno).");
            if (fd >= 0) close(fd);
            return JNI_FALSE;
        }
    }
    // NULL-terminated device list. {nullptr} means CPU only: without it llama.cpp would offload
    // to any registered GPU device, including for batch ops when the user chose CPU.
    ggml_backend_dev_t devices[2] = { gpu_dev, nullptr };

    std::string path_str;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path_str = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }

    bool path_readable = false;
    if (!path_str.empty()) {
        if (access(path_str.c_str(), R_OK) == 0) {
            path_readable = true;
        } else {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Path %s not directly readable (errno: %d, %s). Checking FD...",
                                path_str.c_str(), errno, strerror(errno));
        }
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.devices = devices;
    mparams.n_gpu_layers = gpu_dev != nullptr ? -1 : 0; // -1 = every layer
    if (gpu_dev != nullptr) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU_OFFLOAD requested device=%s (%s) n_gpu_layers=all",
                            ggml_backend_dev_name(gpu_dev), ggml_backend_dev_description(gpu_dev));
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU_OFFLOAD off (CPU only)");
    }

    const auto t_load_start = phase_clock::now();
    ModelLoadProgress load_progress;
    mparams.progress_callback = on_model_load_progress;
    mparams.progress_callback_user_data = &load_progress;

    llama_model* model = nullptr;

    // Route 1: Direct file path if readable (app internal data or test runner)
    if (path_readable) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model directly from path: %s", path_str.c_str());
        model = llama_model_load_from_file(path_str.c_str(), mparams);
    }

    // Route 0 (Direct FD / mmap Ingestion): dup(fd) + fdopen to feed fileno(fp) into llama.cpp mmap
    if (!model && fd >= 0) {
        int dup_fd = dup(fd);
        if (dup_fd >= 0) {
            FILE* fp = fdopen(dup_fd, "rb");
            if (fp) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model via detached FD (orig_fd=%d, dup_fd=%d, size=%lld)",
                                    fd, dup_fd, static_cast<long long>(file_size));
                model = llama_model_load_from_file_ptr(fp, mparams);
                std::fclose(fp); // Closes dup_fd cleanly
            } else {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "fdopen failed on dup_fd=%d: %s", dup_fd, strerror(errno));
                close(dup_fd);
            }
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "dup(fd=%d) failed: %s", fd, strerror(errno));
        }
    }

    // Deterministically close original detached FD (from ParcelFileDescriptor.detachFd)
    if (fd >= 0) {
        close(fd);
    }

    if (!model) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to load llama model (path='%s', fd=%d)", path_str.c_str(), fd);
        return JNI_FALSE;
    }
    const auto t_model_done = phase_clock::now();
    if (load_progress.seen_first && load_progress.seen_done) {
        // open + GGUF metadata + vocab + device buffer allocation (OpenCL kernels build here)
        log_phase("model_open_metadata_alloc",
                  std::chrono::duration<double, std::milli>(load_progress.t_first - t_load_start).count());
        // read tensors from storage + upload to the device (Adreno weight repack on GPU)
        log_phase("tensor_load_upload",
                  std::chrono::duration<double, std::milli>(load_progress.t_done - load_progress.t_first).count());
        log_phase("model_finalize",
                  std::chrono::duration<double, std::milli>(t_model_done - load_progress.t_done).count());
    }
    log_phase("model_load", std::chrono::duration<double, std::milli>(t_model_done - t_load_start).count());
    log_cl_kernel_phase("model_load");

    int ctx_size = n_ctx > 0 ? (int)n_ctx : 4096;
    if (ctx_size < 512) ctx_size = 512;
    if (ctx_size > 262144) ctx_size = 262144;
    int threads = n_threads > 0 ? (int)n_threads : 4;
    if (threads < 1) threads = 1;
    if (threads > 16) threads = 16;
    int batch = ctx_size < 512 ? ctx_size : 512;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = ctx_size;
    cparams.n_batch = batch;
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;
    __android_log_print(ANDROID_LOG_INFO, TAG, "Context params: n_ctx=%d n_threads=%d n_batch=%d",
                        ctx_size, threads, batch);

    const auto t_ctx_start = phase_clock::now();
    llama_context* ctx = llama_init_from_model(model, cparams);
    if (ctx) {
        log_phase("context_alloc", ms_since(t_ctx_start));
        log_cl_kernel_phase("context_alloc");
    }
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to initialize llama_context from model");
        llama_model_free(model);
        return JNI_FALSE;
    }

    const llama_vocab* vocab = llama_model_get_vocab(model);

    g_active.model = model;
    g_active.ctx = ctx;
    g_active.vocab = vocab;
    g_active.fd = -1;
    g_active.n_threads = threads;
    g_active.use_gpu = gpu_dev != nullptr;
    g_active.size = file_size > 0 ? static_cast<size_t>(file_size) : static_cast<size_t>(llama_model_size(model));
    try {
        g_active.templates = common_chat_templates_init(model, "");
        g_active.template_can_think = common_chat_templates_support_enable_thinking(g_active.templates.get());
        __android_log_print(ANDROID_LOG_INFO, TAG, "Chat template ready. enable_thinking=%d",
                            g_active.template_can_think ? 1 : 0);
    } catch (const std::exception& e) {
        g_active.templates.reset();
        g_active.template_can_think = false;
        __android_log_print(ANDROID_LOG_WARN, TAG, "Chat template init failed: %s", e.what());
    }

    log_phase("load_total", ms_since(t_load_start), g_active.use_gpu ? "backend=gpu_opencl" : "backend=cpu");
    __android_log_print(ANDROID_LOG_INFO, TAG, "Model successfully resident in memory! Size: %zu bytes", g_active.size);
    return JNI_TRUE;
}

static bool vocab_has_token(const llama_vocab* vocab, const char* name) {
    if (vocab == nullptr || name == nullptr) return false;
    llama_token tok = LLAMA_TOKEN_NULL;
    int32_t n = llama_tokenize(vocab, name, (int32_t)strlen(name), &tok, 1, false, true);
    if (n == 1 && tok != LLAMA_TOKEN_NULL) {
        const char* text = llama_vocab_get_text(vocab, tok);
        if (text != nullptr && strcmp(text, name) == 0) {
            return true;
        }
    }
    return false;
}

static const char* resolve_chat_template(const llama_model* model, const llama_vocab* vocab) {
    if (model == nullptr) return nullptr;
    const char* chat_tmpl = llama_model_chat_template(model, nullptr);
    if (chat_tmpl != nullptr && chat_tmpl[0] != '\0') {
        return chat_tmpl;
    }
    if (vocab == nullptr) return nullptr;
    if (vocab_has_token(vocab, "<|turn>")) {
        return "gemma4";
    }
    if (vocab_has_token(vocab, "<start_of_turn>")) {
        return "gemma";
    }
    if (vocab_has_token(vocab, "<|start_header_id|>")) {
        return "llama3";
    }
    if (vocab_has_token(vocab, "<|im_start|>")) {
        return "chatml";
    }
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_getChatTemplateNative(
    JNIEnv* env,
    jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.model) return nullptr;
    const char* chat_tmpl = resolve_chat_template(g_active.model, g_active.vocab);
    if (!chat_tmpl) return nullptr;
    return env->NewStringUTF(chat_tmpl);
}

// The loaded template's own ASR preset (llama.cpp common_chat_get_asr_prompt): {system, user}, or null when
// the template has none and only the generic default would come back (the caller keeps its own prompt).
// LFM2: "Perform ASR." / ""; LFM3: "Perform ASR in <language>." / "".
extern "C" JNIEXPORT jobjectArray JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_asrPresetNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jlanguage
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    if (!g_active.model || !g_active.templates) return nullptr;
    const char* lang_c = jlanguage ? env->GetStringUTFChars(jlanguage, nullptr) : nullptr;
    const std::string language = lang_c ? lang_c : "";
    if (lang_c) env->ReleaseStringUTFChars(jlanguage, lang_c);
    const common_chat_prompt_preset preset = common_chat_get_asr_prompt(g_active.templates.get(), language);
    if (preset.system.empty()) return nullptr;
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(2, string_class, nullptr);
    env->SetObjectArrayElement(out, 0, env->NewStringUTF(preset.system.c_str()));
    env->SetObjectArrayElement(out, 1, env->NewStringUTF(preset.user.c_str()));
    return out;
}

// Remembers the paired mmproj and builds nothing. The vision encoder costs seconds of load time and
// hundreds of MB of RAM that a text-only chat never uses, so ensure_media_locked() builds it when the
// first image turn arrives, and adds the audio encoder (Gemma 4 gemma4a) only on the first speech-in turn.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_registerMmprojNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd
) {
    std::lock_guard<std::mutex> lock(g_active_mutex);
    const auto t_register_start = phase_clock::now();

    std::string path_str;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path_str = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }

    std::string fname;
    int kept_fd = -1;
    if (!path_str.empty() && access(path_str.c_str(), R_OK) == 0) {
        fname = path_str;
    } else if (fd >= 0) {
        int dup_fd = dup(fd);
        if (dup_fd >= 0) {
            fname = std::string("/proc/self/fd/") + std::to_string(dup_fd);
            kept_fd = dup_fd;
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mmproj dup(fd=%d) failed: %s", fd, strerror(errno));
        }
    }
    if (fd >= 0) {
        close(fd);
    }

    if (g_active.model == nullptr || fname.empty()) {
        if (kept_fd >= 0) close(kept_fd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "mmproj register skipped: model resident=%d path='%s'",
                            g_active.model != nullptr, path_str.c_str());
        if (g_active.model != nullptr) unload_locked();
        return JNI_FALSE;
    }

    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
    }
    g_active.mtmd_has_audio = false;
    if (g_active.mmproj_fd >= 0) {
        close(g_active.mmproj_fd);
        g_active.mmproj_fd = -1;
    }
    g_active.mmproj_path = fname;
    g_active.mmproj_fd = kept_fd;

    log_phase("mmproj_register", ms_since(t_register_start), "encoders=deferred");
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "MMPROJ_REGISTERED path=%s vision=deferred_to_first_image_turn audio=deferred_to_first_audio_turn",
                        fname.c_str());
    return JNI_TRUE;
}

// Builds the mmproj encoders. Caller holds g_active_mutex.
// An image turn needs the vision encoder; a speech-in turn also needs the audio encoder. A context built
// for vision only (skip_audio) is rebuilt with audio on the first speech-in turn and then kept, so image
// turns that follow reuse it. Fails fast: the model stays resident and the turn errors.
static bool ensure_media_locked(bool need_audio) {
    if (g_active.mtmd != nullptr && (!need_audio || g_active.mtmd_has_audio)) return true;
    if (g_active.model == nullptr || g_active.mmproj_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, need_audio ? "TEST_GEMMA_SPEECH_IN_FAIL no projector" : "TEST_VIS_01_4_NO_PROJECTOR");
        return false;
    }
    // Free the vision-only context before building the one with audio, so both are never resident at once.
    if (g_active.mtmd != nullptr) {
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
        g_active.mtmd_has_audio = false;
    }

    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = g_active.use_gpu;
    params.warmup = false;
    params.print_timings = false;
    params.n_threads = g_active.n_threads;
    // The gemma4a audio encoder is built only for a speech-in turn.
    params.skip_audio = !need_audio;
    // Speech-out weights stay on CPU even when this load was a speech-in turn. The 2B context is separate.
    params.gen_audio_use_gpu = false;

    __android_log_print(ANDROID_LOG_INFO, TAG, "Loading %s encoder from %s",
                        need_audio ? "media + audio (first speech-in turn)" : "vision (first image turn)",
                        g_active.mmproj_path.c_str());
    const auto t_start = phase_clock::now();
    mtmd_context* mtmd = mtmd_init_from_file(g_active.mmproj_path.c_str(), g_active.model, params);
    if (mtmd == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "%s lazy encoder load failed for '%s'",
                            need_audio ? "TEST_GEMMA_SPEECH_IN_FAIL" : "TEST_VIS_01_4_FAIL",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (need_audio && !mtmd_support_audio(mtmd)) {
        mtmd_free(mtmd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL mmproj '%s' has no audio encoder",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (!need_audio && !mtmd_support_vision(mtmd)) {
        mtmd_free(mtmd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_VIS_01_4_FAIL mmproj '%s' has no vision encoder",
                            g_active.mmproj_path.c_str());
        return false;
    }
    if (need_audio) {
        const int rate = mtmd_get_audio_sample_rate(mtmd);
        if (rate != 16000) {
            mtmd_free(mtmd);
            __android_log_print(ANDROID_LOG_ERROR, TAG, "TEST_GEMMA_SPEECH_IN_FAIL audio encoder wants %d Hz, clips are 16000 Hz", rate);
            return false;
        }
    }

    log_phase(need_audio ? "mmproj_audio_lazy_load" : "mmproj_vision_lazy_load", ms_since(t_start),
              need_audio ? "trigger=first_audio_turn" : "trigger=first_image_turn audio=not_loaded");
    log_cl_kernel_phase(need_audio ? "mmproj_audio_lazy_load" : "mmproj_vision_lazy_load");
    g_active.mtmd = mtmd;
    g_active.mtmd_has_audio = need_audio;
    __android_log_print(ANDROID_LOG_INFO, TAG, "MMPROJ_LOADED vision=%d audio=%d lazy=1 gpu=%d",
                        mtmd_support_vision(mtmd) ? 1 : 0,
                        mtmd_support_audio(mtmd) ? 1 : 0,
                        params.use_gpu ? 1 : 0);
    return true;
}
