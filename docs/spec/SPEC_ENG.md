# Specification: Native Engine, Lifecycle & Hardware Architecture (`ENG`)

## ENG-01 Engine Decoupling
###### req-eng-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Direct mapping from uncompressed FDs[cite: [2](../TRACE.md#cite-2)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
Inference engines are decoupled from the daemon: model weights are mapped directly into process virtual memory and executed by the llama.cpp runtime.
**Summary:** Zero-Copy GGUF Native `mmap` & llama.cpp

### ENG-01.1 Direct Virtual Memory Mapping
###### req-eng-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Zero Java heap weight allocation
**Summary:** Direct GGUF `mmap(MAP_PRIVATE)` from uncompressed FDs
*   **Direct Virtual Memory Mapping ([`ENG-01.1`](#req-eng-01-1)):** Native engines map `.gguf` weights directly into process virtual memory via `mmap(MAP_PRIVATE)` from uncompressed file descriptors (`pfd.detachFd()`), preventing duplicate multi-gigabyte heap allocations. Memory is automatically unmapped on `ComponentCallbacks2.onTrimMemory()`, on 60s idle timeout, or during modal eviction. Descriptors provided via Storage Access Framework (SAF) trees backed by cloud storage (Google Drive/OneDrive) or non-seekable FUSE filesystems do not support POSIX `mmap(MAP_PRIVATE)`, throwing kernel `ENODEV` or `EACCES` faults. `SafModelLoader` applies a 4 KB header pre-flight probe ([`AST-01.6`](SPEC_AST.md#req-ast-01-6)) to validate memory mapping compatibility before catalog registration.

### ENG-01.2 llama.cpp Runtime
###### req-eng-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `bindx_llama` with deterministic `applyChatTemplate` contract & fallbacks
**Summary:** llama.cpp Native Submodule with NEON & AVX2
*   **llama.cpp Runtime ([`ENG-01.2`](#req-eng-01-2)):** Integrated as a Git submodule in `bindx-service/src/main/cpp/llama.cpp`. Built with `-O3 -DNDEBUG`, ARM NEON vectorization for `arm64-v8a`, and AVX2/FMA/F16C SIMD intrinsics for x86_64 emulator targets. Streams tokens across JNI to Kotlin AIDL pipelines. Respects `InferenceRequest.applyChatTemplate`: when true, applies embedded GGUF Jinja chat template if present, or canonical architectural fallbacks (Gemma 4 `<|turn>`, Gemma 1/2 `<start_of_turn>`, Llama 3 `<|start_header_id|>`, or ChatML `<|im_start|>`) resolved deterministically from the model's vocabulary; when false, passes raw prompt untouched for code infilling and raw text completion. A non-empty system prompt passed as one string is prefixed `System: ` and a blank line, unless the prompt already starts with `System: `. Llama reads a system role only from that prefix.

---

## ENG-02 Hardware Acceleration Backends
###### req-eng-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Multi-backend engine routing[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Hardware Acceleration Backends & Lifecycle
BindX decouples native inference runtimes across common contracts defined in `:bindx-common` (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`):

### ENG-02.1 LiteRT Engine
###### req-eng-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 42.9 tok/s on Adreno 830 GPU
**Summary:** LiteRT Engine Isolated Module (Adreno OpenCL)
*   **LiteRT Engine ([`ENG-02.1`](#req-eng-02-1)):** Google LiteRT-LM runtime isolated in `:engine-litert` (preventing experimental Kotlin 2.3 metadata leakage into the base app). Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`. A text request that carries a Lane 3 frame JPEG-encodes that frame and sends it as `Content.ImageBytes` with the text. The engine is created with `visionBackend` set to the same backend as the text model, so the vision encoder inside the `.litertlm` is initialized. Verified on device (Snapdragon 8 Elite / Adreno 830 GPU) with `gemma-4-E2B-it.litertlm` answering visual text prompt with attached Lane 3 frame (`TEST_LITERT_IMAGE_BYTES`). The system text is the conversation's system instruction, not a `System: ` prefix. Each call asks for thinking. The thought channel is written inside `<think>` tags, and an empty thought channel adds no tags. If thinking cannot be enabled, that call opens the conversation without it.

#### ENG-02.1.1 LiteRT-LM GPU-to-CPU fallback investigation
###### req-eng-02-1-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-1-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Diagnostic only. A thrown GPU delegate now recycles the worker (`ENG-15.4`) and does not load CPU in that turn. Capture the on-device `HARDWARE_DELEGATE_FAULT` Adreno OpenCL trace. A RAM skip still selects CPU.
*   **LiteRT-LM GPU-to-CPU fallback investigation ([`ENG-02.1.1`](#req-eng-02-1-1)):** Diagnostic follow-on only. A thrown GPU or NPU delegate now recycles the worker ([`ENG-15.4`](#req-eng-15-4)) and does not load CPU in that turn. On device, capture the `HARDWARE_DELEGATE_FAULT` Adreno OpenCL initialize trace and compare it with a known-good baseline. A RAM affordance skip still selects CPU.

#### ENG-02.1.2 LiteRT accelerator affordance
###### req-eng-02-1-2
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-02-1-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** File-size CPU force is removed. GPU/NPU when `!lowMemory` and `availMem >= file + 900 MiB`. A thrown GPU or NPU initialize closes that engine and recycles the worker (`ENG-15.4`). A RAM skip still continues, including to CPU. `maxNumTokens` tier caps remain until `ENG-07.5`. Device check open.
**Summary:** LiteRT GPU/NPU Affordance Uses Free RAM
*   **LiteRT accelerator affordance ([`ENG-02.1.2`](#req-eng-02-1-2)):** The file-size CPU force is retired. GPU and NPU are attempted only when `MemoryInfo.lowMemory` is false and `availMem >= fileSizeBytes + 900 MiB` (`900 × 1024 × 1024` = 943,718,400). `CPU_ONLY` still skips both. A thrown GPU or NPU `initialize()` closes that `Engine`, recycles `:inference_worker`, and fails the turn ([`ENG-15.4`](#req-eng-15-4)). CPU is not loaded in that same turn. A RAM affordance skip still continues to the next tier, including CPU, without a kill. Tiered `maxNumTokens` caps remain until peak prediction ([`ENG-07.5`](#req-eng-07-5)): file ≥ 2 GiB caps at 4096, file ≥ 1200 MiB caps at 8192, otherwise 16384.

#### ENG-02.1.3 Llama JNI Multi-Byte UTF-8 Stream Decoding Buffer
###### req-eng-02-1-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-1-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Buffers partial multi-byte UTF-8 sequences (emojis) in native `libbindx_llama` before `NewStringUTF` to eliminate JNI SIGABRT worker crashes and 510 restart loops.
*   **Llama JNI Multi-Byte UTF-8 Stream Decoding Buffer ([`ENG-02.1.3`](#req-eng-02-1-3)):** Native `libbindx_llama` buffers incomplete multi-byte UTF-8 sequences (such as 4-byte emojis like `0x20 0xf0 0x9f`) across token generation callbacks before constructing `jstring` via `NewStringUTF`. Incomplete trailing code units are retained in a native stream buffer until the remaining bytes arrive on subsequent token emissions, eliminating JNI `SIGABRT` crashes on Android ART and preventing `ERROR_WORKER_CRASHED` (510) restart loops.

#### ENG-02.1.4 LiteRT-LM GPU Memory Affordance Calibration
###### req-eng-02-1-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-1-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Calibrates LiteRT GPU memory affordance margin (500 MiB) so 2.58 GB Gemma 4 E2B stays on GPU with ~3.2 GB free RAM, allowing LMK to reclaim cached empty memory (CEM) processes instead of falling back to slow CPU; verified via RouteLabelTest.
*   **LiteRT-LM GPU Memory Affordance Calibration ([`ENG-02.1.4`](#req-eng-02-1-4)):** Calibrates the GPU memory affordance margin check in `LiteRtAccelAffordance` (`MARGIN_BYTES = 500 MiB`) to allow vision-language models like Gemma 4 E2B (`2.58 GB`) to allocate on GPU on 12 GB devices when available RAM is ~3.2 GB. This allows the Android Low Memory Killer (LMK) to reclaim cached empty memory (CEM) processes as needed instead of prematurely dropping back to slow CPU inference. Parent: [`ENG-02.1`](#req-eng-02-1) ([`SPEC_VISION.md`](#req-eng-02-1) §2.2).

### ENG-02.2 Qualcomm Hexagon HTP / QNN
###### req-eng-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** FastRPC vendor discovery, Hexagon V79
**Summary:** Qualcomm Hexagon HTP / QNN NPU Engine
*   **Qualcomm Hexagon HTP / QNN ([`ENG-02.2`](#req-eng-02-2)):** Integrated via `QnnEngine` (`libbindx_qnn.so`). Dynamically resolves `libQnnHtp.so` and executes `resolveFastRpcSearchPaths(context)` targeting device vendor partitions (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`). Injects `ADSP_LIBRARY_PATH` strictly prior to native library initialization, enabling native Hexagon V79 NPU execution while preserving a zero-bloat, single-APK workflow (`bindx-service-debug.apk`).

### ENG-02.3 MediaTek NeuroPilot
###### req-eng-02-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Dimensity APU acceleration target
**Summary:** MediaTek NeuroPilot APU Backend Plugin
*   **MediaTek NeuroPilot ([`ENG-02.3`](#req-eng-02-3)):** Dedicated NeuroPilot runtime plugin alongside Vulkan/CPU for Dimensity APU acceleration (planned).

### ENG-02.4 Hardware Acceleration Tuning Cards
###### req-eng-02-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Persisted in `ModelTuningPrefs`. Honesty child `ENG-02.4.2` Broken (Lev 2026-10-06); `ENG-02.4.1` Shipped.|Persisted in ModelTuningPrefs. Children ENG-02.4.1 and ENG-02.4.2 Shipped.
**Summary:** Hardware Acceleration Tuning Cards (`AUTO`/`GPU`/`NPU`/`CPU`)
*   **Hardware Acceleration Tuning Cards ([`ENG-02.4`](#req-eng-02-4)):** User-facing selection cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) persisted in `ModelTuningPrefs`. `LifecycleManager` dynamically reloads models on preference changes without waiting for idle timeouts.

#### ENG-02.4.1 Acceleration Label Honesty & Fallback Surfacing
###### req-eng-02-4-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-4-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `HardwareAssetMatrix.evaluate(preference=)` distinguishes chosen `CPU_ONLY` (`🟢 CPU`) from true cascade Fallback (`🟡 CPU Fallback`). Hub list / RouteLabel / compact chip updated. Unit: HardwareAssetMatrixTest, RouteLabelTest, ModelItemFormatTest.
*   **Acceleration Label Honesty & Fallback Surfacing ([`ENG-02.4.1`](#req-eng-02-4-1)):** The Hub models list, model cards, and any RouteLabel / run-status chrome must reflect the **chosen** acceleration preference. Do **not** report CPU as `"Fallback"` when the user explicitly selected `CPU_ONLY` (or otherwise chose CPU). When a real fallback occurs (e.g. delegated tier skipped by RAM affordance, or AUTO cascade lands on a lower tier), surface that event clearly so the user can update settings (context limits, preference, or residency) rather than silently mislabeling the intentional path.

#### ENG-02.4.2 Format-Constrained Acceleration Options
###### req-eng-02-4-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-4-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `allowedAccelerationPreferences(format)`: GGUF → AUTO/CPU_ONLY only (GPU/NPU cards disabled with reason); LiteRT keeps full set. Invalid stored NPU/GPU on GGUF clamps to AUTO on load/save. Unit: FormatAccelerationOptionsTest.
*   **Format-Constrained Acceleration Options ([`ENG-02.4.2`](#req-eng-02-4-2)):** Tuning cards and capability chips must only offer accelerators the active format/runtime can actually select. Per the Snapdragon matrix: `.gguf` / `LlamaEngine` exposes `AUTO` and `CPU_ONLY` only (e.g. Bonsai 1.7 GGUF runs on CPU; advertising NPU or selecting `PREFER_NPU` must not be offered as a no-op). `.litertlm` may offer GPU/NPU/CPU. Explain in UI copy when a backend is unavailable for that format.

### ENG-02.5 SDK / IPC Lifecycle Event Dispatch
###### req-eng-02-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Same callback as IPC-01.2. Phone Lev 2026-09-30.
**Summary:** SDK / IPC Lifecycle Event Dispatch (`onStatusUpdate`)
*   **SDK / IPC Lifecycle Event Dispatch ([`ENG-02.5`](#req-eng-02-5)):** The daemon emits phase updates only through `IInferenceCallback.onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis)` ([`IPC-01.2`](SPEC_IPC.md#req-ipc-01-2)). That callback tells the client when weights are loading, when a cross-modality swap is in progress, when LiteRT shaders are compiling, when the prompt is warming, and when generation has started. `SWAPPING` and `UNLOADING` stay chrome states, not extra status codes.

### ENG-02.6 LiteRT-LM Runtime Caching
###### req-eng-02-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Bypasses warm load shader compilation
**Summary:** LiteRT-LM OpenCL/NPU Shader Cache (`litert_cache/`)
*   **LiteRT-LM Runtime Caching ([`ENG-02.6`](#req-eng-02-6)):** `.litertlm` bundles compile OpenCL/NPU kernels at first run, saving cache blobs under the app's internal cache directory (`context.cacheDir/litert_cache/`). Subsequent loads bypass shader compilation, dramatically reducing warm model reload latencies.

#### ENG-02.6.1 Multi-Backend Cache Artifact Accumulation
###### req-eng-02-6-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-6-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [Task 3.9](../ROADMAP.md#phase-3-declarative-recipe-flow-dynamic-dispatcher--storage-ast-01ast-05): Policy for pruning/exposing dormant CPU/GPU caches
**Summary:** Multi-Backend Cache Governance & Dormant Artifact Eviction
*   **Multi-Backend Cache Artifact Accumulation ([`ENG-02.6.1`](#req-eng-02-6-1)):** Switching acceleration modes (`AUTO`, `PREFER_GPU`, `CPU_ONLY`) compiles and persists distinct, large backend-specific cache artifacts without invalidating or purging artifacts from previous modes:
    *   *CPU (`XNNPACK`):* Re-packs and reorders quantized weight tensors into ARM NEON SIMD micro-kernel layouts, writing multi-hundred-megabyte `.xnnpack_cache` binaries to disk (e.g., ~788 MB for Gemma 4 E2B).
    *   *GPU (`MLDrift` / OpenCL):* Transforms weights into GPU texture memory layouts, generating `_mldrift_weight_cache.bin` files (e.g., ~776 MB for Gemma 4 E2B) along with compiled OpenCL shader binaries in `_mldrift_program_cache.bin` (~18-26 MB).
*   **Acceleration Switching & Storage Footprint Implications:**
    *   *Dormant Cache Duplication:* Changing the acceleration preference causes the runtime to compile a brand-new cache artifact on the first inference pass. Switching *away* from a mode leaves massive, dormant cache files on disk. For example, Gemma 4 E2B accumulated ~1.52 GB across both backends (788 MB CPU + 776 MB GPU + 26 MB shaders), bringing its total disk footprint to ~3.98 GB--effectively exceeding the heavier Gemma 4 E4B model (~3.52 GB).
    *   *Warm-Up Latency & Disk Overhead:* Initial cache generation requires noticeable CPU/GPU compute time and consumes significant non-volatile app storage.
    *   *Governance Dilemma:* The system must balance internal automated eviction (pruning dormant backend caches on mode switch or storage pressure at the cost of re-compilation latency if switched back) against user transparency (surfacing per-backend breakdowns, warnings on mode switch, and manual cache purging).

### ENG-02.7 Model Tuning & Sampling Controls
###### req-eng-02-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Modernized tuning sheet controls
**Summary:** Model Tuning & Sampling Controls UI Redesign

#### ENG-02.7.1 UI Hierarchy & Progressive Disclosure
###### req-eng-02-7-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Categorized parameter layout
**Summary:** Progressive Disclosure Tabs (Core, Sampling, Hardware)
*   **UI Hierarchy & Progressive Disclosure ([`ENG-02.7.1`](#req-eng-02-7-1)):** Replace flat slider lists with structured collapsible categories or tabs (*Core Generation*, *Sampling Parameters*, *Hardware & Memory*) to maintain clean readability while supporting granular parameter control.
*   **Modality-Aware Context Window:** `n_ctx` slider presets range from 512 to 32,768 for TEXT_LLM/VISION (recommended 4096 or sidecar config); 512 to 2048 for TTS/STT (recommended 512).
*   **CPU Threads:** Default is calculated as `cores / 2` clamped to `[2, 8]`, labeled `Default: N (device)`.

#### ENG-02.7.2 Sampling Knobs & Discrete Stepping
###### req-eng-02-7-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Snapping intervals on all knobs
**Summary:** Discrete Slider Stepping (temperature 0.05, n_ctx 512, top_p 0.01)
*   **Sampling Knobs & Discrete Stepping ([`ENG-02.7.2`](#req-eng-02-7-2)):** Sliders snap to logical step intervals (e.g., `temperature` step: `0.05`, `n_ctx` step: `512` or powers of 2, `top_p` step: `0.01`):
    *   Max tokens (`n_predict`): 256-32768 (default 2048, step 256).
    *   Top K: 1-100 (default 40, step 1).
    *   Top P: 0.0-1.0 (default 0.95, step 0.01).
    *   Temperature: 0.0-2.0 (default 0.8, step 0.05).

#### ENG-02.7.3 Manual Numeric Input Dialogs
###### req-eng-02-7-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-02-7-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `OutlinedTextField` bounded entry
**Summary:** Tap-to-Edit Numeric Input Alert Dialogs with Validation
*   **Manual Numeric Input Dialogs ([`ENG-02.7.3`](#req-eng-02-7-3)):** Tapping any numeric parameter value label opens an alert dialog containing an `OutlinedTextField` for direct keyboard numeric entry, with strict clamp validation against allowed bounds ($[\min, \max]$).
*   **Cycling Status Phrases:** User-facing status indicators replace raw step tokens: *"Thinking..."*, *"Imagining..."*, *"Painting canvas..."*, *"Composing structure..."*, *"Refining details..."*.

### ENG-02.8 Spoke Status Chrome Parking Strip
###### req-eng-02-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** Manual
**Notes:** Shipped product: resident-only single combined fixed-size pill outside model dropdown; client-side SWAPPING (from+to, 2.5s VoxelMorphEngine) on modality flip; bubble modality icon (green privacy badge removed); Tune lab kept. Hub phases come from shipped `onStatusUpdate` (`IPC-01.2`); first Lane 2 token/partial may promote GENERATING when it races ahead of code 4 (not from mic/TTS/client flags). Same-modality load unloads then loads one icon. Code 3 clocks the warmup laser. Legend/HTML multi-slot = Future (TODO). Hub Runtime does not sell this chrome. Selector is the text engine name only (`VIS-07.12`). Vision bubble heading is `Name · Vision`.
**Summary:** Spoke Status Chrome Parking Strip (outside model selector)
*   **Spoke Status Chrome Parking Strip ([`ENG-02.8`](#req-eng-02-8)):** Product chrome on the Spoke chat top bar **outside** the model-name dropdown (selector shows the text engine name only ([`VIS-07.12`](SPEC_VISION.md#req-vis-07-12)). The label stays on that text engine while a decoupled vision tool call is in flight). **Resident-only** slots for active inference modalities (typically one = the modality currently generating); not a permanent five-icon shelf. Rendered as a **single combined pill** with **fixed size** (does not grow on morph). When no in-flight Hub status is set, client-side modality flips (`TEXT_LLM` ↔ `TEXT_TO_IMAGE` / `VISION` / `STT` / `TTS`) emit `SWAPPING` with from+to slots for a **2.5s** `VoxelMorphEngine` corridor morph inside the pill. Generating modality comes from request routing. Icons may slide apart (Compose corridor gaps) when multi-resident; voxel morph runs in the active slot or corridor. No phase-word labels on the chrome itself. Shield / escalate slot inside the dropdown is reserved (do not invent escalate UI). Bubble headings show a **modality icon**; the green privacy badge is removed from bubble chrome. An in-flight `onStatusUpdate` ([`IPC-01.2`](SPEC_IPC.md#req-ipc-01-2) / [`ENG-02.5`](#req-eng-02-5)) wins for the turn: a cross-modality code 1 uses that pair for the same 2.5s morph, then holds the destination slot loading until code 3 or 4. A same-modality code 1 keeps one icon and unloads it for 2.5s, then loads it for 2.5s, then holds the assembled icon until code 3 or 4. Code 3 clocks the warmup laser until code 4 replaces it. Hub `InferenceStatus` is the parking source of truth; when Lane 2 delivers the first streamed token/partial before Lane 1 status code 4, the client may promote parking to `GENERATING` (stream deduction, not invention). Do **not** invent `GENERATING` from mic-on/hold/VAD, local TTS playback, or client turn flags (`isGenerating`). Hub Runtime is a daemon and does **not** advertise this chrome as product UX; engine-side `HubModelChromeBus` stays in-process and does not cross Binder. Manager Tune lab remains for knobs. A vision turn reports modality `VISION` on the status detail and the parking icon even when the model's catalog primary is `TEXT_LLM`. While a turn is in flight the model pill keeps the text engine name. The parking icon follows the request in flight, including `VISION` on a decoupled describe call. The assistant bubble heading for a vision turn is `Name · Vision`. **Future:** legend / animated explainer on modality-icon tap (load/unload/parallel). **Future:** HTML lab multi-slot parking if needed for the website (app-side layout is authoritative).

### Hardware Cascade Logic

1.  **`AUTO` (Default):**
    *   `.litertlm` bundles: inspects binary for ahead-of-time (AOT) Qualcomm subgraphs (`TF_LITE_AUX`). If present, routes to Hexagon NPU. If absent, routes to Adreno GPU via OpenCL. NPU and GPU both require the [`ENG-02.1.2`](#req-eng-02-1-2) free-RAM check. A skipped accelerator continues to CPU. A thrown NPU or GPU delegate recycles the worker and fails the turn ([`ENG-15.4`](#req-eng-15-4)).
    *   `.gguf` weights: routes to multi-core NEON CPU (`LlamaEngine`).
    *   `.serialized.bin` contexts: routes to Hexagon HTP NPU (`QnnEngine`).
2.  **`PREFER_GPU`:** Targets Qualcomm Adreno GPU OpenCL kernels directly (`libOpenCL.so` / MLDrift). Bypasses NPU. Attempted only when free RAM passes the [`ENG-02.1.2`](#req-eng-02-1-2) check (`!lowMemory` and `availMem >= file size + 900 MiB`). A failed RAM check selects CPU. A thrown GPU delegate recycles the worker and does not load CPU in that turn ([`ENG-15.4`](#req-eng-15-4)).
3.  **`PREFER_NPU`:** Targets Qualcomm Hexagon Tensor Processor (HTP). Minimizes power and thermal draw. NPU and the GPU fallback use the same [`ENG-02.1.2`](#req-eng-02-1-2) free-RAM check. A skipped tier continues. A thrown NPU or GPU delegate recycles the worker and does not load CPU in that turn ([`ENG-15.4`](#req-eng-15-4)).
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

## ENG-04 Workload Priority Scheduler & Preemption Engine
###### req-eng-04
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 3-tier preemption & task priority[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [7](../TRACE.md#cite-7), [10](../TRACE.md#cite-10)]
Workloads are governed by three hard scheduling tiers:

### ENG-04.1 3-Tier Scheduling Hierarchy (`REALTIME` > `INTERACTIVE` > `BATCH`)
###### req-eng-04-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Enforces QoS execution order
1.  `STREAMING_REALTIME` ([`ENG-04.1`](#req-eng-04-1)): Live STT audio chunk processing, VAD, and live vision camera frames.
2.  `INTERACTIVE_UI` ([`ENG-04.1`](#req-eng-04-1)): Active conversational LLM token generation, syntax highlighting, and UI state.
3.  `BATCH_BACKGROUND` ([`ENG-04.1`](#req-eng-04-1)): Offline vector indexing, background document ingestion, and image diffusion.

### ENG-04.2 Cooperative Preemption
###### req-eng-04-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Prevents audio starvation during LLM gen
**Summary:** Cooperative Token Preemption (~4 token / 20ms slices)
*   **Cooperative Preemption ([`ENG-04.2`](#req-eng-04-2)):** Long-running text inference operates in short token chunks (~4 tokens), yielding ~20ms execution slices to allow real-time STT to drain sliding PCM audio buffers.

### ENG-04.3 Hardware / CPU Affinity
###### req-eng-04-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Pins STT to NEON; demotes background
**Summary:** Hardware & CPU Affinity with Swipe-Away Demotion
*   **Hardware / CPU Affinity ([`ENG-04.3`](#req-eng-04-3)):** If the target NPU/GPU driver does not support hardware context switching, non-preemptible matrix workloads remain on GPU/NPU while streaming STT is pinned to high-efficiency CPU cores (ARM NEON).
*   **Foreground Affinity & Swipe-Away ([`ENG-04.3`](#req-eng-04-3)):** Foreground spoke applications receive interactive priority. Tapping recent apps or swiping away demotes running tasks to batch background priority.

### ENG-04.4 Client-Selectable Inference Lifecycle
###### req-eng-04-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-009`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SDK lifecycle mode per request. Default stops on swipe-away or background; `FINISH_IN_BACKGROUND` continues within OS limits and never overrides the freezer.
**Summary:** Client-Selectable Inference Lifecycle (stop when backgrounded vs finish in background)
*   **Client-Selectable Inference Lifecycle ([`ENG-04.4`](#req-eng-04-4)):** Each request carries a lifecycle mode that the client picks through the client SDK (`:hub-client-sdk` / `BindXClient`).
    *   **`STOP_WHEN_BACKGROUNDED` (default):** When the client app is swiped away or goes to the background, the daemon cancels its running and queued turns and frees the accelerator, which spares thermals and battery. The client gets a cancelled status, not a silent stall.
    *   **`FINISH_IN_BACKGROUND`:** The client declares a long-running job that the user expects to finish without waiting in the app, such as a batch image or a long document summary. The turn keeps running after the app leaves the foreground, within OS limits. BindX never works around the OS app freezer, Doze, or background-execution limits; if the OS freezes or kills the process, the turn ends with a clear status that the client can retry. Battery and thermal throttling ([`ENG-11`](#req-eng-11)) still apply.
    *   **SDK guidance:** The SDK documents how to choose. Use the default for interactive chat, voice, and anything the user watches. Use `FINISH_IN_BACKGROUND` only for jobs whose result is still wanted after the user leaves, and show the user that the job will continue. The SDK also explains that background turns run at `BATCH_BACKGROUND` priority ([`ENG-04.1`](#req-eng-04-1)) and may be slower or stopped by the OS.

### Scheduling & Preemption Rules

*   **Serialization Trap Defense:** Audio at 16 kHz cannot sit in a naive FIFO queue behind a 7B parameter text job; doing so causes unrecoverable buffer lag or dropped frames.

---

## ENG-07 Additive Memory Residency & Streaming TTS Budget
###### req-eng-07
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 2.5GB RAM ceiling & budget policy[cite: [8](../TRACE.md#cite-8)]
**Cites:** [cite: [6](../TRACE.md#cite-6), [8](../TRACE.md#cite-8)]
Models co-reside under an additive RAM budget: a 2.5 GB mobile ceiling, a dynamic headroom governor with pre-flight queries, idle eviction and peak-resource prediction.
**Summary:** Additive Residency & 60s Idle Eviction

### Additive RAM Formula & Proportional Headroom Governor

$$\text{RAM}_{\text{active}} = \text{RAM}_{\text{OS}} + \sum_{m \in \text{Active}} \left( \text{Weights}_m + \text{KV\_Cache}_m + \text{ScratchBuffer}_m \right)$$

BindX enforces a strict 2.5 GB mobile RAM ceiling on baseline memory-constrained profiles ([`ENG-07.1`](#req-eng-07-1)), governed by dynamic proportional headroom calculations and pre-flight graph queries:

*   **Proportional Headroom Budgeting (`ActivityManager`):**
    Instead of fixed static byte floors that fail across diverse hardware tiers, the platform calculates dynamic headroom using Android's `ActivityManager.MemoryInfo`:
    $$\text{TargetHeadroom} = \max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$$
    $$\text{PermissibleFootprint} = \text{AvailMem} - \text{TargetHeadroom}$$
*   **Pre-Flight Graph Size Queries ([`ENG-07.2`](#req-eng-07-2), [`ENG-07.2.1`](#req-eng-07-2-1)):**
    Each native engine inspects and exposes the exact mmap tensor byte sizes and context allocation prior to execution:
    $$\text{CandidateFootprint} = \text{ModelWeightBytes} + \text{KVBytes}$$
    When a secondary modality is requested (e.g. image diffusion or concurrent TTS), the governor compares $\text{CandidateFootprint}$ directly against $\text{PermissibleFootprint}$. If it fits with dynamic headroom margin, co-residency is preserved (both models stay warm); if it does not fit, the platform sequentially stages execution or evicts the least recently used model before loading.
*   **Model load + TTFT logging (logcat; Room Future):** Hub logs `BindXPerf` samples for `load_ms` (model load only), `ttft_ms` (first token after generate starts — excludes load), and `gen_ms` (generation-only). COMPLETE/`InferenceAuditLog.durationMs` is **generation-only** so tok/s never divides by load+gen. In the target architecture, latency and timing breakdowns (`loadMs`, `generationMs`, `ttftMs`) belong exclusively in the out-of-band `InferenceStats` envelope delivered via `IInferenceCallback.onComplete(stats)`, never injected as pseudo-HTML comment strings into the chat stream. Load is surfaced separately in Spoke/Inspector when > 0. TODO: persist `ModelPerfSample` in Room for time-series graphs ([`INSP-01.3`](SPEC_INSPECTOR.md#req-insp-01-3), [`ENG-13`](#req-eng-13), [`INSP-02.1`](SPEC_INSPECTOR.md#req-insp-02-1)).
    *   *Architectural Alignment:* Out-of-band typed delivery via `InferenceStats` on `IInferenceCallback.onComplete` shipped in Step 7.3 ([`INSP-01.3`](SPEC_INSPECTOR.md#req-insp-01-3)). Diffusion progress / preview / final image moved to typed Lane 1 callbacks ([`IMG-01.2.1`](SPEC_IMAGE.md#req-img-01-2-1), [`SPEC_IPC.md` §2.3.1](SPEC_IPC.md)). Remaining audio decoupling is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-eng-02).

### ENG-07.1 2.5 GB Mobile RAM Ceiling
###### req-eng-07-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Tracks active weights + KV + scratch
**Summary:** Additive RAM Formula & 2.5GB Mobile Ceiling
On baseline mobile profiles, peak daemon + worker RSS must never exceed **2.5 GB**, preventing Android Low Memory Killer (LMK) aborts.

### ENG-07.2 Dynamic Headroom Governor & Pre-Flight Queries
###### req-eng-07-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Dynamic footprint verification via `PermissibleFootprint`: evict only when candidate model footprint cannot fit headroom margin; preserves warm co-residency on flagships.
**Summary:** Sequential Modality Staging & Dynamic Footprint Verification
Prior to launching image diffusion, the daemon evaluates dynamic system headroom:
$$\text{TargetHeadroom} = \max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$$
$$\text{PermissibleFootprint} = \text{AvailMem} - \text{TargetHeadroom}$$
*   **Pre-Flight Graph Queries:** The native engine queries mmap tensor byte sizes and context requirements:
    $$\text{CandidateFootprint} = \text{Weights}_{\text{TE}} + \text{Weights}_{\text{UNet}} + \text{Weights}_{\text{VAE}} + \text{ScratchBuffers}$$
*   **Deterministic Eviction:** If $\text{CandidateFootprint} > \text{PermissibleFootprint}$, the daemon invokes `unloadResident("TEXT")` to evict text LLM weights before Hexagon QNN graphs are loaded, guaranteeing that large language models and multi-graph diffusion pipelines never collide in RAM.
*   **Additive Multi-Turn Residency:** If available memory safely accommodates both models, co-residency is preserved to enable fast multimodal switching without reloading penalties.

#### ENG-07.2.1 Additive Multi-Turn Residency
###### req-eng-07-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Dynamic proportional headroom governor (Sprint 7 Step 7.7) preserves warm LLM+diffusion residency when candidate footprint fits permissible headroom.
**Summary:** Restore RAM-Aware Modality Co-Residency

### ENG-07.3 Idle Eviction Policy
###### req-eng-07-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Purges idle models after timeout
**Summary:** 60s Idle Eviction & OOM Fail-Loud Invalidation
*   **Idle Eviction Policy ([`ENG-07.3`](#req-eng-07-3)):** If no inference is requested for 60 seconds (`model_idle_timeout_ms`, clamped 30-120s), both LLM and Piper runtimes are completely unloaded.
*   **Graph Invalidation on OOM ([`ENG-07.3`](#req-eng-07-3)):** If an out-of-memory fault or corrupted synthesis occurs, the engine fails loud and invalidates the active `OrtSession` immediately. Damaged computation graphs must never be reused. Never unload the LLM mid-generation to free memory for TTS.

### ENG-07.5 Smart peak-resource prediction
###### req-eng-07-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Predict peak for the specific model + accelerator + context + cached binaries combo; stage/refuse loads to **avoid crashing at all costs**. Do not implement now.
**Summary:** Smart Peak-Resource Prediction (Model+Accel+Context+Caches)
*   **Smart peak-resource prediction ([`ENG-07.5`](#req-eng-07-5)):** Hub predicts peak RAM for the specific **model + accelerator + context** combo, including items and cached binaries that combo would load (e.g. LiteRT OpenCL/NPU caches), and stages or refuses loads so the service **avoids crashing at all costs**. Do not implement now.

#### ENG-07.5.1 Resource-constraint acknowledgement
###### req-eng-07-5-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** When Hub must shrink valid `n_ctx`/resource params, ack via `HUB_FINAL_SAY` or new `RESOURCE_CONSTRAINT` so Spoke can compact context gracefully (chunked if shrink is large).
**Summary:** Resource-Constraint Ack (No Silent Clamp of Valid Values)
*   **Resource-constraint acknowledgement ([`ENG-07.5.1`](#req-eng-07-5-1)):** Silent clamping of valid values is wrong. When Hub must shrink `n_ctx`/context or rewrite resource params the app asked for validly, emit `HUB_FINAL_SAY` or add `RESOURCE_CONSTRAINT` on `InferenceAck` so Spoke can manage context gracefully (compact in chunks if context must shrink a lot mid-chat).

#### ENG-07.5.2 Prefer serial model loading over cutting context
###### req-eng-07-5-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-07-5-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** When residency and requested context cannot both fit, prefer serial load/unload for service resilience before cutting context; context shrink only with `ENG-07.5.1` ack.
*   **Prefer serial model loading over cutting context ([`ENG-07.5.2`](#req-eng-07-5-2)):** When residency and requested context cannot both fit, prefer service resilience via serial load/unload of modalities/models before cutting context. Context shrink only after serial staging still cannot fit, and only with an [`ENG-07.5.1`](#req-eng-07-5-1) ack.
*   **Additive Multi-Turn Residency:** When RAM permits, the last-used LLM and Piper ONNX runtime remain warm across multi-turn interactions. Piper is not unloaded between sentence chunks.

### Mid-Generation Streaming TTS Memory Budget Policy ([`TTS-04`](SPEC_TTS.md#req-tts-04))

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

## ENG-08 Android 15+ 16 KB Page Alignment
###### req-eng-08
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-08) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-008`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Built with `-Wl,-z,max-page-size=16384`[cite: [6](../TRACE.md#cite-6)]
**Cites:** [cite: [6](../TRACE.md#cite-6)]
**Summary:** Android 15+ 16KB Page Alignment
Modern Android 15 kernels (e.g., Samsung Galaxy S25 Ultra) enforce 16 KB virtual memory pages. Shared libraries compiled with 4 KB page boundaries fail to load:
*   **Linker Segment Alignment:** All compiled `.so` files must set ELF `LOAD` segment alignment to 16 KB boundaries by passing `-Wl,-z,max-page-size=16384` to CMake / linker.
*   **Zip Entry Alignment:** Set `android.packagingOptions.jniLibs.useLegacyPackaging = false` in AGP 8.5+ so `.so` files are uncompressed and aligned via `zipalign -P 16 -v 4`.
*   *Operational Commands & Verification:* See [`DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md).

---

## ENG-09 Execution Wake Locks
###### req-eng-09
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-09) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-009`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Prevents Android CEM freezer traps[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Background Inference Partial Wake Lock
*   **Execution Wake Locks ([`ENG-09`](#req-eng-09)):** Active inference acquires `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) in `LifecycleManager` to prevent Android CEM freezer traps when the screen turns off.

---

## ENG-10 Vector Embeddings Axis
###### req-eng-10
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-010`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Semantic retrieval engine[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
Small embedding models provide on-device vector search: document ingestion for RAG and a multi-app local semantic search API.
**Summary:** Vector Embeddings Axis & Document RAG

### ENG-10.1 Vector Embeddings & Document Ingestion for RAG
###### req-eng-10-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-010`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** On-device embedding models
**Summary:** Vector Embeddings Axis (`all-MiniLM-L6-v2`, `bge-micro`)
*   **Vector Embeddings & Document Ingestion for RAG ([`ENG-10.1`](#req-eng-10-1), [`ENG-10.2`](#req-eng-10-2)):** Supports small embedding models (`all-MiniLM-L6-v2`, `bge-micro`) for on-device vector search and prompt retrieval grounding ([`ENG-10.1`](#req-eng-10-1)). Document ingestion pipelines parse `.txt`, `.pdf`, and `.md` files via SAF into chunked text embeddings stored in a local SQLite vector table (`DocumentChunkEntity`) queried dynamically during inference ([`ENG-10.2`](#req-eng-10-2)).

### ENG-10.2 SAF Document Ingestion for RAG (TXT/PDF/MD to SQLite)
###### req-eng-10-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-010`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Local document chunk embedding

### ENG-10.3 Multi-App Local RAG & Semantic Search Service API
###### req-eng-10-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-010`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Inter-app semantic search and document retrieval IPC interface on bindx-service.
*   **Multi-App Local RAG & Semantic Search Service API ([`ENG-10.3`](#req-eng-10-3)):** Exposes an inter-app semantic search and document retrieval IPC interface on `:bindx-service`. Multiple client applications can register local document collections with BindX to be parsed, chunked, and embedded by the shared on-device embedding runtime, and query top-$k$ semantic matches without embedding redundant vector databases in each app.

Vector embeddings runtime (`all-MiniLM-L6-v2`, `bge-micro`) for local semantic search. Summary in [`SPEC_MAIN.md`](SPEC_MAIN.md).

---

## ENG-11 Watchdog Throttling
###### req-eng-11
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-11) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-011`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Thermal and frequency loop guard[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Quota & Battery Guard Watchdog
*   **Watchdog Throttling ([`ENG-11`](#req-eng-11)):** Monitors device thermal envelopes and battery draw, asserting throttle limits if rogue spoke apps initiate continuous inference loops.

---

## ENG-13 Multi-Model Benchmark Harness
###### req-eng-13
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-13) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** BindX Manager comparative evaluator[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
*   **Multi-Model Benchmark Harness ([`ENG-13`](#req-eng-13)):** Benchmark suite in BindX Manager for comparative speed (tok/s), Time-To-First-Token (TTFT), serial load/unload cycles, blind testing, and side-by-side TTS evaluation.

---

## ENG-14 System 1 Decision Runtime
###### req-eng-14
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-014`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** On-device encoder. Not a chat model.
**Summary:** System 1 Decision Runtime (Laya)
*   **System 1 Decision Runtime ([`ENG-14`](#req-eng-14)):** Laya is an on-device Apache-2.0 encoder, the open local counterpart of the hosted Jev decision API. It is not an autoregressive chat model.

### ENG-14.1 Checkpoints
###### req-eng-14-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-014`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** English and multilingual encoder weights.
**Summary:** Local Laya Checkpoints (Apache-2.0)
*   **Checkpoints ([`ENG-14.1`](#req-eng-14-1)):** Ship the English checkpoint and the multilingual checkpoint as local weights ([Laya local model reference](https://x.com/suraj_sharma14/status/2102254059151565233)). No network fetch at inference time.

### ENG-14.2 Typed Result
###### req-eng-14-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-014`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Structured completion. No generated prose.
**Summary:** Typed Decision Result (choice, score, noul)
*   **Typed Result ([`ENG-14.2`](#req-eng-14-2)):** One forward pass returns `choice` (a label from the caller-supplied options), `score` (a value on the caller-supplied rubric), or `noul` (a calibrated yes/no). The daemon delivers that structure on completion. It does not synthesize prose tokens. Consent uses modality `SYSTEM_1`.

---

## ENG-15 Private Inference Worker Process
###### req-eng-15
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Multi-gigabyte compute runtimes isolated in :inference_worker; daemon hosts public AIDL and auth.
**Summary:** Private Inference Worker Process Boundary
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

### ENG-15.1 Process Guard & Initialization
###### req-eng-15-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-03) [`GAP-ENG-03`](SPEC_GAP.md#gap-eng-03) \|API 27/28 cmdline detection; daemon dynamic foreground elevation during turns and cached idle process discipline.
**Summary:** Process Guard, Manifest Quarantine & Notification Linkage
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
* *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-03) Active implementation divergence (holding persistent notification 1001 while idle-warm vs. dynamic execution-scoped elevation) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-eng-03).

### ENG-15.2 Data Transport & Lane Handoff
###### req-eng-15-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Kernel-brokered splice() Lane 2 pipe supervisor; zero-copy FD transfer, SIGPIPE immunity, 5s write timeout, and out-of-band audit verification.
**Summary:** Lane 2/3/4 Pipe & SharedMemory Cross-Process Forwarding
The daemon coordinates pipe and memory descriptors as a **Kernel-Brokered Supervisor**, preserving zero-trust audit custody without paying user-space proxying overhead:

* **Lane 2 Kernel Pipe Splicing:**
  1. The client invokes `IBindXService.streamInference()`.
  2. The daemon provisions two pipe pairs: `Pipe_Worker` and `Pipe_Client`.
  3. The daemon returns the read end of `Pipe_Client` to the Spoke client and passes the write end of `Pipe_Worker` to `:inference_worker`.
  4. In the daemon, a kernel-level bridge forwards pages using the `splice()` / `tee()` system calls. Pages move directly between kernel page caches without entering the daemon's user-space heap.
  5. The daemon monitors descriptor boundaries, tracking real-time byte counts and detecting native EOF or crash events instantly.
  6. The native engine in the worker writes pure payload bytes ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)). Out-of-band completion metrics are sent directly to the daemon via `workerFinished()`.

* **Native SIGPIPE Immunity & 5-Second Write Guard ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)):** Native worker execution runtimes explicitly invoke `signal(SIGPIPE, SIG_IGN)` to prevent worker exit 141 if a client process dies mid-stream. Descriptor writes in `TokenPipeWriter` enforce non-blocking `poll()` bounded by a 5-second timeout, aborting stalled turns with `ERROR_TIMEOUT` (408) and preventing engine deadlock.

* **Lane 4 Ashmem Audio Ring Buffer ([`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1)):**
  Audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, ~2 seconds of 16 kHz 16-bit mono PCM) shared between Spoke and Daemon, with a read-only descriptor forwarded to `:inference_worker`. Spoke writes PCM into the ring buffer and pings the daemon via lightweight index updates (<1 KB synchronous AIDL), eliminating double-hop Binder parcel forwarding.

* **Out-of-Band Audit Verification:**
  Upon turn termination, the worker signals the daemon with execution metrics (`chunks`, `promptTokens`, `completionTokens`, `durationMs`). The daemon validates that the worker's reported byte count matches the kernel pipe descriptor's tracked bytes, writes the authoritative Room audit record ([`ENG-15.5`](#req-eng-15-5)), and dispatches `IInferenceCallback.onComplete(stats)` to the client. If the worker crashes, the daemon detects pipe closure, writes a crash record, and emits `onError(510)`.

* **Large Inbound Prompts:**
Prompts $\ge 800\text{ KB}$ are transmitted over `largePromptPipe` using framed chunks ([`IPC-02.1`](SPEC_IPC.md#req-ipc-02-1)), bypassing Binder parcel size limitations.

* **Lane 3 SharedMemory Forwarding:**
`InferenceRequest.frameMemory` is forwarded to the worker over AIDL. The worker invokes `SharedMemory.mapReadOnly()`, obtaining a direct `ByteBuffer` mapped directly to native tensors without heap copies.

* **One-Shot & Interim Cache Handling:**
Until session KV snapshots ([`ENG-15.6`](#req-eng-15-6)) are implemented, the worker clears the KV cache and opens a fresh LiteRT conversation on every call. A Gemma 4 audio recording longer than 30 seconds is the exception in [`STT-03.14.1`](SPEC_STT.md#req-stt-03-14-1): its segments share one turn and the cache is not cleared between those segments (not implemented). A request with no `sessionId` stays one-shot: the cache is cleared before the prompt and nothing is written.

### ENG-15.3 Lifecycle Status Passthrough
###### req-eng-15-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Passes phase codes 0-4 and percent-encoded detail string across process boundary.
**Summary:** Structured Lifecycle Status Relay (`onStatusUpdate`)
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

### ENG-15.4 Failure Handling & Process Recycling
###### req-eng-15-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Unexpected death emits 510; RECYCLING state suppresses duplicate error; daemon connection stays up.
**Summary:** Crash Containment, Error 510 & Hardware Recycle Engine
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
8. **Verification Evidence:** Emulator verification used `ACTION_TEST_WORKER_SELF_TERMINATE` because `run-as` cannot signal the worker on that image. Real Adreno and Hexagon delegate fault traces remain [`ENG-02.1.1`](#req-eng-02-1-1) on physical SM-S938U.

### ENG-15.5 Database & Audit Isolation
###### req-eng-15-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Worker contains zero SQLite/Room dependencies; JSON execution payload persisted by daemon.
**Summary:** Database Isolation & Asynchronous Audit Relay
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
The daemon receives `auditJson` (carrying response text and completion count), unmarshals performance metrics, injects caller UID/package provenance, and executes the database insert into `InferenceAuditLog` asynchronously on its I/O dispatcher. For image runs, `auditJson` names the PNG file under `generated_images/`; the daemon stores a `![prompt](file://...)` reference to that PNG in Room (never inline Base64), and completion tokens stay 4.

### ENG-15.6 Cross-Process Session State & Zero-Wear Room Audit Recovery
###### req-eng-15-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-15-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) [`GAP-IPC-05`](SPEC_GAP.md#gap-ipc-05) \|In-memory KV cache retention during active sessions; clean RAM discard on cold unload; turn reconstruction via Room audit transcript replay without flash disk wear.
**Summary:** Cross-Process Session Recovery via Room Audit Replay
To prevent cold-load re-tokenization delays across turns while completely eliminating NAND flash wear and disk I/O latency spikes (avoiding raw 400 MB–1 GB KV cache serialization to disk):

* **Session Slot Key & In-Memory Isolation:**
Conversations are isolated per slot using the canonical composite session key: `(callingUid, callingPackage, clientSessionId, loadedModelId)` ([`IPC-01.8`](SPEC_IPC.md#req-ipc-01-8)). Two conversations in the same app are two slots. Another app cannot continue this conversation, and distinct callers sharing a package name or Linux UID remain strictly partitioned.
* *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) Active implementation divergence (un-namespaced raw client session IDs and shared empty sinkhole) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ipc-05).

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

### ENG-15.7 Auxiliary Modalities in Worker
###### req-eng-15-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Audio and image execution moved into worker; pre-diffusion TEXT eviction verified.
**Summary:** Auxiliary Modality Migration (Sherpa, Piper, SD, QNN)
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
Prior to launching Hexagon NPU image diffusion, the daemon evaluates dynamic headroom via `PermissibleFootprint` and pre-flight graph size queries: if the candidate diffusion footprint exceeds permissible headroom, the daemon issues an explicit `unloadResident("TEXT")` to guarantee that text LLM weights and multi-graph UNet binaries never collide in memory ([`ENG-07.1`](#req-eng-07-1), [`ENG-07.2`](#req-eng-07-2), [`ENG-07.2.1`](#req-eng-07-2-1)). Complete image generation, token delivery, and preview specifications are canonically defined in [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

* **Neural TTS Warm Sessions:**
TTS maintains a warm `OrtSession` across sentence chunks of the same voice ([`TTS-03.2`](SPEC_TTS.md#req-tts-03-2)), requires the adjacent `.onnx.json` sidecar, and reports the synthesized WAV in `auditJson` (`audioFile`, `audioBytes`), which the daemon stores as the typed `audioUri` / `audioBytes` audit columns (no bracketed audio text in `responseText`). Switching voices triggers `unloadResident("TTS")`. Frame tag `0x03 COMPLETE` sets `completionTokens` to the number of `0x01` chunks written.

* **Memory Trimming & Native Flags:**
On `ComponentCallbacks2.onTrimMemory()` at `TRIM_MEMORY_RUNNING_LOW` or above, the daemon calls `unloadResident("ALL")` and `trimMemory` only if the worker is bound. `stable-diffusion.cpp` stays gated behind `bindx.buildSd=false` ([`INFRA-10`](SPEC_IMAGE.md#req-infra-10)).

* **Verification Evidence:**
Slice 3 phone-checked on physical Samsung Galaxy S25 Ultra (SM-S938U) on 2026-10-02: Piper cold-loaded `en_US-ryan-medium` and subsequent sentences reused the warm session; Sherpa NeMo returned live partial transcripts; QNN SD 1.5 generated imagery after text LLM eviction without daemon engine logs; Whisper Tiny verified in worker. Full JVM regression suite (`:bindx-service:testDebugUnitTest --tests org.bindx.runtime.*`) passes (161 tests, 0 failures).

---

## INFRA-04 Submodule Governance & CI/CD Regression Gate
###### req-infra-04
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-04) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-004`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** Periodic upstream sync of `llama.cpp` & `stable-diffusion.cpp` gated on CI/CD tests
**Summary:** Submodule & Dependency Upgrade Governance
*   **Submodule Governance & CI/CD Regression Gate ([`INFRA-04`](#req-infra-04)):** Upstream native submodules (`llama.cpp`, `stable-diffusion.cpp`) are strictly pinned to commits verified on physical hardware. Periodic dependency upgrades are explicitly deferred until automated CI/CD build matrices and emulator/device regression suites are in place to validate native ABI, shader compilation, and memory alignment stability before bumping pointers.

---

## Cross-Domain References

### On-Device Image Diffusion ([`IMG-01`](SPEC_IMAGE.md#req-img-01))

> [!NOTE]
> All on-device image generation and diffusion runtime specifications ([`IMG-01`](SPEC_IMAGE.md#req-img-01)), Hexagon NPU QNN execution ([`IMG-01.1`](SPEC_IMAGE.md#req-img-01-1)), token delivery ([`IMG-01.2`](SPEC_IMAGE.md#req-img-01-2)), progressive step previews ([`IMG-01.2.1`](SPEC_IMAGE.md#req-img-01-2-1)), diffusion tuning UI ([`IMG-01.2.2`](SPEC_IMAGE.md#req-img-01-2-2)), SDK/AIDL parameter exposure & negotiation ([`IMG-01.2.3`](SPEC_IMAGE.md#req-img-01-2-3)), quality remediations ([`IMG-01.2.4`](SPEC_IMAGE.md#req-img-01-2-4)), image router & runtimes ([`IMG-01.4`](SPEC_IMAGE.md#req-img-01-4)..[`IMG-01.6`](SPEC_IMAGE.md#req-img-01-6)), checkpoint roadmap ([`IMG-01.7`](SPEC_IMAGE.md#req-img-01-7)), and stage unload discipline ([`IMG-01.5`](SPEC_IMAGE.md#req-img-01-5)) have been consolidated into the dedicated modality specification: [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

### Multimodal Vision Projectors & Omnimodal Execution ([`VIS-06`](SPEC_VISION.md#req-vis-06))

> [!NOTE]
> All on-device vision understanding, multimodal vision projector runtime specifications ([`VIS-06.1`](SPEC_VISION.md#req-vis-06-1)), native omnimodal execution & image input pipelines ([`VIS-06.2`](SPEC_VISION.md#req-vis-06-2), [`VIS-06.3`](SPEC_VISION.md#req-vis-06-3)), and visual patch token accounting ([`VIS-06.4`](SPEC_VISION.md#req-vis-06-4)) have been consolidated into the dedicated modality specification: [`SPEC_VISION.md`](SPEC_VISION.md).
