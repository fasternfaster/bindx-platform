# Specification: Native Engine, Lifecycle & Hardware Architecture (`ENG`)

## 1. Engine Decoupling & Hardware Acceleration Backends (`ENG-01`, `ENG-02`)
BindX decouples native inference runtimes across common contracts defined in `:bindx-common` (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`):

*   **Direct Virtual Memory Mapping (`ENG-01`):** Native engines map `.gguf` weights directly into process virtual memory via `mmap(MAP_PRIVATE)` from uncompressed file descriptors (`pfd.detachFd()`), preventing duplicate multi-gigabyte heap allocations. Memory is automatically unmapped on `ComponentCallbacks2.onTrimMemory()`, on 60s idle timeout, or during modal eviction.
*   **llama.cpp Runtime (`ENG-01`):** Integrated as a Git submodule in `bindx-service/src/main/cpp/llama.cpp`. Built with `-O3 -DNDEBUG`, ARM NEON vectorization for `arm64-v8a`, and AVX2/FMA/F16C SIMD intrinsics for x86_64 emulator targets. Streams tokens across JNI to Kotlin AIDL pipelines.
*   **LiteRT Engine (`ENG-02`):** Google LiteRT-LM runtime isolated in `:engine-litert` (preventing experimental Kotlin 2.3 metadata leakage into the base app). Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`.
*   **Qualcomm Hexagon HTP / QNN (`ENG-02`):** Integrated via `QnnEngine` (`libbindx_qnn.so`). Dynamically resolves `libQnnHtp.so` and executes `resolveFastRpcSearchPaths(context)` targeting device vendor partitions (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`). Injects `ADSP_LIBRARY_PATH` strictly prior to native library initialization, enabling native Hexagon V79 NPU execution while preserving a zero-bloat, single-APK workflow (`bindx-service-debug.apk`).
*   **MediaTek NeuroPilot (`ENG-02`):** Dedicated NeuroPilot runtime plugin alongside Vulkan/CPU for Dimensity APU acceleration (planned).
*   **Hardware Acceleration Tuning Cards:** User-facing selection cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) persisted in `ModelTuningPrefs`. `LifecycleManager` dynamically reloads models on preference changes without waiting for idle timeouts.

### Hardware Cascade Logic
1.  **`AUTO` (Default):**
    *   `.litertlm` bundles: inspects binary for ahead-of-time (AOT) Qualcomm subgraphs (`TF_LITE_AUX`). If present, routes to Hexagon NPU. If absent, routes to Adreno GPU via OpenCL. Falls back to multi-core CPU.
    *   `.gguf` weights: routes to multi-core NEON CPU (`LlamaEngine`).
    *   `.serialized.bin` contexts: routes to Hexagon HTP NPU (`QnnEngine`).
2.  **`PREFER_GPU`:** Targets Qualcomm Adreno GPU OpenCL kernels directly (`libOpenCL.so` / MLDrift). Bypasses NPU. Falls back to CPU if GPU driver fails or shaders fail to compile.
3.  **`PREFER_NPU`:** Targets Qualcomm Hexagon Tensor Processor (HTP). Minimizes power and thermal draw. Falls back to GPU, then CPU.
4.  **`CPU_ONLY`:** Disables all hardware delegates; forces execution onto ARM NEON CPU cores.

### Snapdragon 8 Elite (SM8750 Baseline) Benchmark Matrix

| Format | Engine Implementation | Runtime Module | Primary Hardware Target | Acceleration Preference | SM8750 Throughput / Latency | Tested Models |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`.litertlm`** | `LiteRtLlmEngine` (LiteRT-LM 0.17+) | `:engine-litert` | Qualcomm Adreno 830 GPU (`libOpenCL.so`) | `AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY` | **42.9 tok/s** (~23 ms/tok) on GPU; **31.7 tok/s** on CPU; **15.5 tok/s** on NPU compiler plugin | `gemma-4-E2B-it.litertlm`, `gemma-4-E4B-it.litertlm` |
| **`.gguf`** | `LlamaEngine` (native `bindx_llama`) | `:bindx-service` | Multi-core ARM CPU (NEON / KleidiAI) | `AUTO`, `CPU_ONLY` | **81.8 tok/s** (Qwen 0.5B); **28–35 tok/s** (Gemma 2B Q4_0); **45 tok/s** (Bonsai 1.7B) | `qwen2.5-0.5b-instruct-q4_k_m.gguf`, `gemma-4-E2B_q4_0-it.gguf`, `Bonsai-1.7B-Q1_0.gguf` |
| **`.serialized.bin`** | `QnnEngine` (QNN 2.22 SDK) | `:bindx-service` | Qualcomm Hexagon HTP v79 NPU | `PREFER_NPU`, `AUTO` | Direct NPU execution (< 15 ms latency) | Qualcomm AI Hub QNN Context Binaries |
| **`.onnx` (TTS)** | `PiperTtsEngine` (ONNX Runtime) | `:bindx-service` | ARM CPU / NNAPI | Default | Real-time factor < 0.15 (mid-gen streaming) | `piper-en_US-lessac-low.onnx`, `en_US-ryan-medium.onnx` |
| **`.bin` (STT)** | `WhisperEngine` (`whisper.cpp`) | `:bindx-service` | ARM CPU (NEON) | Default | Batch transcription < 1.2s per 5s audio | `whisper-tiny.en.bin` |

---

## 2. Audio Pipeline Runtimes: STT & TTS (`ENG-03`, `ENG-06`)

### On-Device Streaming STT (`ENG-03`)
*   **Batch Whisper Deprecation:** Whisper batch execution via `whisper_full` is unusable for interactive live voice. The 30-second fixed encoder window lacks streaming word partials, causes audio processing timers to climb 30s+, and ignores mic-stop events until late batch completion.
*   **Streaming STT Architecture:** Production interactive voice routes to streaming on-device STT (Sherpa-ONNX Zipformer / RNN-T, Moonshine, or Vosk).
*   **Latency Budget:** Partial transcription tokens emit to the spoke voice HUD within 250ms of speech onset. Tapping mic-stop immediately finalizes transcription without background hangs.
*   **Spoke Routing:** Sets `usesHubStt=true`, fully retiring platform `SpeechRecognizer` fallbacks and eliminating external cloud privacy notices.

### Neural Speech Synthesis (`ENG-06`)
*   **Production Offline Synthesis:** Offline speech synthesis via `PiperTtsEngine` utilizing OnnxRuntime and raw G2P prosody.
*   **Warm Session Lifecycle:** Maintains a warm `OrtSession` across sentence chunks of the same voice, eliminating ~1s inter-chunk pauses. Streams mid-generation sentences.
*   **Audit Audio Hints:** Saves audit audio under `tts_audio/` with spaces after file path hints (`[WAV Audio: N bytes, file: /data/user/0/.../tts_audio/...wav]`).
*   **Sidecar Deserialization Gotcha:** Piper requires both `.onnx` weights and the adjacent `.onnx.json` config containing `phoneme_id_map` and sample rate. Loading via Android SAF (`content://`) must parse the adjacent JSON descriptor; failure to deserialize results in an empty phoneme dictionary and an unusable 0.5s audio chirp. Store Piper voices under app-specific storage (`file://`) to guarantee resolution.

---

## 3. Workload Priority Scheduler & Preemption Engine (`ENG-04`)
Workloads are governed by three hard scheduling tiers:
1.  `STREAMING_REALTIME`: Live STT audio chunk processing, VAD, and live vision camera frames.
2.  `INTERACTIVE_UI`: Active conversational LLM token generation, syntax highlighting, and UI state.
3.  `BATCH_BACKGROUND`: Offline vector indexing, background document ingestion, and image diffusion.

### Scheduling & Preemption Rules
*   **Serialization Trap Defense:** Audio at 16 kHz cannot sit in a naive FIFO queue behind a 7B parameter text job; doing so causes unrecoverable buffer lag or dropped frames.
*   **Cooperative Preemption:** Long-running text inference operates in short token chunks (~4 tokens), yielding ~20ms execution slices to allow real-time STT to drain sliding PCM audio buffers.
*   **Hardware / CPU Affinity:** If the target NPU/GPU driver does not support hardware context switching, non-preemptible matrix workloads remain on GPU/NPU while streaming STT is pinned to high-efficiency CPU cores (ARM NEON).
*   **Foreground Affinity & Swipe-Away:** Foreground spoke applications receive interactive priority. Tapping recent apps or swiping away demotes running tasks to batch background priority.

---

## 4. Additive Memory Residency & Streaming TTS Budget (`ENG-04`, `ENG-07`)

### Additive RAM Formula
$$\text{RAM}_{\text{active}} = \text{RAM}_{\text{OS}} + \sum_{m \in \text{Active}} \left( \text{Weights}_m + \text{KV\_Cache}_m + \text{ScratchBuffer}_m \right)$$

BindX enforces a strict 2.5 GB mobile RAM ceiling:
*   **Sequential Modality Staging:** High-footprint runtimes are mutually exclusive. `LifecycleManager` automatically evicts LLM context and unloads native weights before initializing diffusion models (`BK-SDM-Tiny LCM`).
*   **Additive Multi-Turn Residency:** When RAM permits, the last-used LLM and Piper ONNX runtime remain warm across multi-turn interactions. Piper is not unloaded between sentence chunks.
*   **Idle Eviction Policy:** If no inference is requested for 60 seconds (`model_idle_timeout_ms`, clamped 30–120s), both LLM and Piper runtimes are completely unloaded.
*   **Graph Invalidation on OOM:** If an out-of-memory fault or corrupted synthesis occurs, the engine fails loud and invalidates the active `OrtSession` immediately. Damaged computation graphs must never be reused. Never unload the LLM mid-generation to free memory for TTS.

### Mid-Generation Streaming TTS Memory Budget Policy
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

#### Budget Inputs & Thresholds

| Threshold Constant | Default Value | Meaning |
| :--- | :--- | :--- |
| `OVERLAP_MIN_AVAIL_BYTES` | **1.2 GB** | Device available RAM must be above this AND LLM size <= max to allow simultaneous overlap. |
| `OVERLAP_MAX_LLM_BYTES` | **800 MB** | Gemma-sized models (~3 GB) always exceed this, forcing SERIAL mode. |
| `SERIAL_MIN_AVAIL_BYTES` | **400 MB** | Below this threshold, mode becomes DEGRADED (sequential TTS, platform fallback on OOM). |
| `PIPER_FOOTPRINT_BYTES` | **80 MB** | Heuristic coexistence cost for Piper ONNX weights + runtime workspace. |

#### Decision Rules
1.  Override file / pref wins (`overlap` | `serial` | `degraded`).
2.  `lowMemory == true` → **SERIAL** (logs low memory state).
3.  `availMem < SERIAL_MIN_AVAIL_BYTES` → **DEGRADED**.
4.  `availMem >= OVERLAP_MIN_AVAIL_BYTES` AND `0 < llmSize <= OVERLAP_MAX_LLM_BYTES` → **OVERLAP**.
5.  Else → **SERIAL** (shipping default for ~3 GB models).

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
`EnglishG2P` maps punctuation to prosody pad tokens: commas insert ~150–300ms pauses, periods insert ~400–600ms pauses. Inter-sentence dead air must not come from model reload.

---

## 5. Android 15+ 16 KB Page Alignment (`ENG-08`)
Modern Android 15 kernels (e.g., Samsung Galaxy S25 Ultra) enforce 16 KB virtual memory pages. Shared libraries compiled with 4 KB page boundaries fail to load:
*   **Linker Segment Alignment:** All compiled `.so` files must set ELF `LOAD` segment alignment to 16 KB boundaries by passing `-Wl,-z,max-page-size=16384` to CMake / linker.
*   **Zip Entry Alignment:** Set `android.packagingOptions.jniLibs.useLegacyPackaging = false` in AGP 8.5+ so `.so` files are uncompressed and aligned via `zipalign -P 16 -v 4`.
*   **NDK OpenMP Traps:** NDK `libomp.so` defaults to 4 KB alignment and triggers system loader crashes. CMake configuration sets `-DGGML_OPENMP=OFF`; `llama.cpp` uses its own internal thread pool.
*   *Operational Commands & Verification:* See [`DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md).

---

## 6. Execution Protection & Auxiliary Runtimes (`ENG-05`, `ENG-09`..`ENG-13`)
*   **Execution Wake Locks (`ENG-09`):** Active inference acquires `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) in `LifecycleManager` to prevent Android CEM freezer traps when the screen turns off.
*   **On-Device Image Diffusion (`ENG-05`):** 320 MB pruned Stable Diffusion UNet (`BK-SDM-Tiny LCM`) paired with 10.5 MB `TAESD` decoder. Emits progressive tokens (`⚡ Init`, `🎨 Step 1/4`, `🧠 Step 2/4`, `✨ Step 3/4`, `🖼️ Step 4/4`) with image delivery over AIDL via Base64 data URIs (`![alt](data:image/png;base64,...)`), bypassing scoped storage cross-package permissions.
*   **Multimodal Vision Projectors (`ENG-12`):** Ingests camera frames and documents using `mmproj` models (`mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream) to evaluate visual tokens alongside prompts.
*   **Vector Embeddings Axis (`ENG-10`):** Supports small embedding models (`all-MiniLM-L6-v2`, `bge-micro`) for on-device vector search and retrieval.
*   **Watchdog Throttling (`ENG-11`):** Monitors device thermal envelopes and battery draw, asserting throttle limits if rogue spoke apps initiate continuous inference loops.
*   **Multi-Model Benchmark Harness (`ENG-13`):** Benchmark suite in BindX Manager for comparative speed (tok/s), Time-To-First-Token (TTFT), serial load/unload cycles, blind testing, and side-by-side TTS evaluation.

---

## 7. Model Tuning & Sampling Controls
*   **Modality-Aware Context Window:** `n_ctx` slider presets range from 512 to 32,768 for TEXT_LLM/VISION (recommended 4096 or sidecar config); 512 to 2048 for TTS/STT (recommended 512).
*   **CPU Threads:** Default is calculated as `cores / 2` clamped to `[2, 8]`, labeled `Default: N (device)`.
*   **Sampling Knobs (Edge Gallery Flexibility):**
    *   Max tokens (`n_predict`): 256–32768 (default 2048).
    *   Top K: 1–100 (default 40).
    *   Top P: 0.0–1.0 (default 0.95).
    *   Temperature: 0.0–2.0 (default 0.8).
*   **Plain-English UX:** Everyday labels (*Conversation memory*, *Processing power*, *Creativity*, *Word choice variety*, *Answer focus*) with collapsed technical aliases (`temperature`, `top_k`, `top_p`).
*   **Cycling Status Phrases:** User-facing status indicators replace raw step tokens: *"Thinking..."*, *"Imagining..."*, *"Painting canvas..."*, *"Composing structure..."*, *"Refining details..."*.