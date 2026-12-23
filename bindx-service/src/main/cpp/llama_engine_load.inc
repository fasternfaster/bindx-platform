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

#ifdef BINDX_GGML_HEXAGON
#include "ggml-hexagon.h"
#endif

static void ensure_hexagon_registered() {
#ifdef BINDX_GGML_HEXAGON
    static std::once_flag once;
    std::call_once(once, []() {
        ggml_backend_register(ggml_backend_hexagon_reg());
    });
#endif
}

static bool is_hexagon_device(ggml_backend_dev_t dev) {
    if (dev == nullptr) return false;
    const char* name = ggml_backend_dev_name(dev);
    return name != nullptr && strncmp(name, "HTP", 3) == 0;
}

// Experimental MoE streaming lane (branch feature/qwen4-moe-streaming). Read from Android system
// properties so `adb shell setprop` drives it with no app change; unset means the old behavior.
//   debug.bindx.gpu_backend   = vulkan | opencl   which GPU device find_gpu_device() prefers
//   debug.bindx.moe_cache_mib = N > 0             experts stay in host memory, N MiB device cache
static std::string debug_prop(const char* name) {
    char value[PROP_VALUE_MAX] = {0};
    __system_property_get(name, value);
    return value;
}

static int moe_cache_mib_prop() {
    const std::string v = debug_prop("debug.bindx.moe_cache_mib");
    return v.empty() ? 0 : std::max(0, atoi(v.c_str()));
}

// Set when a Vulkan submit or pipeline compile throws. The process stays up and the
// next GPU load uses the discrete device (OpenCL) instead of the device that faulted.
static bool g_vulkan_gave_up = false;
static bool g_vulkan_fault_this_call = false;

template <typename F>
static int call_or_gpu_fault(const char* where, F&& fn) {
    try {
        return fn();
    } catch (const std::exception& e) {
        g_vulkan_gave_up = true;
        g_vulkan_fault_this_call = true;
        __android_log_print(ANDROID_LOG_ERROR, TAG, "GPU_FAULT where=%s %s", where, e.what());
        return -1;
    } catch (...) {
        g_vulkan_gave_up = true;
        g_vulkan_fault_this_call = true;
        __android_log_print(ANDROID_LOG_ERROR, TAG, "GPU_FAULT where=%s unknown", where);
        return -1;
    }
}

// OpenCL registers as GPU. Adreno Vulkan registers as IGPU (integrated). An empty
// debug.bindx.gpu_backend keeps the first discrete GPU so the default stays OpenCL.
static bool is_offload_gpu(ggml_backend_dev_t dev) {
    if (dev == nullptr || is_hexagon_device(dev)) return false;
    const enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
    return type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU;
}

static ggml_backend_dev_t find_gpu_device() {
    const std::string want = debug_prop("debug.bindx.gpu_backend");
    ggml_backend_dev_t first_discrete = nullptr;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!is_offload_gpu(dev)) continue;
        const bool discrete = ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_GPU;
        if (want.empty()) {
            if (discrete) return dev;
            continue;
        }
        std::string name = ggml_backend_dev_name(dev);
        for (auto& ch : name) ch = static_cast<char>(tolower(ch));
        if (g_vulkan_gave_up && name.find("vulkan") != std::string::npos) continue;
        if (name.find(want) != std::string::npos) return dev;
        if (discrete && first_discrete == nullptr) first_discrete = dev;
    }
    return first_discrete;
}

static ggml_backend_dev_t find_npu_device() {
    ensure_hexagon_registered();
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_GPU && is_hexagon_device(dev)) {
            return dev;
        }
    }
    return nullptr;
}

// "Name (description)" of the GPU device find_gpu_device() would offload to, or null when
// there is none. Cheap: no kernel compile, no context.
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

extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_vulkanGaveUpNative(
    JNIEnv* /* env */,
    jobject /* this */
) {
    return g_vulkan_gave_up ? JNI_TRUE : JNI_FALSE;
}

// "Name (description)" of the first Hexagon NPU device ggml registered, or null when there is none.
extern "C" JNIEXPORT jstring JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_npuDeviceNameNative(
    JNIEnv* env,
    jobject /* this */
) {
    ggml_backend_dev_t dev = find_npu_device();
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

// True when the GGUF template changes its render with enable_thinking. The false
// render is then the thinking-off prompt and must not gain an empty thought block.
// A template that renders the same either way ignores the flag.
static bool template_owns_thinking_off(const common_chat_templates* tmpls) {
    if (tmpls == nullptr) return false;
    try {
        const auto now = std::chrono::system_clock::now();
        auto render = [&](bool on) {
            common_chat_templates_inputs inputs;
            common_chat_msg msg;
            msg.role = "user";
            msg.content = "test";
            inputs.messages.push_back(std::move(msg));
            inputs.add_generation_prompt = true;
            inputs.use_jinja = true;
            inputs.enable_thinking = on;
            inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
            inputs.now = now;
            return common_chat_templates_apply(tmpls, inputs).prompt.str();
        };
        const std::string off = render(false);
        const std::string on = render(true);
        if (off.empty() || on.empty()) return false;
        return off != on;
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "thinking-off probe failed: %s", e.what());
        return false;
    }
}

// True when the GGUF template supports thinking AND does not immediately close it
// when enable_thinking=true (e.g. LFM3-Omni emits <think></think> unconditionally).
static bool template_supports_thinking(const common_chat_templates* tmpls) {
    if (tmpls == nullptr) return false;
    try {
        common_chat_templates_inputs inputs;
        common_chat_msg msg;
        msg.role = "user";
        msg.content = "test";
        inputs.messages.push_back(std::move(msg));
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;
        inputs.enable_thinking = true;
        inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
        inputs.now = std::chrono::system_clock::now();
        const auto params = common_chat_templates_apply(tmpls, inputs);
        if (!params.supports_thinking) return false;
        const std::string rendered = params.prompt.str();
        if (rendered.empty()) return false;
        for (const auto& end : params.thinking_end_tags) {
            if (!end.empty() && rendered.find(end) != std::string::npos) {
                return false;
            }
        }
        if (rendered.find("</think>") != std::string::npos) {
            return false;
        }
        return true;
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "thinking capability probe failed: %s", e.what());
        return false;
    }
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
    jboolean use_gpu,
    jboolean use_npu,
    jintArray shard_fds
) {
    live_asr_join_worker();
    ScopedWeightsWriteLock lock(LockRole::Load);
    unload_locked();

    // Extra split shards after the primary. The caller detached every fd; this function closes them.
    std::vector<int> extra_fds;
    if (shard_fds != nullptr) {
        const jsize n_extra = env->GetArrayLength(shard_fds);
        if (n_extra > 0) {
            extra_fds.resize(static_cast<size_t>(n_extra));
            env->GetIntArrayRegion(shard_fds, 0, n_extra, extra_fds.data());
        }
    }
    auto close_inputs = [&]() {
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
        for (int sfd : extra_fds) {
            if (sfd >= 0) close(sfd);
        }
        extra_fds.clear();
    };

    if (!cpu_has_required_isa()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG,
                            "CPU lacks dotprod/i8mm required by this build (hwcap=0x%lx hwcap2=0x%lx)",
                            getauxval(AT_HWCAP), getauxval(AT_HWCAP2));
        close_inputs();
        return JNI_FALSE;
    }

    // Accelerator is an explicit choice. A request with no matching device fails the load.
    ggml_backend_dev_t accel_dev = nullptr;
    if (use_npu == JNI_TRUE) {
        accel_dev = find_npu_device();
        if (accel_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "NPU_OFFLOAD unavailable: Hexagon NPU requested but ggml registered no HTP device.");
            close_inputs();
            return JNI_FALSE;
        }
    } else if (use_gpu == JNI_TRUE) {
        accel_dev = find_gpu_device();
        if (accel_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "GPU_OFFLOAD unavailable: GPU requested but ggml registered no GPU device "
                                "(vendor libOpenCL.so missing or not an Adreno).");
            close_inputs();
            return JNI_FALSE;
        }
    }
    // NULL-terminated device list. {nullptr} means CPU only: without it llama.cpp would offload
    // to any registered accelerator device, including for batch ops when the user chose CPU.
    ggml_backend_dev_t devices[2] = { accel_dev, nullptr };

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
    mparams.n_gpu_layers = accel_dev != nullptr ? -1 : 0; // -1 = every layer
    // MoE streaming: routed experts and the Engram table stay host-side (mmap, lazy rows); the
    // MoE cache holds the hot experts on the GPU. Needs a GPU device, else it stays off.
    const int moe_cache_mib = accel_dev != nullptr && use_npu != JNI_TRUE ? moe_cache_mib_prop() : 0;
    static const llama_model_tensor_buft_override moe_overrides[] = {
        { "\\.ffn_(up|down|gate|gate_up)_(ch|)exps", ggml_backend_cpu_buffer_type() },
        { "per_layer_token_embd", ggml_backend_cpu_buffer_type() },
        { nullptr, nullptr },
    };
    if (moe_cache_mib > 0) {
        mparams.tensor_buft_overrides = moe_overrides;
        mparams.lazy_mode = LLAMA_LAZY_MODE_ON;
        __android_log_print(ANDROID_LOG_INFO, TAG, "MOE_STREAM on: cache=%d MiB, experts+per_layer_token_embd host mmap, lazy=on",
                            moe_cache_mib);
    }
    // Full40-HMX-Compact on a 12 GB phone. Engram stays CPU mmap. Outer experts
    // (blk.0-3 and blk.24-39, ~4.0 GiB) stay CPU mmap too: pinning them on HTP
    // pushed dmabuf to 6.9 GiB and lmkd killed the worker. Moving only blk.0-3
    // (~0.8 GiB, HTP buffer 5199 MiB) dropped decode from 5.53 to 2.00 tok/s
    // because the extra pin evicted the CPU expert cache. Mid experts
    // (blk.4-23) and the dense trunk stay on HTP0 (~4.4 GiB). --no-repack.
    // Random mmap is set with the split; CPU expert ranges are marked normal
    // again after load.
    static const llama_model_tensor_buft_override hmx_overrides[] = {
        { "per_layer_token_embd", ggml_backend_cpu_buffer_type() },
        { "blk\\.([0-3]|2[4-9]|3[0-9])\\.ffn_(up|down|gate|gate_up)_(ch|)exps", ggml_backend_cpu_buffer_type() },
        { nullptr, nullptr },
    };
    if (use_npu == JNI_TRUE) {
        setenv("LLAMA_MMAP_RANDOM", "1", 1);
        mparams.use_extra_bufts = false;
        mparams.tensor_buft_overrides = hmx_overrides;
        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "HMX_SPLIT engram+outer experts CPU mmap, mid experts HTP, no-repack");
    } else {
        setenv("LLAMA_MMAP_RANDOM", "", 1);
    }
    if (accel_dev != nullptr) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "%s requested device=%s (%s) n_gpu_layers=all",
                            use_npu == JNI_TRUE ? "NPU_OFFLOAD" : "GPU_OFFLOAD",
                            ggml_backend_dev_name(accel_dev), ggml_backend_dev_description(accel_dev));
    } else {
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU_OFFLOAD off (CPU only)");
    }

    const auto t_load_start = phase_clock::now();
    ModelLoadProgress load_progress;
    mparams.progress_callback = on_model_load_progress;
    mparams.progress_callback_user_data = &load_progress;

    llama_model* model = nullptr;
    size_t opened_shard_count = 0;

    // Route 1: Direct file path if readable (app internal data or test runner)
    if (path_readable) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model directly from path: %s", path_str.c_str());
        model = llama_model_load_from_file(path_str.c_str(), mparams);
    }

    // Route 0 (Direct FD / mmap Ingestion): dup + fdopen each shard. The primary is files[0].
    // fclose after load closes the dup; the mapping stays. Same for every split.
    if (!model && fd >= 0) {
        std::vector<FILE*> opened;
        auto close_opened = [&]() {
            for (FILE* fp : opened) {
                if (fp) std::fclose(fp);
            }
            opened.clear();
        };
        auto open_dup = [&](int src) -> bool {
            const int dup_fd = dup(src);
            if (dup_fd < 0) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "dup(fd=%d) failed: %s", src, strerror(errno));
                return false;
            }
            FILE* fp = fdopen(dup_fd, "rb");
            if (!fp) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "fdopen failed on dup_fd=%d: %s", dup_fd, strerror(errno));
                close(dup_fd);
                return false;
            }
            opened.push_back(fp);
            opened_shard_count = opened.size();
            return true;
        };

        bool opened_ok = open_dup(fd);
        for (int sfd : extra_fds) {
            if (!opened_ok) break;
            if (sfd < 0) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "split shard fd is invalid");
                opened_ok = false;
                break;
            }
            opened_ok = open_dup(sfd);
        }
        if (opened_ok && !opened.empty()) {
            if (opened.size() == 1) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model via detached FD (orig_fd=%d, size=%lld)",
                                    fd, static_cast<long long>(file_size));
                model = llama_model_load_from_file_ptr(opened[0], mparams);
            } else {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Loading llama model via %zu detached FDs (orig_fd=%d, size=%lld)",
                                    opened.size(), fd, static_cast<long long>(file_size));
                model = llama_model_load_from_file_ptrs(opened.data(), opened.size(), mparams);
            }
        }
        close_opened();
    }

    // Preserve a dup'd target FD when loading on NPU so registerDraftNative can inspect/repack
    // the GGUF for the dedicated LFM3+DFlash2 Hexagon HTP engine (Sprint 45).
    int saved_npu_fd = (use_npu == JNI_TRUE && fd >= 0 && extra_fds.empty()) ? dup(fd) : -1;

    // Deterministically close original detached FDs (from ParcelFileDescriptor.detachFd)
    const int reported_fd = fd;
    close_inputs();

    if (!model) {
        if (saved_npu_fd >= 0) close(saved_npu_fd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to load llama model (path='%s', fd=%d, shards=%zu)",
                            path_str.c_str(), reported_fd, opened_shard_count);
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
    if (moe_cache_mib > 0) {
        cparams.moe_cache_size = static_cast<size_t>(moe_cache_mib) * 1024 * 1024;
        cparams.moe_cache_cpu_share = 0.0f; // misses upload; a CPU share would fault experts through the page cache
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        cparams.type_k = GGML_TYPE_Q8_0;
        cparams.type_v = GGML_TYPE_Q8_0;
        batch = std::min(batch, 256);
        cparams.n_batch = batch;
        cparams.n_ubatch = batch;
    } else if (use_npu == JNI_TRUE) {
        // Compact card: -b 128 -ub 128 -fa on -ctk q8_0 -ctv q8_0. HMX flash-attn wants Q8 KV.
        batch = std::min(batch, 128);
        cparams.n_batch = batch;
        cparams.n_ubatch = batch;
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        cparams.type_k = GGML_TYPE_Q8_0;
        cparams.type_v = GGML_TYPE_Q8_0;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "Context params: n_ctx=%d n_threads=%d n_batch=%d",
                        ctx_size, threads, batch);

    const auto t_ctx_start = phase_clock::now();
    llama_context* ctx = llama_init_from_model(model, cparams);
    if (ctx) {
        log_phase("context_alloc", ms_since(t_ctx_start));
        log_cl_kernel_phase("context_alloc");
    }
    if (!ctx) {
        if (saved_npu_fd >= 0) close(saved_npu_fd);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to initialize llama_context from model");
        llama_model_free(model);
        return JNI_FALSE;
    }

    const llama_vocab* vocab = llama_model_get_vocab(model);

    g_active.model = model;
    g_active.ctx = ctx;
    g_active.vocab = vocab;
    g_active.fd = saved_npu_fd;
    g_active.n_threads = threads;
    g_active.n_batch = batch;
    g_active.ctx_params = cparams;
    g_active.use_gpu = (use_gpu == JNI_TRUE) && (accel_dev != nullptr);
    g_active.use_npu = (use_npu == JNI_TRUE) && (accel_dev != nullptr);
    g_active.size = file_size > 0 ? static_cast<size_t>(file_size) : static_cast<size_t>(llama_model_size(model));
    ledger_set_context("chat", measure_llama_context(ctx, threads, false), g_active.size);
    try {
        g_active.templates = common_chat_templates_init(model, "");
        g_active.template_can_think = template_supports_thinking(g_active.templates.get());
        g_active.template_owns_thinking_off = template_owns_thinking_off(g_active.templates.get());
        __android_log_print(ANDROID_LOG_INFO, TAG, "Chat template ready. enable_thinking=%d owns_thinking_off=%d",
                            g_active.template_can_think ? 1 : 0,
                            g_active.template_owns_thinking_off ? 1 : 0);
    } catch (const std::exception& e) {
        g_active.templates.reset();
        g_active.template_can_think = false;
        g_active.template_owns_thinking_off = false;
        __android_log_print(ANDROID_LOG_WARN, TAG, "Chat template init failed: %s", e.what());
    }

    std::string backend_detail = "backend=cpu";
    if (g_active.use_npu) {
        backend_detail = "backend=npu_hexagon";
    } else if (g_active.use_gpu && accel_dev != nullptr) {
        backend_detail = std::string("backend=") + ggml_backend_dev_name(accel_dev);
    }
    log_phase("load_total", ms_since(t_load_start), backend_detail.c_str());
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
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex);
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
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex);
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
    jint fd,
    jint vision_max_tokens,
    jboolean vision_use_gpu
) {
    // Replacing the projector frees mtmd out from under a live session.
    live_asr_join_worker();
    ScopedWeightsWriteLock lock(LockRole::Other);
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
            fname = std::string("fd:") + std::to_string(dup_fd);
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
    g_active.vision_max_tokens = vision_max_tokens > 0 ? static_cast<int>(vision_max_tokens) : 0;
    g_active.vision_use_gpu = (vision_use_gpu == JNI_TRUE) && g_active.use_gpu;

    log_phase("mmproj_register", ms_since(t_register_start), "encoders=deferred");
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "MMPROJ_REGISTERED path=%s vision=deferred_to_first_image_turn audio=deferred_to_first_audio_turn",
                        fname.c_str());
    return JNI_TRUE;
}

// Builds the mmproj encoders. Caller holds shared_lock(g_weights_mutex) and must NOT hold g_mtmd_mutex.
// Fast path takes shared_lock(g_mtmd_mutex) so concurrent turns never block when mtmd is already ready.
static bool ensure_media_locked(bool need_audio) {
    {
        std::shared_lock<std::shared_mutex> mtmd_read(g_mtmd_mutex);
        if (g_active.mtmd != nullptr && (!need_audio || g_active.mtmd_has_audio)) return true;
    }
    if (g_active.model == nullptr || g_active.mmproj_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, need_audio ? "TEST_GEMMA_SPEECH_IN_FAIL no projector" : "TEST_VIS_01_4_NO_PROJECTOR");
        return false;
    }
    std::unique_lock<std::shared_mutex> mtmd_write(g_mtmd_mutex);
    if (g_active.mtmd != nullptr && (!need_audio || g_active.mtmd_has_audio)) return true;
    // Free the vision-only context before building the one with audio, so both are never resident at once.
    if (g_active.mtmd != nullptr) {
        ScopedGpuComputeLock gpu(LockRole::Other);
        mtmd_free(g_active.mtmd);
        g_active.mtmd = nullptr;
        g_active.mtmd_has_audio = false;
    }

    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = g_active.vision_use_gpu;
    params.warmup = false;
    params.print_timings = false;
    params.n_threads = g_active.n_threads;
    // The gemma4a audio encoder is built only for a speech-in turn.
    params.skip_audio = !need_audio;
    // Speech-out weights stay on CPU even when this load was a speech-in turn. The 2B context is separate.
    params.gen_audio_use_gpu = false;
    if (g_active.vision_max_tokens > 0) {
        params.image_max_tokens = g_active.vision_max_tokens;
    }

    __android_log_print(ANDROID_LOG_INFO, TAG, "Loading %s encoder from %s",
                        need_audio ? "media + audio (first speech-in turn)" : "vision (first image turn)",
                        g_active.mmproj_path.c_str());
    const auto t_start = phase_clock::now();
    mtmd_context* mtmd = nullptr;
    {
        ScopedGpuComputeLock gpu(LockRole::Other);
        mtmd = mtmd_init_from_file(g_active.mmproj_path.c_str(), g_active.model, params);
    }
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

static bool model_arch_is(const llama_model* model, const char* arch) {
    if (model == nullptr || arch == nullptr) return false;
    char buf[64] = {0};
    if (llama_model_meta_val_str(model, "general.architecture", buf, sizeof(buf)) <= 0) return false;
    return std::strcmp(buf, arch) == 0;
}

// Declared for the llama.cpp test hook. The GPU buffer list ends with the CPU buffer, so an
// unsupported MTP op is stored there instead of failing the load.
extern const std::vector<std::pair<std::string, ggml_tensor*>>& llama_internal_get_tensor_map(const llama_model* model);

// Trunk blocks stay out. Gemma 4 assistant heads are blk.0..nextn and the nextn.* projections.
static bool mtp_head_tensor_name(const std::string& name, int trunk) {
    if (name.find("nextn") != std::string::npos) return true;
    if (name.rfind("blk.", 0) != 0) return false;
    char* end = nullptr;
    const long il = std::strtol(name.c_str() + 4, &end, 10);
    return end != name.c_str() + 4 && end != nullptr && *end == '.' && il >= trunk;
}

struct MtpHeadPlace {
    int gpu = 0;
    int cpu = 0;
    std::string first_cpu_name;
    std::string first_cpu_buf;
};

static MtpHeadPlace mtp_head_place(const llama_model* model, ggml_backend_dev_t gpu_dev) {
    MtpHeadPlace place;
    const int trunk = llama_model_n_layer(model);
    for (const auto& entry : llama_internal_get_tensor_map(model)) {
        if (!mtp_head_tensor_name(entry.first, trunk)) continue;
        const ggml_tensor* tensor = entry.second;
        const ggml_backend_buffer_t buffer = tensor != nullptr ? tensor->buffer : nullptr;
        const ggml_backend_buffer_type_t buft = buffer != nullptr ? ggml_backend_buffer_get_type(buffer) : nullptr;
        const ggml_backend_dev_t dev = buft != nullptr ? ggml_backend_buft_get_device(buft) : nullptr;
        const bool on_gpu = gpu_dev != nullptr && dev == gpu_dev && buffer != nullptr && !ggml_backend_buffer_is_host(buffer);
        if (on_gpu) {
            place.gpu++;
            continue;
        }
        place.cpu++;
        if (place.first_cpu_name.empty()) {
            place.first_cpu_name = entry.first;
            place.first_cpu_buf = buffer != nullptr ? ggml_backend_buffer_name(buffer) : "none";
        }
    }
    return place;
}

// Loads the paired MTP GGUF and builds a draft context that shares the target KV (ctx_other).
// Pointers land on g_active only after the speculator exists, so a failure can free the locals
// and unload the text model without a double free. A non-gemma4 trunk, or a draft that cannot
// be used, fails the whole load. There is no silent fallback to ordinary decoding.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_registerDraftNative(
    JNIEnv* env,
    jobject /* this */,
    jstring jpath,
    jint fd
) {
    // A failed draft unloads the text model, which the live session is still decoding on.
    live_asr_join_worker();
    ScopedWeightsWriteLock lock(LockRole::Other);

    std::string path_str;
    if (jpath != nullptr) {
        const char* p = env->GetStringUTFChars(jpath, nullptr);
        if (p) {
            path_str = p;
            env->ReleaseStringUTFChars(jpath, p);
        }
    }

    auto close_fd = [&]() {
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
    };

    if (g_active.model == nullptr || g_active.ctx == nullptr) {
        close_fd();
        __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft register skipped: text model is not resident");
        return JNI_FALSE;
    }

#ifdef BINDX_LFM3_HTP
    // Sprint 45: Route eligible LFM3 + DFlash2 packs on Snapdragon NPU to the dedicated
    // Hexagon HTP v79 tree-verify engine (liblfm3_htp_v79.so). Falls back cleanly to
    // llama.cpp if ineligible or if FastRPC/ION init fails.
    if (g_active.use_npu && g_active.mtmd == nullptr && (!path_str.empty() || fd >= 0) &&
        bindx::Lfm3HtpSession::isEligibleGguf(g_active.fd, g_active.size, path_str, fd)) {
        auto sess = std::make_unique<bindx::Lfm3HtpSession>();
        const uint32_t req_max_seq = std::max<uint32_t>(2048u, static_cast<uint32_t>(g_active.ctx_params.n_ctx));
        if (sess->load(g_active.fd, g_active.size, path_str, fd, g_native_lib_dir, req_max_seq, 48000u)) {
            g_active.lfm3_htp = std::move(sess);
            if (g_active.fd >= 0) {
                close(g_active.fd);
                g_active.fd = -1;
            }
            close_fd();
            // Free duplicate llama.cpp KV/compute context while dedicated HTP engine owns text turns;
            // lazily recreated via ensure_llama_ctx_locked() only if a turn falls back to llama.cpp.
            if (g_active.ctx != nullptr) {
                llama_free(g_active.ctx);
                g_active.ctx = nullptr;
                g_kv_tokens.clear();
                ledger_set_context("chat", ResidentContextInfo{}, g_active.size);
            }
            __android_log_print(ANDROID_LOG_INFO, TAG,
                                "TEST_ENG_01_6_LFM3_HTP_ACTIVE max_seq=%u (req=%u) draft=%s fd=%d (freed llama ctx)",
                                g_active.lfm3_htp->maxSeqLen(), req_max_seq,
                                path_str.empty() ? "<saf-fd>" : path_str.c_str(), fd);
            return JNI_TRUE;
        }
        __android_log_print(ANDROID_LOG_WARN, TAG,
                            "LFM3 HTP dedicated engine load failed; falling back to llama.cpp DFlash2");
    }
#endif

    ggml_backend_dev_t gpu_dev = nullptr;
    if (g_active.use_npu) {
        gpu_dev = find_npu_device();
        if (gpu_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "MTP draft refused: text model is on NPU but ggml registered no HTP device");
            close_fd();
            unload_locked();
            return JNI_FALSE;
        }
    } else if (g_active.use_gpu) {
        gpu_dev = find_gpu_device();
        if (gpu_dev == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG,
                                "MTP draft refused: text model is on GPU but ggml registered no GPU device");
            close_fd();
            unload_locked();
            return JNI_FALSE;
        }
    }
    ggml_backend_dev_t devices[2] = { gpu_dev, nullptr };

    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.devices = devices;
    mparams.n_gpu_layers = gpu_dev != nullptr ? -1 : 0;
    // The paired file is MTP-only. The default leaves load_mtp false and skips the nextn tensors.
    mparams.load_mtp = true;

    llama_model* draft_model = nullptr;
    const bool path_readable = !path_str.empty() && access(path_str.c_str(), R_OK) == 0;
    if (path_readable) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "Loading MTP draft from path: %s", path_str.c_str());
        draft_model = llama_model_load_from_file(path_str.c_str(), mparams);
    }
    if (draft_model == nullptr && fd >= 0) {
        int dup_fd = dup(fd);
        if (dup_fd >= 0) {
            FILE* fp = fdopen(dup_fd, "rb");
            if (fp) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Loading MTP draft via detached FD (orig_fd=%d)", fd);
                draft_model = llama_model_load_from_file_ptr(fp, mparams);
                std::fclose(fp);
            } else {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft fdopen failed on dup_fd=%d: %s", dup_fd, strerror(errno));
                close(dup_fd);
            }
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft dup(fd=%d) failed: %s", fd, strerror(errno));
        }
    }
    close_fd();

    llama_context* draft_ctx = nullptr;
    common_speculative* spec = nullptr;
    auto fail = [&](const char* why) -> jboolean {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft load failed: %s", why);
        if (spec != nullptr) {
            common_speculative_free(spec);
            spec = nullptr;
        }
        if (draft_ctx != nullptr) {
            llama_free(draft_ctx);
            draft_ctx = nullptr;
        }
        if (draft_model != nullptr) {
            llama_model_free(draft_model);
            draft_model = nullptr;
        }
        unload_locked();
        return JNI_FALSE;
    };

    if (draft_model == nullptr) return fail("model file did not load");

    const enum llama_dflash_variant dflash_variant = llama_model_dflash_variant(draft_model);
    if (dflash_variant != LLAMA_DFLASH_VARIANT_NONE) {
        if (!common_speculative_are_compatible(g_active.model, draft_model)) {
            return fail("draft vocab is not compatible with the target");
        }
        const uint32_t target_layer_ids_n = llama_model_target_layer_ids_n(draft_model);
        const int32_t* target_layer_ids = llama_model_target_layer_ids(draft_model);
        const int32_t n_layer_tgt = llama_model_n_layer(g_active.model);
        if (target_layer_ids_n == 0 || target_layer_ids == nullptr) {
            return fail("DFlash draft has no target_layer_ids");
        }
        for (uint32_t k = 0; k < target_layer_ids_n; ++k) {
            if (target_layer_ids[k] < 0 || target_layer_ids[k] >= n_layer_tgt) {
                return fail("DFlash target_layer_ids out of range for target model");
            }
        }

        int32_t block_size = 16;
        char bs_buf[32] = {0};
        if (llama_model_meta_val_str(draft_model, "dflash.block_size", bs_buf, sizeof(bs_buf)) >= 0) {
            block_size = std::atoi(bs_buf);
        }
        if (block_size < 2) block_size = 2;

        // Hybrid/recurrent targets (e.g. LFM3) need per-token recurrent-state rollback snapshots
        // so llama_memory_seq_rm can trim rejected draft tokens without failing.
        const uint32_t need_rs = static_cast<uint32_t>(block_size - 1);
        if (llama_n_rs_seq(g_active.ctx) < need_rs &&
            (llama_model_is_hybrid(g_active.model) || llama_model_is_recurrent(g_active.model))) {
            llama_context_params tgt_cparams = g_active.ctx_params;
            tgt_cparams.n_rs_seq = need_rs;
            llama_free(g_active.ctx);
            g_active.ctx = llama_init_from_model(g_active.model, tgt_cparams);
            g_kv_tokens.clear();
            if (g_active.ctx == nullptr) return fail("target context re-init with n_rs_seq failed");
            g_active.ctx_params = tgt_cparams;
            ledger_set_context("chat", measure_llama_context(g_active.ctx, g_active.n_threads, false), g_active.size);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                                "DFlash target context re-initialized with n_rs_seq=%u (actual=%u)",
                                need_rs, llama_n_rs_seq(g_active.ctx));
        }

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = llama_n_ctx(g_active.ctx);
        cparams.n_batch = g_active.n_batch > 0 ? static_cast<uint32_t>(g_active.n_batch) : 512;
        cparams.n_ubatch = cparams.n_batch;
        cparams.n_threads = g_active.n_threads;
        cparams.n_threads_batch = g_active.n_threads;
        cparams.ctx_other = g_active.ctx;
        cparams.n_outputs_max = static_cast<uint32_t>(block_size);
        cparams.n_outputs_max_per_seq = static_cast<uint32_t>(block_size);
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        if (g_active.use_npu) {
            cparams.type_k = GGML_TYPE_Q8_0;
            cparams.type_v = GGML_TYPE_Q8_0;
        }

        draft_ctx = llama_init_from_model(draft_model, cparams);
        if (draft_ctx == nullptr) return fail("DFlash context was not created");

        common_params_speculative spec_params;
        spec_params.types = { COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH };
        spec_params.draft.n_max = block_size - 1;
        spec_params.draft.ctx_tgt = g_active.ctx;
        spec_params.draft.ctx_dft = draft_ctx;
        spec_params.draft.n_gpu_layers = gpu_dev != nullptr ? -1 : 0;
        try {
            spec = common_speculative_init(spec_params, 1);
        } catch (const std::exception& e) {
            return fail(e.what());
        }
        if (spec == nullptr) return fail("common_speculative_init returned null");

        g_active.draft_model = draft_model;
        g_active.draft_ctx = draft_ctx;
        g_active.spec = spec;
        const bool shared_kv = llama_get_memory(draft_ctx) == llama_get_memory(g_active.ctx);
        ledger_set_context("draft", measure_llama_context(draft_ctx, g_active.n_threads, shared_kv), g_active.size);
        __android_log_print(ANDROID_LOG_INFO, TAG,
                            "TEST_ENG_01_6_DRAFT dflash_variant=%d block_size=%d n_max=%d gpu=%d",
                            (int) dflash_variant, block_size, block_size - 1, gpu_dev != nullptr ? 1 : 0);
        return JNI_TRUE;
    }

    if (!model_arch_is(g_active.model, "gemma4")) {
        char buf[64] = {0};
        llama_model_meta_val_str(g_active.model, "general.architecture", buf, sizeof(buf));
        __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP draft refused: architecture='%s' is not gemma4", buf);
        return fail("architecture is not gemma4");
    }

    const int32_t nextn = llama_model_n_layer_nextn(draft_model);
    const int32_t embd_draft = llama_model_n_embd_out(draft_model);
    const int32_t embd_tgt = llama_model_n_embd_out(g_active.model);
    if (nextn <= 0) return fail("draft has no nextn layers");
    if (embd_draft <= 0 || embd_tgt <= 0 || embd_draft != embd_tgt) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "MTP n_embd_out draft=%d target=%d", embd_draft, embd_tgt);
        return fail("n_embd_out mismatch");
    }
    if (!common_speculative_are_compatible(g_active.model, draft_model)) {
        return fail("draft vocab is not compatible with the target");
    }

    const MtpHeadPlace heads = mtp_head_place(draft_model, gpu_dev);
    if (gpu_dev != nullptr && (heads.cpu > 0 || heads.gpu == 0)) {
        const std::string reason = heads.gpu == 0 && heads.cpu == 0
            ? "no MTP head tensor was found to place on the GPU"
            : "MTP head stayed on CPU: " + std::to_string(heads.cpu) +
                  " tensor(s), first " + heads.first_cpu_name + " buffer=" + heads.first_cpu_buf;
        __android_log_print(ANDROID_LOG_ERROR, TAG,
                            "TEST_ENG_01_6_DRAFT refused device=%s (%s) heads_gpu=%d heads_cpu=%d %s",
                            ggml_backend_dev_name(gpu_dev), ggml_backend_dev_description(gpu_dev),
                            heads.gpu, heads.cpu, reason.c_str());
        return fail(reason.c_str());
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = llama_n_ctx(g_active.ctx);
    cparams.n_batch = g_active.n_batch > 0 ? static_cast<uint32_t>(g_active.n_batch) : 512;
    cparams.n_threads = g_active.n_threads;
    cparams.n_threads_batch = g_active.n_threads;
    cparams.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
    cparams.ctx_other = g_active.ctx;

    draft_ctx = llama_init_from_model(draft_model, cparams);
    if (draft_ctx == nullptr) return fail("MTP context was not created");

    common_params_speculative spec_params;
    spec_params.types = { COMMON_SPECULATIVE_TYPE_DRAFT_MTP };
    spec_params.draft.n_max = 3;
    spec_params.draft.ctx_tgt = g_active.ctx;
    spec_params.draft.ctx_dft = draft_ctx;
    spec_params.draft.n_gpu_layers = gpu_dev != nullptr ? -1 : 0;
    spec = common_speculative_init(spec_params, 1);
    if (spec == nullptr) return fail("common_speculative_init returned null");

    g_active.draft_model = draft_model;
    g_active.draft_ctx = draft_ctx;
    g_active.spec = spec;
    const bool shared_kv = llama_get_memory(draft_ctx) == llama_get_memory(g_active.ctx);
    ledger_set_context("draft", measure_llama_context(draft_ctx, g_active.n_threads, shared_kv), g_active.size);
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "TEST_ENG_01_6_DRAFT nextn=%d n_embd_out=%d gpu=%d heads_gpu=%d heads_cpu=%d",
                        nextn, embd_draft, gpu_dev != nullptr ? 1 : 0, heads.gpu, heads.cpu);
    return JNI_TRUE;
}
