# Specification: Native Engine, Lifecycle & Hardware Architecture (`ENG`)

## ENG-01 Inference Runtimes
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
*   **llama.cpp Runtime ([`ENG-01.2`](#req-eng-01-2)):** Integrated as a Git submodule in `bindx-service/src/main/cpp/llama.cpp`. Built with `-O3 -DNDEBUG`, ARM NEON vectorization for `arm64-v8a`, and AVX2/FMA/F16C SIMD intrinsics for x86_64 emulator targets. Streams tokens across JNI to Kotlin AIDL pipelines. Respects `InferenceRequest.applyChatTemplate`: when true, applies embedded GGUF Jinja chat template if present, or canonical architectural fallbacks (Gemma 4 `<|turn>`, Gemma 1/2 `<start_of_turn>`, Llama 3 `<|start_header_id|>`, or ChatML `<|im_start|>`) resolved deterministically from the model's vocabulary; when false, passes raw prompt untouched for code infilling and raw text completion. A non-empty system prompt passed as one string is prefixed `System: ` and a blank line, unless the prompt already starts with `System: `. Llama reads a system role only from that prefix. The submodule is pinned to the BindX fork `https://github.com/fasternfaster/llama.cpp` branch `bindx/qwen4-v1.1.1`, based on upstream `v1.1.1` (`1579b0254`); **LFM3-Audio and LFM3-Omni need llama.cpp `b11960` (`v0.8.0`) or newer**, so a pin below that base does not open those models and text, speech-in, speech-out and vision on them are not expected to work ([`INFRA-04`](SPEC_INFRA.md#req-infra-04)). Includes forked support for `aion` (`LLM_ARCH_AION`, Microsoft Aion Instruct such as `Aion-1.0-Instruct-2.3B`, emulator verified 2026-12-08 on `Aion-1.0-Instruct-2.3B-AD-IQ3_S.gguf` and classified as a supported text architecture in Hub `ModalityCompatibility.TEXT_ARCH`) and native upstream `spark2_5` support covering `Spark-X2.5` and `Spark-X2.6` (such as `Spark-X2.6-4B-GGUF`, also in `ModalityCompatibility.TEXT_ARCH`).

### ENG-01.3 LiteRT Engine
###### req-eng-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 42.9 tok/s on Adreno 830 GPU
**Summary:** LiteRT Engine Isolated Module (Adreno OpenCL)
*   **LiteRT Engine ([`ENG-01.3`](#req-eng-01-3)):** Google LiteRT-LM runtime isolated in `:engine-litert` (preventing experimental Kotlin 2.3 metadata leakage into the base app). Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`. A text request that carries Lane 3 frames (`frameMemories`) JPEG-encodes each frame and sends them all as one `Content.ImageBytes` per image, in order, with the text in one turn (`TEST_LITERT_IMAGE_COUNT`; multi-image device verification open). Llama.cpp's `libmtmd` path takes the same list: one media marker per image and `mtmd_tokenize` with N bitmaps. The engine is created with `visionBackend` set to the same backend as the text model, so the vision encoder inside the `.litertlm` is initialized. Verified on device (Snapdragon 8 Elite / Adreno 830 GPU) with `gemma-4-E2B-it.litertlm` answering visual text prompt with attached Lane 3 frame (`TEST_LITERT_IMAGE_BYTES`). The system text is the conversation's system instruction, not a `System: ` prefix. Each call asks for thinking. The thought channel is written inside `<think>` tags, and an empty thought channel adds no tags. If thinking cannot be enabled, that call opens the conversation without it.

#### ENG-01.3.1 LiteRT-LM GPU-to-CPU fallback investigation
###### req-eng-01-3-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-3-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Diagnostic only. A thrown GPU delegate now recycles the worker (`RT-04.4`) and does not load CPU in that turn. Capture the on-device `HARDWARE_DELEGATE_FAULT` Adreno OpenCL trace. A RAM skip still selects CPU.
*   **LiteRT-LM GPU-to-CPU fallback investigation ([`ENG-01.3.1`](#req-eng-01-3-1)):** Diagnostic follow-on only. A thrown GPU or NPU delegate now recycles the worker ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)) and does not load CPU in that turn. On device, capture the `HARDWARE_DELEGATE_FAULT` Adreno OpenCL initialize trace and compare it with a known-good baseline. A RAM affordance skip still selects CPU.

#### ENG-01.3.2 LiteRT accelerator affordance
###### req-eng-01-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** File-size CPU force is removed. GPU/NPU are attempted when `!lowMemory`. Weight-file size does not skip. Tiered `maxNumTokens` caps are retired; context is the asked window, shrunk only by [`ENG-07.5.2`](#req-eng-07-5-2) with an ack. A thrown GPU or NPU initialize closes that engine and recycles the worker (`RT-04.4`). A low-memory skip still continues, including to CPU. Phone 2026-10-15 17:42, Galaxy S25 harness: `gemma-4-E4B-it` asked context 16384, `lowMemory=false`, weight file 3659530240 bytes above availMem 2966822912. Plan Load, peak 7600 MB, permissible 8890 MB. `Backend.GPU()` ran. lmkd killed the worker on the 16384 and 14336 attempts before any token. [`ENG-07.5.3`](#req-eng-07-5-3) acked 16384 to 12288. The next worker loaded the file on Qualcomm Adreno GPU and the turn completed STOP (5 prompt tokens, 4 completion tokens). The daemon stayed up. No 507 and no 510. lmkd killed that worker after the turn. The sheet context had been 8192; this confirmation asked 16384, and the backoff stored 12288 with rejected 16384.
**Summary:** LiteRT GPU/NPU Attempted Unless Low Memory
*   **LiteRT accelerator affordance ([`ENG-01.3.2`](#req-eng-01-3-2)):** The file-size CPU force is retired. GPU and NPU are attempted when `MemoryInfo.lowMemory` is false. Weight-file size is not compared to `availMem`, and the headroom margin is not a skip threshold. The same file that loads on CPU is tried on GPU. `CPU_ONLY` still skips both. A thrown GPU or NPU `initialize()` closes that `Engine`, recycles `:inference_worker`, and fails the turn ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)). CPU is not loaded in that same turn. A low-memory skip still continues to the next tier, including CPU, without a kill. The tiered `maxNumTokens` caps (4096 / 8192 / 16384 by file size) are retired. LiteRT context is the asked window. [`ENG-07.5.2`](#req-eng-07-5-2) shrinks it, with an [`ENG-07.5.1`](#req-eng-07-5-1) ack, only when the peak does not fit. The engine does not apply a second cap.

#### ENG-01.3.3 Llama JNI Multi-Byte UTF-8 Stream Decoding Buffer
###### req-eng-01-3-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Buffers partial multi-byte UTF-8 sequences (emojis) in native `libbindx_llama` before `NewStringUTF` to eliminate JNI SIGABRT worker crashes and 510 restart loops.
*   **Llama JNI Multi-Byte UTF-8 Stream Decoding Buffer ([`ENG-01.3.3`](#req-eng-01-3-3)):** Native `libbindx_llama` buffers incomplete multi-byte UTF-8 sequences (such as 4-byte emojis like `0x20 0xf0 0x9f`) across token generation callbacks before constructing `jstring` via `NewStringUTF`. Incomplete trailing code units are retained in a native stream buffer until the remaining bytes arrive on subsequent token emissions, eliminating JNI `SIGABRT` crashes on Android ART and preventing `ERROR_WORKER_CRASHED` (510) restart loops.

#### ENG-01.3.4 LiteRT-LM GPU Memory Affordance Calibration
###### req-eng-01-3-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** The 500 MiB margin no longer gates GPU. [`ENG-01.3.2`](#req-eng-01-3-2) attempts GPU whenever `!lowMemory`. The Hub preset is recorded only.
*   **LiteRT-LM GPU Memory Affordance Calibration ([`ENG-01.3.4`](#req-eng-01-3-4)):** The headroom margin in `LiteRtAccelAffordance` stays available as a recorded Hub preset (`MARGIN_BYTES = 500 MiB` fallback, default preset 100 MiB). It does not skip GPU. [`ENG-01.3.2`](#req-eng-01-3-2) attempts GPU and NPU whenever `MemoryInfo.lowMemory` is false, including when free RAM is under the weight file. Parent: [`ENG-01.3`](#req-eng-01-3).

#### ENG-01.3.5 LiteRT-LM Runtime Caching
###### req-eng-01-3-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Bypasses warm load shader compilation
**Summary:** LiteRT-LM OpenCL/NPU Shader Cache (`litert_cache/`)
*   **LiteRT-LM Runtime Caching ([`ENG-01.3.5`](#req-eng-01-3-5)):** `.litertlm` bundles compile OpenCL/NPU kernels at first run, saving cache blobs under the app's internal cache directory (`context.cacheDir/litert_cache/`). Subsequent loads bypass shader compilation, dramatically reducing warm model reload latencies.

##### ENG-01.3.5.1 Multi-Backend Cache Artifact Accumulation
###### req-eng-01-3-5-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-3-5-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [Task 3.9](../ROADMAP.md#phase-3-declarative-recipe-flow-dynamic-dispatcher--storage-ast-01ast-05): Policy for pruning/exposing dormant CPU/GPU caches
**Summary:** Multi-Backend Cache Governance & Dormant Artifact Eviction
*   **Multi-Backend Cache Artifact Accumulation ([`ENG-01.3.5.1`](#req-eng-01-3-5-1)):** Switching acceleration modes (`AUTO`, `PREFER_GPU`, `CPU_ONLY`) compiles and persists distinct, large backend-specific cache artifacts without invalidating or purging artifacts from previous modes:
    *   *CPU (`XNNPACK`):* Re-packs and reorders quantized weight tensors into ARM NEON SIMD micro-kernel layouts, writing multi-hundred-megabyte `.xnnpack_cache` binaries to disk (e.g., ~788 MB for Gemma 4 E2B).
    *   *GPU (`MLDrift` / OpenCL):* Transforms weights into GPU texture memory layouts, generating `_mldrift_weight_cache.bin` files (e.g., ~776 MB for Gemma 4 E2B) along with compiled OpenCL shader binaries in `_mldrift_program_cache.bin` (~18-26 MB).
*   **Acceleration Switching & Storage Footprint Implications:**
    *   *Dormant Cache Duplication:* Changing the acceleration preference causes the runtime to compile a brand-new cache artifact on the first inference pass. Switching *away* from a mode leaves massive, dormant cache files on disk. For example, Gemma 4 E2B accumulated ~1.52 GB across both backends (788 MB CPU + 776 MB GPU + 26 MB shaders), bringing its total disk footprint to ~3.98 GB--effectively exceeding the heavier Gemma 4 E4B model (~3.52 GB).
    *   *Warm-Up Latency & Disk Overhead:* Initial cache generation requires noticeable CPU/GPU compute time and consumes significant non-volatile app storage.
    *   *Governance Dilemma:* The system must balance internal automated eviction (pruning dormant backend caches on mode switch or storage pressure at the cost of re-compilation latency if switched back) against user transparency (surfacing per-backend breakdowns, warnings on mode switch, and manual cache purging).

#### ENG-01.3.6 Model Thinking & Reasoning Token Budget
###### req-eng-01-3-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-3-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Thinking control in the Model Tuning sheet is Off, Low, Medium, High, or Custom. Custom is the blue value badge: it opens a text box and a slider that steps by 512. Typed -1 is unlimited and can use the whole context. It is not capped like High. The other budgets are a fraction of the context window with a hard cap, then reduced by the prompt, an answer reserve, and headroom. A zero budget still closes thinking on a template that ignores `enable_thinking`. A template that honors the flag, including Gemma 4 E2B and E4B, keeps the render it wrote and stops at `<|turn>model`. The 512-token answer overflow still applies when a positive budget is hit. JVM tests cover the formula. The phone sheet is not reinstalled. E2B speech-in on the phone returned a transcript (2026-11-12).
**Summary:** Universal Thinking Controls & Max Thought Token Budget
*   **Model Thinking & Reasoning Token Budget ([`ENG-01.3.6`](#req-eng-01-3-6)):** Controls thinking / chain-of-thought generation across reasoning models (Bonsai 2, Qwen 3.5, DeepSeek-R1, LiteRT-LM) without reloading native engines:
    *   *Model Tuning Sheet:* Exposed in the Hub Manager model tuning sheet (`ModelTuningSheet.kt` / `ModelTuningPrefs.kt`) as Off, Low, Medium, High, or Custom. The tier budget is `min(fraction × context, hard cap)`: Low is 5% capped at 2,048, Medium is 12.5% capped at 8,192, and High is 25% capped at 16,384. Custom is the blue value badge, not a fifth chip. Tapping it selects Custom, opens an inline text box, and shows a slider whose left end is unlimited and whose other stops move by 512. A typed positive count is clamped to the room left in the window and is not rounded to 512. Typed `-1` is unlimited: it is not given High's cap, answer reserve, or headroom, so thinking may use the whole context. No saved tier is Medium. A previously saved `0` is Off, a saved `-1` is Custom unlimited, and any other saved count is Custom. At generation the effective limit for every budget except unlimited is `min(tier budget, context − prompt tokens − answer reserve − headroom)`. Headroom is at least 5% of the context and at least 1,000 tokens. The answer reserve is 5% up to 4,096 on Low, 7.5% up to 8,192 on Medium, and 12.5% up to 16,384 on High and on a positive Custom count. Unlimited Custom (`-1`) keeps no answer reserve and no headroom. The GGUF loop applies that clamp after the prompt is tokenized. Unlimited (`-1`) skips the clamp. LiteRT receives the same budget with the prompt term still at zero, because its thought ceiling is fixed when the conversation opens. An app request of `0` is Off, `-1` is unlimited, and a positive count is Custom unless the sheet's Important lock is on.
    *   *Response Overflow Guarantee:* If `thought_tokens` hits `max_thought_tokens` (even when `max_thought_tokens == max_response_tokens`), the runtime forcefully closes the thinking block (injecting `</think>\n` into the KV cache context) and guarantees an additional minimum overflow margin of **512 tokens** for the final response so reasoning never starves the actual answer.
    *   *Zero-Budget Instant Response (`0`):* When set to `0`, a template whose `enable_thinking=false` render differs from `enable_thinking=true` is left as that template wrote it. Gemma 4 E2B and E4B stop at `<|turn>model` and do not get an empty `<|channel>thought` block. A template that ignores the flag gets an empty block in its own markers (`<think>\n</think>\n`, or `<|channel>thought\n<channel|>` when those are the template's markers).
    *   *Engine Enforcement:*
        *   *GGUF (`llama.cpp`):* The native token generation loop in `llama_engine.cpp` tracks tokens between `<think>` and `</think>`, forcefully encoding closure tokens into the decode loop when the budget is reached.
        *   *LiteRT-LM:* Sets `enable_thinking` on the Jinja template and configures channel token ceilings.
    *   *App override (`thoughtTier`):* `TextGenerationParams.thoughtTier` (`off`, `low`, `med`, `high`) lets an app pick a tier without a token count. Precedence is User, then App, then Hub, and the Hub Important lock still has the final say. The runtime resolves the tier against the loaded context like the Hub sheet does. `appliedParamsJson` records `thoughtTier`, `thoughtBudget`, and `thoughtAppOverride`, and the Inspector turn footer shows a `Thinking: Med (App)` pill (plain `Thinking: Med` when the Hub value applied).
    *   *Spoke Chat UX Scope:* The Text card in the Spoke Models screen has an Options button that opens a Thinking Effort dialog (Default (Hub), Off, Low, Medium, High), saved per model in `spoke_chat_prefs` as `thought_tier_<modelId>` and sent as `thoughtTier`. Default sends nothing. Spoke Chat no longer sends `maxTokens` on text turns, so the Hub's tuned max-token value applies (it had sent 1024, which won over a Hub value of 8192). A turn that sends pictures keeps its 4096 cap. JVM tests cover the tier resolution; the phone is not reinstalled.
    *   *Prior-Turn Thinking Preservation (`preserve_prior_thinking`):* Spoke Chat settings expose **Preserve prior thinking** (`Auto`, `On`, `Off`; default `Auto`, saved in `spoke_chat_prefs` as `preserve_prior_thinking`). `Auto` preserves prior turns' thinking on Web API models and omits it on local models to conserve small context windows. When enabled, structured Web API turns carry cleaned prior reasoning in `reasoning_content` (passed natively to OpenAI-compatible servers, mapped to `{"thought": true, "text": ...}` parts for Gemini, and wrapped in `<think>...</think>` for Anthropic and OpenAI Responses where unsigned native thinking blocks are rejected). Flat/local transcripts and mid-chat model switches strip foreign markers and re-wrap prior thinking in the active model's markers (`<|channel>thought...<channel|>` for Gemma 4, `<think>...</think>` otherwise). `computeContextBreakdown` excludes prior turns' thinking when preservation is off.

### ENG-01.4 Runtime token accounting
###### req-eng-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** The runtime publishes vocabulary counts. Clients do not estimate. Verified on device across GGUF and LiteRT: live tok/s and context gauge update during the turn, and Spoke Chat finished clocks match the Inspector dock.
**Summary:** Runtime-Owned Vocabulary Token Counts
*   **Runtime token accounting ([`ENG-01.4`](#req-eng-01-4)):** The BindX runtime is the only component that turns an engine counter into the token counts a client displays or stores. Spoke, the Inspector, and any other client do no character division, no Lane 2 piece counting, and no flat per-image weight. When the engine can count, that count is the published count. When it cannot, the runtime publishes no new count and the client keeps the last published count.
    *   **Three counts on `InferenceStats`:** `promptTokens` is the vocabulary tokens prefilled for this turn. `completionTokens` is the vocabulary tokens decoded this turn, including thought tokens the engine decoded. `contextTokens` is the tokens occupying the session now. Tokens per second uses these vocabulary counts over generation time. It is not pieces per second. `prefillMs` is the time spent evaluating `promptTokens`. Prefill tok/s is that count divided by `prefillMs`. A warm follow-up counts only the new suffix. A regenerate counts the prompt that was actually read. Spoke shows the count, the duration, and the tok/s under the user bubble. While a turn is running, Spoke may show its own Load / Gen estimate. When the turn completes, Spoke replaces that estimate with the runtime's `loadMs`, `durationMs`, and vocabulary tok/s, the same numbers the Inspector shows.
    *   **GGUF:** `promptTokens` is `llama_tokenize`'s `n_tokens`, including visual tokens the multimodal path already counts. `prefillMs` is the time around the prompt `llama_decode`. `completionTokens` is `gen_tokens = n_cur - n_tokens`. `contextTokens` is the ids still in the context (`n_cur` while the turn is generating). A count of text that has not been prefilled, including the suffix after a context compress, uses `llama_tokenize` on the text the runtime would prefill. Thought ids stay in that count until a later prompt omits them ([`ENG-01.3.6`](#req-eng-01-3-6)).
    *   **LiteRT:** `contextTokens` is `Conversation.getTokenCount()`, the tokens in the KV cache (prefill plus decode still retained). That method takes no channel argument. `promptTokens` is `BenchmarkInfo.lastPrefillTokenCount`. `prefillMs` is the time spent evaluating that prefill. `completionTokens` is `BenchmarkInfo.lastDecodeTokenCount`. Tokens per second may use `lastDecodeTokensPerSecond` when that info is present. Benchmark info requires `ExperimentalFlags.enableBenchmark` set before `Engine.initialize()`. `getBenchmarkInfo()` throws when that flag was off. While thought tokens are still in the KV cache, `getTokenCount()` includes them, so the gauge moves during thinking. If the runtime then drops the thought channel from the cache (`ExperimentalFlags.filterChannelContentFromKvCache`), the next `getTokenCount()` is the retained size and the gauge follows it. `lastDecodeTokenCount` still includes the thought tokens that were decoded. The on-screen thought stays in the transcript ([`ENG-01.3.6`](#req-eng-01-3-6)).
    *   **Ceiling:** These counts are compared with the session context (`maxNumTokens`, or the asked or acked `nCtx`). They are not compared with the max output-token cap.
    *   **Live publication:** While a text turn is active, the runtime pushes `contextTokens` on Lane 1 at least every 150 ms while the count is changing, and again on `IInferenceCallback.onComplete`. The Spoke gauge ([`SPOKE-11.2`](SPEC_SPOKE.md#req-spoke-11-2)) draws that number. A compress asks the runtime to count the suffix from the last Context Memory Anchor and snaps to the returned count in that same action.
    *   **Pipe:** Lane 2 stays UTF-8 text ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)). The number of writes is not a token count. The legacy framed drain check still compares CHUNK frames with the chunk count on that frame. It does not compare them with vocabulary `completionTokens`.

### ENG-01.5 Ternary Quantization Runtime Evaluation & Bonsai 2 Staging
###### req-eng-01-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Evaluates 1.58-bit / ternary quantization runtime compatibility for PrismML Bonsai 2 models on ARM NEON.
**Summary:** Ternary Quantization Runtime Evaluation (PrismML Bonsai 2)
*   **Ternary Quantization Runtime Evaluation ([`ENG-01.5`](#req-eng-01-5)):** Evaluates and stages phone-scale PrismML Bonsai 2 ternary models (weights constrained to $\{-1, 0, 1\}$ with group-wise scaling) within `bindx_llama`:
    *   *Zero-Sidecar Binary Discovery:* `WeightFileInspector` and `ScannedModelAssembler` dynamically parse GGUF metadata (`general.architecture`, `general.name`, `tokenizer.chat_template`, `quantization_version`) directly from raw headers without JSON sidecars or model name hardcoding.
    *   *Hadamard-Folded QuaRot Activation Runtime:* Ported Fast Walsh-Hadamard Transform (FWHT) activation transform kernels into `bindx-service/src/main/cpp/llama.cpp`. Standard un-rotated models bypass Hadamard logic (`if (!hdmd) return cur;`), while Bonsai 2 QuaRot-rotated checkpoints multiply rotated weights correctly without generating scrambled tokens.
    *   *Standard-Compatible `Q2_0`:* 521 MB resident weights, 509 MB compute buffer, ~1.03 GB total RSS. Benchmarked on Snapdragon 8 Elite (SM-S938U): prompt prefill at 37.9 tok/s, generation at 24.06 tok/s.
    *   *Dense Ternary `PTQ1_0`:* Custom GGML tensor type 143 (1.75 bpw). 409 MB resident weights (saving 112 MB / 25% vs `Q2_0`), 509 MB compute buffer, ~918 MB total RSS. Accelerated via ARM NEON + `i8mm` (`vmmlaq_s32`) vectorized dot product kernels on Cortex CPU: prompt prefill at 30.4 tok/s, generation at 18.38 tok/s.
    *   *Mobile RAM Ceiling Compliance:* Both variants operate well below the 2.5 GB mobile RAM ceiling ([`ENG-07.1`](#req-eng-07-1)) with sub-600 ms cold load times over zero-copy mmap.
    *   *Throughput Bottleneck at Scale & Engine Limitation:* Scaling evaluation to 9B parameters (`Ternary-Bonsai-2-9B-Q2_0` at 2.55 GB and `PTQ1_0` at 1.99 GB) drops generation throughput to 2.5–3.5 tok/s on Snapdragon 8 Elite CPU. This limitation arises from three architectural factors: (1) ARM KleidiAI provides no optimized microkernels for ternary tensor types (`Q2_0`, `PTQ1_0`), falling back to basic NEON loops; (2) per-layer online Fast Walsh-Hadamard Transform (FWHT) activation rotations across all 32 transformer layers impose compute overhead on every token; and (3) `llama.cpp` lacks GPU compute shaders for `PTQ1_0` (while `Q2_0` Vulkan is unverified on Adreno 830).
    *   *Exclusion from Curated Starter Suite:* Although `bindx_llama` fully supports loading, discovering, and executing ternary models, ternary checkpoints are classified as experimental research assets and explicitly excluded from the curated starter suite in [`MODEL_GUIDE.md`](../MODEL_GUIDE.md) until hardware-accelerated (NPU/GPU) or KleidiAI ternary kernels are developed upstream.

### ENG-01.6 Gemma 4 MTP Speculative Decoding
###### req-eng-01-6
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-01-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Paired `mtp-*.gguf` is already scanned and hidden. The draft shares the target KV. KV stays in RAM. The tuning switch chooses whether the draft loads.
**Summary:** Gemma 4 draft-mtp speculative decoding
*   **Gemma 4 MTP speculative decoding ([`ENG-01.6`](#req-eng-01-6)):** A Gemma 4 GGUF with a paired MTP draft loads that draft for plain text when the tuning switch is on, and decodes through llama.cpp `draft-mtp`. With no saved switch, a GPU load leaves the draft off and a CPU or Auto load turns it on. A saved switch wins over that default. The draft context uses the target KV, so the draft adds weights and not a second cache. The cache stays in RAM. A paired draft whose model architecture is not `gemma4`, or a draft that cannot be loaded, fails the model load. Ordinary decoding is not used in place of a failed draft. Image, audio, and mixed-audio turns keep the existing decode loop.

#### ENG-01.6.1 Load the draft and decode through draft-mtp
###### req-eng-01-6-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-6-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Galaxy S25, Gemma 4 E2B Q4_0, 2026-11-10. CPU logged `TEST_ENG_01_6_DRAFT gpu=0`, prefill held 31, drafted 2334, accepted 930, generated 1707, 26.54 tok/s, finish STOP. GPU logged `gpu=1`, `nextn=4`, `n_embd_out=1536`, drafted 1557, accepted 591, generated 1109, 5.80 tok/s, finish STOP.
**Summary:** Load the paired MTP draft and decode text with draft-mtp
*   **Load the draft and decode through `draft-mtp` ([`ENG-01.6.1`](#req-eng-01-6-1)):** When the tuning switch is on, the text load opens the paired draft and builds an MTP context with `ctx_other` set to the target context. A plain text turn prefills every prompt token except the last, then drafts and verifies through `common_speculative`. Accepted tokens use the same sampler chain as a turn with no draft. The last emitted token is written into the KV cache before the turn returns.

#### ENG-01.6.2 Adreno OpenCL MTP heads
###### req-eng-01-6-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-6-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Galaxy S25 Adreno 830 OpenCL, 2026-11-10. The draft load logged `heads_gpu=46 heads_cpu=0`, with the target offloaded 36/36 and the draft 5/5. The refuse line was not logged because every head was on the GPU.
**Summary:** Fail the load when MTP heads cannot run on Adreno OpenCL
*   **Adreno OpenCL MTP heads ([`ENG-01.6.2`](#req-eng-01-6-2)):** When the text model is loaded on Adreno OpenCL, the MTP heads must run on that same device. An unsupported head fails the model load and logs the reason. The load does not continue on CPU.

#### ENG-01.6.3 Device tok/s and peak RAM
###### req-eng-01-6-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-6-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Same prompt, with the draft and without it.
**Summary:** Measure tok/s and peak RAM with and without MTP
*   **Device tok/s and peak RAM ([`ENG-01.6.3`](#req-eng-01-6-3)):** On the Galaxy S25, one prompt is timed with the paired draft loaded and once without it. The log records tok/s and peak RAM for both runs.

#### ENG-01.6.4 Keep-warm and speech-in KV with a draft
###### req-eng-01-6-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-6-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** The throwaway speech-in cache stays in RAM.
**Summary:** Warm follow-up and speech-in KV restore with a draft attached
*   **Keep-warm and speech-in KV with a draft ([`ENG-01.6.4`](#req-eng-01-6-4)):** A warm follow-up continues the same KV with the draft still attached. The speech-in throwaway save and restore stays in RAM and does not write a cache file. A restored turn still drafts.

#### ENG-01.6.5 Settings toggle
###### req-eng-01-6-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-6-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Galaxy S25, Gemma 4 E2B Q4_0, 2026-11-11, no saved switch. CPU_ONLY loaded the draft (`gpu=0`, `heads_cpu=46`) and finished STOP at 36.40 tok/s over 215 tokens. PREFER_GPU logged `TEST_ENG_01_6_DRAFT skipped` and finished STOP at 24.34 tok/s over 10 tokens, with no MTP line. The switch was visible on the tuning sheet. A saved override and Reset were not exercised.
**Summary:** Tuning switch for the paired MTP draft
*   **Settings toggle ([`ENG-01.6.5`](#req-eng-01-6-5)):** The model tuning sheet shows an MTP draft switch when a GGUF has a paired mtp file. On loads that draft for plain text. Off leaves it unloaded. With no saved value, GPU is off and CPU or Auto is on. Saving the switch keeps that choice when the accelerator changes. Reset clears the saved choice so the accelerator default applies again. The next turn reloads when the draft choice changes.

### ENG-01.7 Raon-1 nano
###### req-eng-01-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Hub already reads `general.architecture` `raon1nano` and marks the file unsupported. The graph ships on the KRAFTON llama.cpp branch `raon-1-nano-preview`. The port lands on the llama.cpp tree BindX already builds. Context, the thinking budget, RAM fit, and the Gemma 4 MTP loader stay on their current requirements. The published LiteRT-LM bundle is a 4096-token file that answers without thinking.
**Summary:** Load a Raon-1 nano text GGUF
*   **Raon-1 nano ([`ENG-01.7`](#req-eng-01-7)):** A text GGUF whose `general.architecture` is `raon1nano` loads in the existing llama.cpp engine and completes a plain-text turn. The graph is KRAFTON Raon-1 nano: 24 layers, 18 Raon Delta Attention and 6 gated MLA, Raon-mHC with 4 residual streams, a 256-wide per-layer embedding, tied embeddings, vocabulary 259840, SwiGLU, and no positional encoding. The weights are Apache-2.0. Context stays on the existing slider and RAM fit ([`ENG-16.3.1`](#req-eng-16-3-1), [`ENG-07.5.2`](#req-eng-07-5-2)). The model's 262144-token length uses that same ceiling. Thinking stays on the existing budget ([`ENG-01.3.6`](#req-eng-01-3-6)). Sampling stays on the existing sheet. The Gemma 4 MTP loader ([`ENG-01.6`](#req-eng-01-6)) does not open this file. Context shift for architectures that already shift stays as it is. When this hybrid graph cannot shift, only this model fails that operation.

#### ENG-01.7.1 Port the graph onto the current llama.cpp pin
###### req-eng-01-7-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-7-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Source commits are on `krafton-ai/llama.cpp` branch `raon-1-nano-preview` (graph `13c1206`, 2026-11-10, plus the FFN F32 accumulator and the Raon tokenizer). Upstream llama.cpp PR 31107 is Raon-1 mini, a different checkpoint. The phone OpenCL backend, LFM3 speech-out, and Gemma 4 MTP stay in the tree this port edits.
**Summary:** CPU plain-text turn on a published Q4_K_M
*   **Port the graph onto the current llama.cpp pin ([`ENG-01.7.1`](#req-eng-01-7-1)):** The `raon1nano` graph, its GGUF keys, and the tokenizer that file needs compile into the llama.cpp tree BindX already builds. `:bindx-service:buildCMakeDebug[arm64-v8a]` succeeds. On the Galaxy S25, one published `Q4_K_M` from `KRAFTON/Raon-1-nano-gguf` loads on CPU and finishes STOP on a short English prompt and a short Korean prompt. The turn uses the chat template stored in the GGUF. The Adreno X1-85 prefill patch and the Raon nextn MTP head stay out of this slice.

#### ENG-01.7.2 Adreno OpenCL turn
###### req-eng-01-7-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-7-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** KRAFTON's OpenCL commit targets Adreno X1-85 prefill tiles. The phone check is Adreno 830 on the Galaxy S25.
**Summary:** One GPU plain-text turn on the phone Adreno
*   **Adreno OpenCL turn ([`ENG-01.7.2`](#req-eng-01-7-2)):** The same published `Q4_K_M` completes one plain-text turn on the phone Adreno OpenCL backend and finishes STOP. A GPU load failure leaves the CPU load from [`ENG-01.7.1`](#req-eng-01-7-1) working. A thrown GPU initialize still recycles the worker ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)).

#### ENG-01.7.3 Published LiteRT-LM bundle
###### req-eng-01-7-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-7-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `KRAFTON/Raon-1-nano-litert-lm` is 4-bit weights with fp16 activations, a 4096-token context, and answers without thinking. KRAFTON checked it with Python `litert-lm` 0.18.1 on Apple silicon. This runtime links `litertlm-android` 0.12.0. The check records whether that file opens. It does not change the LiteRT-LM version and does not convert the safetensors.
**Summary:** Probe the published LiteRT-LM bundle on the current runtime
*   **Published LiteRT-LM bundle ([`ENG-01.7.3`](#req-eng-01-7-3)):** One file from `KRAFTON/Raon-1-nano-litert-lm` is loaded by the current `:engine-litert` on the Galaxy S25. The result is recorded: the file completes a plain-text turn, or the load fails and the failure is the record. The LiteRT-LM version stays 0.12.0. Gemma 4 `.litertlm` loads stay on their current path. This check does not gate [`ENG-01.7.1`](#req-eng-01-7-1).

#### ENG-01.7.4 Hub text classification
###### req-eng-01-7-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-7-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Until the graph loads, a `raon1nano` header stays `WeightKind.OTHER` with the unsupported-architecture mark. The text row of [`AST-03.3.1`](SPEC_AST.md#req-ast-03-3-1) already queries llama.cpp text GGUF. This requirement adds no Hub filter.
**Summary:** Classify raon1nano as text after the runtime opens it
*   **Hub text classification ([`ENG-01.7.4`](#req-eng-01-7-4)):** After [`ENG-01.7.1`](#req-eng-01-7-1) loads the graph, a weight header with `general.architecture` `raon1nano` and `general.type` `model` is a text model. The text-architecture set used by the Hub header check includes `raon1nano`. A file that still fails to load keeps the unsupported-architecture mark.

### ENG-01.8 ONNX Runtime GenAI Engine
###### req-eng-01-8
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Native C/C++ engine plugin binding `onnxruntime-genai` for quantized INT4 text models (`model.onnx` + `genai_config.json`). Reuses the vendored ONNX Runtime infrastructure and Qualcomm QNN Execution Provider.
**Summary:** ONNX Runtime GenAI Text LLM Engine
*   **ONNX Runtime GenAI Engine ([`ENG-01.8`](#req-eng-01-8)):** Adds an ONNX text LLM execution path to `:bindx-service` via the ONNX Runtime GenAI native library (`libbindx_ort_genai.so`). Quantized text models packaged with `genai_config.json` load into the engine, stream generated token chunks through the Lane 1 text pipe, and observe the standard residency ceiling and context sizing.

#### ENG-01.8.1 Native C++ Wrapper & Model Packaging
###### req-eng-01-8-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Native engine implementing `InferenceEngine` interface via `libbindx_ort_genai.so` and CMake build integration.
**Summary:** Native C++ JNI bridge for ONNX Runtime GenAI
*   **Native C++ Wrapper & Model Packaging ([`ENG-01.8.1`](#req-eng-01-8-1)):** Integrate the `onnxruntime-genai` C API into the CMake build of `:bindx-service`. Expose an `OrtGenAiEngine` implementing the `InferenceEngine` interface. Reads the model folder containing `model.onnx`, `genai_config.json`, tokenizer configs, and external data tensors. Compiles clean with `./gradlew :bindx-service:buildCMakeDebug[arm64-v8a]`.

#### ENG-01.8.2 CPU & Qualcomm QNN Execution Provider
###### req-eng-01-8-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Execution provider selection leveraging existing QNN FastRPC discovery on Snapdragon chips.
**Summary:** CPU baseline and QNN NPU hardware execution
*   **CPU & Qualcomm QNN Execution Provider ([`ENG-01.8.2`](#req-eng-01-8-2)):** The engine supports CPU execution as a baseline fallback and binds the QNN Execution Provider using existing `resolveFastRpcSearchPaths(context)` logic for Hexagon HTP execution. A failure in QNN provider initialization falls back cleanly to CPU without crashing the inference worker.

#### ENG-01.8.3 Streaming Token Output & Cancellation
###### req-eng-01-8-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Token-by-token decoding generator loop linked to the outbound wire pipe and caller interrupt tokens.
**Summary:** Token stream generator and cancellation check
*   **Streaming Token Output & Cancellation ([`ENG-01.8.3`](#req-eng-01-8-3)):** Connects `OgaGenerator` to the outbound token pipe (`Lane 1`), dispatching partial token string chunks. Checks the atomic cancellation flag on each step to halt generation inside 50ms upon caller stop or voice barge-in.

#### ENG-01.8.4 Hub Model Classification & Sidecar Detection
###### req-eng-01-8-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Hub scanner detects folders or archives containing `genai_config.json` and `model.onnx` as text LLM models.
**Summary:** Classify ONNX GenAI packages as text LLMs
*   **Hub Model Classification & Sidecar Detection ([`ENG-01.8.4`](#req-eng-01-8-4)):** Extend Hub scanner to detect folders or archives containing `genai_config.json` alongside `model.onnx` as `WeightKind.TEXT_LLM` with runtime `ONNX_GENAI`. Distinguishes text models from existing STT/TTS ONNX models.

#### ENG-01.8.5 Model Manager Marketplace Compatible Filters
###### req-eng-01-8-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-01-8-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Updates Model Manager Hugging Face search queries and compatibility checks to recognize ONNX GenAI text LLM packages.
**Summary:** Model Manager live query filters for ONNX text LLMs
*   **Model Manager Marketplace Compatible Filters ([`ENG-01.8.5`](#req-eng-01-8-5)):** Updates Model Manager `ModalityCompatibility` to include ONNX queries (`pipeline_tag=text-generation&filter=onnx`) under `TEXT_LLM`. Recognizes repositories containing `model.onnx` and `genai_config.json` as compatible, allowing users to discover and download them directly from the Text tab.

### ENG-01.9 TensorFold Vulkan Engine
###### req-eng-01-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Isolated `:engine-tensorfold` module inside `:inference_worker` executing `libtensorfold_vulkan.so` (from Apache-2.0 `ThinkOffApp/TensorFold` `android-0.4.2`) over Android Vulkan 1.2+ for sharded Qwen 4 MoE NVFP4 checkpoints. Galaxy S25 (SM8750 / Adreno 830) verified 2026-12-13 (`Qwen4-35B-A3B-NVFP4`, 47.38 GB on disk): cold load 11.1 s, prefill 6.23–8.35 tok/s, decode 5.79–6.04 tok/s (`mtp=1`), total PSS ~6.00 GB.
**Summary:** In-worker TensorFold Vulkan engine module (`:engine-tensorfold`) for sharded Qwen 4 MoE NVFP4 checkpoints.
*   **TensorFold Vulkan Engine ([`ENG-01.9`](#req-eng-01-9)):** Isolated Gradle module `:engine-tensorfold` loaded inside `:inference_worker` (mirroring `:engine-litert`, [`ENG-01.3`](#req-eng-01-3)), executing `libtensorfold_vulkan.so` (cross-compiled from Apache-2.0 `ThinkOffApp/TensorFold` branch `android-0.4.2`, fork of `ashhart/TensorFold`, via Zig + SPIR-V) over Android Vulkan (`libvulkan.so`) with zero `INTERNET` permission ([`SEC-01`](SPEC_SEC.md#req-sec-01)). Zero code is taken from AGPL-3.0 `ThinkOffApp/tensorfold-android`. Supports flash-streamed execution of large sharded safetensors checkpoints (e.g., ~44–47 GB Qwen 4 MoE NVFP4) within mobile RAM residency ceilings ([`ENG-07`](SPEC_ENG.md#req-eng-07)).

#### ENG-01.9.1 Native Zig Vulkan Shared Library & `:engine-tensorfold` Module
###### req-eng-01-9-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-9-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Standalone Zig 0.17 + NDK 27 `glslc` cross-compile script producing `arm64-v8a` `libtensorfold_vulkan.so` packaged in `:engine-tensorfold`.
**Summary:** Native Zig Vulkan Shared Library & `:engine-tensorfold` Module
*   **Native Zig Vulkan Shared Library ([`ENG-01.9.1`](#req-eng-01-9-1)):** A standalone Zig 0.17.0 + NDK 27 `glslc` cross-compile script (`scripts/build_tensorfold_android.ps1`) produces `arm64-v8a` `libtensorfold_vulkan.so` (16 KB page-aligned, linking Android `libvulkan.so`) from `ThinkOffApp/TensorFold@android-0.4.2`, exposing its C ABI (`tf_vk_chat_generate_messages`, `tf_vk_chat_stop`) via a thin JNI bridge (`libbindx_tensorfold_jni.so`). Packaged in `:engine-tensorfold` implementing `InferenceEngine` so `:bindx-service` CMake/NDK builds do not require Zig.

#### ENG-01.9.2 Sharded Safetensors / NVFP4 Model Discovery & Directory Handoff
###### req-eng-01-9-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-9-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** `WeightFileInspector` and `ModelFormat.TENSORFOLD` detect sharded Qwen 4 MoE NVFP4 directories and pass directory access to `:inference_worker`.
**Summary:** Sharded Safetensors / NVFP4 Model Discovery & Directory Handoff
*   **Sharded Safetensors / NVFP4 Discovery ([`ENG-01.9.2`](#req-eng-01-9-2)):** Extends `WeightFileInspector` and `ModelFormat` (`TENSORFOLD`) to recognize multi-file HuggingFace safetensors directories containing `config.json` (`model_type: "qwen4_moe"` / `Qwen4MoeForConditionalGeneration`), `hf_quant_config.json` (`MIXED_PRECISION` / `NVFP4`), `model.safetensors.index.json` + `model-*-of-*.safetensors`, optional `mtp_experts_nvfp4.safetensors`, and `tokenizer.json` / `tokenizer-compat/` (`chat_template.jinja`), handing directory path/FDs to `:inference_worker`.

#### ENG-01.9.3 Streaming Token Output, Cancellation & Worker Isolation
###### req-eng-01-9-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-9-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-001`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Streams Lane 2 UTF-8 tokens, publishes `ENG-01.4` counts, honors `cancelInference`, and isolates Vulkan fence timeouts via `RT-04.4`.
**Summary:** Streaming Token Output, Cancellation & Worker Isolation
*   **Streaming, Cancellation & Isolation ([`ENG-01.9.3`](#req-eng-01-9-3)):** Streams generated UTF-8 tokens from `libtensorfold_vulkan.so` over Lane 2 ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)), publishes runtime vocabulary counts ([`ENG-01.4`](#req-eng-01-4)), honors caller cancellation (`cancelInference` → `tf_vk_chat_stop()`), respects thinking controls ([`ENG-01.3.6`](#req-eng-01-3-6)) where supported, and isolates Vulkan fence timeouts or driver exits inside `:inference_worker` via [`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4) worker recycling without terminating `org.bindx.runtime`.

#### ENG-01.9.4 Hub Model Tuning Engine Selection & On-Device Verification
###### req-eng-01-9-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-9-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Hub Model Tuning exposes TensorFold engine selection, enforces mutual residency eviction, and benchmarks Qwen 4 MoE NVFP4 on SM8750 (2026-12-13: 5.79–6.04 tok/s decode, 6.23–8.35 tok/s prefill, ~6.00 GB PSS).
**Summary:** Hub Model Tuning Engine Selection & On-Device Verification
*   **Hub Tuning & SM8750 Verification ([`ENG-01.9.4`](#req-eng-01-9-4)):** Exposes TensorFold runtime/engine selection and status indicators in Hub Model Tuning for compatible checkpoints, enforces mutual residency eviction against `llama.cpp` and LiteRT inside `:inference_worker`, and verifies plain-text Qwen 4 MoE NVFP4 generation on Snapdragon 8 Elite (SM8750 / Adreno 830) measuring prefill/decode tok/s and peak RSS.

### ENG-01.10 Universal Stream Loop Guard
###### req-eng-01-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-10) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`LoopGuardTest`](../../bindx-common/src/test/kotlin/org/bindx/runtime/common/LoopGuardTest.kt)
*   **Universal Stream Loop Guard ([`ENG-01.10`](#req-eng-01-10)):** Lightweight stream-level repetition detector in `:bindx-common` (`LoopGuard`) active across all text engines (`llama.cpp`, LiteRT, TensorFold), configurable per model under Core Generation Parameters (`Off`, `Balanced` default, `Strict`). Checks exact token-hash suffix periodicity every 16 tokens in `Balanced` (`p = 8..128`, 3 repeats for `< 32` or 2 repeats for `p >= 32`; `Strict`: every 8 tokens, `p = 6..128`, 2 repeats for `p >= 16`) plus periodic fuzzy checks (zlib compression ratio on the last 512 bytes `< 0.22` and 4-gram uniqueness on the last 256 tokens `< 0.30`), and resets its window across `</think>` so drafted answers do not false-positive. When a loop occurs inside `<think>`, TensorFold truncates the repeated cycle, closes `</think>`, and runs a bounded recovery pass to emit a final answer; when a loop occurs in the answer, decoding halts cleanly and records `finishReason = "loop"`.

### ENG-01.11 Dedicated LFM3 + DFlash2 Hexagon HTP Engine
###### req-eng-01-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-11) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-12-21 (Sprint 45 closed, SM_S938U / Snapdragon 8 Elite HTP v79). `liblfm3_htp_v79.so` packaged in `:bindx-service` (`BindxLfm3Htp.cmake`). Standalone `lfm3_stage2_test` reached 134.9 tok/s (greedy); end-to-end `:bindx-service` verified 2026-12-21 on `LFM3-1.7B-QAD-Q4_0` + `LFM3-1.7B-DFlash2-Q4_0` (`tree_size=16`, `temp=0.1, top_k=50`): 1,189–2,058 tok/s prefill, 71.9–86.5 tok/s sampled decode (75.7 tok/s at 1.4k ctx, 89.6 tok/s at 3k ctx), 1.77 s cold load directly from Q4_0 GGUFs.
**Summary:** Dedicated Hexagon HTP v79 inference engine (`liblfm3_htp_v79.so`) for LFM3 + DFlash2 speculative tree verification directly from Q4_0 GGUF weights.
*   **Dedicated LFM3 + DFlash2 Hexagon HTP Engine ([`ENG-01.11`](#req-eng-01-11)):** Native Hexagon DSP skeleton (`liblfm3_htp_v79.so`) and FastRPC host session (`Lfm3HtpSession`) packaged inside `:bindx-service` executing 24-layer LFM3 (`LFM3-1.7B` and compatible fine-tunes) plus 5-layer DFlash2 speculative decoding directly from published `Q4_0` GGUF files with zero QNN context-binary conversion. Runs the entire `commit → draft → tree-verify → accept` cycle on the Hexagon DSP in a single FastRPC call, with automatic fallback to `LlamaEngine` for non-LFM3 models, non-NPU preferences, or unsupported SoCs.

#### ENG-01.11.1 Direct Q4_0 GGUF Loader, HMX/HVX Forward & HMX FP16 FlashAttention
###### req-eng-01-11-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-11-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Verified 2026-12-21 on SM_S938U (`lfm3_stage1_test` greedy token-for-token parity vs `llama.cpp`; dynamic HMX FP16 FlashAttention `BC=1024/512` + prefill `M=256` achieving 1,837–2,058 tok/s prefill).
**Summary:** Direct Q4_0 GGUF loading via Android SAF FDs, HMX/HVX 24-layer LFM3 forward, and HMX FP16 FlashAttention prefill.
*   **Direct Q4_0 GGUF Loader & HMX/HVX Forward ([`ENG-01.11.1`](#req-eng-01-11-1)):** Reads target and draft `Q4_0` GGUFs directly (supporting detached Android SAF file descriptors), repacks weights into HMX-friendly tiles in zero-copy ION/RPCMEM buffers, and executes all 24 LFM3 layers (18 3-tap short-conv + 6 GQA attention layers with fused `attn_gate` QKV, fused HMX RMSNorm, head-major VTCM KV cache, and dynamic HMX FP16 FlashAttention) on Hexagon HTP v79 with greedy token-for-token parity against `llama.cpp`.

#### ENG-01.11.2 On-DSP DFlash2 Best-First Draft Tree & Single-RPC Verify Cycle
###### req-eng-01-11-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-11-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Verified 2026-12-21 on SM_S938U. Default `tree_size=16` selected via 48-run interleaved Latin-square sweep. Supports greedy and probabilistic rejection sampling (`temp`, `top_k`, `repeat_penalty`), 48k pruned `token_freq_mix` draft `lm_head`, 2-stage Q4_0→Q6_K `lm_head` screening, and deferred `conv_commit` / `kv_move` / `tap_move`.
**Summary:** On-DSP 5-layer DFlash2 drafter, 48k pruned draft `lm_head`, best-first tree verification, and on-DSP rejection sampling.
*   **DFlash2 Best-First Draft Tree & Single-RPC Cycle ([`ENG-01.11.2`](#req-eng-01-11-2)):** Captures target feature taps on-DSP at layers `[3, 7, 11, 19, 23]`, runs the 5-layer DFlash2 drafter with a 48k pruned `token_freq_mix` `lm_head` (plus special tokens) and `Q8_0` selector lattice, builds a best-first draft tree (default `tree_size=16`), verifies all tree nodes in one forward pass using tree-parent indexing for both attention and 3-tap short-conv without mutating committed states, and executes greedy or probabilistic rejection sampling (`spec_accept`) and deferred state commit on-DSP inside the same FastRPC round.

#### ENG-01.11.3 Runtime Wiring, SAF Draft Handoff & Warm Multi-Turn Prefix Reuse
###### req-eng-01-11-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-11-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Verified 2026-12-21 on SM_S938U via `TestControlReceiver` and Spoke Chat. Preserves dup'd target and SAF draft FDs on NPU load, supports exact prefix reuse / warm multi-turn suffix prefill, thinking-budget force-close (`ENG-01.3.6`), tool-call stop, and clean VTCM release on fallback.
**Summary:** `:bindx-service` integration, SAF FD handoff, warm multi-turn prefix reuse, thinking force-close, and clean fallback.
*   **Runtime Wiring & Multi-Turn Lifecycle ([`ENG-01.11.3`](#req-eng-01-11-3)):** Routes eligible LFM3 + DFlash2 packs on Snapdragon HTP v79 when `PREFER_NPU` is active (with DFlash2 defaulting on for `PREFER_NPU` and off for CPU/GPU/Auto in `ModelTuningPrefs`, [`ENG-01.6.5`](#req-eng-01-6-5)), preserves duplicated target and detached SAF draft FDs across load handoff, supports exact token-prefix reuse and warm multi-turn suffix prefill, honors thinking-budget force-close ([`ENG-01.3.6`](#req-eng-01-3-6)) and tool-call stops, and releases VTCM cleanly on fallback to `LlamaEngine`.

#### ENG-01.11.4 Native Packaging & Build Integration
###### req-eng-01-11-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01-11-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `BindxLfm3Htp.cmake` compiles `liblfm3_htp_v79.so` with Hexagon SDK 6.7.0.1 and packages it into `:bindx-service` `arm64-v8a` APK libs; `./gradlew :bindx-service:assembleDebug` and `ModelTuningPrefsResolutionTest` pass.
**Summary:** CMake/Hexagon SDK build integration and APK packaging for `liblfm3_htp_v79.so`.
*   **Native Packaging & Build Integration ([`ENG-01.11.4`](#req-eng-01-11-4)):** Compiles `liblfm3_htp_v79.so` via `BindxLfm3Htp.cmake` (Hexagon SDK 6.7.0.1) and packages the DSP skeleton alongside `libbindx_llama.so` in `:bindx-service` (`arm64-v8a`), enabling zero-sidecar discovery via `ADSP_LIBRARY_PATH` at runtime.

---

## ENG-02 Hardware Acceleration Backends
###### req-eng-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Multi-backend engine routing[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Hardware Acceleration Backends & Lifecycle
BindX decouples native inference runtimes across common contracts defined in `:bindx-common` (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`):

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

---

## ENG-07 Additive Memory Residency
###### req-eng-07
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 2.5GB RAM ceiling & budget policy[cite: [8](../TRACE.md#cite-8)] The inpaint UNet stays mapped between image turns when its projected peak fits and the folder is under 4 GB. Galaxy S25 harness 2026-10-15 (bindx-platform `193ac45`): two Uncrop turns, 28 steps, CFG 7.5, seed 42, 64 px, `realvis51-inpaint-npu-8elite`. Decision HOLD, peak 2311 MB, permissible 8890 MB. First `unet_load` 3916 ms, second `unet_load` 0. VmHWM 1906012 KB. Both PNGs sha256 `a38377241f2a966ed75a1749627d29182b427ad94d9865b6c8efb69c48bf65f7`. Daemon pid 1899 and worker pid 1935 stayed up. The idle timeout released the UNet at 60 s.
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
*   **Pre-Flight Graph Size Queries ([`ENG-07.2`](#req-eng-07-2), [`TTS-03.2`](SPEC_TTS.md#req-tts-03-2)):**
    Each native engine inspects and exposes the exact mmap tensor byte sizes and context allocation prior to execution:
    $$\text{CandidateFootprint} = \text{ModelWeightBytes} + \text{KVBytes}$$
    When a secondary modality is requested (e.g. image diffusion or concurrent TTS), the governor compares $\text{CandidateFootprint}$ directly against $\text{PermissibleFootprint}$. If it fits with dynamic headroom margin, co-residency is preserved (both models stay warm); if it does not fit, the platform sequentially stages execution or evicts the least recently used model before loading.
*   **Model load + TTFT logging (logcat; Room Future):** Hub logs `BindXPerf` samples for `load_ms` (model load only), `ttft_ms` (first token after generate starts — excludes load), and `gen_ms` (generation-only). COMPLETE/`InferenceAuditLog.durationMs` is **generation-only** so tok/s never divides by load+gen. In the target architecture, latency and timing breakdowns (`loadMs`, `generationMs`, `ttftMs`) belong exclusively in the out-of-band `InferenceStats` envelope delivered via `IInferenceCallback.onComplete(stats)`, never injected as pseudo-HTML comment strings into the chat stream. Load is surfaced separately in Spoke/Inspector when > 0. TODO: persist `ModelPerfSample` in Room for time-series graphs ([`INSP-04`](SPEC_INSPECTOR.md#req-insp-04), [`ENG-13`](#req-eng-13), [`INSP-02.1`](SPEC_INSPECTOR.md#req-insp-02-1)).
    *   *Architectural Alignment:* Out-of-band typed delivery via `InferenceStats` on `IInferenceCallback.onComplete` shipped in Step 7.3 ([`INSP-04`](SPEC_INSPECTOR.md#req-insp-04)), diffusion progress / preview / final image moved to typed Lane 1 callbacks ([`IMG-01.2.1`](SPEC_IMAGE.md#req-img-01-2-1), [`SPEC_IPC.md` §2.3.1](SPEC_IPC.md)), and TTS/STT/image audit persistence uses typed Room columns (`audioUri` / `audioBytes`, `imageUri`).

The mid-generation streaming TTS memory budget (budget inputs, decision rules, warm `OrtSession` and prefetch, Spoke override file, G2P pause timing) is specified in [`TTS-04`](SPEC_TTS.md#req-tts-04).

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
*   **Warm inpaint UNet:** Between image turns the EPContext UNet stays mapped when the projected peak of the UNet plus the largest companion stage fits ([`ENG-07.5`](#req-eng-07-5)) and the model folder is under 4 GB. The next turn's `unet_load` is 0. Memory trim at `TRIM_MEMORY_RUNNING_LOW`, thermal status CRITICAL, low battery, and the daemon's keep-warm unload of the image model ([`ENG-07.3`](#req-eng-07-3)) release it. The worker runs no idle timer of its own. A QNN serialized-bin diffusion directory that is already resident skips the native reload.

### ENG-07.3 Idle Eviction Policy
###### req-eng-07-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Purges idle models after timeout
**Summary:** 60s Idle Eviction & OOM Fail-Loud Invalidation
*   **Keep-Warm Policy ([`ENG-07.3`](#req-eng-07-3)):** After the last turn, resident models stay loaded per one global setting, `keep_warm` in `bindx_prefs`: Off (unload when the last turn ends), 5 min (default), 30 min, 1 hour, or Until memory is needed. When the screen turns off (ACTION_SCREEN_OFF), the 15 s memory watch pauses and an idle 1-minute grace timer begins; remaining off unloads resident models and drops the foreground service state to allow Android process freeze and conserve battery. When all client apps unbind and no turns are running, models unload immediately. The setting covers every resident model: text, image (QNN diffusion and the inpaint UNet), STT, and TTS. An image-only residency keeps the hold too.
    *   *Unload order (`ResidencyEviction`):* text is kept longest. Every release unloads image first, then STT, then TTS, then text. Keep-warm Off, a timer that runs out, and the Unload action unload everything in that order. Memory pressure unloads in that order and stops once a fresh sample shows no pressure, so text goes only when the others were not enough. Each release logs `TEST_KEEP_WARM_EVICT order=` with free RAM and the threshold.
    *   *Pressure:* memory pressure always wins. While warm and idle the daemon samples `ActivityManager.MemoryInfo` when the turn ends and then every 15 s. It releases on `lowMemory` or free RAM below 1.5x the threshold. `onTrimMemory` at `TRIM_MEMORY_BACKGROUND` or above (or RUNNING_LOW/RUNNING_CRITICAL on older Android) and `onLowMemory` release too. `TRIM_MEMORY_UI_HIDDEN` does not. Pressure during a turn waits for the turn to end, so an image turn that ends under pressure unloads the image first.
    *   *Foreground:* while anything is warm, `BindXService` stays a `specialUse` foreground service with no wake lock. Its notification names every resident model (e.g. "gemma-4-E2B-it + sd15 kept ready") with the calling app's label and icon and an Unload action that unloads them all. Unloading the last resident drops the foreground.
*   **Graph Invalidation on OOM ([`ENG-07.3`](#req-eng-07-3)):** If an out-of-memory fault or corrupted synthesis occurs, the engine fails loud and invalidates the active `OrtSession` immediately. Damaged computation graphs must never be reused. Never unload the LLM mid-generation to free memory for TTS.

### ENG-07.5 Smart peak-resource prediction
###### req-eng-07-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Predict peak for the model + accelerator + context + that accelerator's caches. While `lowMemory` is false, permissible RAM is total minus headroom. A short free-RAM or free-swap snapshot does not refuse the load; the worker is started so Android can reclaim cached apps. Shipped 2026-10-13 for cold text/vision loads (`PeakResourcePlanner.kt`). Emulator check accepted 2026-10-15: Qwen2.5-0.5B Q4_K_M GGUF on CPU, 3 GB refused peak 682 MB vs permissible 532 MB with 507 and the service stayed up; 6 GB loaded. Co-residency phone-checked 2026-10-15 on the Galaxy S25: Gemma 4 E2B beside SDXS diffusion stayed resident (`diffusion decision=KEEP`), and the image follow-up found diffusion already warm. Daemon and worker stayed up.
**Summary:** Smart Peak-Resource Prediction (Model+Accel+Context+Caches)
*   **Smart peak-resource prediction ([`ENG-07.5`](#req-eng-07-5)):** Hub predicts peak RAM for the specific **model + accelerator + context** combo, including items and cached binaries that combo would load (e.g. LiteRT OpenCL/NPU caches), and stages or refuses loads so the service **avoids crashing at all costs**.
    *   *Estimate (`PeakResourcePredictor`):* $\text{Peak} = \text{Weights} + n_{ctx} \times \text{KV/token} + \text{Workspace} + \text{Projector} + \text{CachedBinaries}$, with KV/token = 56 KB per GB of weights (floor 16 KB), workspace = 64 MB + 10% (CPU) / 25% (GPU) / 15% (NPU) of weights, 600 MB for a paired mmproj, and the LiteRT cache files for that accelerator. A GPU load counts MLDrift caches. A CPU XNNPACK cache is not part of the GPU peak.
    *   *Plan (`LoadPlanner`):* while `lowMemory` is false, permissible RAM is $\text{TotalMem} - \text{TargetHeadroom}$, minus residents that stay loaded. Free RAM and free swap are logged, including the 55% low-swap line, and do not refuse the load. Cached apps are reclaimable, and the worker is started so Android can free that memory. A kill by lmkd is the result of that attempt. The peak formula does not predict that kill when the peak already fits total RAM minus headroom. Under `lowMemory`, permissible stays $\text{AvailMem} - \text{TargetHeadroom}$ ([`ENG-07.2`](#req-eng-07-2)) and every resident is evicted first. Otherwise evict residents only until the peak fits (stage): the previous LLM first (this load replaces it), then the idle image model, then TTS. A text turn that needs memory evicts the idle image instead of failing. A QNN serialized-bin text load still drops diffusion, because that graph cannot share the HTP backend. Idle and pressure unloads follow the [`ENG-07.3`](#req-eng-07-3) order, so text goes last. If the peak still cannot fit in total RAM minus headroom, refuse before the worker loads anything with `ERROR_OOM` (507) and a message naming peak and budget. No ActivityManager reading means no refusal.
    *   *Scope:* cold TEXT_LLM / VISION loads in `TextInferencePath`. Image and TTS loads still use the [`ENG-07.2`](#req-eng-07-2) residency decision. Before an image load the other residents go STT, TTS, then text, each only while the image still does not fit; text goes only when the others were not enough, and that logs `TEST_KEEP_WARM_EVICT_TEXT_FOR_IMAGE` with free RAM, headroom, and the load size. Only an evicted text model shows as a swap in the Spoke parking strip.

#### ENG-07.5.1 Resource-constraint acknowledgement
###### req-eng-07-5-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-5-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** When Hub must shrink valid `n_ctx`/resource params, ack via `HUB_FINAL_SAY` or new `RESOURCE_CONSTRAINT` so Spoke can compact context gracefully (chunked if shrink is large). Phone 2026-10-15 17:42, Galaxy S25 harness: `gemma-4-E4B-it` acked `RESOURCE_CONSTRAINT` 16384 to 12288 after pre-token lmkd deaths. The tiered LiteRT cap is retired, so that ack is the phone check.
**Summary:** Resource-Constraint Ack (No Silent Clamp of Valid Values)
*   **Resource-constraint acknowledgement ([`ENG-07.5.1`](#req-eng-07-5-1)):** Silent clamping of valid values is wrong. When Hub must shrink `n_ctx`/context or rewrite resource params the app asked for validly, emit `HUB_FINAL_SAY` or add `RESOURCE_CONSTRAINT` on `InferenceAck` so Spoke can manage context gracefully (compact in chunks if context must shrink a lot mid-chat).
    *   *Shipped 2026-10-13:* `InferenceAckReason.RESOURCE_CONSTRAINT` plus `InferenceAck.askedContextTokens` / `providedContextTokens` (bindx-open). `TextInferencePath` resolves the context window as `ContextResolution(asked, provided, cause)` before the params ack; any shrink goes out on `onParamsAcknowledged` as `RESOURCE_CONSTRAINT` with both sizes and the cause. The LiteRT size cap that used to shrink first is retired ([`ENG-01.3.2`](#req-eng-01-3-2)); the remaining shrinks are the [`ENG-07.5.2`](#req-eng-07-5-2) fit cut and the [`ENG-07.5.3`](#req-eng-07-5-3) death backoff. Invalid values (outside 512-131072) are still validated, not acked. Phone 2026-10-15 17:42, Galaxy S25 harness: `gemma-4-E4B-it` acked `RESOURCE_CONSTRAINT` 16384 to 12288.

#### ENG-07.5.2 Prefer serial model loading over cutting context
###### req-eng-07-5-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-5-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** When residency and requested context cannot both fit, prefer serial load/unload for service resilience before cutting context; context shrink only with an [`ENG-07.5.1`](#req-eng-07-5-1) ack. A pre-token worker death is [`ENG-07.5.3`](#req-eng-07-5-3). The one-shot cut to two thirds of the failed peak is withdrawn. Emulator check accepted 2026-10-15: Qwen2.5-0.5B GGUF on CPU, 3 GB cut 4096 to 2711 and 32768 to 8510, 4 GB cut 32768 to 31115. Each cut was acked and the turn completed. Staging order is covered by `ContextFitPlannerTest`.
*   **Prefer serial model loading over cutting context ([`ENG-07.5.2`](#req-eng-07-5-2)):** When residency and requested context cannot both fit, prefer service resilience via serial load/unload of modalities/models before cutting context. Context shrink only after serial staging still cannot fit, and only with an [`ENG-07.5.1`](#req-eng-07-5-1) ack.
    *   *Shipped 2026-10-13 (`ContextFitPlanner`):* plan at the asked context first, staging residents as needed. Only when a fully staged load is still refused, cut the context to the largest size whose predicted peak fits (`(PermissibleFootprint + all residents - fixed peak) / KV per token`), never below 512 tokens. Below 512, refuse with `ERROR_OOM`. Any cut is acked as `RESOURCE_CONSTRAINT` with asked and provided sizes.
    *   *Load-death backoff:* a pre-token worker death is [`ENG-07.5.3`](#req-eng-07-5-3). The one-shot cut to two thirds of the failed peak is withdrawn.
*   **Additive Multi-Turn Residency:** When RAM permits, the last-used LLM and Piper ONNX runtime remain warm across multi-turn interactions. Piper is not unloaded between sentence chunks.

#### ENG-07.5.3 LMKD context backoff
###### req-eng-07-5-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-5-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-007`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-10-15. `ContextFitPlanner.contextAfterLmkdDeath` and the text/vision retry in `TextInferencePath`. JVM-tested (16384 walk, 512 floor, a death after a token byte, tuning write-back). Phone 2026-10-15 17:42, Galaxy S25 harness: `gemma-4-E4B-it` asked 16384. lmkd killed the worker before any token at 16384 and 14336. The ack was 16384 to 12288. Adreno then completed STOP. The daemon stayed up. No 507 and no 510. The sheet stored 12288 with rejected 16384.
**Summary:** LMKD Context Backoff (2048 Tokens per Death)
*   **LMKD context backoff ([`ENG-07.5.3`](#req-eng-07-5-3)):** When a text or vision worker dies before any token byte is spliced, the daemon keeps the client pipe open and does not emit 510. The next context is the context that died minus 2048 tokens. If that result is below 512, the next context is 512. The daemon acks [`ENG-07.5.1`](#req-eng-07-5-1) `RESOURCE_CONSTRAINT` with the original asked size and this provided size, then loads again in a fresh worker. Each further pre-token death repeats that step from the context that just died. A death when the context is already 512, a step that cannot make a smaller window, or a death after any token byte has moved, closes the pipe and surfaces 510. The same context is not tried again. From 16384 the walk is 14336, 12288, 10240, 8192, and so on. Only `:inference_worker` dies. The daemon stays up.
    *   *Tuning write-back:* the first successful load after one or more of these cuts stores the context that loaded in that model's `ModelTuningPrefs` and sets a flag that the previous saved value was too high and caused lmkd, keeping the rejected value. The flag clears when the user saves a different context. The ack still reports the original ask and the provided size. The write is the record of that failure.
    *   *Unchanged planner:* a peak that fits total RAM minus headroom is still attempted at the asked context. This backoff starts only after the worker dies. It replaces the withdrawn one-shot cut to two thirds of the failed peak.
    *   *Shipped 2026-10-15:* `ContextFitPlanner.contextAfterLmkdDeath` and the text/vision retry in `TextInferencePath`. JVM tests cover the 16384 walk, the 512 floor, a death after a token byte, and the tuning write-back. Phone 2026-10-15 17:42, Galaxy S25 harness: `gemma-4-E4B-it` asked 16384. lmkd killed the worker before any token at 16384 and 14336. The ack was 16384 to 12288. Adreno then completed STOP. The daemon stayed up. No 507 and no 510. The sheet stored 12288 with rejected 16384.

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

### ENG-10.4 Spoke Chat Document Cache & Tool-Calling Reader Skill
###### req-eng-10-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-10-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped client-side document cache (Jsoup, Readability4J, Mammoth, PdfBox-Android) and read_document_chunk/search_document tool calls in DocumentTools.kt. JVM: DocumentToolsTest. Scanned PDF page rendering still waits.
*   **Spoke Chat Document Cache & Tool-Calling Reader Skill ([`ENG-10.4`](#req-eng-10-4)):** Spoke Chat caches an attached TXT, Markdown, CSV, HTML, DOCX, or PDF file under app-private `attachments/docs/<doc_id>/`, keeping the file bytes and the extracted text together. HTML is extracted with Jsoup 1.17.2 and Readability4J 1.0.8. A link keeps its anchor text and, when the address is http or https, that absolute URL. An image keeps its alt text. Image bytes and file paths stay out. A DOCX is converted to HTML with Mammoth 1.13.0, then that same extractor. Embedded images are written under that document's cache folder. A PDF is extracted with PdfBox-Android 2.0.27.0. Attachment streams the source URI to disk off the main thread, extracts page-by-page using disk-backed PDFBox memory directly to `text.txt`, streams `text.txt` line-by-line for previews, `read_document_chunk`, and `search_document`, and caps tools-off inline paste at 64 KB so 100 MB+ PDFs do not OOM or freeze the UI. Each page is a `# Page N` marker. A link keeps its anchor text when the annotation has one, and the URL either way. BouncyCastle is not packaged, so an encrypted PDF is not cached. The attach message sends an index line per document (id, name, and line count) and the first section of each. That section runs through the next heading (ignoring PDF `# Page N` markers so previews and section reads continue across page breaks), or about 40 lines, whichever comes first. A shorter file comes back whole. Combined first sections stay within the open-page character cap. Partial attach previews, later-turn index lines, and partial `read_document_chunk` headers include the shown line range (when partial) and an explicit `read_document_chunk` / `search_document` continuation hint. A later message on that path sends the index lines only. The stored bubble stays the user's text. `read_document_chunk(doc_id, offset, limit)` returns one line range, headed `[doc_id — lines start–end of total]` (with a continuation hint when more lines remain). A missing offset starts at line 1. A missing limit reads one section. The ceiling is about 80 lines and 2000 characters, and a smaller context shortens it. `search_document(doc_id, query)` is a case-insensitive phrase search. Each hit is `line: snippet`. At most 8 hits, then a line that more match. Both tools refuse a document that is not attached on this chat. If `read_file` fails because a file is not in the workspace (or no workspace is chosen) and its name matches an attached chat document, the error redirects the model to `read_document_chunk(doc_id=...)` and `search_document(doc_id=...)`. One Documents switch, default off, offers both tools while the chat has a cached document. They are not in the toolbox drawer. When those tools are not offered, the converted text is added to the prompt instead. The cache is removed with that attachment. A PDF page whose extracted body has fewer than 5 characters is labeled `(scan)` on its heading. Spaces and link lines do not count. Rendering that page still waits. EPUB stays refused. Other text, such as JSON and logs, still pastes its first 64 KB into that one send.
    *   *Architectural Boundary (Spoke App vs. BindX Service):* Skill definition, tool schema registration, and skill execution are managed **client-side within Spoke Chat**, not inside `:bindx-service`. This preserves the daemon's Zero-Internet boundary ([`SEC-01`](SPEC_SEC.md#req-sec-01)), avoids bloat and complex IPC proxying for custom app skills, and allows spoke apps to implement custom domain-specific tools (calculators, local file readers, authenticated web APIs) without platform privileges.

---

## ENG-13 Multi-Model Benchmark Harness
###### req-eng-13
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** BindX Manager comparative evaluator[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
*   **Multi-Model Benchmark Harness ([`ENG-13`](#req-eng-13)):** Benchmark suite in BindX Manager for comparative speed (tok/s), Time-To-First-Token (TTFT), serial load/unload cycles, blind testing, and side-by-side TTS evaluation.

### ENG-13.1 Model Manager Test & Benchmark Workspace
###### req-eng-13-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [Sprint 22](../sprints/SPRINT_22.md): Model Manager Test workspace and navigation.
*   **Model Manager Test & Benchmark Workspace ([`ENG-13.1`](#req-eng-13-1)):** A dedicated top-level navigation section ("Test" or "Benchmark") within BindX Model Manager (`bindx-ui`) providing integrated access to single-model validation (Playground) and multi-model comparative benchmarking across installed models.

### ENG-13.2 Standalone Single-Model Testing (Playground)
###### req-eng-13-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [Sprint 22](../sprints/SPRINT_22.md): Modality-specific playground with live metrics, multi-turn text, and no spoke pipeline.
*   **Standalone Single-Model Testing Playground ([`ENG-13.2`](#req-eng-13-2)):** Interactive test interface for individual models displaying real-time execution metrics (TTFT, tok/s, total tokens, duration, peak RSS) similar to Spoke Chat, adapted to five distinct modality workflows:
    *   **Text / LLM:** Input prompt with multi-turn conversation support; streams answer with live generation metrics. Operates as isolated language generation without Spoke Chat's autonomous modality chaining or tool execution pipeline.
    *   **Text-to-Speech (TTS):** Input text prompt with direct neural speech synthesis; output plays audio directly via `AudioTrack`. Stop ends that playback. The saved clip's play control does not start a second stream while the live track is still playing.
    *   **Speech-to-Text (STT):** Audio input via live microphone streaming, snippet recording, or audio file selection (`.wav`/`.m4a`); output displays transcribed text and recognition latency.
    *   **Image Generation:** Prompt input with generation parameter controls (inference steps, CFG scale, dimensions, seed); output renders high-resolution image preview.
    *   **Vision Multimodal:** Multi-file image attachment alongside text prompt input; output produces evaluated text analysis.

### ENG-13.3 Serial Multi-Model Same-Modality Comparative Benchmark
###### req-eng-13-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Device compare of image models in Manager, 2026-11-03. Serial load, infer, unload, and swipable cards.
*   **Serial Multi-Model Comparative Benchmark ([`ENG-13.3`](#req-eng-13-3)):** Batch benchmark evaluator across multiple user-selected models sharing the same modality. Enforces strict serial lifecycle execution (**Load → Infer → Unload** per model) to preserve mobile device RAM residency ceilings without OOM risk. Delivers outputs in a swipable card UI where each card's sticky header displays model name and individual performance metrics (TTFT in seconds, tok/s, peak RAM, latency), enabling horizontal swipe navigation to directly compare generation quality. Tapping ΔTemp on a card opens that model's thermal graph, from its start marker through its end marker, without the cooldown before or after it. The SoC/Bat button opens the latest suite, including every model in that run and the cooldown between them. Both graphs are stored with the benchmark and are still there after the app is closed. A later run replaces the suite graph and the graphs of the models that ran; models that did not run keep their saved graphs. Opening another benchmark while this one is still running, or while its results are not stored, asks to save or discard them. A TTS run speaks text through the benchmark's normalization setting: each model's own saved rules, or one shared preset including custom rules. The linguistic-class stress run is unchanged and still scores raw text. An image-generation run uses the same prompts and seed for every model. While a turn is running, the card shows the denoising preview frames, then the finished image. It reports time to the first denoising step, the steps taken, steps per second, total time, and peak RAM. Steps and CFG are either each model's own defaults or one shared pair. Acceleration profiles are not offered. Expected-answer eval is not offered. Image-edit models are not in this run.

### ENG-13.4 Performance Metrics Summary Comparison Matrix
###### req-eng-13-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-013`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Image matrix includes the steps taken. Device compare 2026-11-03.
*   **Performance Metrics Summary Comparison Matrix ([`ENG-13.4`](#req-eng-13-4)):** Aggregated tabular comparative report in BindX Manager presenting side-by-side performance telemetry across all models in a benchmark run (model load time, Time-To-First-Token in seconds, generation throughput in tok/s, total execution latency, and peak RAM consumption). In landscape the matrix stays full width. The SoC/Bat button on that header opens the thermal graph. The graph is not shown beside the matrix. An image run uses time to the first denoising step, the steps taken, and steps per second instead of the token columns.

### ENG-13.7 Single-Model Tuning Sweep
###### req-eng-13-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13-7) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`BenchmarkTuningSweepTest`](../../bindx-ui/src/test/kotlin/org/bindx/manager/ui/BenchmarkTuningSweepTest.kt)
*   **Single-Model Tuning Sweep ([`ENG-13.7`](#req-eng-13-7)):** Local text entries in BindX Manager's Benchmark workspace support per-entry tuning overrides (`|tune=...`) alongside acceleration profiles (`|accel=...`), allowing one model to be swept across multiple presets or custom configurations in a single serial run (`Tune:` and `+ Tune` chips). TensorFold entries offer Fast (4-bit) vs Exact (8-bit) dense precision (`TF_VK_Q4`), Expert cache precision (`TF_VK_EXP_BITS`: 4/3/2-bit), MoE cache size (`TF_VK_CACHE_MB`), MTP draft head (`TF_VK_MTP`), Prefill chunk (`TF_VK_PREFILL_CHUNK`), and Thinking overrides; GGUF/LiteRT entries offer Context Length, Thread Count, and Thinking overrides. Each entry sends its overrides to `org.bindx.runtime` via optional fields on `TextGenerationParams` (`contextLength`, `threadCount`, `moeCacheMib`, `tfFastMode`, `tfExpBits`, `tfMtpEnabled`, `tfPrefillChunk`, `thoughtTier`). Changing tuning on an entry that already holds results keeps the previous entry and inserts the new variant right after it.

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

### ENG-14.3 Candidate Decision Model Evaluation (Vega 0.8B vs. Laya)
###### req-eng-14-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-014`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Evaluates Vega 0.8B decision model against Laya for on-device System 1 choice and score accuracy.
**Summary:** Candidate Decision Model Evaluation (Vega 0.8B vs. Laya)
*   **Candidate Decision Model Evaluation ([`ENG-14.3`](#req-eng-14-3)):** Evaluates the Vega 0.8B decision model alongside Laya for on-device System 1 single-pass classification and scoring:
    *   *Comparative Benchmark:* Evaluates accuracy, confidence calibration, single-forward-pass latency (ms), and resident memory footprint on mobile SoCs.
    *   *Selection Contract:* Determines whether Vega 0.8B provides superior task routing or intent classification over Laya for agentic gating and Spoke action dispatch.

---

## ENG-16 Model Tuning: Acceleration Cards & Sampling Controls
###### req-eng-16
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Persisted in `ModelTuningPrefs`. Honesty child `ENG-16.2` Broken (2026-10-06); `ENG-16.1` Shipped.|Persisted in ModelTuningPrefs. Children ENG-16.1 and ENG-16.2 Shipped.
**Summary:** Hardware Acceleration Tuning Cards (`AUTO`/`GPU`/`NPU`/`CPU`)
*   **Hardware Acceleration Tuning Cards ([`ENG-16`](#req-eng-16)):** User-facing selection cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) persisted in `ModelTuningPrefs`. `LifecycleManager` dynamically reloads models on preference changes without waiting for idle timeouts.

### ENG-16.1 Acceleration Label Honesty & Fallback Surfacing
###### req-eng-16-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `HardwareAssetMatrix.evaluate(preference=)` distinguishes chosen `CPU_ONLY` (`🟢 CPU`) from true cascade Fallback (`🟡 CPU Fallback`). Hub list / RouteLabel / compact chip updated. Unit: HardwareAssetMatrixTest, RouteLabelTest, ModelItemFormatTest.
*   **Acceleration Label Honesty & Fallback Surfacing ([`ENG-16.1`](#req-eng-16-1)):** The Hub models list, model cards, and any RouteLabel / run-status chrome must reflect the **chosen** acceleration preference. Do **not** report CPU as `"Fallback"` when the user explicitly selected `CPU_ONLY` (or otherwise chose CPU). When a real fallback occurs (e.g. delegated tier skipped by RAM affordance, or AUTO cascade lands on a lower tier), surface that event clearly so the user can update settings (context limits, preference, or residency) rather than silently mislabeling the intentional path.

### ENG-16.2 Format-Constrained Acceleration Options
###### req-eng-16-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `allowedAccelerationPreferences(format)`: GGUF → AUTO/CPU_ONLY only (GPU/NPU cards disabled with reason); LiteRT keeps full set. Invalid stored NPU/GPU on GGUF clamps to AUTO on load/save. Unit: FormatAccelerationOptionsTest.
*   **Format-Constrained Acceleration Options ([`ENG-16.2`](#req-eng-16-2)):** Tuning cards and capability chips must only offer accelerators the active format/runtime can actually select. Per the Snapdragon matrix: `.gguf` / `LlamaEngine` exposes `AUTO` and `CPU_ONLY` only (e.g. Bonsai 1.7 GGUF runs on CPU; advertising NPU or selecting `PREFER_NPU` must not be offered as a no-op). `.litertlm` may offer GPU/NPU/CPU. Explain in UI copy when a backend is unavailable for that format.

### ENG-16.3 Model Tuning & Sampling Controls
###### req-eng-16-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Manual test 2026-11-11. Collapsible sections, sampling steps, numeric entry, and the context-budget warning.
**Summary:** Model Tuning & Sampling Controls UI Redesign

#### ENG-16.3.1 UI Hierarchy & Progressive Disclosure
###### req-eng-16-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Manual test 2026-11-11. Three collapsible sections. Core Generation and Hardware & Memory start open. Sampling Parameters starts closed.
**Summary:** Collapsible sections (Core Generation, Sampling Parameters, Hardware & Memory)
*   **UI Hierarchy & Progressive Disclosure ([`ENG-16.3.1`](#req-eng-16-3-1)):** The tuning sheet groups its controls into collapsible sections named Core Generation, Sampling Parameters, and Hardware & Memory. Core Generation and Hardware & Memory start open. Sampling Parameters starts closed. The context slider, its numeric entry, and the context-budget warning stay as they are inside Hardware & Memory.
*   **Model Details:** On the tuning sheet's enable row, between the enable switch and the rename button, the sheet shows the BindX Model Manager icon and the label "Model Details". Tapping it opens the catalog card whose file SHA-256 is the SHA-256 of this file. The catalog digest is the Hugging Face LFS oid (`sha256` on the catalog model and on each package file). The phone hashes each weight once, caches the digest against the file length, and reports `fileSha256s` with the model. A catalog id match still counts as installed. A digest match counts as installed even when the names differ. When the digest is not in the catalog, the sheet still opens a details card for that installed file. A Model Manager download saves `hf_repo` and `download_url` in the sidecar, and the card opens that Hugging Face repo. When the sidecar has no repo, Model Manager searches Hugging Face by the weight filename and keeps a repo whose LFS oid equals this file. The most-downloaded match is the one shown, and that repo and download URL are written into the sidecar beside the weight so the next open does not search again. When none match, the card uses the file's name, modality, size, and format. When Model Manager is not installed, the control opens the install page.
*   **Modality-Aware Context Window:** Text and vision `n_ctx` is a linear slider from 512 with step 512 (recommended 4096 or the sidecar value). The top step is the largest multiple of 512, at most the model's own context length and at most 262144, where weights + KV cache + scratch (including projector and caches) leave 1 GB of the phone's RAM free (e.g., 11 GB on a 12 GB phone, 7 GB on an 8 GB phone). A model that declares nothing above 32768 keeps that top. KV geometry is read from the GGUF header (`attention.head_count_kv`, `attention.key_length`, `attention.sliding_window_pattern`, `shortconv.l_cache`) or from `llm` in `bindx.json`. A layer with no KV heads keeps a fixed conv state. A sliding-window layer caches only its window. The other layers grow with context at FP16. When neither file has those keys, the dense per-token estimate is used. The model name is not used. Unread RAM keeps the top at 32768. The slider does not snap to powers of two. TTS/STT stay on 512 to 2048 (recommended 512). A precise value uses [`ENG-16.3.3`](#req-eng-16-3-3).
*   **CPU Threads:** Default is calculated as `cores / 2` clamped to `[2, 8]`, labeled `Default: N (device)`.

#### ENG-16.3.2 Sampling Knobs & Discrete Stepping
###### req-eng-16-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-10-15. Text and vision `n_ctx` is a linear slider from 512 to 32768 with step 512 and no power-of-two snap. Confirmed the sheet on the Galaxy S25 the same day for `gemma-4-E4B-it`: 12288 tokens shown, and the slider moved by 512. JVM-tested.
**Summary:** Discrete Slider Stepping (temperature 0.05, n_ctx 512, top_p 0.01)
*   **Sampling Knobs & Discrete Stepping ([`ENG-16.3.2`](#req-eng-16-3-2)):** Sliders move by fixed steps (`temperature` step `0.05`, `n_ctx` step `512`, `top_p` step `0.01`). The context slider is linear across its range. Its top is the RAM ceiling in [`ENG-16.3.1`](#req-eng-16-3-1), not a fixed 32768. It does not snap to powers of two:
    *   Max tokens (`n_predict`): 256-32768 (default 2048, step 256).
    *   Top K: 1-100 (default 40, step 1).
    *   Top P: 0.0-1.0 (default 0.95, step 0.01).
    *   Temperature: 0.0-2.0 (default 0.8, step 0.05).

#### ENG-16.3.3 Manual Numeric Input Dialogs
###### req-eng-16-3-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-10-15 for context length. Tapping the value accepts any integer from 512 to 131072 and does not round it to the step of 512. Confirmed on the Galaxy S25 the same day that a typed value stayed off the 512 step. JVM-tested. Other numeric knobs and the cycling status phrases are unchanged.
**Summary:** Tap the blue value badge to type an exact number on a tuning slider
*   **Manual Numeric Input Dialogs ([`ENG-16.3.3`](#req-eng-16-3-3)):** Tapping the blue value badge on a Model Tuning slider opens an inline text box for an exact number. The slider and its minus and plus buttons stay. A typed value is clamped to that control's bounds and is not rounded to the slider step. The context slider still steps by 512. Other sliders keep their own steps.
    *   *Context length:* a typed `n_ctx` is any integer from 512 through 262144. A value outside that range clamps to the nearer bound. The typed value is kept as entered and is not rounded to the slider step of 512.
*   **Cycling Status Phrases:** User-facing status indicators replace raw step tokens during active generation (*"Thinking..."*, *"Imagining..."*, *"Painting canvas..."*, *"Composing structure..."*, *"Refining details..."*). During engine initialization, weight loading, and shader compilation, concrete phase strings are displayed instead per [`SPOKE-02.11`](SPEC_SPOKE.md#req-spoke-02-11).

#### ENG-16.3.4 Context budget warning
###### req-eng-16-3-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-10-15. The tuning sheet warns when the selected context's predicted peak exceeds permissible RAM, and it names the rejected context and the context that loaded when the LMKD flag is set. The warning does not change or block the value. Confirmed on the Galaxy S25 the same day: no warning at 12288, the warning appeared only above the computed peak and did not block the value, and the sheet named rejected 16384 and loaded 12288. JVM-tested.
**Summary:** Context Budget Warning and LMKD Flag
*   **Context budget warning ([`ENG-16.3.4`](#req-eng-16-3-4)):** The tuning dialog computes the largest context whose [`ENG-07.5`](#req-eng-07-5) predicted peak fits permissible RAM for the acceleration that model would use. While `lowMemory` is false, permissible RAM is total RAM minus headroom. When the selected context is above that limit, the dialog warns that the load may take several attempts and that each failed attempt restarts the inference worker. The warning does not change the selected value and does not block saving it. There is no fixed token threshold.
    *   *LMKD flag:* when [`ENG-07.5.3`](#req-eng-07-5-3) has set the flag, the same dialog names the rejected context and the context that loaded, and says the rejected value was too high and caused lmkd.

#### ENG-16.3.5 Spoke Context Capacity And Grow-To-Ceiling
###### req-eng-16-3-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16-3-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Shipped 2026-11-19 (JVM-tested; screens were not opened; the phone was not used). Grow is off by default. The saved context is the ceiling. Each rise adds the saved maximum answer length plus 512. A rise discards the warm KV and prefills. No `session_kv/` write. Context Capacity starts with the adjust controls collapsed and shows the tuner RAM impact. Unit: ContextGrowthPlanTest (6), InferenceStatsTailTest (5), BindXClientTest (23), WorkerTextTurnCharacterizationTest (13), TextInferencePathHandoffTest (19), SpokeContextCapacityTest (5).
**Summary:** Spoke context in a Context Capacity modal, with RAM impact and grow-to-ceiling
*   **Spoke context control and grow-to-ceiling ([`ENG-16.3.5`](#req-eng-16-3-5)):** Spoke Chat changes the context of the selected on-device text or vision model in a modal titled Context Capacity. The modal is wider and taller than a short sheet so the RAM block and the adjust controls fit. The adjust-context controls are collapsed by default. The RAM impact uses the same elements as the tuning sheet ([`ENG-16.3.4`](#req-eng-16-3-4)): the predicted peak against permissible RAM, the budget warning, and the LMKD line when that flag is set. The control writes the same per-model value as the tuning sheet, with the same floor, step, and ceiling as [`ENG-16.3.1`](#req-eng-16-3-1) and [`ENG-16.3.3`](#req-eng-16-3-3). For a Web API model, context is server-controlled and read-only: Hub and Spoke display the provider-reported limit with a disabled control ("Server-controlled"), ignore saved per-model context overrides, show no RAM block, and do not offer growth. TTS and STT stay on the short slider and have no Spoke control. The modal also provides a **Tune in BindX** deep link (`BindXClient.openModelTuning`) to open the active model's tuning sheet directly in BindX Hub.
    *   *Grow:* A switch on that control, off by default. The saved context is the ceiling. While grow is on, the loaded window is the smallest multiple of 512, from 512 up to the ceiling, that holds the prompt about to be sent plus the saved maximum answer length. A later turn that would not fit raises the loaded window by the saved maximum answer length plus 512, and never above the ceiling. When the room left under the ceiling is smaller than that step, the window rises to the ceiling. Each rise reloads the context and discards the warm KV cache the same way an unload does ([`RT-04.6`](SPEC_RUNTIME.md#req-rt-04-6)). The next turn prefills. Nothing is written to `session_kv/`. While the loaded window does not change, the warm cache stays. The gauge uses the loaded window. The control also shows the ceiling. A prompt that does not fit the ceiling does not grow past it. Spoke says, once, that the context grew and the conversation was reloaded. Growth is on-device text and vision only. The maximum answer length is that model's saved max-token reply budget.

---

## Cross-Domain References

### On-Device Image Diffusion ([`IMG-01`](SPEC_IMAGE.md#req-img-01))

> [!NOTE]
> All on-device image generation and diffusion runtime specifications ([`IMG-01`](SPEC_IMAGE.md#req-img-01)), Hexagon NPU QNN execution ([`IMG-01.1`](SPEC_IMAGE.md#req-img-01-1)), token delivery ([`IMG-01.2`](SPEC_IMAGE.md#req-img-01-2)), progressive step previews ([`IMG-01.2.1`](SPEC_IMAGE.md#req-img-01-2-1)), diffusion tuning UI ([`IMG-01.2.2`](SPEC_IMAGE.md#req-img-01-2-2)), SDK/AIDL parameter exposure & negotiation ([`IMG-01.2.3`](SPEC_IMAGE.md#req-img-01-2-3)), quality remediations ([`IMG-01.2.4`](SPEC_IMAGE.md#req-img-01-2-4)), image router & runtimes ([`IMG-01.4`](SPEC_IMAGE.md#req-img-01-4)..[`IMG-01.6`](SPEC_IMAGE.md#req-img-01-6)), checkpoint roadmap ([`IMG-01.7`](SPEC_IMAGE.md#req-img-01-7)), and stage unload discipline ([`IMG-01.5`](SPEC_IMAGE.md#req-img-01-5)) have been consolidated into the dedicated modality specification: [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

### Multimodal Vision Projectors & Omnimodal Execution ([`VIS-01`](SPEC_VISION.md#req-vis-01))

> [!NOTE]
> All on-device vision understanding, multimodal vision projector runtime specifications ([`VIS-01.2`](SPEC_VISION.md#req-vis-01-2)), native omnimodal execution & image input pipelines ([`VIS-01.3`](SPEC_VISION.md#req-vis-01-3), [`VIS-01.4`](SPEC_VISION.md#req-vis-01-4)), and visual patch token accounting ([`VIS-01.5`](SPEC_VISION.md#req-vis-01-5)) have been consolidated into the dedicated modality specification: [`SPEC_VISION.md`](SPEC_VISION.md).
