# Specification: Native Engine, Lifecycle & Hardware Architecture (`ENG`)

## 1. Engine Decoupling & Hardware Acceleration Backends (`ENG-01`, `ENG-02`)
BindX decouples native inference runtimes across common contracts defined in `:bindx-common` (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`):

*   **Direct Virtual Memory Mapping (`ENG-01.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-1) Native engines map `.gguf` weights directly into process virtual memory via `mmap(MAP_PRIVATE)` from uncompressed file descriptors (`pfd.detachFd()`), preventing duplicate multi-gigabyte heap allocations. Memory is automatically unmapped on `ComponentCallbacks2.onTrimMemory()`, on 60s idle timeout, or during modal eviction. Descriptors provided via Storage Access Framework (SAF) trees backed by cloud storage (Google Drive/OneDrive) or non-seekable FUSE filesystems do not support POSIX `mmap(MAP_PRIVATE)`, throwing kernel `ENODEV` or `EACCES` faults. `SafModelLoader` applies a 4 KB header pre-flight probe (`AST-01.6`) to validate memory mapping compatibility before catalog registration.
*   **llama.cpp Runtime (`ENG-01.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-2) Integrated as a Git submodule in `bindx-service/src/main/cpp/llama.cpp`. Built with `-O3 -DNDEBUG`, ARM NEON vectorization for `arm64-v8a`, and AVX2/FMA/F16C SIMD intrinsics for x86_64 emulator targets. Streams tokens across JNI to Kotlin AIDL pipelines. Respects `InferenceRequest.applyChatTemplate`: when true, applies embedded GGUF Jinja chat template if present, or canonical architectural fallbacks (Gemma 4 `<|turn>`, Gemma 1/2 `<start_of_turn>`, Llama 3 `<|start_header_id|>`, or ChatML `<|im_start|>`) resolved deterministically from the model's vocabulary; when false, passes raw prompt untouched for code infilling and raw text completion. A non-empty system prompt passed as one string is prefixed `System: ` and a blank line, unless the prompt already starts with `System: `. Llama reads a system role only from that prefix.
*   **Submodule Governance & CI/CD Regression Gate (`INFRA-04`):** Upstream native submodules (`llama.cpp`, `stable-diffusion.cpp`) are strictly pinned to commits verified on physical hardware. Periodic dependency upgrades are explicitly deferred until automated CI/CD build matrices and emulator/device regression suites are in place to validate native ABI, shader compilation, and memory alignment stability before bumping pointers.
*   **LiteRT Engine (`ENG-02.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-1) Google LiteRT-LM runtime isolated in `:engine-litert` (preventing experimental Kotlin 2.3 metadata leakage into the base app). Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`. A text request that carries a Lane 3 frame JPEG-encodes that frame and sends it as `Content.ImageBytes` with the text. The engine is created with `visionBackend` set to the same backend as the text model, so the vision encoder inside the `.litertlm` is initialized. Verified on device (Snapdragon 8 Elite / Adreno 830 GPU) with `gemma-4-E2B-it.litertlm` answering visual text prompt with attached Lane 3 frame (`TEST_LITERT_IMAGE_BYTES`). The system text is the conversation's system instruction, not a `System: ` prefix. Each call asks for thinking. The thought channel is written inside `<think>` tags, and an empty thought channel adds no tags. If thinking cannot be enabled, that call opens the conversation without it.
*   **LiteRT-LM GPU-to-CPU fallback investigation (`ENG-02.1.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-1-1) Diagnostic follow-on only. A thrown GPU or NPU delegate now recycles the worker (`ENG-15.4` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-4)) and does not load CPU in that turn. On device, capture the `HARDWARE_DELEGATE_FAULT` Adreno OpenCL initialize trace and compare it with a known-good baseline. A RAM affordance skip still selects CPU.
*   **LiteRT accelerator affordance (`ENG-02.1.2`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-02-1-2) The file-size CPU force is retired. GPU and NPU are attempted only when `MemoryInfo.lowMemory` is false and `availMem >= fileSizeBytes + 900 MiB` (`900 × 1024 × 1024` = 943,718,400). `CPU_ONLY` still skips both. A thrown GPU or NPU `initialize()` closes that `Engine`, recycles `:inference_worker`, and fails the turn (`ENG-15.4`). CPU is not loaded in that same turn. A RAM affordance skip still continues to the next tier, including CPU, without a kill. Tiered `maxNumTokens` caps remain until peak prediction (`ENG-07.5`): file ≥ 2 GiB caps at 4096, file ≥ 1200 MiB caps at 8192, otherwise 16384.
*   **Llama JNI Multi-Byte UTF-8 Stream Decoding Buffer (`ENG-02.1.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-1-3) Native `libbindx_llama` buffers incomplete multi-byte UTF-8 sequences (such as 4-byte emojis like `0x20 0xf0 0x9f`) across token generation callbacks before constructing `jstring` via `NewStringUTF`. Incomplete trailing code units are retained in a native stream buffer until the remaining bytes arrive on subsequent token emissions, eliminating JNI `SIGABRT` crashes on Android ART and preventing `ERROR_WORKER_CRASHED` (510) restart loops.
*   **LiteRT-LM GPU Memory Affordance Calibration (`ENG-02.1.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-1-4) Calibrate the GPU memory affordance margin check in `LiteRtLlmEngine` to allow vision models like Gemma 4 E2B (`2.58 GB`) to allocate on GPU on 12 GB devices when available RAM is ~3.2 GB, allowing Android LMK to reclaim cached empty memory (CEM) processes as needed instead of falling back to slow CPU execution.
*   **Qualcomm Hexagon HTP / QNN (`ENG-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-2) Integrated via `QnnEngine` (`libbindx_qnn.so`). Dynamically resolves `libQnnHtp.so` and executes `resolveFastRpcSearchPaths(context)` targeting device vendor partitions (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`). Injects `ADSP_LIBRARY_PATH` strictly prior to native library initialization, enabling native Hexagon V79 NPU execution while preserving a zero-bloat, single-APK workflow (`bindx-service-debug.apk`).
*   **MediaTek NeuroPilot (`ENG-02.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-3) Dedicated NeuroPilot runtime plugin alongside Vulkan/CPU for Dimensity APU acceleration (planned).
*   **Hardware Acceleration Tuning Cards (`ENG-02.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-4) User-facing selection cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) persisted in `ModelTuningPrefs`. `LifecycleManager` dynamically reloads models on preference changes without waiting for idle timeouts.
*   **SDK / IPC Lifecycle Event Dispatch (`ENG-02.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-5) The daemon emits phase updates only through `IInferenceCallback.onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis)` (`IPC-01.2`). That callback tells the client when weights are loading, when a cross-modality swap is in progress, when LiteRT shaders are compiling, when the prompt is warming, and when generation has started. `SWAPPING` and `UNLOADING` stay chrome states, not extra status codes.
*   **Spoke Status Chrome Parking Strip (`ENG-02.8`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-8) Product chrome on the Spoke chat top bar **outside** the model-name dropdown (selector shows the text engine name only (`SPOKE-07.12`). The label stays on that text engine while a decoupled vision tool call is in flight). **Resident-only** slots for active inference modalities (typically one = the modality currently generating); not a permanent five-icon shelf. Rendered as a **single combined pill** with **fixed size** (does not grow on morph). When no in-flight Hub status is set, client-side modality flips (`TEXT_LLM` ↔ `TEXT_TO_IMAGE` / `VISION` / `STT` / `TTS`) emit `SWAPPING` with from+to slots for a **2.5s** `VoxelMorphEngine` corridor morph inside the pill. Generating modality comes from request routing. Icons may slide apart (Compose corridor gaps) when multi-resident; voxel morph runs in the active slot or corridor. No phase-word labels on the chrome itself. Shield / escalate slot inside the dropdown is reserved (do not invent escalate UI). Bubble headings show a **modality icon**; the green privacy badge is removed from bubble chrome. An in-flight `onStatusUpdate` (`IPC-01.2` / `ENG-02.5`) wins for the turn: a cross-modality code 1 uses that pair for the same 2.5s morph, then holds the destination slot loading until code 3 or 4. A same-modality code 1 keeps one icon and unloads it for 2.5s, then loads it for 2.5s, then holds the assembled icon until code 3 or 4. Code 3 clocks the warmup laser until code 4 replaces it. Hub Runtime is a daemon and does **not** advertise this chrome as product UX; engine-side `HubModelChromeBus` stays in-process and does not cross Binder. Manager Tune lab remains for knobs. A vision turn reports modality `VISION` on the status detail and the parking icon even when the model's catalog primary is `TEXT_LLM`. While a turn is in flight the model pill keeps the text engine name. The parking icon follows the request in flight, including `VISION` on a decoupled describe call. The assistant bubble heading for a vision turn is `Name · Vision`. **Future:** legend / animated explainer on modality-icon tap (load/unload/parallel). **Future:** HTML lab multi-slot parking if needed for the website (app-side layout is authoritative).

*   **LiteRT-LM Runtime Caching (`ENG-02.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-6) `.litertlm` bundles compile OpenCL/NPU kernels at first run, saving cache blobs under the app's internal cache directory (`context.cacheDir/litert_cache/`). Subsequent loads bypass shader compilation, dramatically reducing warm model reload latencies.
    *   **Multi-Backend Cache Artifact Accumulation (`ENG-02.6.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-6-1) Switching acceleration modes (`AUTO`, `PREFER_GPU`, `CPU_ONLY`) compiles and persists distinct, large backend-specific cache artifacts without invalidating or purging artifacts from previous modes:
        *   *CPU (`XNNPACK`):* Re-packs and reorders quantized weight tensors into ARM NEON SIMD micro-kernel layouts, writing multi-hundred-megabyte `.xnnpack_cache` binaries to disk (e.g., ~788 MB for Gemma 4 E2B).
        *   *GPU (`MLDrift` / OpenCL):* Transforms weights into GPU texture memory layouts, generating `_mldrift_weight_cache.bin` files (e.g., ~776 MB for Gemma 4 E2B) along with compiled OpenCL shader binaries in `_mldrift_program_cache.bin` (~18-26 MB).
    *   **Acceleration Switching & Storage Footprint Implications:**
        *   *Dormant Cache Duplication:* Changing the acceleration preference causes the runtime to compile a brand-new cache artifact on the first inference pass. Switching *away* from a mode leaves massive, dormant cache files on disk. For example, Gemma 4 E2B accumulated ~1.52 GB across both backends (788 MB CPU + 776 MB GPU + 26 MB shaders), bringing its total disk footprint to ~3.98 GB--effectively exceeding the heavier Gemma 4 E4B model (~3.52 GB).
        *   *Warm-Up Latency & Disk Overhead:* Initial cache generation requires noticeable CPU/GPU compute time and consumes significant non-volatile app storage.
        *   *Governance Dilemma:* The system must balance internal automated eviction (pruning dormant backend caches on mode switch or storage pressure at the cost of re-compilation latency if switched back) against user transparency (surfacing per-backend breakdowns, warnings on mode switch, and manual cache purging).

### Hardware Cascade Logic
1.  **`AUTO` (Default):**
    *   `.litertlm` bundles: inspects binary for ahead-of-time (AOT) Qualcomm subgraphs (`TF_LITE_AUX`). If present, routes to Hexagon NPU. If absent, routes to Adreno GPU via OpenCL. NPU and GPU both require the `ENG-02.1.2` free-RAM check. A skipped accelerator continues to CPU. A thrown NPU or GPU delegate recycles the worker and fails the turn (`ENG-15.4`).
    *   `.gguf` weights: routes to multi-core NEON CPU (`LlamaEngine`).
    *   `.serialized.bin` contexts: routes to Hexagon HTP NPU (`QnnEngine`).
2.  **`PREFER_GPU`:** Targets Qualcomm Adreno GPU OpenCL kernels directly (`libOpenCL.so` / MLDrift). Bypasses NPU. Attempted only when free RAM passes the `ENG-02.1.2` check (`!lowMemory` and `availMem >= file size + 900 MiB`). A failed RAM check selects CPU. A thrown GPU delegate recycles the worker and does not load CPU in that turn (`ENG-15.4`).
3.  **`PREFER_NPU`:** Targets Qualcomm Hexagon Tensor Processor (HTP). Minimizes power and thermal draw. NPU and the GPU fallback use the same `ENG-02.1.2` free-RAM check. A skipped tier continues. A thrown NPU or GPU delegate recycles the worker and does not load CPU in that turn (`ENG-15.4`).
4.  **`CPU_ONLY`:** Disables all hardware delegates; forces execution onto ARM NEON CPU cores.

### Snapdragon 8 Elite (SM8750 Baseline) Benchmark Matrix

| Format | Engine Implementation | Runtime Module | Primary Hardware Target | Acceleration Preference | SM8750 Throughput / Latency | Tested Models |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`.litertlm`** | `LiteRtLlmEngine` (LiteRT-LM 0.17+) | `:engine-litert` | Qualcomm Adreno 830 GPU (`libOpenCL.so`) | `AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY` | **42.9 tok/s** (~23 ms/tok) on GPU; **31.7 tok/s** on CPU; **15.5 tok/s** on NPU compiler plugin | `gemma-4-E2B-it.litertlm`, `gemma-4-E4B-it.litertlm` |
| **`.gguf`** | `LlamaEngine` (native `bindx_llama`) | `:bindx-service` | Multi-core ARM CPU (NEON / KleidiAI) | `AUTO`, `CPU_ONLY` | **81.8 tok/s** (Qwen 0.5B); **28-35 tok/s** (Gemma 2B Q4_0); **45 tok/s** (Bonsai 1.7B) | `qwen2.5-0.5b-instruct-q4_k_m.gguf`, `gemma-4-E2B_q4_0-it.gguf`, `Bonsai-1.7B-Q1_0.gguf` |
| **`.serialized.bin`** | `QnnEngine` (QNN 2.22 SDK) | `:bindx-service` | Qualcomm Hexagon HTP v79 NPU | `PREFER_NPU`, `AUTO` | Direct NPU execution (< 15 ms latency) | Qualcomm AI Hub QNN Context Binaries |
| **`.onnx` (TTS)** | `PiperTtsEngine` (ONNX Runtime) | `:bindx-service` | ARM CPU / NNAPI | Default | Real-time factor < 0.15 (mid-gen streaming) | `piper-en_US-lessac-low.onnx`, `en_US-ryan-medium.onnx` |
| **`.bin` (STT)** | `WhisperEngine` (`whisper.cpp`) | `:bindx-service` | ARM CPU (NEON) | Default | Batch transcription < 1.2s per 5s audio | `whisper-tiny.en.bin` |

---

## 2. Audio Pipeline Runtimes: STT & TTS (`ENG-03`, `ENG-06`)

### On-Device Streaming STT (`ENG-03`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03)
*   **Batch Whisper Deprecation (`ENG-03.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-03-3) Whisper batch execution via `whisper_full` is unusable for interactive live voice. The 30-second fixed encoder window lacks streaming word partials, causes audio processing timers to climb 30s+, and ignores mic-stop events until late batch completion. Interactive live voice stays on a selected streaming Sherpa pack. Batch STT is a separate picker row. Its recorder is a player scrubber that shows elapsed length and seconds remaining, and it stops at 30 seconds. While hold-for-review is on, that text stays in the composer until Send (`SPOKE-07.14`).
*   **Streaming STT Architecture (`ENG-03.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-03-1) Production interactive voice routes to streaming on-device STT powered by Sherpa-ONNX (Zipformer / RNN-T) compiled as native runtime `libbindx_stt.so` with `SherpaSttEngine` JNI layer. Operating as a pure DSP transform engine ($\text{PCM in} \rightarrow \text{Text out}$), it ingests 16 kHz 16-bit linear PCM from the Lane 4 SharedMemory ring buffer (`IPC-04.1`), computing acoustic features frame-by-frame with <50ms processing latency per chunk. The engine runs in `:inference_worker` (`ENG-15.7` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-7)) and contains zero Android hardware audio APIs (`AudioRecord`, `AudioTrack`, `AudioManager`, `AcousticEchoCanceler`). Automated regression tests (`TC-ENG-003`) execute in headless JVM / CI environments by streaming raw byte fixtures with zero physical audio hardware mocks required. That process split was phone-checked on SM-S938U on 2026-10-02.
*   **Latency Budget & Endpointing (`ENG-03.2`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03-2) Partial transcription tokens emit to the spoke voice HUD within 250ms of speech onset. Integrates streaming endpoint detection to finalize utterances promptly upon speech termination. Tapping mic-stop or barge-in interruption immediately cancels and resets the recognition stream without background hangs.
*   **Sherpa Bundle Directory Load Contract (`ENG-03.4`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03-4) Catalog entities produced by `AST-01.5` expose a **directory URI** (pack root) so `SherpaSttEngine.loadFromDir` / `loadExplicit` resolve encoder, decoder, joiner, and tokens together. Never pass a lone component `.onnx` URI as the model identity for streaming STT.
*   **Spoke Routing:** The platform recognizer stays a speech-in row even when BindX STT models are installed (`SPOKE-07.15`). That row says it is not from BindX and cannot guarantee privacy. Selecting a BindX STT model sets `usesHubStt=true`. Selecting the platform row uses `SpeechRecognizer`.

### Neural Speech Synthesis (`ENG-06`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-06)
*   **Production Offline Synthesis (`ENG-06.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-06-1) Offline speech synthesis via `PiperTtsEngine` utilizing OnnxRuntime and raw G2P prosody. Operating as a pure neural transform engine ($\text{Text in} \rightarrow \text{PCM out}$), it streams synthesized raw 16 kHz PCM directly to the Lane 2 POSIX pipe. It contains zero Android audio APIs (`AudioTrack`, `AudioManager`). Automated regression tests (`TC-ENG-006`) execute in headless JVM / CI environments without hardware audio mocks. The engine runs in `:inference_worker` (`ENG-15.7`). That process split was phone-checked on SM-S938U on 2026-10-02.
*   **Audit Audio Hints (`ENG-06.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-06-3) Saves audit audio under `tts_audio/`. In the target architecture, audio file URIs and byte counts are stored as structured columns in the Room `InferenceAuditEntity` schema (`audioUri`, `audioBytes`) rather than parsed from bracketed text strings in the conversational response transcript.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) Active implementation divergence (legacy `[WAV Audio: N bytes, file: ...]` string hints in `responseText` vs. structured Room entity columns) is tracked in [`SPEC_GAP.md#gap-eng-02`](SPEC_GAP.md#gap-eng-02).
*   **Multi-Language Neural TTS & Script Model/Dictionary Support (`ENG-06.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-06-4) Extends on-device neural speech synthesis beyond English by supporting modular multi-language G2P dictionaries and language-specific Piper models/phoneme maps (e.g., Russian Cyrillic, CJK, Arabic). Enables dynamic dictionary switching or multi-model runtime dispatching so non-Latin scripts synthesize through local neural ONNX models without degrading to platform `TextToSpeech` fallback.
*   **Markdown Table Text Speech Synthesis Support (`ENG-06.5`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-06-5) Preserves text within markdown table rows during speech synthesis preprocessing. Replaces pipe delimiters with prosodic pause separators (commas and sentence periods) rather than discarding the table lines, preventing tabular information from being silently omitted.
*   **Alphanumeric Acronym & IP Address Normalization (`ENG-06.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-06-6) Extends `EnglishG2P` acronym evaluation to recognize alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) and spell them letter-by-letter without hardcoded dictionary entries. Injects comma/pause prosody tokens between IPv4 address octets to produce natural spoken cadence instead of continuous monotone digit slurring.
*   **Sidecar Deserialization Requirement:** Piper requires both `.onnx` weights and the adjacent `.onnx.json` config containing `phoneme_id_map` and sample rate. Loading via Android SAF (`content://`) must parse the adjacent JSON descriptor; failure to deserialize results in an empty phoneme dictionary and an unusable 0.5s audio chirp. Store Piper voices under app-specific storage (`file://`) to guarantee resolution.

---

## 3. Workload Priority Scheduler & Preemption Engine (`ENG-04`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04)
Workloads are governed by three hard scheduling tiers:
1.  `STREAMING_REALTIME` (`ENG-04.1` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-1)): Live STT audio chunk processing, VAD, and live vision camera frames.
2.  `INTERACTIVE_UI` (`ENG-04.1`): Active conversational LLM token generation, syntax highlighting, and UI state.
3.  `BATCH_BACKGROUND` (`ENG-04.1`): Offline vector indexing, background document ingestion, and image diffusion.

### Scheduling & Preemption Rules
*   **Serialization Trap Defense:** Audio at 16 kHz cannot sit in a naive FIFO queue behind a 7B parameter text job; doing so causes unrecoverable buffer lag or dropped frames.
*   **Cooperative Preemption (`ENG-04.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-2) Long-running text inference operates in short token chunks (~4 tokens), yielding ~20ms execution slices to allow real-time STT to drain sliding PCM audio buffers.
*   **Hardware / CPU Affinity (`ENG-04.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-3) If the target NPU/GPU driver does not support hardware context switching, non-preemptible matrix workloads remain on GPU/NPU while streaming STT is pinned to high-efficiency CPU cores (ARM NEON).
*   **Foreground Affinity & Swipe-Away (`ENG-04.3`):** Foreground spoke applications receive interactive priority. Tapping recent apps or swiping away demotes running tasks to batch background priority.

---

## 4. Additive Memory Residency & Streaming TTS Budget (`ENG-04`, `ENG-07`)

### Additive RAM Formula & Proportional Headroom Governor
$$\text{RAM}_{\text{active}} = \text{RAM}_{\text{OS}} + \sum_{m \in \text{Active}} \left( \text{Weights}_m + \text{KV\_Cache}_m + \text{ScratchBuffer}_m \right)$$

BindX enforces a strict 2.5 GB mobile RAM ceiling on baseline memory-constrained profiles (`ENG-07.1`), governed by dynamic proportional headroom calculations and pre-flight graph queries:

*   **Proportional Headroom Budgeting (`ActivityManager`):**
    Instead of fixed static byte floors that fail across diverse hardware tiers, the platform calculates dynamic headroom using Android's `ActivityManager.MemoryInfo`:
    $$\text{TargetHeadroom} = \max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$$
    $$\text{PermissibleFootprint} = \text{AvailMem} - \text{TargetHeadroom}$$
*   **Pre-Flight Graph Size Queries (`ENG-07.2` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2), `ENG-07.2.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2-1)):**
    Each native engine inspects and exposes the exact mmap tensor byte sizes and context allocation prior to execution:
    $$\text{CandidateFootprint} = \text{ModelWeightBytes} + \text{KVBytes}$$
    When a secondary modality is requested (e.g. image diffusion or concurrent TTS), the governor compares $\text{CandidateFootprint}$ directly against $\text{PermissibleFootprint}$. If it fits with dynamic headroom margin, co-residency is preserved (both models stay warm); if it does not fit, the platform sequentially stages execution or evicts the least recently used model before loading.
*   **Model load + TTFT logging (logcat; Room Future):** Hub logs `BindXPerf` samples for `load_ms` (model load only), `ttft_ms` (first token after generate starts — excludes load), and `gen_ms` (generation-only). COMPLETE/`InferenceAuditLog.durationMs` is **generation-only** so tok/s never divides by load+gen. In the target architecture, latency and timing breakdowns (`loadMs`, `generationMs`, `ttftMs`) belong exclusively in the out-of-band `InferenceStats` envelope delivered via `IInferenceCallback.onComplete(stats)`, never injected as pseudo-HTML comment strings into the chat stream. Load is surfaced separately in Spoke/Inspector when > 0. TODO: persist `ModelPerfSample` in Room for time-series graphs (`SPOKE-03.3`, `ENG-13`, `SPOKE-08.1`).
    *   *Architectural Alignment:* Out-of-band typed delivery via `InferenceStats` on `IInferenceCallback.onComplete` shipped in Step 7.3 (`SPOKE-03.3`). Remaining preview/audio decoupling tracked in [`SPEC_GAP.md#gap-eng-02`](SPEC_GAP.md#gap-eng-02).
*   **Smart peak-resource prediction (`ENG-07.5`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5) Hub predicts peak RAM for the specific **model + accelerator + context** combo, including items and cached binaries that combo would load (e.g. LiteRT OpenCL/NPU caches), and stages or refuses loads so the service **avoids crashing at all costs**. Do not implement now.
    *   **Resource-constraint acknowledgement (`ENG-07.5.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5-1) Silent clamping of valid values is wrong. When Hub must shrink `n_ctx`/context or rewrite resource params the app asked for validly, emit `HUB_FINAL_SAY` or add `RESOURCE_CONSTRAINT` on `InferenceAck` so Spoke can manage context gracefully (compact in chunks if context must shrink a lot mid-chat).
    *   **Prefer serial model loading over cutting context (`ENG-07.5.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5-2) When residency and requested context cannot both fit, prefer service resilience via serial load/unload of modalities/models before cutting context. Context shrink only after serial staging still cannot fit, and only with an `ENG-07.5.1` ack.
*   **Additive Multi-Turn Residency:** When RAM permits, the last-used LLM and Piper ONNX runtime remain warm across multi-turn interactions. Piper is not unloaded between sentence chunks.
*   **Idle Eviction Policy (`ENG-07.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-3) If no inference is requested for 60 seconds (`model_idle_timeout_ms`, clamped 30-120s), both LLM and Piper runtimes are completely unloaded.
*   **Graph Invalidation on OOM (`ENG-07.3`):** If an out-of-memory fault or corrupted synthesis occurs, the engine fails loud and invalidates the active `OrtSession` immediately. Damaged computation graphs must never be reused. Never unload the LLM mid-generation to free memory for TTS.

### Mid-Generation Streaming TTS Memory Budget Policy (`ENG-07.4`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-4)
```
LLM tokens (hub TEXT_LLM)
        │
        ▼
InferenceCoordinator          ◄── UI keeps raw markdown in the node
        │ visible deltas
        ▼
StreamingSentenceBuffer       ◄── sentence segmentation lives on the spoke
        │ completed sentences
        ▼
StreamingTtsBudget.decide()   ◄── OVERLAP | SERIAL | DEGRADED
        │
        ├─ SERIAL / DEGRADED ──► wait for onComplete ──► AudioAssistant.speak(full)
        └─ OVERLAP ──► enqueue each sentence while TEXT_LLM still runs
                              │
                              ▼
                    AudioAssistant (single-flight + play queue)
                              │ sanitizeForSpeech (synth path only)
                              ▼
                    Hub Modality.TTS  (Piper)  ──► WAV ──► MediaPlayer
```

> **Diagram Alt-Text:**  
> Mid-generation streaming TTS architecture. LLM tokens stream to spoke sentence buffer, which evaluates memory budget. If budget permits (OVERLAP), completed sentences stream to Piper TTS while LLM continues generating. Under memory pressure (SERIAL/DEGRADED), TTS waits for full response completion.

#### Budget Inputs & Headroom Thresholds

In the target architecture, budget decisions evaluate dynamic headroom against secondary synthesis requirements rather than rigid byte caps on primary models:

| Budget Parameter | Formula / Target Value | Meaning |
| :--- | :--- | :--- |
| `TargetHeadroom` | $\max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$ | Dynamic safety buffer reserved for Android OS and background services. |
| `PermissibleFootprint` | $\text{AvailMem} - \text{TargetHeadroom}$ | Maximum allowable RAM for co-resident secondary inference pipelines. |
| `PIPER_FOOTPRINT_BYTES` | **80 MB** | Coexistence cost for Piper ONNX weights + runtime workspace buffers. |

#### Decision Rules (Target Architecture)
1.  Override file / pref wins (`overlap` | `serial` | `degraded`).
2.  `lowMemory == true` -> **SERIAL** (logs low memory state).
3.  `availMem < TargetHeadroom` -> **DEGRADED** (sequential TTS, platform fallback on OOM).
4.  `PermissibleFootprint >= PIPER_FOOTPRINT_BYTES` -> **OVERLAP** (permits 2B–3B models to stream speech concurrently on 12–16 GB flagships whenever headroom is verified).
5.  Else -> **SERIAL** (safely serialized execution on RAM-constrained devices).

#### Warm OrtSession & Prefetch Rules
1.  Keep Piper `OrtSession` warm across multi-chunk playback of the same voice.
2.  Prefetch: Synthesize chunk $N+1$ via background worker while chunk $N$ is playing in `MediaPlayer`.
3.  Unload Piper only: before a new LLM `loadModel`, on 60s idle timeout, on explicit cancellation, on OOM, or when the voice model ID changes.

#### Spoke Override File
Force overlap mode for testing via ADB:
```bash
adb shell "mkdir -p /sdcard/Android/data/org.bindx.chat/files"
adb shell "echo overlap > /sdcard/Android/data/org.bindx.chat/files/tts_stream_mode"
# Options: auto | overlap | serial | degraded
```

#### G2P Pause Timing (Intra-WAV)
`EnglishG2P` maps punctuation to prosody pad tokens: commas insert ~150-300ms pauses, periods insert ~400-600ms pauses. Inter-sentence dead air must not come from model reload.

---

## 5. Android 15+ 16 KB Page Alignment (`ENG-08`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-08)
Modern Android 15 kernels (e.g., Samsung Galaxy S25 Ultra) enforce 16 KB virtual memory pages. Shared libraries compiled with 4 KB page boundaries fail to load:
*   **Linker Segment Alignment:** All compiled `.so` files must set ELF `LOAD` segment alignment to 16 KB boundaries by passing `-Wl,-z,max-page-size=16384` to CMake / linker.
*   **Zip Entry Alignment:** Set `android.packagingOptions.jniLibs.useLegacyPackaging = false` in AGP 8.5+ so `.so` files are uncompressed and aligned via `zipalign -P 16 -v 4`.
*   *Operational Commands & Verification:* See [`DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md).

---

## 6. Private Inference Worker Process (`ENG-15`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15)

To isolate core platform coordination from native runtime crashes, memory fragmentation, and GPU/NPU driver faults, all heavy neural inference executes in an isolated private sub-process: `org.bindx.runtime:inference_worker`.

### Architecture & Responsibility Separation

```mermaid
flowchart TD
    subgraph Client["Calling App (Spoke / Client SDK)"]
        SpokeUI["Spoke Client / UI"]
    end

    subgraph DaemonProcess["Main Daemon Process: org.bindx.runtime"]
        Service["BindXService (Public AIDL)"]
        Auth["App Identity & Cert Auth (SEC-02)"]
        Consent["Modality Consent Engine (SEC-03)"]
        Audit["Room Audit Database (AuditLogEntity)"]
        Lifecycle["Lifecycle & WakeLock Manager (ENG-09)"]
        DaemonNotif["Foreground Notification Manager (ID: 1001)"]
    end

    subgraph WorkerProcess["Worker Process: org.bindx.runtime:inference_worker"]
        WorkerService["InferenceWorkerService (Internal AIDL)"]
        NativeLlama["llama.cpp (CPU / KleidiAI)"]
        NativeLiteRT["LiteRT-LM (Adreno OpenCL)"]
        NativeQNN["QnnEngine (Hexagon NPU)"]
        NativeSherpa["Sherpa-ONNX STT (Zipformer / RNN-T)"]
        NativePiper["Piper TTS (ONNX Runtime)"]
        NativeSD["Stable Diffusion Engine"]
    end

    SpokeUI -->|"Lane 1: AIDL Control"| Service
    Service --> Auth
    Auth --> Consent
    Consent --> Lifecycle
    Lifecycle -->|"bindService(BIND_AUTO_CREATE | BIND_IMPORTANT)"| WorkerService
    WorkerService --> NativeLlama
    WorkerService --> NativeLiteRT
    WorkerService --> NativeQNN
    WorkerService --> NativeSherpa
    WorkerService --> NativePiper
    WorkerService --> NativeSD

    Service -->|"Lane 2: Returns Read FD (Pipe_Client)"| SpokeUI
    WorkerService -->|"Lane 2: Writes Pipe_Worker"| Service
    Service -.->|"Kernel splice() Bridge"| SpokeUI
    SpokeUI -->|"Lane 3: Ashmem Direct Buffer"| WorkerService
    SpokeUI -->|"Lane 4: Ashmem Ring Buffer (Write)"| Service
    Service -->|"Lane 4: Ashmem Ring Buffer (Read-Only)"| WorkerService

    WorkerService -->|"workerFinished (stats & bytes)"| Audit
```

| Responsibility Dimension | Main Daemon Process (`org.bindx.runtime`) | Private Worker (`:inference_worker`) |
| --- | --- | --- |
| **OS Role & Visibility** | Coordinates lifecycle; holds Foreground Notification `1001`. | Headless helper; bound via `BIND_IMPORTANT`. |
| **Android Permissions** | Holds system permissions (No `INTERNET`). | Inherits app domain; opens device nodes (`/dev/kgsl-3d0`, `/dev/adsprpc-smd`). |
| **Persistence & Auth** | Room DB, App Authenticator, Modality Consent, Settings. | **Zero DB access**. Pure compute slave. |
| **Memory Ceiling** | Base ART runtime baseline (~80–110 MB PSS; measured ~104 MB PSS, 217 MB RSS on emulator). | Hosts multi-gigabyte resident weight graphs and scratch buffers. |
| **Crash Blast Radius** | Survives native SEGV / driver faults; reports status to Spoke. | Discarded and recycled on hardware/driver panic. |

---

### 6.1 Process Guard & Initialization (`ENG-15.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-1)

* **Manifest Declaration:**
`InferenceWorkerService` is declared with `android:process=":inference_worker"` and `android:exported="false"`.

* **Early Process Detection:**
In `BindXApplication.onCreate()`, the process identity is resolved before initializing Room databases, notification channels, or background daemon coroutine pools:
* *API 28+:* Resolved via `Application.getProcessName()`.
* *API 26–27:* Resolved via `/proc/self/cmdline` (stripping trailing NUL bytes).

* **Startup Bypass:**
If execution is occurring within `:inference_worker`, initialization returns early, bypassing all daemon coordinator subsystems.

* **OS Priority & Foreground Binding:**
* The daemon binds the worker using `Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT`.
* **Execution-Scoped Dynamic Elevation (Android 14+ / API 34+):** The daemon elevates to `startForeground()` under `FOREGROUND_SERVICE_TYPE_DATA_SYNC` displaying Notification ID `1001` with the active calling app's icon *strictly during active generation*.
* *Text during active generation:* `"Preparing your answer for <App>…"`.
* **Idle Cached Process Discipline:** Upon turn completion (or cancellation), the daemon invokes `stopForeground(STOP_FOREGROUND_DETACH)`, removing the active notification. The idle daemon and `:inference_worker` sit as standard cached processes, allowing Android's memory management to discard clean pages from `mmap(MAP_PRIVATE)` without pinning foreground services.
* *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-03) Active implementation divergence (holding persistent notification 1001 while idle-warm vs. dynamic execution-scoped elevation) is tracked in [`SPEC_GAP.md#gap-eng-03`](SPEC_GAP.md#gap-eng-03).

---

### 6.2 Data Transport & Lane Handoff (`ENG-15.2`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-2)

The daemon coordinates pipe and memory descriptors as a **Kernel-Brokered Supervisor**, preserving zero-trust audit custody without paying user-space proxying overhead:

* **Lane 2 Kernel Pipe Splicing:**
  1. The client invokes `IBindXService.streamInference()`.
  2. The daemon provisions two pipe pairs: `Pipe_Worker` and `Pipe_Client`.
  3. The daemon returns the read end of `Pipe_Client` to the Spoke client and passes the write end of `Pipe_Worker` to `:inference_worker`.
  4. In the daemon, a kernel-level bridge forwards pages using the `splice()` / `tee()` system calls. Pages move directly between kernel page caches without entering the daemon's user-space heap.
  5. The daemon monitors descriptor boundaries, tracking real-time byte counts and detecting native EOF or crash events instantly.
  6. The native engine in the worker writes pure payload bytes (`IPC-02.3`). Out-of-band completion metrics are sent directly to the daemon via `workerFinished()`.

* **Native SIGPIPE Immunity & 5-Second Write Guard (`IPC-02.3`):** Native worker execution runtimes explicitly invoke `signal(SIGPIPE, SIG_IGN)` to prevent worker exit 141 if a client process dies mid-stream. Descriptor writes in `TokenPipeWriter` enforce non-blocking `poll()` bounded by a 5-second timeout, aborting stalled turns with `ERROR_TIMEOUT` and preventing engine deadlock.
* *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-04) Active implementation divergence (unbounded blocking pipe write deadlock and unhandled SIGPIPE crash) is tracked in [`SPEC_GAP.md#gap-ipc-04`](SPEC_GAP.md#gap-ipc-04).

* **Lane 4 Ashmem Audio Ring Buffer (`IPC-04.1`):**
  Audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, ~2 seconds of 16 kHz 16-bit mono PCM) shared between Spoke and Daemon, with a read-only descriptor forwarded to `:inference_worker`. Spoke writes PCM into the ring buffer and pings the daemon via lightweight index updates (<1 KB synchronous AIDL), eliminating double-hop Binder parcel forwarding.

* **Out-of-Band Audit Verification:**
  Upon turn termination, the worker signals the daemon with execution metrics (`chunks`, `promptTokens`, `completionTokens`, `durationMs`). The daemon validates that the worker's reported byte count matches the kernel pipe descriptor's tracked bytes, writes the authoritative Room audit record (`ENG-15.5`), and dispatches `IInferenceCallback.onComplete(stats)` to the client. If the worker crashes, the daemon detects pipe closure, writes a crash record, and emits `onError(510)`.

* **Large Inbound Prompts:**
Prompts $\ge 800\text{ KB}$ are transmitted over `largePromptPipe` using framed chunks (`IPC-02.1`), bypassing Binder parcel size limitations.

* **Lane 3 SharedMemory Forwarding:**
`InferenceRequest.frameMemory` is forwarded to the worker over AIDL. The worker invokes `SharedMemory.mapReadOnly()`, obtaining a direct `ByteBuffer` mapped directly to native tensors without heap copies.

* **One-Shot & Interim Cache Handling:**
Until session KV snapshots (`ENG-15.6`) are implemented, the worker clears the KV cache and opens a fresh LiteRT conversation on every call. A Gemma 4 audio recording longer than 30 seconds is the exception in `SPOKE-07.14.1`: its segments share one turn and the cache is not cleared between those segments (not implemented). A request with no `sessionId` stays one-shot: the cache is cleared before the prompt and nothing is written.

---

### 6.3 Lifecycle Status Passthrough (`ENG-15.3`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-3)

The worker dispatches granular execution milestones to the daemon via `IInferenceWorkerCallback.onStatusUpdate()`, and the daemon forwards them to `IInferenceCallback.onStatusUpdate()` (logging `TEST_IPC_01_2_STATUS`):

```mermaid
sequenceDiagram
    autonumber
    participant Spoke as Spoke Client
    participant Daemon as Daemon (BindXService)
    participant Worker as Worker (:inference_worker)

    Worker->>Daemon: onStatusUpdate(STATUS_LOADING_WEIGHTS, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_LOADING_WEIGHTS, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_WARMING_UP, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_WARMING_UP, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_GENERATING, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_GENERATING, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_IDLE, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_IDLE, details, elapsed)
```

* **Payload Invariants:**
Status updates follow the exact structured format: `v=1;modality=;modelId=;swapFrom=;swapTo=` with UTF-8 percent-encoded values.

* **Deduplication & Order:**
Each status code (`0` through `4`) is dispatched at most once per turn. Downward status regressions during an active turn are suppressed.

---

### 6.4 Failure Handling & Process Recycling (`ENG-15.4`)

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> BINDING: Inference Request
    BINDING --> IDLE_WARM: Service Connected
    IDLE_WARM --> RUNNING: executeInference()
    RUNNING --> IDLE_WARM: Generation Complete (0x03)

    RUNNING --> WORKER_CRASHED: Unexpected Death / SIGSEGV
    RUNNING --> RECYCLING: Hardware Delegate Fault (NPU/GPU)

    WORKER_CRASHED --> DISCONNECTED: Emit 510 on Lane 2 -> Unbind
    RECYCLING --> DISCONNECTED: Suppress 510 -> Kill PID -> Unbind

    DISCONNECTED --> BINDING: User Retry / Next Turn
```

#### Unexpected Worker Crash (Native SEGV / LMK Kill)

1. Worker terminates abruptly.
2. The daemon detects disconnection via `IBinder.DeathRecipient`.
3. The daemon writes in-band frame `0x04` (`ERROR_WORKER_CRASHED`, code `510`) to the Lane 2 pipe.
4. The daemon emits `STATUS_IDLE` across AIDL, closes the pipe write-end, and unbinds the dead service so Android does not keep `:inference_worker` alive.
5. Every registered turn listener is notified of the unexpected death.
6. The public client connection to `BindXService` remains **`CONNECTED`**.
7. The Spoke app catches `WorkerCrashedException` and renders an interactive retry card without dropping the IPC session. Tapping Retry binds a fresh worker process.

#### Controlled Hardware Failure Recycle (Delegate Fault)

1. If an OpenCL shader compilation fails or Qualcomm QNN driver faults with `HARDWARE_DELEGATE_FAULT`, the worker reports `onHardwareFailure` to the daemon.
2. The daemon transitions internal state to `RECYCLING`.
3. The worker writes `ERROR_WORKER_CRASHED` (510) and closes the pipe.
4. The daemon invokes `Process.killProcess(workerPid)` via `recycleWorker(forceKill = true)` and awaits binder death.
5. Because the daemon is in `RECYCLING` state, duplicate `510` errors and spurious crash logs are suppressed.
6. The dead worker is released, transitioning to `DISCONNECTED`; the next inference request spawns a clean worker process.
7. **Affordance Invariant:** A failed hardware delegate attempt terminates the turn immediately and does **not** silently fall back to CPU within that same turn. A RAM affordance skip still selects CPU. Same-backend LiteRT greedy sampler retry is not a CPU load.
8. **Verification Evidence:** Emulator verification used `ACTION_TEST_WORKER_SELF_TERMINATE` because `run-as` cannot signal the worker on that image. Real Adreno and Hexagon delegate fault traces remain `ENG-02.1.1` on physical SM-S938U.

---

### 6.5 Database & Audit Isolation (`ENG-15.5`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-5)

* **Zero Database Footprint in Worker:**
`:inference_worker` never instantiates Room databases, SQLite drivers, or local preferences.

* **Audit Handoff Contract:**
Upon execution termination, the worker invokes:
```kotlin
onExecutionFinished(
    chunksWritten: Int,
    promptTokens: Int,
    durationMs: Long,
    auditJson: String
)
```

* **Daemon Persistence:**
The daemon receives `auditJson` (carrying response text and completion count), unmarshals performance metrics, injects caller UID/package provenance, and executes the database insert into `AuditLogEntity` asynchronously on its I/O dispatcher. For image runs, `auditJson` names the PNG file under `generated_images/`; the daemon rebuilds the data URI for Room, and completion tokens stay 4.

---

### 6.6 Cross-Process Session State & Zero-Wear Room Audit Recovery (`ENG-15.6`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-15-6)

To prevent cold-load re-tokenization delays across turns while completely eliminating NAND flash wear and disk I/O latency spikes (avoiding raw 400 MB–1 GB KV cache serialization to disk):

* **Session Slot Key & In-Memory Isolation:**
Conversations are isolated per slot using the canonical composite session key: `(callingUid, callingPackage, clientSessionId, loadedModelId)` (`IPC-01.8`). Two conversations in the same app are two slots. Another app cannot continue this conversation, and distinct callers sharing a package name or Linux UID remain strictly partitioned.
* *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) Active implementation divergence (un-namespaced raw client session IDs and shared empty sinkhole) is tracked in [`SPEC_GAP.md#gap-ipc-05`](SPEC_GAP.md#gap-ipc-05).

* **Warm In-Memory Cache Retention:**
* *Active / Resident Sessions:* The raw KV cache tensors (`llama.cpp`) or live conversation states (`LiteRT`) remain warm in system RAM during active resident sessions. An ongoing conversation appends newly generated and user tokens directly without re-tokenization.
* *Switched Session:* When switching between active conversation sessions within the same model, in-memory KV slots are rotated if memory budgets allow.

* **Cold Unload & Zero-Flash-Wear Discard:**
* When a model is unloaded (due to idle timeout, modal swap, or memory trim), raw KV cache tensors are **discarded cleanly from RAM**. The engine does *not* serialize 400 MB–1 GB KV cache blobs to non-volatile flash storage (`session_kv/` is eliminated), protecting NAND flash endurance and preventing heavy I/O freezes.

* **Turn Reconstruction via Room Audit Log Replay:**
* When a previously dropped or evicted session resumes, the daemon reconstructs the prompt context deterministically by querying the persisted tokenized turn history and partial completions stored in the daemon's Room `InferenceAuditEntity` / `AuditLogDao`.
* The client or engine replays the canonical transcript turns to re-prime the KV state, seamlessly restoring context without disk-persisted tensor cache dependencies.

* **Silent Requests:**
Requests flagged with `InferenceRequest.silent = true` (e.g. background title generation or routing probes) carry `sessionId` and evaluate against the warm RAM cache without mutating session turn history, appending audit records, or displacing resident conversation states.

---

### 6.7 Auxiliary Modalities in Worker (`ENG-15.7`)

All native auxiliary runtimes are instantiated strictly inside `:inference_worker`:

| Engine Target | Modality Tag | Implementation Class | Native Libraries Loaded |
| --- | --- | --- | --- |
| **Streaming STT** | `SPEECH_TO_TEXT` | `SherpaSttEngine` | `libbindx_stt.so`, `libonnxruntime.so` |
| **Batch STT** | `SPEECH_TO_TEXT` | `WhisperEngine` | `libwhisper.so` |
| **Neural TTS** | `TEXT_TO_SPEECH` | `PiperTtsEngine` | `libpiper.so`, `libonnxruntime.so` |
| **Image Diffusion** | `TEXT_TO_IMAGE` | `QnnEngine` / `StableDiffusionEngine` | `libbindx_qnn.so`, `libcdsprpc.so`, `libQnnHtpV79Skel.so` |

* **Daemon Purity & Pure Transform Boundary:**
The daemon brokers the public AIDL call, consent, and Room audit, but never constructs auxiliary engines or loads their native libraries. Diagnostic probes invoke internal `runDiagnostic` in the worker. Furthermore, both `:bindx-service` and `:inference_worker` maintain zero imports of Android hardware audio APIs (`android.media.AudioRecord`, `android.media.AudioTrack`, `android.media.AudioManager`, `android.media.audiofx.AcousticEchoCanceler`, `android.media.audiofx.NoiseSuppressor`). Engines interact strictly with raw `ByteBuffer` memory-mapped buffers or standard I/O streams.

* **Audio Streaming Handshake (Lane 4):**
On `startAudioSession(sessionId)`, the daemon allocates a circular `SharedMemory.create("bindx_audio_ring", 65536)` (~64 KB) ring buffer. The daemon provides read/write access to `:audio-duplex` and passes a read-only descriptor (`PROT_READ`) to `:inference_worker`. The client library signals audio delivery via atomic index pings (`advanceAudioWritePointer(bytesWritten)`, <1 KB AIDL), eliminating double-hop `AudioChunk` Binder parcel forwarding. The daemon tracks audit byte metrics and writes `stt_audio/session_*.wav` files when Keep User Voice is enabled without copying audio parcels across process boundaries.

* **Streaming Transcripts:**
Interim recognition tokens emit across `onPartialTranscript()` to the daemon, which forwards them directly to the spoke's `onPartialToken()` callback. A Sherpa load failure invokes `onError` and does not fall back to Whisper.

* **Batch STT Transport:**
Batch STT executes via `executeInference` with modality `STT`: Whisper writes transcripts on Lane 2, and prompts $\ge 800\text{ KB}$ use `largePromptPipe`.

* **Diffusion Mutual Exclusion & Progress:**
Prior to launching Hexagon NPU image diffusion, the daemon evaluates dynamic headroom via `PermissibleFootprint` and pre-flight graph size queries: if the candidate diffusion footprint exceeds permissible headroom, the daemon issues an explicit `unloadResident("TEXT")` to guarantee that text LLM weights and multi-graph UNet binaries never collide in memory (`ENG-07.1`, `ENG-07.2`, `ENG-07.2.1`). The worker streams DDIM progress markers and sparse previews over Lane 2, and writes the final PNG to `generated_images/img_<timestamp>.png`.

* **Neural TTS Warm Sessions:**
TTS maintains a warm `OrtSession` across sentence chunks of the same voice (`ENG-06.2`), requires the adjacent `.onnx.json` sidecar, and records audio hints (`[WAV Audio: N bytes, file: /path/to/tts_audio/...]`). Switching voices triggers `unloadResident("TTS")`. Frame tag `0x03 COMPLETE` sets `completionTokens` to the number of `0x01` chunks written.

* **Memory Trimming & Native Flags:**
On `ComponentCallbacks2.onTrimMemory()` at `TRIM_MEMORY_RUNNING_LOW` or above, the daemon calls `unloadResident("ALL")` and `trimMemory` only if the worker is bound. `stable-diffusion.cpp` stays gated behind `bindx.buildSd=false` (`INFRA-10`).

* **Verification Evidence:**
Slice 3 phone-checked on physical Samsung Galaxy S25 Ultra (SM-S938U) on 2026-10-02: Piper cold-loaded `en_US-ryan-medium` and subsequent sentences reused the warm session; Sherpa NeMo returned live partial transcripts; QNN SD 1.5 generated imagery after text LLM eviction without daemon engine logs; Whisper Tiny verified in worker. Full JVM regression suite (`:bindx-service:testDebugUnitTest --tests org.bindx.runtime.*`) passes (161 tests, 0 failures).

---

## 7. Auxiliary Runtimes & Execution Protection (`ENG-05`, `ENG-09`..`ENG-14`)
*   **Execution Wake Locks (`ENG-09`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-09) Active inference acquires `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) in `LifecycleManager` to prevent Android CEM freezer traps when the screen turns off.
*   **On-Device Image Diffusion (`ENG-05`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05) Multi-graph pipeline executing on Qualcomm Snapdragon 8 Elite Hexagon v79 NPU via QNN (`text_encoder.bin`, `unet.bin`, `vae.bin`). Verified on device via `TC-ENG-005` with latency ~4.4s and peak RSS 1220 MB (< 2.5 GB ceiling).
    *   **First Proof (`ENG-05.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-1) Stable Diffusion 1.5 context binaries loaded on Hexagon v79 NPU via FastRPC (`libcdsprpc.so`, `libQnnHtpV79Skel.so`). The text-encoder graph is accepted as `stable_diffusion_v1_5_text_encoder`, `text_encoder`, `textEncoder`, or `model`. UNet is accepted as `stable_diffusion_v1_5_unet`, `unet`, or `model`. VAE is accepted as `stable_diffusion_v1_5_vae`, `vae`, `vae_decoder`, or `model`.
    *   **Delivery (`ENG-05.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2) Markdown image data URI delivered on `onToken` with PNG file written to app storage (`generated_images/img_<timestamp>.png`).
        *   **Progressive Step Previews & Progress Indication (`ENG-05.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-1) During multi-step QNN DDIM sampling, Hub streams incremental **progress** and optional **preview frames** so Spoke shows resolving imagery + percent instead of an idle spinner. In the target architecture, progress updates and intermediate preview frames stream across dedicated out-of-band typed channels (typed IPC event callbacks or distinct binary preview frame tags on Lane 2), completely separated from the final text content stream. Previews carry raw or compressed binary images directly without Base64 text-expansion overhead, and progress updates emit structured integers (`step`, `total`, `pct`). Final PNG delivery remains ENG-05.2 (`![…](data:image/png;base64,…)` on the token pipe, then `onComplete`).
            *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) Active implementation divergence (ad-hoc markdown wire tags `<!--bindx:diff-progress-->` and `<!--bindx:diff-preview-->` on the token pipe vs. typed out-of-band preview events) is tracked in [`SPEC_GAP.md#gap-eng-02`](SPEC_GAP.md#gap-eng-02).
            *   **Native cadence:** After each DDIM reverse step, emit progress. Decode latents through the resident VAE for a preview on a **sparse** schedule by default (~every `max(1, steps/5)` milestones, including an early frame). Preview cadence is a product/perf tradeoff — extra VAE passes add latency.
            *   **Inspect all steps (opt-in):** `ImageGenerationParams.inspectAllSteps` (default **false**) and/or Hub Model Tuning toggle **Inspect all steps**. When either is on, emit a preview for **every** denoise step (Inspector/debug). Default remains off for performance. Hub OR request enables (no Important! lock on this debug dial).
            *   **Spoke:** Show progress (status line / route suffix). On each preview or final image event, **replace** the in-bubble image markdown rather than appending stacked images. Final ENG-05.2 PNG replaces the last preview.
            *   **Visual continuity:** DDIM with `eta=0` is deterministic but **discrete**. Sparse decode intervals will **jump** between frames (structure appears, then detail). Even every-step inspect mode is stepwise, not motion-interpolated; denser previews look smoother but still step.
        *   **Diffusion Parameter Model Tuning (`ENG-05.2.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-2) Per-model tuning for `TEXT_TO_IMAGE` models in BindX Manager (`ModelTuningSheet.kt`) exposing sliders and inputs for Inference Steps (1–100, default 15), Guidance / CFG Scale (1.0–15.0, default 7.5), Negative Prompt text, and Seed configuration, each with an **Important!** Hub-lock checkbox (ENG-05.2.3). Inapplicable acceleration selector cards (AUTO / GPU / CPU) are suppressed because mobile diffusion graph binaries run dedicated on the Qualcomm Hexagon NPU. Text sampling dials (max tokens / temperature) also expose Important! locks.
        *   **SDK & AIDL Diffusion Parameter Exposure (`ENG-05.2.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-3) Spoke apps pass generation knobs on a thin `InferenceRequest` envelope using nested parcelable bags (greenfield; no mega-optionals on the envelope itself). The control-lane mirror of this contract is `IPC-01.1.1` in [`SPEC_IPC.md`](SPEC_IPC.md).
            *   **Parameter bags:** `TextGenerationParams` carries `temperature`, `maxTokens`, and `applyChatTemplate` (null means unset / use Hub defaults). `ImageGenerationParams` **today** carries `steps`, `cfgScale`, `seed`, `negativePrompt` (blank or zero means unset), and `inspectAllSteps` (boolean, default false — ENG-05.2.1 every-step previews). Image knobs apply on the QNN/binary diffusion path; Stable Diffusion native CFG wiring is ignored for now.
            *   **Steps max (decision 2026-09-28):** Hub coerce `DIFFUSION_STEPS_MIN..MAX` is **1–100** (was 1–50). Evidence: (1) HF Diffusers SD1.5 default `num_inference_steps=50` but hard scheduler ceiling is `num_train_timesteps` (1000) — DDIM rejects only `steps > 1000`; (2) Qualcomm `ai-engine-direct-helper` SD1.5 sample calls `scheduler.set_timesteps(user_step)` and loops `range(user_step)` with no engine 50 cap (demo comment `{20,30,50}` is UX guidance, not HTP limit); (3) BindX native `DdimScheduler` accepts any positive step count — the old 50 was prefs/`ModelTuningSheet` only. Soft caveat: AI Hub UNet uint16 timestep scale (~0.01477) saturates t≳969 (early trailing timesteps may share q=65535); that is calibration, not a reason to keep max 50. Latency/thermals grow ~linear with steps (product tradeoff).
            *   **Future `ImageGenerationParams` fields (request flags first; Model Tuning UI optional later):** fuller SD1.5 control without waiting on Hub sliders. Spec intent — implement on the bag + engine path; Hub prefs remain optional mirrors where a dial exists.
                *   **`numOutputs` / `numSamples` (Int, 0=unset, default 1):** generate N images per request (distinct seeds derived from base seed). Hub may clamp for RAM/thermal. Prefer request flag before Hub UI.
                *   **`initImage` (URI and/or bytes pipe):** base / img2img source. Prefer content URI or Lane-3 frameMemory; large blobs use the existing POSIX/bytes pipe pattern rather than Binder megabytes. Ties to `ENG-05.3` / IMG-07 when wired.
                *   **`strength` (Float, 0=unset):** img2img denoise strength in (0,1]; ignored when no init image.
                *   **`width` / `height` (Int, 0=unset):** requested output resolution. **Today** AI Hub SD1.5 QNN graphs are fixed **512×512** (latent 64×64×4); non-512 requests ack `CLAMPED` (or `HUB_FINAL_SAY`) to 512 until a multi-profile / sd.cpp path exists (`ENG-05.6`). Spec still exposes the flags so apps can send intent early.
                *   **Hub vs request flags:** same ENG-05.2.3 precedence (User→App→Hub + Important!). New fields may ship as **request-only** initially (no Model Tuning slider) until UI catches up; unset falls through to engine defaults.
            *   **Unified Hierarchical Cascading Precedence:** Generation dials and system instructions follow the unified cascading config model: $\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$. The per-dial and per-prompt **Important!** Hub lock in BindX Manager Model Tuning grants Hub immutable final-say over the app request. (The User layer is specified for future personalization; shipping resolvers implement App → Hub + Important!).
            *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-01) Active implementation divergence (legacy asymmetric prompt precedence vs. generation dials) is tracked in [`SPEC_GAP.md#gap-ast-01`](SPEC_GAP.md#gap-ast-01).
            *   **Asked ≠ provided acknowledgement:** Whenever Hub (or the engine) does not honor the value the app asked for, the daemon emits `IInferenceCallback.onParamsAcknowledged(InferenceAck)`. The Kotlin SDK surfaces the same payload as `InferenceEvent.ParamsAcknowledged`. The ack is primarily a **shield for app developers**: spokes can explain performance or quality outcomes when Hub/engine overrode a request the app cannot control (end users may otherwise blame the spoke). Notifying the *end user* is **case-by-case** product policy—not an automatic toast for every ack.
            *   **`InferenceAckReason` codes** (comma-separated on `InferenceAck.reasons`; one or more may apply):
                *   **`CLAMPED`:** Hub accepted the app's dial but forced it into an allowed range before execution. *Example:* the app asks for `steps = 150`; Hub clamps to the Model Tuning max (100) and acks `CLAMPED` with `providedImageParams.steps = 100`.
                *   **`IMPORTANT_OVERRIDE`:** The dial's **Important!** Hub lock was checked, so Hub's saved value replaced the app's request. *Example:* Spoke asks for `cfgScale = 3.0`, but Hub Important! locks CFG at 7.5; the run uses 7.5 and acks `IMPORTANT_OVERRIDE`.
                *   **`MODEL_SUBSTITUTION`:** Hub could not (or would not) run the exact model or minimum tier the app asked for, and substituted another catalog model. *Example:* the app prefers a Large TEXT_LLM that is missing or disabled; Hub selects a Medium model and acks `MODEL_SUBSTITUTION` with `askedModelId` / `providedModelId` filled in.
                *   **`HUB_FINAL_SAY`:** Catch-all when Hub policy, not a simple clamp or Important! dial, is the reason asked ≠ provided (for example a Hub-wide safety or resource policy that rewrites params). Prefer a more specific reason when one applies; use `HUB_FINAL_SAY` when only Hub authority explains the change.
                *   **`RESOURCE_CONSTRAINT` (Future — `ENG-07.5.1`):** Hub rewrote resource-related params (e.g. `n_ctx`/context) because predicted peak load cannot fit. Prefer this specific reason over silent clamp; until shipped, `HUB_FINAL_SAY` may carry the same signal.
            *   **`allowCloudFallback`** remains a placeholder; selective remote escalation is future work.
            *   **Verification:** JVM unit tests cover resolvers and ack CSV parsing. GPU/NPU diffusion E2E (Important! override + ack) **phone-verified by Lev 2026-09-28** (see [`TESTING.md`](../TESTING.md) ENG-05.2.3).
        *   **Diffusion Quality & Step Schedule Investigation (`ENG-05.2.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-4) Shipped (Manual Test, phone Lev 2026-09-28). Root fixes: (1) stop double `latent/0.18215` before AI Hub `VaeDecoderQuantizable` (scale already baked in — double scale crushed contrast / purple cast); (2) `clip_sample=false` per SD1.5 `scheduler_config.json` (true collapsed high-CFG multi-step subjects); (3) CLIP `</w>` vocab in OpenAI/sd.cpp order (unordered_map scramble mis-conditioned prompts); (4) prior slices kept — HF trailing DDIM, `final_alpha=1.0`, metadata-driven TE/UNet/VAE quant. Hub steps max raised **50→100** (prefs constant; no QNN hard limit).
    *   **Real:** modality `TEXT_TO_IMAGE` is brokered by the daemon to `:inference_worker`, which runs `QnnEngine`. The call reports `onRoutingDecided`, calls `unloadResident("TEXT")` before the Hexagon graphs load, executes the text encoder, UNet denoising loop, and VAE decoder, writes a PNG under `generated_images/`, returns a markdown data URI on the Lane 2 pipe, followed by `onComplete` and a daemon Room audit (`ENG-15.7`).
*   **Image-to-Image Edit (`ENG-05.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-3) Not in the MVP. IMG-07 is a candidate after SD-Turbo is measured. The same stack would take a Lane 3 `frameMemory` image plus the text prompt and return an edited image through the `ENG-05.2` data URI. A request with no frame stays text-to-image.
*   **Image Engine Router (`ENG-05.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-4) After both engines exist, an unpruned SD 1.x / 2.x / SDXL `.safetensors` or `.gguf` goes to `stable-diffusion.cpp`. A pruned UNet or a QNN context bin (SDXS, SnapFusion, BK-SDM, W8A16) goes to ORT-QNN. Task order is IMG-10 then IMG-19.
    *   **Phase 1 Library (`ENG-05.4.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-4-2) `stable-diffusion.cpp`, Adreno OpenCL, built first (IMG-02). Standard checkpoints, then LoRA (IMG-05), image-to-image (IMG-07), and inpaint (IMG-08). Not vendored. Rejects pruned graphs such as SDXS.
    *   **Vulkan backend on Adreno 830 (ENG-05.4.2 / INFRA-10):** Prefer OpenCL/QNN image paths; bypass stable-diffusion.cpp Vulkan on Qualcomm Adreno 830 (proprietary driver compiler bugs). Native libbindx_sd Vulkan build remains opt-in ( indx.buildSd); default off per INFRA-10.
    *   **Phase 2 Library (`ENG-05.4.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-4-1) ONNX Runtime QNN Execution Provider on Hexagon HTP (IMG-11), after IMG-10. W8A16. Three static graphs per model. `onnxruntime-android` 1.28.0 does not register the QNN EP. `QnnEngine` only maps `.serialized.bin` files for the text path.
    *   **Phase 3 Library (`ENG-05.4.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-4-3) PyTorch ExecuTorch with the Qualcomm backend (IMG-20). `torch.export`, no ONNX step. Not in the tree. Starts only after a Phase 2 image has been measured.
*   **Phase 2 Stage Residency (`ENG-05.5`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-5) IMG-14. Encode, unload the text encoder, denoise, unload the UNet, decode, unload the VAE. Peak RSS stays under the 2.5 GB ceiling (`ENG-07.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-1)). The LLM eviction in `ENG-07.2` still happens before the first image stage. SDXS uses a TAESD decode.
*   **Phase 2 Graph Profiles (`ENG-05.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-6) IMG-12 and IMG-13. First profile is 512×512, batch 1, prompt length 77. The export runs off device. The daemon compiles or loads a context for HTP v79 (`libQnnHtpV79Skel.so` on Snapdragon 8 Elite / SM8750). A v73 or v75 binary does not cover that device. The compile reads a local file and does not add `INTERNET`.
*   **Image Checkpoint Roster (`ENG-05.7`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7) Checkpoints in [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md). They are not members of the curated starter pack (`AST-03`).
    *   **Phase 1 Checkpoints (`ENG-05.7.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-1) SD-Turbo (IMG-04), DreamShaper 8 + LCM-LoRA and Realistic Vision v5.1 + LCM-LoRA (IMG-06), SDXL-Lightning (IMG-09). SDXL-Lightning's planning RSS is 3.8–4.2 GB, so it waits on a flagship exception to the 2.5 GB ceiling.
    *   **Phase 2 Checkpoints (`ENG-05.7.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-2) SDXS-512-DreamShaper (IMG-15), SnapFusion and BK-SDM-v1.5 (IMG-16), Qualcomm AI Hub SD 1.5 (IMG-17), and W8A16 SD-Turbo (IMG-18), all on ORT-QNN.
    *   **Phase 3 Checkpoints (`ENG-05.7.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-3) `torch.export` SD 1.5 and SD-Turbo (IMG-21), then a mobile DiT whose operators are not stable in ONNX (IMG-22).
    *   **Phase 1 Conditioning (`ENG-05.7.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-4) LoRA (IMG-05), image-to-image (IMG-07), and inpaint (IMG-08) on `stable-diffusion.cpp`. Inpaint needs a mask contract. Lane 3 carries one frame today. A list of frames is `IPC-03.3`.
*   **System 1 Decision Runtime (`ENG-14`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14) Laya is an on-device Apache-2.0 encoder, the open local counterpart of the hosted Jev decision API. It is not an autoregressive chat model.
    *   **Checkpoints (`ENG-14.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14-1) Ship the English checkpoint and the multilingual checkpoint as local weights ([Laya local model reference](https://x.com/suraj_sharma14/status/2102254059151565233)). No network fetch at inference time.
    *   **Typed Result (`ENG-14.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14-2) One forward pass returns `choice` (a label from the caller-supplied options), `score` (a value on the caller-supplied rubric), or `noul` (a calibrated yes/no). The daemon delivers that structure on completion. It does not synthesize prose tokens. Consent uses modality `SYSTEM_1`.
*   **Multimodal Vision Projectors (`ENG-12.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-12-1) Ingests camera frames and documents using `mmproj` models (`mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream) to evaluate visual tokens alongside prompts.
*   **Native Omnimodal Execution & Image Input Pipeline (`ENG-12.2` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-12-2), `ENG-12.3` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-12-3)):** Gemma 4 E2B/E4B, SmolVLM, and Moondream run image tokens through `libmtmd` (`ENG-12.2`). The catalog row stays the text GGUF. The vision tower is the sibling `mmproj*.gguf` already stored on `LocalModelEntity.pairedProjectorUriString` (for example `mmproj-gemma-4-E2B-it-BF16.gguf`). After the text model is resident, load calls `mtmd_init_from_file` on that file. A text GGUF with no paired projector does not initialize `libmtmd`. A paired projector that fails to initialize fails the load and unloads the text model. Paired projector load verified on device (`MMPROJ_LOADED vision=1 audio=1`). One Lane 3 frame is what shipped and was checked on device. A list of frames, bounded by total pixel bytes, is `IPC-03.3`. A request that carries a Lane 3 frame reads that direct RGBA buffer, packs RGB, and evaluates it with `mtmd_tokenize` and `mtmd_helper_eval_chunks` (`ENG-12.3`). A request with no resident projector fails instead of ignoring the image. The voice session is not part of this path. Visual QA verified on device (105s CPU vision tower on Gemma 4 E2B + Q8_0 mmproj).
*   **Multimodal Visual Patch Token Accounting (`ENG-12.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-12-4) When an inference request carries Lane 3 image frames processed through `libmtmd` or a vision encoder, the native worker and pipeline must calculate and include the visual patch tokens (e.g. 256, 576, or model-specific patch grid count) in `WorkerTurnEnd.promptTokens` and Room `InferenceAuditLog.promptTokens`. Fixes the audit metering defect where image tokens are omitted from prompt token counts.
*   **Vector Embeddings & Document Ingestion for RAG (`ENG-10.1` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-1), `ENG-10.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-2)):** Supports small embedding models (`all-MiniLM-L6-v2`, `bge-micro`) for on-device vector search and prompt retrieval grounding (`ENG-10.1`). Document ingestion pipelines parse `.txt`, `.pdf`, and `.md` files via SAF into chunked text embeddings stored in a local SQLite vector table (`DocumentChunkEntity`) queried dynamically during inference (`ENG-10.2`).
*   **Multi-App Local RAG & Semantic Search Service API (`ENG-10.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-3) Exposes an inter-app semantic search and document retrieval IPC interface on `:bindx-service`. Multiple client applications can register local document collections with BindX to be parsed, chunked, and embedded by the shared on-device embedding runtime, and query top-$k$ semantic matches without embedding redundant vector databases in each app.
*   **Watchdog Throttling (`ENG-11`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-11) Monitors device thermal envelopes and battery draw, asserting throttle limits if rogue spoke apps initiate continuous inference loops.
*   **Multi-Model Benchmark Harness (`ENG-13`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-13) Benchmark suite in BindX Manager for comparative speed (tok/s), Time-To-First-Token (TTFT), serial load/unload cycles, blind testing, and side-by-side TTS evaluation.

---

## 8. Model Tuning & Sampling Controls (`ENG-02.7`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7)
*   **UI Hierarchy & Progressive Disclosure (`ENG-02.7.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-1) Replace flat slider lists with structured collapsible categories or tabs (*Core Generation*, *Sampling Parameters*, *Hardware & Memory*) to maintain clean readability while supporting granular parameter control.
*   **Modality-Aware Context Window:** `n_ctx` slider presets range from 512 to 32,768 for TEXT_LLM/VISION (recommended 4096 or sidecar config); 512 to 2048 for TTS/STT (recommended 512).
*   **CPU Threads:** Default is calculated as `cores / 2` clamped to `[2, 8]`, labeled `Default: N (device)`.
*   **Sampling Knobs & Discrete Stepping (`ENG-02.7.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-2) Sliders snap to logical step intervals (e.g., `temperature` step: `0.05`, `n_ctx` step: `512` or powers of 2, `top_p` step: `0.01`):
    *   Max tokens (`n_predict`): 256-32768 (default 2048, step 256).
    *   Top K: 1-100 (default 40, step 1).
    *   Top P: 0.0-1.0 (default 0.95, step 0.01).
    *   Temperature: 0.0-2.0 (default 0.8, step 0.05).
*   **Manual Numeric Input Dialogs (`ENG-02.7.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-3) Tapping any numeric parameter value label opens an alert dialog containing an `OutlinedTextField` for direct keyboard numeric entry, with strict clamp validation against allowed bounds ($[\min, \max]$).
*   **Cycling Status Phrases:** User-facing status indicators replace raw step tokens: *"Thinking..."*, *"Imagining..."*, *"Painting canvas..."*, *"Composing structure..."*, *"Refining details..."*.
