# BindX Verification Matrix & Test Strategy (`TESTING.md`)

This document outlines the testing strategy, automated test matrix, execution commands, throughput benchmarks, and verification criteria across on-device inference engines, hardware backends, IPC transport lanes, and spoke applications.

Testing spans three progressive gates: Local Host Unit Tests, IPC Mock Suite, and Physical Hardware-in-the-Loop (HIL) Tests.

---

## 1. Test Matrix Architecture

```
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                               Automated Test Matrix                                    │
│                                                                                        │
│   ┌─────────────────────┐   ┌───────────────────────────┐   ┌──────────────────────┐   │
│   │   Engine Tier       │   │  Acceleration Preference  │   │   Sampling Profile   │   │
│   ├─────────────────────┤   ├───────────────────────────┤   ├──────────────────────┤   │
│   │ • LiteRtLlmEngine   │   │ • AUTO (Adaptive)         │   │ • Greedy (k=1, t=0)  │   │
│   │ • LlamaEngine       │   │ • PREFER_GPU (OpenCL)     │   │ • Creative (k=40)    │   │
│   │ • QnnEngine         │   │ • PREFER_NPU (Hexagon)    │   │ • Long Context (4K)  │   │
│   │ • Sherpa / Piper    │   │ • CPU_ONLY (NEON)         │   │ • Short Prompt (128) │   │
│   └─────────────────────┘   └───────────────────────────┘   └──────────────────────┘   │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

> **Diagram Alt-Text:**  
> Test matrix structure evaluating four inference engines (LiteRT, Llama, QNN, Sherpa/Piper) across four hardware acceleration preferences (AUTO, GPU, NPU, CPU) and four sampling profiles.

---

## 2. Test Cases Organized by Function & Domain

### <a id="1-security--authentication-test-cases-sec" name="1-security--authentication-test-cases-sec"></a><a id="1-security-authentication-test-cases-sec" name="1-security-authentication-test-cases-sec"></a>1. Security & Authentication Test Cases (`SEC`)

| Test ID | Function / Area | Verification Objective | Primary Gate / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-SEC-001`** | Manifest Audit | Confirm zero internet permissions in daemon. | Package manifest audit: `aapt dump permissions bindx-service.apk`. |
| **`TC-SEC-002`** | App Authenticator | Reject callers with invalid or forged signatures. | Mock untrusted UID certificate; assert `SecurityException`. |
| **`TC-SEC-003`** | Consent Escalation | Verify dynamic prompts on new modality access. | Trigger image generation from text-only app; assert modal blocks IPC until approved. |
| **`TC-SEC-004`** | Cloud Bridge Perm | Ensure signature isolation on cloud gateway. | Bind from differently signed APK; assert bind rejection. |
| **`TC-SEC-005`** | Modality Defaults | Verify grant-all vs ask-each modality toggle. | Toggle `consent_default_grant_all`; assert modal defaults. |
| **`TC-SEC-006`** | Web Route Adapters | Map BindX prompt to web chat API without giving daemon internet sockets. | See [Detailed Specification](#tc-sec-006-web-route-adapters--socketless-daemon-boundary) below. |
| **`TC-SEC-009`** | Local OpenAI Server | Verify Manager-hosted OpenAI API router, HTTPS/TLS, client API key view/copy + consent, all modality endpoints, audit proxy toggle, and self-loopback blocking (including Tailnet/LAN hops). | JVM unit tests (Keystore-backed auth, view/copy, duplicate renew, self-loopback probe & hop header, OpenAI JSON/SSE serialization) + device/emulator curl verification across all endpoints + `aapt dump permissions bindx-service.apk` confirming zero `INTERNET`. |

#### TC-SEC-006: Web Route Adapters & Socketless Daemon Boundary
* **Target Requirements:** `SEC-04.1`, `SEC-04.2`, `SEC-04.3`, `SEC-04.4`, `AST-05.10`
* **Verification Objective:** Map a BindX prompt onto a web chat API without giving the daemon process a network socket, enforce `https://` outside local LAN, filter visibility via per-app Web API Access, and record identical Hub audit rows.
* **Verification Assertions:**
  * **Gemini Adapter (Manager-Only):** Gemini `generateContent` with a free-tier key returns streamed `onToken` text and displays an amber cloud badge.
  * **Phone check (2026-11-25, `SEC-04.1`):** Gemini API (free-tier key) connected in Model Manager; Model Manager Playground streamed a first-turn response and Spoke Chat (tools off) streamed thinking and answer together after a transient upstream HTTP 503 spike. Defects found and fixed: (1) Spoke Chat tools enabled failed with HTTP 400 (`Unknown name "additionalProperties"`), fixed via Gemini schema field whitelisting in `WebApiTools.sanitizeGeminiSchema`; (2) Playground follow-up stuck spinning after thinking, fixed by removing the 2048 cloud `maxTokens` cap, finalizing `isStreaming` in `finally`, accepting `data:` SSE lines, and parsing Gemini `finishReason`; (3) transient HTTP 503 now retries once without marking the endpoint inaccessible. JVM: `:bindx-ui:testDebugUnitTest --tests "org.bindx.manager.cloud.WebApiToolsTest" --tests "org.bindx.manager.cloud.CloudStreamerProtocolTest"` (passed). Phone re-check for tools-enabled Gemini and Playground follow-up is still open.
  * **OpenAI-Compatible Chat Completions & Responses (`SEC-04.2`, `SEC-04.3`):** `POST {baseUrl}/v1/chat/completions` and `POST {baseUrl}/v1/responses` stream tokens against a LAN base URL (`http://` allowed) or public host (`https://` required; non-LAN `http://` rejected).
  * **Anthropic Messages (`SEC-04.4`):** `POST {baseUrl}/v1/messages` streams `content_block_delta` chunks into `onToken` and populates `InferenceStats`.
  * **Per-App Web API Access Filter & Audit (`SEC-04`, `AST-05.10`):** Web API access is enabled by default for authorized spoke apps; toggling it off hides Web API models from `getAvailableModelsJson` / `hasCapability` for that app and rejects direct requests with `ERROR_FORBIDDEN`. Web API turns write Room `InferenceAuditLog` rows identically to on-device models without evicting warm native models.
  * **Daemon Security Boundary:** `aapt dump permissions` on packaged `bindx-service.apk` confirms `android.permission.INTERNET` remains completely absent.

---

### <a id="2-ipc-transport-test-cases-ipc" name="2-ipc-transport-test-cases-ipc"></a>2. IPC Transport Test Cases (`IPC`)

| Test ID | Function / Area | Target Scope / Objective | Primary Verification Gate |
| :--- | :--- | :--- | :--- |
| **`TC-IPC-001`** | Control AIDL | Synchronous state handshakes (<5ms, <1KB), tuned n_ctx discovery, lifecycle events. | See [Detailed Specification](#tc-ipc-001-control-aidl-protocol--state-handshakes) below. |
| **`TC-IPC-002`** | POSIX Pipe | Symmetric 800KB+ prompt pipe, streaming token pipe, adaptive 25ms micro-batching. | See [Detailed Specification](#tc-ipc-002-posix-prompt--token-pipe-streaming) below. |
| **`TC-IPC-003`** | SharedMemory | Zero-copy transfer of 4K bitmap buffers via `PROT_READ` Ashmem. | See [Detailed Specification](#tc-ipc-003-sharedmemory-zero-copy-frame-streaming) below. |
| **`TC-IPC-004`** | Audio Chunks | Low-jitter 16 kHz mono PCM sliding buffer streaming via `IAudioStreamCallback`. | HIL: packet jitter < 15ms across 100 turns. |

#### TC-IPC-001: Control AIDL Protocol & State Handshakes
* **Target Requirements:** `IPC-01`, `IPC-01.1`, `IPC-01.2`, `IPC-01.2.1`, `IPC-01.3`, `IPC-01.4`, `IPC-01.5`
* **Verification Objectives:** Validate synchronous AIDL state handshakes complete under 5ms with payload < 1 KB, verify lifecycle state transitions, and ensure dynamically tuned context discovery.
* **Execution & Verification Assertions:**
  * **Handshake Latency & Payload:** Ping `BindXService` with `getSystemCapabilityManifest()`; verify execution latency < 5ms and return payload < 1 KB.
  * **Tuned Context Discovery (`IPC-01.5`):** Tune the context window in BindX Manager, switch back to Spoke while the process stays bound, and confirm the gauge shows the tuned value via `getAvailableModelsJson` and an `onResume` re-pull.
  * **Lifecycle State Notifications (`IPC-01.2`):** Daemon logs `TEST_IPC_01_2_STATUS code=<n> modality=<code>` from `PipedCallback.onStatusUpdate`.
  * **Worker heartbeat (`IPC-01.2.1`):** During a long load with no tokens, code `5` repeats about every 10s, including while the engine thread is inside a native call. Codes `0`–`4` still fire once each. Code `5` does not change parking phase. JVM: `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.engine.worker.WorkerAlivePulseTest` and `--tests org.bindx.runtime.service.InferenceStatusNotifierTest`. Phone check is still open. A silent worker still trips the Spoke idle window (`SPOKE-01.8`).
  * **Emulator cold start:** Cold start `qwen2.5-0.5b-instruct-q4_k_m` emits status codes 1, 3, 4, and 0 once each, does not emit code 2, and finishes with `TEST_INFERENCE_COMPLETE` reason `STOP`.
  * **Warmup:** The warmup indicator runs until the first token. A text-to-text model swap unloads, then loads the one icon.

#### TC-IPC-002: POSIX Prompt & Token Pipe Streaming
* **Target Requirements:** `IPC-02`, `IPC-02.1`, `IPC-02.2`, `IPC-02.3`
* **Verification Objectives:** Stream > 2MB tokens without IPC buffer faults; support length-prefixed inbound prompts >= 800 KB; assert adaptive 25ms micro-batching.
* **Automated Test Suites (JVM & Scripts):**
  * **Stress Test Suite:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.service.IpcPipeStressTest` (7 tests, passes).
  * **Outbound Wire Pipe & Drain Assertion:** `:spec:test` and `:sdk:test` (`TokenPipeHelperTest`, `BindXClientTest`).
  * **Scripted Integration Suite (`powershell scripts/test_sprint5_ipc.ps1`):**
    * `TC-S5-01`: Normal pipe stream.
    * `TC-S5-02`: Truncation detection (error 508).
    * `TC-S5-03`: Token count mismatch (error 508).
    * `TC-S5-04`: Mid-turn service death (error 509).
    * `TC-S5-05`: Background clean death (`rebind_attempts=0`).
    * `TC-S5-06`: Low memory notification ID 1001 verified via dumpsys and direct screencap.
  * **Adaptive Micro-Batching:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.service.AdaptiveTokenMicroBatcherTest` (25ms quiet gap or 4-token burst aggregation).
  * **Lane 2 stall timeout (JVM):** `:spec:testDebugUnitTest --tests org.bindx.core.Lane2WriteTest` and `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.service.KernelPipeSupervisorTest`. A reader that does not drain fails the write with `ERROR_TIMEOUT` (408).
  * **Lane 2 stall and closed reader (emulator-5554, 2026-10-08):** Pass the whole `am` command as one `adb shell` string. `reader=stall` keeps the read end open and does not drain. `reader=close` closes it after the first chunk.
    ```powershell
    adb -s emulator-5554 shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE -n org.bindx.runtime/.service.TestControlReceiver --es modelId qwen2.5-0.5b-instruct-q4_k_m --es prompt hello --ei maxTokens 64 --es reader stall"
    adb -s emulator-5554 shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE -n org.bindx.runtime/.service.TestControlReceiver --es modelId qwen2.5-0.5b-instruct-q4_k_m --es prompt hello --ei maxTokens 64 --es reader close"
    ```
    Stall logged `TEST_IPC_02_3_STALL code=408` and `TEST_IPC_02_3_STALL_DONE signaled=true workerPid=5411`. Close logged `TEST_IPC_02_3_READER_CLOSED`, `TEST_IPC_02_3_KILL_READER code=508`, and `TEST_IPC_02_3_KILL_READER_DONE signaled=true workerPid=5411`. The worker process stayed in `ps` for both. Logcat had no signal 13, exit 141, or `has died`. `Os.splice` is hidden on this image, so the daemon used the stream `poll()` path for the 408.

#### TC-IPC-003: SharedMemory Zero-Copy Frame Streaming
* **Target Requirements:** `IPC-03`, `IPC-03.1`, `IPC-03.2`, `IPC-03.3`
* **Verification Objectives:** Zero-copy transfer of 4K bitmap buffers mapped read-only in native inference worker.
* **Automated Test Suites (JVM & Emulator):**
  * **JVM Unit Tests:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.service.FrameMemoryTest` (direct read-only view, 3840x2160 checksum, reject buffers exceeding 4K ceiling).
  * **Emulator verification:**
    ```powershell
    adb shell am broadcast -a org.bindx.TEST_IPC_003 -n org.bindx.runtime/.service.TestControlReceiver
    ```
    *Assertions:* 3840x2160 `PROT_READ` map was direct and read-only; 8x8 frame crossed Binder (`FRAME_MAPPED`, `TEST_IPC_003_SUCCESS`).
* **Multi-image requests (`IPC-03.3`, `List<SharedMemory>`; JVM-verified, device open):**
  * One `BXF1` region per image. There is no `BXF2` container; the earlier plan for one packed region was replaced by the list.
  * JVM: `:bindx-open:spec:test` (`FrameMemoryHelperTest`: order, 10 accepted and 11 refused, empty list, 42 MiB total refused before any region is made, bad headers, attaching twice) and `FrameMemoryTest.testThreeFramesKeepOrderAndEachMapsToItsOwnBytes`, `testMoreThanTenFramesAreRefused`, `testTotalOverBudgetIsRefusedBeforeAnyRegionIsMade`.
  * Audit: `AuditRetentionAttachmentTest.testPersistThreeFramesWritesOneFilePerImageInOrder` (`req_<id>.jpg`, `req_<id>_1.jpg`, `req_<id>_2.jpg`) and `TextInferencePathHandoffTest` (one `![Attached Image](...)` line per image).
  * Emulator: `TEST_IPC_003` now sends three 8x8 frames in one Binder request, so the daemon receives several descriptors; expect `FRAME_MAPPED #0`, `#1`, `#2` and `TEST_IPC_003_SUCCESS`.
  * Limits: more than 10 images or more than 42 MiB in total is refused with `ERROR_BAD_REQUEST` on the client, the daemon, and the worker.
  * A longer list does not continue across requests; the user removes pictures.
---

### <a id="3-native-engine--hardware-alignment-test-cases-eng" name="3-native-engine--hardware-alignment-test-cases-eng"></a><a id="3-native-engine-hardware-alignment-test-cases-eng" name="3-native-engine-hardware-alignment-test-cases-eng"></a>3. Native Engine & Hardware Alignment Test Cases (`ENG`)

| Test ID | Function / Area | Verification Objective | Primary Verification Gate |
| :--- | :--- | :--- | :--- |
| **`TC-ENG-001`** | `mmap` Loader | Validate zero-copy virtual memory mapping from uncompressed FDs. | Ingest 3.8GB GGUF; assert RSS does not increase by full file size. |
| **`TC-ENG-002`** | Hardware Accel | Validate LiteRT GPU and QNN NPU routing. | See [Detailed Specification](#tc-eng-002-hardware-acceleration-routing--lifecycle) below. |
| **`TC-ENG-003`** | Streaming STT | Verify partial transcription token latency. | Stream audio into Sherpa-ONNX; assert partial tokens emit within 250ms. |
| **`TC-ENG-004`** | Memory Stager | RAM ceiling preservation during modality switch. | Evict LLM when memory constrained; keep peak RSS under 2.5 GB ceiling. |
| **`TC-ENG-005`** | Stable Diffusion on NPU | Generate an image over AIDL via QNN NPU, delivered as typed Lane 1 events (`onDiffusionProgress` / `onImageGenerated` file path + fd; Lane 2 empty). | See [Detailed Specification](#tc-eng-005-stable-diffusion-on-npu-qnn-hexagon-v79) below. |
| **`TC-ENG-006`** | Piper TTS Audio | Validate warm session and phoneme map deserialization. | Synthesize sentence via SAF; verify warm session eliminates pause. |
| **`TC-ENG-007`** | Idle Eviction | Purge native models after 60s inactivity. | Assert model unloads and memory is reclaimed at $T + 60,000$ms. |
| **`TC-ENG-008`** | 16KB Alignment | Verify Android 15 / S25 ELF 16KB page size compliance. | Assert `LOAD` segments report `Align == 0x4000` via `llvm-readelf -l`. |
| **`TC-ENG-009`** | Wake Lock | Ensure inference survives screen sleep without CEM suspension. | Initiate 500-token generation; sleep screen via ADB; assert completion. |
| **`TC-ENG-010`** | Vector Embeddings | Validate local semantic search dense float embeddings. | Pass text to `bge-micro`; verify 384-dimensional dense float output < 50ms. |
| **`TC-ENG-011`** | Guard Watchdog | Throttle runaway inference loops on thermal/battery limit. | Continuous generation loop triggers watchdog throttle threshold. |
| **`TC-ENG-012`** | Vision Projector | Validate visual token evaluation (`mmproj`). | See [Detailed Specification](#tc-eng-012-vision-projector--multimodal-evaluation-mmproj) below. |
| **`TC-ENG-013`** | Benchmark Harness | Execute serial comparative model benchmarks. | Manager benchmark suite: verify load/unload, TTFT, tok/s, peak RAM. |
| **`TC-ENG-014`** | System 1 / Laya | Typed decision outputs without generated prose. | Offline checkpoint: verify `choice`, `score`, and `noul` outputs. |
| **`TC-ENG-015`** | Inference Worker Process | Daemon stays bound when worker dies; planned recycle suppression. | See [Detailed Specification](#tc-eng-015-inference-worker-process-lifecycle--crash-resilience) below. |
| **`TC-ENG-016`** | Keep-Warm Residency | Any-model hold and text-last eviction (Sprint 22 C1, C2). | Phone, read-only logcat: image turn with text warm logs `TEST_KEEP_WARM_EVICT` for STT/TTS before TEXT; image-only turn holds; notification names every resident and Unload works. |
| **`TC-ENG-017`** | Keep-Warm Under Pressure | Memory watch and battery while warm (C3, C4). | Phone: `TEST_KEEP_WARM_RELEASE` before any lmkd kill of the worker; log trim levels; battery drop over 1 h warm idle recorded. |
| **`TC-ENG-018`** | Speech-In Session | Cancel latency, LiteRT second conversation, KV restore (C6, C7, C8). | Phone: time from cancel to worker stop on both engines (also during audio prefill); LiteRT second conversation allowed and its RSS delta; llama.cpp restore time. |
| **`TC-ENG-019`** | Audio and OpenCL Costs | Gemma audio encoder on OpenCL, LiteRT audio backend memory, POOL_2D CPU fallback (C10, C11, C15). | Phone: audio encode runs on OpenCL or fails with a reason; RSS with and without the audio backend; time spent in CPU POOL_2D per image. |
| **`TC-ENG-020`** | Catalog Rescan | One rescan after a classification schema bump (C9). | Phone after upgrade: one rescan; Gemma 4 GGUF with an audio mmproj is tagged `TEXT_LLM,VISION,STT`. |
| **`TC-ENG-021`** | STT Residency Size | Measure STT worker memory (C12). | Phone: STT-only resident RSS vs `STT_RESIDENT_BYTES` (150 MB estimate); update the constant from the measurement. |

#### TC-ENG-002: Hardware Acceleration Routing & Lifecycle
* **Target Requirements:** `ENG-02`, `ENG-01.3`, `ENG-01.3.4`, `ENG-01.3.6`, `ENG-02.2`, `ENG-16`, `IPC-01.9`
* **Verification Objective:** Validate execution routing across Adreno OpenCL GPU and Hexagon NPU backends, ensuring client notification dispatch and affordance margin calibration.
* **Execution & Assertions:**
  * **Backend Library Loading:** Execute test broadcasts for `PREFER_GPU` and `PREFER_NPU`; verify `libOpenCL.so` is loaded on Adreno and `libQnnHtp.so` on Hexagon.
  * **Lifecycle Notifications (`IPC-01.9`):** The Spoke client UI follows `onStatusUpdate` lifecycle callbacks (see `TC-IPC-001` for the emulator status log).
  * **GPU Memory Affordance (`ENG-01.3.2`, `ENG-01.3.4`):** Verified via `RouteLabelTest`: GPU is attempted when `lowMemory` is false, including when free RAM is under the weight file (Gemma 4 E2B and the 3.41 GiB E4B file). `lowMemory` still refuses. The headroom margin does not skip GPU.
  * **Model Thinking & Reasoning Token Budget (`ENG-01.3.6`):** Verified on physical device: Hub Model Tuning Sheet exposes "Max Thought Tokens" slider clamped to `maxResponseTokens` (`0` = Off, `-1` = Unlimited, step 64). With `maxThoughtTokens = 0`, `<think>\n</think>\n` is prefilled on GGUF (and `enable_thinking=false` on LiteRT-LM) yielding immediate responses without `<think>` pondering. Positive limits force-close reasoning with `</think>\n` upon reaching the budget and guarantee a 512-token response overflow margin so answers are never starved. Prior turn `<think>...</think>` blocks are stripped from subsequent prompt re-prefills while remaining preserved in the chat transcript.
  * **Spoke Context Capacity & Grow-To-Ceiling (`ENG-16.3.5`):** Verified on 2026-11-19 via JVM unit suites (screens were not opened; the phone was not used): `ContextGrowthPlanTest` (6 passed), `InferenceStatsTailTest` (5 passed), `BindXClientTest` (23 passed), `WorkerTextTurnCharacterizationTest` (13 passed), `TextInferencePathHandoffTest` (19 passed), `ContextBudgetTest` (9 passed), `ContextPresetsTest` (9 passed), `ExactEntryTest` (5 passed), `LmkdContextPrefsTest` (4 passed), and `SpokeContextCapacityTest` (5 passed).

#### TC-ENG-005: Stable Diffusion on NPU (QNN Hexagon v79)
* **Target Requirements:** `IMG-01`, `IMG-01.1.1`, `IMG-01.2.1`, `IMG-01.2.3`, `IMG-01.2.4`, `IPC-01.1.1`
* **Verification Objective:** Generate a 512x512 image over AIDL via Qualcomm QNN NPU within memory and latency targets, delivered as a typed `GeneratedImage` (file path + read-only fd) on `IInferenceCallback.onImageGenerated` before `onComplete`, with no wire tags or Base64 on Lane 2. `scripts/test_sprint6_sd.ps1` asserts `TEST_IMG_01_2_IMAGE` and a clean Lane 2.
* **Physical Device Baseline (Samsung Galaxy S25 Ultra / Snapdragon 8 Elite):**
  * **Latency:** Measured latency 4.4s.
  * **Memory:** Peak RSS 1220 MB (< 2.5 GB design ceiling).
  * **Payload Delivery:** An older baseline delivered a PNG as a base64 data URI on `onToken`. Current delivery is a typed `onImageGenerated` file path.
  * **Test Script:** Automated verification script `powershell scripts/test_sprint6_sd.ps1` passes all assertions.
  * **QDC Multi-SoC Verification (2026-11-25, QAIRT 2.52.1):**
    * **`QRD8750` (`SM8750`, HTP `v79`):** `sdxs_512_dreamshaper` cold `781 ms` (`241 ms` load, `728 MB` RSS).
    * **`SM8850` (Gen 5, HTP `v81`):** `sdxs_512_dreamshaper` warm `178 ms` NPU / `334 ms` e2e (`731 MB` RSS); `stable_diffusion_v1_5` 20-step `20.93 s` NPU / `21.17 s` e2e (`1,313 MB` RSS); `dreamshaper8_lcm` 4-step `6.05 s` NPU / `6.15 s` e2e (`1,311 MB` RSS); `realvis51_inpaint` 10-step `2.05 s` UNet NPU.
    * **`SM8975` (Gen 6, HTP `v85`, Android 17):** `sdxs_512_dreamshaper` warm `218 ms` NPU / `309 ms` e2e (`736 MB` RSS); `stable_diffusion_v1_5` 20-step `29.05 s` NPU / `29.15 s` e2e (`1,327 MB` RSS); `dreamshaper8_lcm` 4-step `7.58 s` NPU / `7.70 s` e2e (`1,327 MB` RSS); `realvis51_inpaint` 10-step `1.53 s` UNet NPU (`2.34 GB` HWM).
  * **Qualcomm SD 2.1 Compatibility:** On Snapdragon 8 Elite for Galaxy, select the Qualcomm AI Hub SD 2.1 W8A16 bundle directory. Verify graph discovery succeeds without SD 1.5 graph aliases, encoder and UNet text-conditioning tensor shapes match the binary metadata (`[1, 77, 1024]`), generation completes at 512×512, and Lane 2 remains empty. Record latency and peak RSS; emulator verification is not a substitute for HTP device verification.

##### IMG-01.2.1 Progressive Denoising Previews & Progress (Shipped)
* **Hub / Native Layer:**
  * Emits progress updates on every DDIM step.
  * Generates sparse VAE JPEG previews (~steps/5) by default.
  * When `inspectAllSteps` is enabled (via parameter bag or Hub Model Tuning), emits previews on every step.
  * Progress, preview JPEG bytes, and the final PNG file path arrive as typed Lane 1 callbacks (`onDiffusionProgress` / `onDiffusionPreview` / `onImageGenerated`, logcat `TEST_IMG_01_2_1_PROGRESS`, `TEST_IMG_01_2_1_PREVIEW`, `TEST_IMG_01_2_IMAGE` from `TestControlInferenceProbe`). Lane 2 stays empty (no `TEST_INFERENCE_TOKEN` lines, no `<!--bindx:` tags, no `data:image/`).
* **Spoke Application Layer:**
  * Live replace-preview directly within the chat message bubble.
  * Displays progress percentage and step counts in the bubble only (never overwriting model title).
  * Displays generation duration when *Show Performance Metrics* is toggled on.
  * Automatically hides Speak / Replay actions on image-only bubbles (`IMG-02.10`).
* **Hardware Verification:** Confirm progressive previews and step progress on a Qualcomm device. The emulator has no QNN hardware.

##### IMG-01.2.4 Diffusion Quality & Step Schedule (Shipped)
* **Native Tuning:**
  * Eliminated redundant `/0.18215` factor into AI Hub VAE.
  * Configured `clip_sample=false`.
  * Enforced CLIP `</w>` vocabulary order.
  * Implemented HuggingFace trailing DDIM schedule with TE/UNet/VAE quantization metadata.
  * Logcat verification: `BindXQnn` / `IMG-01.2.4 VAE in`.
* **Hardware Verification:** On a Qualcomm device, confirm natural color and contrast and stable subject appearance across step counts.
* **Step Limit Configuration:**
  * Hub `DIFFUSION_STEPS_MAX` ceiling raised from 50 to 100 (SharedPreferences coercion only; no QNN hard limit).

##### IMG-01.2.3 Parameter Bags, Important! Locks, and Acknowledgment
* **Architecture & Precedence:**
  * Precedence hierarchy (`User -> App -> Hub`), Important! Hub locks, and `InferenceAckReason` codes are defined in [`SPEC_IMAGE.md`](spec/SPEC_IMAGE.md)#25-sdk--aidl-diffusion-parameter-exposure-eng-0523-ipc-0111 (`IMG-01.2.3`) and mirrored in [`SPEC_IPC.md`](spec/SPEC_IPC.md) (`IPC-01.1.1`).
* **Automated JVM Unit Tests (Host / No GPU Required):**
  * `ModelTuningPrefsResolutionTest`: Verifies App -> Hub parameter resolution and Important! dial overrides.
  * `InferenceParamBagsTest` (in `bindx-open`): Verifies parameter bag sentinels and acknowledgment CSV parsing without hardware dependencies.
* **Device check:** Run diffusion end to end with `ImageGenerationParams`, Important! Hub locks, and `TEST_INFERENCE_PARAMS_ACK` / Spoke `PARAMS_ACK`.

#### TC-ENG-012: Vision Projector & Multimodal Evaluation (`mmproj`)
* **Target Requirements:** `VIS-01`, `VIS-01.4`
* **Verification Objective:** Validate visual token evaluation by coupling text GGUF models with multimodal projectors (`mmproj`) via `libmtmd`.
* **Execution Procedure & Assertions:**
  * Load text GGUF and its paired `mmproj` through `libmtmd`.
  * Dispatch a text prompt with one Lane 3 frame (no voice session active) and verify the response references visual features.
  * Broadcast command:
    ```powershell
    adb shell am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId '<id>' --es prompt 'What is in this image?' --ez frame true -p org.bindx.runtime
    ```
  * Assert logcat emits: `TEST_VIS_01_4_FRAME`, `TEST_VIS_01_4_INGEST`, and `TEST_VIS_01_4_EVAL`.
  * Several images in one pass: add `--ei frames 3` (three 8x8 test images, in one request). Assert `TEST_VIS_01_4_FRAME count=3 ...`, one `FRAME_MAPPED #n` per image in the daemon or worker log, and, on a `.litertlm` model, `TEST_LITERT_IMAGE_COUNT 3`. On a GGUF model the log shows one media marker per image and a single `mtmd_tokenize` call. *Status:* JVM and native build verified; on-device multi-image answer open.
  * Real photos: attach three photos of the same face in Spoke and ask whether the same person is in each. The answer must refer to all three. Follow-ups cannot see the pictures again (Sprint 22 Task 8, open).
  * Assert a model lacking a projector emits `TEST_VIS_01_4_NO_PROJECTOR`.
  * *Status:* Emulator lacks paired `mmproj`; physical device test open.

#### TC-ENG-015: Inference Worker Process Lifecycle & Crash Resilience
* **Target Requirements:** `RT-04`, `RT-04.1`, `RT-04.2`, `RT-04.3`, `RT-04.4`, `RT-04.5`, `RT-04.6`, `RT-04.7`
* **Verification Objective:** Daemon remains bound and functional when `:inference_worker` crashes; planned worker recycles suppress error 510; recovery rebind succeeds seamlessly.
* **Automated Test Suites (JVM & SDK):**
  * **Worker Lifecycle:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.engine.WorkerProcessManagerTest` (`DISCONNECTED` to `READY` to death emits error 510; all registered listeners notified; `recycleWorker` sets `RECYCLING` state before `killProcess` and suppresses 510 emission).
  * **Hardware Fault Handling:** `hardwareFaultRecyclesWithForceKillAndSkipsCpu` verifies simulated GPU faults invoke `recycleWorker(forceKill = true)` and cleanly skip CPU fallback.
  * **Failure Reporting:** `HardwareFailureReportTest` verifies Lane 2 pipe closure with error 510 and `STATUS_IDLE`.
  * **IPC Handoff:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.engine.TextInferencePathHandoffTest` validates Lane 2 write-end closure, 800 KB `largePromptPipe` handling, and Room database metrics from `onExecutionFinished`.
  * **SDK Client Resilience:** `:sdk:test --tests org.bindx.client.BindXClientTest.testWorkerCrashedFailsTurnAndKeepsDaemonConnection` verifies client retains `CONNECTED` status and active Binder stub.
  * **Runtime Purity:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.*` passed (158 tests, 0 failures), covering image, TTS, batch STT, Lane 4, and daemon purity handoffs. NPU/GPU failure recycle verified (161 runtime tests, 0 failures).
* **Device check (`RT-04.7`):** On a phone, confirm the daemon and worker stay up across Piper, Sherpa, QNN, and Whisper turns, and that daemon logs do not contain those engines' symbols.
* **Emulator check:** `adb shell kill -9` and `run-as org.bindx.runtime kill -9` are denied on a production image. Broadcast `ACTION_TEST_WORKER_SELF_TERMINATE` on the first token. The worker exits, the daemon stays up, logcat shows `TEST_IPC_01_2_STATUS code=0` and `SPOKE_TURN_FAILED code=510 connection=CONNECTED`, and the Spoke error badge reads `Inference Error (510): Inference worker process died` without flipping the model pill to disconnected. Retry starts a new worker and finishes the answer. Native weights stay in `:inference_worker`.
* **Session cache (`RT-04.6`):**
  * The slot is the canonical session id plus the loaded model id. A second turn on the same chat keeps the KV cache and prefills only the new user suffix (`TEST_RT_04_6_WARM`). A different chat is a different slot. An `ephemeral-` session is one-shot and is not retained.
  * A second slot stays in RAM only when it fits the headroom check (total RAM minus headroom, or free RAM minus headroom when `lowMemory` is set). Otherwise the least recently used slot is dropped.
  * Unload, idle eviction, model swap, and `onTrimMemory` discard every slot from RAM. Nothing is written under `session_kv/` or any other KV file.
  * After a cold start the daemon replays `TEXT_LLM` audit rows for that session when the client prompt does not already contain them (`TEST_RT_04_6_REPLAY`). A null prompt or response column starts history empty. A full client transcript is not doubled.
  * A silent request evaluates and then restores the resident cache. It writes no audit row.
  * JVM: `SessionCacheTest`, `SessionNamespacingAuditTest`. Native gate: `:bindx-service:buildCMakeDebug[arm64-v8a]`.
  * Emulator, 2026-10-20, emulator-5554, Qwen2.5-0.5B, session `cache-b`: the second turn logged `TEST_RT_04_6_SLOT stay` and `TEST_RT_04_6_WARM chars=12`. `org.bindx.notes` with the same client session logged `TEST_RT_04_6_PREFILL` and parked the chat copy (`captured=443409`). Returning logged `TEST_RT_04_6_SLOT restore` and `TEST_RT_04_6_WARM chars=13`. The app files dir has no `session_kv` directory. Room stores the client turn, so the return replay stays one new user line (`TEST_RT_04_6_REPLAY chars=169`).

---

### <a id="4-model-assets--storage-test-cases-ast" name="4-model-assets--storage-test-cases-ast"></a><a id="4-model-assets-storage-test-cases-ast" name="4-model-assets-storage-test-cases-ast"></a>4. Model Assets & Storage Test Cases (`AST`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-AST-001`** | SAF Rescan | Multi-directory dynamic discovery. | Add external folder via SAF `ACTION_OPEN_DOCUMENT_TREE`; tap Rescan; assert newly placed GGUFs appear in catalog. Multi-file directory model packs are identified strictly via canonical `bindx.json` envelopes without legacy fallback, suppressing internal component shards and gating availability on component completeness (`AST-01.5.1`–`AST-01.5.3`). Pre-flight mmap probe on 4 KB header marks non-mappable descriptors unavailable (`AST-01.6`). Scanned folder total footprint sums weights, shards, manifests, companions, and sidecars and surfaces in the Models tab header and Model Storage section (`AST-01.7`). Unused acceleration cache clear under the Hardware Acceleration picker deletes only dormant profile caches (`AST-01.4.1`). Confirmed delete removes dedicated model directories or loose weight + same-stem companions while preserving scan roots (`AST-01.3.1`). JVM: `SafModelLoaderTest`, `ModelStorageSummaryTest`, `UnusedAccelerationCacheClearTest`, `ModelStorageDeleterTest`, `ManagerInstalledModelDeletionTest`. |
| **`TC-AST-002`** | Sidecar Parser | JSON metadata deserialization into SQLite. | Place `.json` next to `.gguf`; assert `LocalModelEntity` parses tier, context window, engine, and modality chips. A whisper.cpp GGML `.bin` with no sidecar is available STT (batch, GGML, tier from `n_audio_layer`); non-Whisper GGML and QNN `.bin` are not STT (`AST-02.2.5`). JVM: `WeightFileInspectorWhisperTest`, `SafModelLoaderTest`, `ModelItemFormatTest`. |
| **`TC-AST-003`** | ADB Ingestion | Automated starter suite acquisition. | Execute `install-and-run.bat [15]`; verify verified models and sidecars deployed to `/sdcard/Android/data/...`. |
| **`TC-AST-004`** | Recipe Onboarding | SDK declarative `AiRecipe` fulfillment. | Call `HubClient.ensureReady(recipe)` when model missing; verify `FULFILL_RECIPE` sheet opens and returns `RESULT_OK`. |
| **`TC-AST-005`** | Model Governance | Explicit model filtering and per-app toggles. | Dispatch `ModelAssigned` request; disable model in Settings; verify disabled model is rejected and never auto-assigned. Model-list headings show `(M)`, or `(N of M)` while a name, chip, or origin narrows the list, and the closed filter summary shows `N of M` or `Show: All` (JVM: `ModelListCountTest`). One button beside that summary cycles All, Local, API, and API up, stays hidden when the list has no Web API model, and API up keeps only Web API rows whose latest check succeeded with no error (JVM: `OriginCycleTest`). One favorite per modality per source is offered first to an empty Spoke slot: the local favorite, then each connected provider by name, then the existing order, skipping an unavailable favorite (JVM: `ModalityFavoriteOrderTest`, 7 passed). A Tools filter keeps a row only when that model is known able to call tools, and the card icon uses the same fact (JVM: `ToolCallCapabilityTest` 4 passed, `GgufChatTemplateTest` 2 passed). |
| **`TC-AST-006`** | System Prompts | Layered system prompt override precedence. | Inject per-app and per-model system prompts; verify prompt composer applies: spoke > per-app > per-model > engine. |

---

### <a id="5-spoke-ux--observability-test-cases-spk" name="5-spoke-ux--observability-test-cases-spk"></a><a id="5-spoke-ux-observability-test-cases-spk" name="5-spoke-ux-observability-test-cases-spk"></a>5. Spoke UX & Observability Test Cases (`SPK`)

| Test ID | Function / Area | Target Scope / Objective | Primary Verification Gate |
| :--- | :--- | :--- | :--- |
| **`TC-SPK-001`** | Branching Tree | Non-destructive edits, in-place token streaming recomposition, frame retention. | See [Detailed Specification](#tc-spk-001-branching-tree--streaming-recomposition) below. |
| **`TC-SPK-002`** | Context Anchor & Typography | Context compression at 70% threshold; inline math and markdown typography. | See [Detailed Specification](#tc-spk-002-context-anchor--typography-verification) below. |
| **`TC-SPK-003`** | Inspector Audit | Typed audio replay (`audioUri`); image settings disclosure; stats; raw view toggle. | See [Detailed Specification](#tc-spk-003-inspector-audit-collapsible-ui--image-disclosure) below. |
| **`TC-SPK-004`** | AEC Barge-In & Speech Synthesis | Hardware AEC echo cancellation, TTS acronyms, multilingual fallback, active cancel. | See [Detailed Specification](#tc-spk-004-voice-hardware-aec-barge-in--piper-tts-synthesis) below. |
| **`TC-SPK-005`** | Session Lineage | Multi-turn parent/branch tracking across AIDL. | See [Detailed Specification](#tc-spk-005-session-lineage) below. |
| **`TC-SPK-006`** | Client-Side VAD | Silence suppression before Binder transmission. | Silero VAD drops silence frames; reduces IPC bandwidth > 60%. |
| **`TC-SPK-007`** | Voice Action HUD & Follow-Up | Multimodal voice overlay, image attachment, text follow-up (`IMG-02.11`), caching. | See [Detailed Specification](#tc-spk-007-voice-action-hud-multimodal-persistence--image-follow-up) below. |
| **`TC-SPK-008`** | Analytics UX | Scheduled audit and media purge. | Set the audit window to 7 days and confirm expired WAVs are deleted. Tool-call rows follow `audit_tool_retention_days` (default 1 day). JVM: `AuditRetentionAttachmentTest.toolRowsPruneOnTheirOwnSchedule`. |
| **`TC-SPK-009`** | Attachment Cache | Cached request file, Inspector audit link, and retention pruning. | See [Detailed Specification](#tc-spk-009-attachment-cache--inspector-audit-linkage) below. |
| **`TC-SPK-010`** | Max-Token Cut-Off | A reply stopped by the max-token limit is marked (Sprint 22 C5). | Phone: low max-token dial; the bubble says "Cut off at the max-token limit" and shows the "Hit max tokens" pill (GGUF; LiteRT reports STOP). |

#### TC-SPK-005: Session Lineage
* **Target Requirements:** `SPOKE-05`, `SPOKE-05.1`
* **Device check (2026-10-20):** emulator-5554, AVD medium_phone, Spoke `org.bindx.chat`, `qwen2.5-0.5b-instruct-q4_k_m` on CPU.
  * Trunk audit row: namespaced `sessionId`, null `parentSessionId`, null `branchId`.
  * Branched turn: new namespaced `sessionId`, `parentSessionId` equal to `10218:org.bindx.chat:` plus the chat-file id, and the same `branchId` on the next turn.
  * `branchId` with a blank parent: `ERROR_FORBIDDEN` (403), message `branchId requires parentSessionId`, no audit row.
* **JVM:** `CanonicalSessionIdTest`, `SessionNamespacingAuditTest`, `AudioStreamHandlerHandoffTest`, `ConversationTreeBranchTest`.
* The stored audit `sessionId` also carries the runtime uid. `InferencePipeline` and `TextInferencePath.writeAudit` call `Binder.getCallingUid()` off the binder thread, so the row's session id is `10217:org.bindx.chat:` plus the binder canonical id. `parentSessionId` stays the binder canonical id.

#### TC-SPK-001: Branching Tree & Streaming Recomposition
* **Target Requirements:** `SPOKE-01.1`, `SPOKE-01.1.1`, `SPOKE-01.4`, `SPOKE-01.7`, `SPOKE-01.8`, `VIS-05.3`
* **Verification Objectives:** Non-destructive branching edits across conversation history; live in-place streaming recomposition; frame retention across branches.
* **Core Verification Procedure:**
  * Edit turn index 3 of 10 in conversation tree.
  * Assert sibling node is created and navigation `< 2 / 2 >` switcher renders.
  * Assert original turns 4–10 remain completely intact in primary branch.
* **Device check:** Live streaming updates the same bubble token by token. A branch edit keeps attached media on both branches.
* **Phone check (2026-10-22, `SPOKE-01.1`, `SPOKE-01.1.1`):** Verified on device. Non-destructive branching and active branch path display on regenerate/edit preserve sibling history and render only the active path with `< N / M >` switcher.
* **Follow stream (`SPOKE-01.7`):** Tokens scrolling into the active bubble keep the bottom in view when the user is already there. Scrolling up holds that position. While following, the live timer stays in one place as lines are added. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.FollowStreamTest`. Phone check is still open.
* **Liveness watchdog (`SPOKE-01.8`):** A worker that is loading, thinking, or replying is not cancelled at the 35s silence window and is not stopped by the 300s text, 120s vision, or 60s image walls. A long prompt with no first token yet, and a long reply, both finish. A worker that goes silent is cancelled. The worker process stays up. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.viewmodel.SpokeTurnWatchTest` and `--tests org.bindx.chat.ui.statuschrome.HubParkingStatusTest`. Phone check is still open.

#### TC-SPK-002: Context Anchor & Typography Verification
* **Target Requirements:** `SPOKE-11.2`, `SPOKE-11`, `SPOKE-11.1`, `SPOKE-02`, `SPOKE-02.9`, `SPOKE-02.13`, `SPOKE-12`, `SPOKE-13`, `SPOKE-16`, `SPOKE-16.1`, `SPOKE-16.2`, `SPOKE-17`
* **Verification Objectives:** Automatic context compression trigger at > 70% window capacity; correct rendering of complex mathematical notations and markdown tables.
* **Scroll position (`SPOKE-12`):** A thin mark in the trailing gutter of a vertical pane or a multi-line field. On a screen pane it sits at the screen edge. On a dialog or menu it sits at that pane's edge, and it does not cover cards or badges. A lazy list sizes it from each row's measured height. It is hidden when the content fits, and it does not take touch. JVM: `:bindx-common:testDebugUnitTest --tests org.bindx.runtime.common.ui.ScrollPositionTest` (9 passed). The phone screen was not opened.
* **Compact switch (`SPOKE-13`):** Every on/off switch in Spoke Chat, the Hub, the Inspector, Model Manager, and Smart Notes uses one short track. Off is slate. On is the Inspector session-badge cyan. Each switch keeps its existing behavior. JVM: `:bindx-common:testDebugUnitTest --tests org.bindx.runtime.common.ui.CompactSwitchTest` (3 passed). The phone screen was not opened.
* **Toolbox (`SPOKE-15`):** When a tool is enabled and the selected text model is known unable to call tools, the toolbox says "This model cannot use tools." and the turn sends no schemas; saved switches stay, and an unknown capability does not warn (JVM: `ToolLoopTest` 13 passed, `CodeSandboxTest` 10 passed).
* **Compaction prompt (`SPOKE-11.3`):** Settings, Chat, stores one compaction prompt and a preserved-step count from 0 to 32 (default 0), a blank prompt uses the three-sentence default, `CompactionSplitTest` passed 6/0, and screens were not opened.
* **Mermaid diagrams (`SPOKE-02.13`, `SPOKE-02`):** Closed `mermaid` fences render locally using bundled Mermaid 12.3.0 inside an opaque `sandbox="allow-scripts"` iframe with strict CSP and fail-closed URL resolution (zero network fetch). Tapping opens fullscreen pan/zoom; syntax errors show the message and raw source; unclosed or non-mermaid fences stay code blocks. Also covers `\underline{...}` / `<u>...</u>` underline rendering and `<sub>`/`<sup>` speech spacing. JVM: `MermaidRenderingTest` (6 passed), `MarkdownTextTest` (19 passed), `InlineMarkdownLinkTest` (3 passed), `SpeechTextSanitizerTest` (48 passed), `PiperTtsEngineConfigTest` (7 passed). Screens were not opened. The phone was not used.
* **Skills tab (`SPOKE-16`):** `ChatSettingsSheet` exposes a `Skills` tab (`SkillsSettingsSection`, `SkillEditorDialog`, `ChatViewModel`, `ChatScreen`) listing `Guide`, `Settings`, and custom skills with `CompactSwitch` enable toggles, `rememberMultiLineEntry` / `verticalScrollWithIndicator` editing, and `AlertDialog` deletion confirmation (including removing built-in skills without re-seeding); `SpokeSkills` CRUD helpers validate fields, avoid built-in and sibling function name collisions, preserve built-in function names, and execute custom skills locally on `InferenceCoordinator` with `leavesPhone = false` and `Tool / <functionName>` audit rows. JVM: `SpokeSkillsCrudTest` (5 passed), `GuideSkillTest` (9 passed), `SettingsSkillTest` (8 passed). Screens were not opened. The phone was not used.
* **Guide skill (`SPOKE-16.1`):** `SpokeSkills` seeds the zero-argument `bindx_guide` skill (`enabled = true`, default on when the tools master switch is on) backed by bundled `/skills/bindx_guide.md` with no network fetch and no planning references, offers and runs it locally on the `OfferedTool`/`DynamicTool` tool loop (`leavesPhone = false`, `Tool / bindx_guide` audit row), and persists edits/disables/removals without re-seeding. JVM: `GuideSkillTest` (9 passed), `SpokeToolsTest` (11 passed), `ToolLoopTest` (13 passed), `ResultCapsTest` (3 passed). Screens were not opened. The phone was not used.
* **Settings skill (`SPOKE-16.2`):** `SpokeSkills` seeds `spoke_settings` (`SkillKind.SETTINGS`, `enabled = false`, seed version 2) without re-seeding after removal; `SettingsSkill` and `PrefsSpokeSettingsPort` read and write only Display, Chat, and Tools settings exposed on `ChatSettingsSheet` (clamping `preserved_steps` `0..32` and `max_tool_rounds` `1..32`, mapping `warn_cloud_speech_fallback` to `!privacy_audio_cloud_accepted`, rejecting Hub/Model Manager/arbitrary keys), always enforce Web access explainer confirmation, Android location permission, and SAF folder picker/clear flows (wired through `ChatViewModel`, `ChatScreen`, and `MainActivity`), and run on `InferenceCoordinator` with `leavesPhone = false` and `Tool / spoke_settings` audit rows. JVM: `SettingsSkillTest` (8 passed), `GuideSkillTest` (9 passed), `SpokeToolsTest` (11 passed), `ToolLoopTest` (13 passed). Screens were not opened. The phone was not used.
* **MCP connections (`SPOKE-17`):** Spoke Chat stores named MCP HTTP endpoints in `spoke_chat_prefs` (`McpStore`), classifies loopback vs LAN vs public URLs (`WebAddress.isLoopback`, `McpAddressPolicy`), permits `http://` strictly for loopback or LAN hosts (`SEC-04.8`) while requiring `https://` for public hosts, allows loopback without Web access while gating LAN/remote connections and disconnecting non-loopback servers immediately when Web access turns off (`McpManager`), validates redirect targets up to 3 hops before opening sockets (`HttpMcpTransport`, `McpJsonRpcClient`), lists discovered tools default-off labeled `<tool> · <server>` in the Tools tab (`McpSettingsSection`), keeps disconnected/error servers `Disconnected` with zero tools offered, leaves `:bindx-service` off the network (`SEC-01`), and runs enabled tools on `InferenceCoordinator` with `leavesPhone` driving `usedWeb` and `Tool / mcp_*` audit rows. JVM: `McpConnectionsTest` (8 passed), `SpokeToolsTest` (11 passed), `ToolLoopTest` (13 passed), `WebToolsTest` (35 passed). Screens were not opened. The phone was not used.
* **Core Verification Procedure:**
  * Inject synthetic conversation history exceeding 70% of model context window.
  * Trigger compression; assert `Context Memory Anchor` reclaims 80%+ context space.
* **Device check:** Superscripts such as `10^8` render. Tables, subscripts, braced superscripts, operator glyphs, and inline math nested in bold are covered by the unit tests below.
* **Phone check (2026-10-08, `SPOKE-11.2`):** Compress lowered the context shown from 15% to 8%.
* **Phone failure (2026-10-08, `SPOKE-11.1`):** That compress destroyed the chat.
* **Code check (`SPOKE-11.1`):** `ConversationTreeCompressTest` keeps one root, leaves the earlier turns above the anchor, moves a trailing user turn under the anchor with the same id, omits pre-anchor history from the prompt, and folds an older anchor root back onto the previous thread. The gauge counts from the last anchor.
* **Phone check (`SPOKE-11.1`, 2026-10-08):** Passed. One thread, the anchor collapsed to a faint "Context compressed" row, and scrolling up showed the last turn. The gauge still dropped.
* **Anchor heading (`SPOKE-11.1`):** An expanded memory anchor hides a leading "Context Memory Anchor" line when the bubble header already says that. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.components.ThinkingDisclosureTest`. Phone check is still open.
* **Generating aurora (`SPOKE-07.3`):** An empty composer is black. Send shows the aurora immediately for text, vision, and image, including the load phase, and live voice uses it too. A phase change fades through black. The top bar and the band around the composer are transparent. Background animations in Chat & Model Settings turns both shaders off and the chat stays black. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.AuroraVisibilityTest --tests org.bindx.chat.ui.ChatBackdropTest`. Phone check passed on 2026-10-21.
* **Typing prism (`SPOKE-07.3.1`):** A non-blank composer, including a `/image` draft, shows the prism. Clearing it returns to black. Send, an image render, and live voice replace it with the aurora. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.ChatBackdropTest`. Phone check passed on 2026-10-21.
* **Live context gauge (`SPOKE-11.2`, phone 2026-10-22):** LiteRT `gemma-4-E2B-it`, prompt "explain reflection in java", thinking unlimited. The gauge moved to 40 after the user turn, then did not move during thinking or the answer. When generation stopped it showed 1008. The Inspector recorded 40 in / 968 out. 40 + 968 = 1008. The gauge must move while thought tokens are in the cache. This check failed.
* **Branch metrics (phone 2026-10-22):** After a regenerate, `< M/N >` updated the user-bubble prefill line to the active reply. Passed.
* **Image context (`IMG-02.6`, phone 2026-10-22):** `/draw` showed 10 tok under the user prompt. That number is `prompt.length / 4`. After the image, the context gauge stayed at 0. The gauge must not add a flat 10, must not show a character estimate, and must not drop a runtime count that was already published. This check failed.
* **Composer paste (`SPOKE-01.9`):** 2026-10-21: Paste already appears beside Copy and Cut when the clipboard has text. No code change.
* **Remediation:**
  * Table parsing and rendering, math-only subscripts, braced superscript unwrapping, operator glyph coverage, and nested math parsing were fully resolved.
  * Covered by `./gradlew :apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.MarkdownTextTest`.

#### TC-SPK-003: Inspector Audit, Collapsible UI & Image Disclosure
* **Target Requirements:** `INSP-01.2.4`, `INSP-01.2.5`, `INSP-01.2.6`, `INSP-01.4`, `INSP-04.1`, `INSP-04.2`, `INSP-06`, `INSP-06.1`
* **Per-app audit capture (`INSP-01.4`):** Level 1 lists authorized apps and apps that already have audit rows when none of them are monitored. Each card has an Audit switch. Select all turns every listed app on, or every listed app off, and is on only when all are on. A package authorized after the one-time seed is not recorded until its switch is on. Packages already authorized or already present in the audit log stay monitored on that first run. JVM: `InspectorAppListTest`, `AuditCapturePolicyTest`.
* **Verification Objectives:** Speak controls bound to the typed `audioUri` audit column and persistently visible; full disclosure of image generation hyperparameters; collapsible token statistics; raw unformatted token view.
* **Typed Audio Replay:**
  * Run a TTS turn and an STT turn with Keep user voice ON; verify the Inspector replays both from `audioUri`, details list the `file://` URI and byte size, and `responseText`/`promptText` contain no `[WAV Audio`.
  * Delete the WAV under `tts_audio/` or `stt_audio/`; verify the speak bar shows "Audio expired" and does not fall back to another file.
* **Image Generation Disclosure (`INSP-06`, `INSP-06.1`):**
  * Following a `TEXT_TO_IMAGE` turn, Inspector Level 3 image panel provides a details chevron displaying applied Steps, CFG scale, Seed, Negative prompt, Inspect all steps, and Size (512x512).
  * Spoke Chat image panel renders the matching disclosure chevron.
  * User-uploaded Camera/Gallery images display Source/Folder.
  * Preview slot maintains fixed layout height while loading (no UI jumping).
  * Inspector must record every Hub run without deduplicating follow-up turns.
  * *Automated Suites:* `AppliedImageGenSettingsTest`, `ImagePanelDetailsTest`.
* **Device check:** Metric chevrons, character-count badges, and the two-row performance line do not clip. Media specs under an image icon wrap. The token row has a `<> Fmt` / `<> Raw` toggle, and block markdown renders headers, tables, and code.
* **Live timer (`INSP-04.2`):** While the turn is running, the in-bubble line is Spoke's estimate. `Load:` counts after weights, shaders, or warmup, and it stays omitted when none of those arrive before generation. A warmup report still counts as Load while the weights stay resident. When the first output token arrives, a shown load time freezes and `Gen:` runs beside it. Once tokens stream, the estimate shows tokens so far divided by that Gen window. Numbers move at most ten times a second. While the turn is generating, the finished metrics line stays hidden. When the turn finishes, Spoke replaces the estimate with the runtime Load, Gen, and tok/s the Inspector shows (`loadMs`, `durationMs`, vocabulary completion tokens over that generation time). After completion the two lines match. A turn with no cold load omits Load. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.components.BubbleTurnTimerTest` covers the estimate. Phone 2026-10-22, same LiteRT turn: Spoke finished Load 7.27s Gen 42.71s 22.7 t/s; Inspector Load 6.4s Gen 43.5s 22.3 t/s, 40 in / 968 out. The finished lines did not match. Recorded. Not fixed.

#### TC-SPK-004: Voice Hardware AEC Barge-In & Piper TTS Synthesis
* **Target Requirements:** `VOICE-01`, `VOICE-04`, `TTS-03.8`, `TTS-03.6`, `VOICE-04.1`
* **Verification Objectives:** Full-duplex voice interaction with hardware Acoustic Echo Cancellation (AEC); letter-by-letter acronym reading; multilingual script fallback; natural speech pacing; immediate playback cancellation on regenerate.
* **AEC Hardware-in-the-Loop Assertions:**
  * **Emulator:** Verify session pairing (`MODE_IN_COMMUNICATION`, shared `audioSessionId`), `AudioTrack` PCM streaming, and graceful AEC fallback.
  * **Physical Device (Mandatory Gate):** Play 80dB TTS output through speaker via `AudioTrack` while microphone is actively recording with hardware AEC. Assert recorded speaker echo drops $\ge 15\text{ dB}$, active TTS playback terminates immediately upon user speech, and state switches to listening without feedback squeal.
* **Device check:** Acronyms such as `QFT`, `AEC`, `LLM`, `TTS`, and `STT` are spelled letter by letter. An expanded thinking bubble reads the reasoning, then the answer. Cyrillic sentences use platform `TextToSpeech` and do not overlap Piper.
* **Live TTS volume controls (`VOICE-01`):** On the phone, start TTS during Live Voice and press volume up/down. Expected: the call-volume UI appears and playback loudness changes in both directions. Verified (2026-10-09).
* **Finished thinking (`TTS-03.8`):** After thinking finishes and the answer starts, the block collapses to the same faint chevron row as "Context compressed". It stays open while thinking is still running. A tap expands it. Read-aloud includes thinking only while that block is expanded. A leading "Thinking Process" line is hidden when the header already says that. JVM: `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.ui.components.ThinkingDisclosureTest`. Phone check is still open.
* **Speech normalization:**
  * `EnglishG2P` splits compounds such as "spacetime" into "space-time". `SpeechTextSanitizer` expands scientific notation. `TtsPlayback` pauses 300ms between sentence chunks. Covered by `EnglishG2PTest`, `SpeechTextSanitizerTest`, and `TtsPlaybackTest`.
  * Mixed Latin and Cyrillic sentences keep both scripts, split at the script boundary, and pause 300ms between sentences.
  * **Phonetics:**
    1. `SpeechTextSanitizer` normalizes base 10 powers ("5.3 x10^22" -> "five point three times ten to the twenty-two") without ^2 squared collisions and normalizes ASCII `x` multiplication prefixes.
    2. Decimals expand to "point" words ("5.3" -> "five point three", "-5.3" -> "negative five point three").
    3. Large numbers with commas or trailing zeros expand to scale words ("100,000,000,000,000" -> "one hundred trillion", up to quintillions).
    4. Sequential lines without terminal punctuation treat linebreaks as pause boundaries with period insertion and 300ms inter-sentence pauses.
    5. `EnglishG2P` emits pause tokens (`spaceId` + `padId`) for colons `:`.
    6. `SpokeParkingChrome` resolves `ModelChromeStatus.IDLE` on `TtsPlaybackState.PAUSED` to halt generating animation ring.
    7. `ChatMessageItem` deduplicates "Thinking Process" headings.
    *CI Unit Tests:* `SpeechTextSanitizerTest`, `EnglishG2PTest`, and `HubParkingStatusTest`.
  * **Active TTS cancellation (`VOICE-04.1`):** Verified via `VoicePlaybackCoordinatorTest` (`testImmediatePlaybackCancellationOnStop`). Immediately halts active TTS playback and purges in-flight synthesized chunks via `audioAssistant.stopPlayback()` when the user taps Regenerate (`retryResponse`) or submits a new turn (`sendMessage`, `branchAndExecute`), resetting `ttsPlayingNodeId` to null.
  * **Phone read-aloud (`TTS-03.6`):** 2026-10-08. Both lines matched. `(555) 123-4567` stayed intelligible. `192.168.1.1` was "one nine two point one six eight point one point one", with no comma between octets.
    ```
    Sample Phone Number: (555) 123-4567
    Sample IP Address: 192.168.1.1
    ```

#### TC-SPK-007: Voice Action HUD, Multimodal Persistence & Image Follow-Up
* **Target Requirements:** `VIS-05.3`, `IMG-02.11`, `VIS-03`, `VIS-03.1`, `VIS-04`, `STT-03.14`, `STT-03.15`
* **Verification Objectives:** Multimodal attachment in voice overlay; image persistence and branching; plain text follow-up turns after image generation (`IMG-02.11`); decoupled vision execution timeout resilience (`VIS-03.1`).
* **Automated Test Suites (JVM):**
  * **Frame Buffers:** `:apps:spoke-chat:testDebugUnitTest --tests org.bindx.chat.frame.RgbaFrameTest` (RGBA packing, 4K fit, dual attaches on single buffer).
  * **Routing & Retry:** `ImageGenTurnTest`, `ModalityIntentRouterTest`, `LlmRetryPolicyTest` (verifies text follow-up is not treated as slash command; error 508 remains retryable).
* **Hardware Broadcast & Ingestion:**
  * From live voice overlay, capture a camera photo and pick an image via SAF.
  * Expected logcat tags: `TEST_SPOKE_07_VOICE_HELD`, `TEST_SPOKE_07_VOICE_RESUMED`, and `TEST_SPOKE_07_FRAME` reporting width and height (native tensor ingest covered by `TC-ENG-012`).
* **Follow-Up Turn Handling (`IMG-02.11`):**
  * Following `/image …`, send a standard text follow-up question.
  * Assert single `COMPLETE` status (no false error 508); chat shows one user + one assistant turn; apps remain responsive.
  * Inspector Level 3 appends exactly one new Q/A record.
  * Logcat verifies `BindXPerf` metrics (load, TTFT, gen) and residency policy (`diffusion decision=KEEP|EVICT`). High RAM preserves both models warm; low RAM unloads QNN diffusion before loading text LLM.
  * Spoke performance metrics display load duration separately when cold; generation speed reports tok/s exclusively.
* **Pipeline Architecture (`VIS-03`, `VIS-03.1`):**
  * Top bar reflects text engine name.
  * Request carries one frame and worker clears cache.
  * Linked vision models describe within thinking process; unlinked vision models describe first, followed by text engine response without frame forwarding.
  * Vision bubble header displays `Name · Vision`.
  * **Two-Pass Execution Timeout Resilience (`VIS-03.1`):** In `InferenceCoordinator.runDescribe`, decoupled image describe execution timeout scales to 120s with a 35s token inactivity watchdog (`timeoutAfterIdle`), eliminating false 30s timeout cancellations during heavy multimodal turns. A live worker outruns that 120s ceiling (`SPOKE-01.8`).
* **Device check:** Reopening chat after a restart keeps the attached image thumbnail. A branch keeps the attached image. The composer shows a draft thumbnail, persisted bitmaps honor EXIF orientation, and photo names drop GUID prefixes. `AttachmentCoordinatorTest` covers the naming rules.
* **Clipboard image (`IMG-02.9`):** 2026-10-21: a copied Spoke image pasted into another chat app. The Google search bar did not accept it.
* **Clipboard image paste (`IMG-02.12`):** Later. Paste of a clipboard image into the Spoke composer is not built. Text paste is unchanged.
* **Image context (`IMG-02.6`, phone 2026-10-22):** `/draw` showed 10 tok under the user prompt. That number is `prompt.length / 4`. After the image, the context gauge stayed at 0. The gauge must not add a flat 10, must not show a character estimate, and must not drop a runtime count that was already published. This check failed. Recorded. Not fixed.
* **Future Scope (`VIS-04`, `STT-03.14`, `STT-03.15`, Not Implemented):**
  * Conversation answering from cached image sessions (`VIS-04`).
  * Dedicated pickers separating Streaming STT and Batch STT; platform STT/TTS labeled as external without privacy guarantees.
  * Hold-for-review mode filling composer until Send is confirmed.
  * Batch capture audio scrubber displaying elapsed time and remaining seconds (30s cap).
  * Persistent toggle for dictation audio on text cards (30s limit).
  * Sequential chunking of long Gemma recordings with system prompt (`STT-03.14.1`).

#### TC-SPK-008: Audit and tool-call retention
* **Target Requirements:** `INSP-02`, `INSP-02.1`
* **JVM:** `:bindx-service:testDebugUnitTest --tests org.bindx.runtime.privacy.AuditRetentionAttachmentTest`
* Tool-call rows (`routeUsed` starting with `Tool / `) follow `audit_tool_retention_days` (default 1 day, 0 = forever). Other Room rows, audio, attachments, and generated images follow `audit_retention_days` (default 14 days, 0 = forever).
* `toolRowsPruneOnTheirOwnSchedule` keeps a 3-day-old attachment when the audit window is forever and still prunes a tool row older than one day.
* The phone was not used.

#### TC-SPK-009: Attachment Cache & Inspector Audit Linkage
* **Target Requirements:** `INSP-02.2`, `INSP-02.2.1`
* **Verification Objectives:** Image attachments persist to dedicated runtime cache; audit logs bind local file URIs; scheduled retention policies purge expired media.
* **Core Verification Procedure:**
  * Dispatch an image request.
  * Assert file is created in runtime attachment cache (`attachment_cache/req_<requestId>.jpg`).
  * Assert Room audit entity records file URI (`InferenceAuditLog.attachmentUri`).
  * Verify Inspector displays thumbnail link that opens the cached image.
  * Advance system clock past `audit_retention_days`; assert image file is deleted while metadata records and other caches persist.
  * Assert *Keep User Voice* preference remains disabled.
* **Automated checks:** `AuditRetentionAttachmentTest` covers JPEG frame extraction, memory preservation, idempotent recall, and 14-day cutoff pruning. `TextInferencePathHandoffTest.attachedFramePersistsToCacheAndBindsAuditUri` covers the daemon cache write, audit URI binding, and markdown prompt prefix.

---

### Voice Pipeline & Hardware AEC Test Procedures

The following procedures verify physical microphone, acoustic echo cancellation, and voice capture harnesses directly on hardware:

#### TC-SPOKE-004: VoIP AEC Echo Isolation (`VOICE-01`, `VOICE-01.1`)
* **Emulator Verification:** Confirm logcat emits `TEST_VOIP_SESSION_OPEN` with matching `sessionId` and graceful `aecAvailable=false` fallback.
* **Physical Device Verification:**
  ```powershell
  adb shell am broadcast -a org.bindx.chat.TEST_AEC_ECHO_ISOLATION -n org.bindx.chat/.audio.AecEchoIsolationReceiver
  adb logcat -d -s AecEchoIsolation:I VoipAudioSession:I | Select-String "TEST_AEC"
  ```
  *Assertion:* `TEST_AEC_ECHO_ISOLATION: ... deltaDb>=15 pass=true` when hardware AEC is active. This path uses the ONNX Runtime 1.28.0 `libonnxruntime.so` that the Gradle `extractOnnxRuntime` task takes from the AARs (QNN build on arm64-v8a, CPU build on x86_64).

#### TEST_VAD_BARGE_IN (Step 2.5 Scripted Gate)
Scripted client-side Silero VAD and barge-in exit verification (does not require live human vocalization):
```powershell
adb shell am broadcast -a org.bindx.chat.TEST_VAD_BARGE_IN -n org.bindx.chat/.audio.VadBargeInReceiver
adb logcat -d -s VadBargeIn:I | Select-String "TEST_VAD_BARGE_IN"
```
* **Assertions:** `silenceFwd=0`, `speechFwd>0`, `firstFwdMs<200`, `bargeMs<250`, and `pass=true`.
* **Execution Details:** Production barge path uses `VoipAudioSession.onPcmCaptured` post-AEC PCM and avoids opening a redundant second `AudioRecord`. The receiver injects deterministic speech-like PCM directly into `SileroVadGate`; full Hub STT Binder forwarding remains Step 2.6.

#### Voice-bug wrap-up
* **Target:** Voice error UX and `TEXT_LLM` retry (`Retrying n/3...`), chat history persistence, STT audit association, Listen scrub, and microphone teardown.
* **Physical-device assertion:** Run the voice flows on a phone. Confirm retry/status feedback, history after reopening chat, the STT audit record on the correct turn, scrubbing the active playback, and microphone release after voice capture ends. Keep verification open until all checks pass.

---

### <a id="6-action-harness-test-cases-act" name="6-action-harness-test-cases-act"></a>6. Action Harness Test Cases (`ACT`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-ACT-001`** | Harness Sandbox | Isolate high-privilege accessibility permissions. | Audit `:bindx-service` and `:bindx-ui` manifests; assert zero accessibility permissions. Verify permissions exist only in `:ai-action-harness`. |
| **`TC-ACT-002`** | Floating HUD Pill | Floating HUD state transitions and kill switch. | Display `SYSTEM_ALERT_WINDOW` pill; cycle OBSERVING/THINKING/CONFIRMING/EXECUTING; tap HUD; assert gesture aborts. |
| **`TC-ACT-003`** | Screen Ingestion | Structured node extraction via Assistant API. | Trigger screen capture via `VoiceInteractionSession`; verify structured hierarchy extracted without raw video recording. |
| **`TC-ACT-004`** | Gesture Drivers | Tap and swipe simulation via Shizuku / ADB. | Dispatch `input tap 500 500` via Shizuku wireless ADB; verify click event registered on target UI element. |

---

### <a id="7-infrastructure--hygiene-test-cases-inf" name="7-infrastructure--hygiene-test-cases-inf"></a><a id="7-infrastructure-hygiene-test-cases-inf" name="7-infrastructure-hygiene-test-cases-inf"></a>7. Infrastructure & Hygiene Test Cases (`INF`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-INF-001`** | CI Distribution | Rolling Alpha and versioned Stable releases. | Trigger GitHub Actions release workflow; verify Alpha cuts `bindx-service` and `sample-spoke-chat` with shared keystore. |
| **`TC-INF-002`** | Identifier Scrub | Purge legacy `ai_hub` keys and packages. | Grep codebase for `ai_hub`; assert legacy SharedPreferences keys and package names are migrated to `bindx`. |
| **`TC-INF-003`** | Large-File Split | Ensure extracted modules preserve behavior and compile cleanly. | See [Detailed Specification](#tc-inf-003-large-file-split-verification-gate) below. |
| **`TC-INF-004`** | Submodule Upstream Sync | Native submodules compile and pass verification tests before advancing pointer, and every pin is fetchable from the URL `.gitmodules` declares. | **Reachability is scripted:** `python3 scripts/check_native_pins.py --fetch` reads `.gitmodules`, and for every entry requires `git ls-remote <url> refs/heads/<branch>` to return exactly the commit in `git ls-tree HEAD <path>`, plus a `git submodule status --recursive` with no `-` (uninitialized here, which is how a green local build hides a pin nobody can fetch) and no `+` (drifted). It runs as the `native-pins` job of `build-test.yml`; `--allow-uninitialized` exists only for a machine that cannot fetch the pin. **Pairing is scripted too:** `python3 scripts/check_ipc_pairing.py` prints the `bindx-platform` ↔ `bindx-open` pair and fails when a `*.Stub` implementation is missing an `override fun` for a declared AIDL method or overrides one nothing declares; it runs in the build job after `bindx-open` is cloned. Then `./gradlew :bindx-service:assembleDebug` + smoke inference test on emulator before committing a submodule pointer bump. |
| **`TC-INF-005`** | Native Prerequisite Gate | A clean clone plus the documented prerequisites produces the declared native library set, and a missing prerequisite reports itself as one. | Fresh clone of `bindx-platform` and `bindx-open`; `git submodule update --init --recursive`. **(a)** With no `cpp/qnn/include/`, configure fails from the prerequisite check (`cpp/cmake/BindxNativePrerequisites.cmake`) naming class 1, the path, the version, and `qnn/README.md`. **(b)** With headers but no `jniLibs/<abi>/libsherpa-onnx-c-api.so`, the same check names the file, its class, and `python scripts/fetch_native_prerequisites.py` instead of `ninja: error: ... missing and no known rule to make it`; deleting or single-byte-editing a declared file re-runs the check rather than failing inside ninja. **(b2)** `python scripts/fetch_native_prerequisites.py --check` exits 0 on a satisfied tree and non-zero, naming every entry, when one is missing or drifted. **(c)** After the helper plus manual QAIRT placement, `./gradlew ':bindx-service:buildCMakeDebug[arm64-v8a]'` succeeds and the produced set equals the manifest for the variant. **(d)** Assert `git ls-files` contains no `.so` under `jniLibs/`, and that `jniLibs/` holds no file the manifest does not declare (no `.pre_*`, no `_ort_backup_*`). **(e)** Assert the manifest records a version and SHA-256 for every class-2 entry and no URL at all for class 1. **(f)** Assert `src/main/jniLibs/` holds no build output — `libbindx_whisper.so` arrives from `build/bindx-jniLibs/<abi>/` — and that removing a declared native library fails `:bindx-service:checkNativeLibrarySet` rather than shipping a thinner APK. **(g)** After editing a whisper.cpp source, assert the staged `libbindx_whisper.so` digest changes; a build output that does not track its sources is the defect this case exists for. **CI coverage:** `native-prerequisites.yml` runs (b2), (d), (e), and the two message assertions (a) and (b) on every change to `bindx-service/src/main/cpp/**`, the module build file, the version catalog, or the helper; each assertion clears `bindx-service/.cxx` and `build/intermediates/cxx` first, because an up-to-date `configureCMakeDebug` never runs the gate and the assertion would pass vacuously. (c), (f) and (g) need a build that produces an APK, which needs the licensed SDK — no CI environment has it. |

#### TC-INF-003: Large-File Split Verification Gate
* **Target Requirements:** `INFRA-03.2`
* **Verification Objective:** Verify that each large-file architectural extraction retains complete behavioral parity and compiles cleanly across all targets.
* **Compilation Gates:**
  * **Daemon Service Extract:** `./gradlew :bindx-service:compileDebugKotlin`
  * **Spoke Application Extract:** `./gradlew :apps:spoke-chat:compileDebugKotlin :apps:spoke-chat:testDebugUnitTest`
#### Duplication & Static Analysis Guidelines
* **Local & CI Clone Detection:** Managed via **PMD CPD** (`./gradlew cpdCheck`; see `scripts/README.md`, `INFRA-11`).
* **SonarQube Static Analysis:** SonarQube duplication is separate: requires SonarScanner executed against an analysis server with duplication rules enabled and adequate Kotlin coverage. CPD serves as the fast local/CI gate; Sonar is utilized when server profiles are wired.

---

## 3. Automated Test Execution Commands (ADB Broadcasts)

*   **Phone runs with the screen off (2026-10-12):** Run phone inference tests with the screen off or locked, so the run checks that the OS app freezer behaves as `RT-01.4` and `RT-04` expect. Do not keep BindX in the foreground just to get past the freezer. A broadcast from `adb shell` cannot start the BindX foreground service, so the frozen case is the one real backgrounded clients hit.

Run these automated verification broadcasts via ADB to exercise native inference pipelines directly on physical hardware or emulators:

### 1. Test LiteRT GPU Acceleration (Adreno 830)
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'gemma-4-E2B-it' --es prompt 'Explain quantum physics in one sentence.' --es accel 'PREFER_GPU' -p org.bindx.runtime"
```

### 2. Test LiteRT CPU Fallback
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'gemma-4-E2B-it' --es prompt 'Explain quantum physics in one sentence.' --es accel 'CPU_ONLY' -p org.bindx.runtime"
```

### 3. Test GGUF Multi-Core CPU Execution (ARM NEON)
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'qwen2.5-0.5b-instruct-q4_k_m' --es prompt 'List 3 prime numbers.' -p org.bindx.runtime"
```

### 4. Monitor Real-Time Throughput & Lifecycle
```powershell
adb shell "logcat -c"
adb shell "logcat" | Select-String "LiteRtLlmEngine|Backend|TestControlReceiver|LifecycleManager|TEST_INFERENCE|NativeEngine"
```

---

## 4. Throughput Benchmarks (Snapdragon 8 Elite / SM8750 Baseline)

| Engine / Pipeline | Model Target | Hardware Backend | Target Throughput | Target Latency |
| :--- | :--- | :--- | :--- | :--- |
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Adreno 830 GPU (`libOpenCL.so`) | **40-45 tok/s** | ~23 ms / token |
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Multi-core ARM CPU | **30-35 tok/s** | ~31 ms / token |
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Hexagon NPU (compiler plugin) | **15.5 tok/s** | ~64 ms / token |
| **LlamaEngine** | `qwen2.5-0.5b-instruct-q4_k_m.gguf` | ARM NEON CPU | **80-85 tok/s** | ~12 ms / token |
| **LlamaEngine** | `Bonsai-1.7B-Q1_0.gguf` | ARM NEON CPU | **40-45 tok/s** | ~23 ms / token |
| **LlamaEngine** | `gemma-4-E2B_q4_0-it.gguf` | ARM NEON CPU | **28-35 tok/s** | ~30 ms / token |
| **PiperTtsEngine** | `en_US-ryan-medium.onnx` | ARM CPU (ONNX Runtime) | Real-time factor < 0.15 | Mid-gen streaming |
| **WhisperEngine** | `whisper-tiny.en.bin` | ARM CPU (NEON) | Batch transcription | < 1.2s per 5s audio |

### 4.1 On-Device Empirical Benchmarks (Galaxy S25 / SM8750 Audit Log Source)

The curated catalog benchmarks (model_catalog.json) are sourced from physical hardware executions on the Samsung Galaxy S25 (SM-S938U, Snapdragon 8 Elite SM8750 / Adreno 830 / Hexagon HTP v79) running Android 15. Each metric is aggregated across real inference turns recorded in inference_audit_logs:

| Model ID | Modality | Engine / Backend | Measured Metric | Sample Count | Source & Hardware Verification |
| :--- | :--- | :--- | :--- | :--- | :--- |
| qwen2.5-0.5b-instruct-q4_k_m | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **45.5 t/s** (eval) | 4 runs | Galaxy S25 SM8750 |
| smollm2-360m-instruct | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **33.3 t/s** (eval) | 5 runs | Galaxy S25 SM8750 |
| llama-3.2-1b-instruct | TEXT_LLM | LlamaEngine (CPU) | **46.8 t/s** (eval) | 2 runs | Galaxy S25 SM8750 |
| qwen2.5-1.5b-instruct | TEXT_LLM | LlamaEngine (CPU) | **38.0 t/s** (eval) | 2 runs | Galaxy S25 SM8750 |
| gemma-4-E2B-it | TEXT_LLM | LiteRtLlmEngine (GPU) | **23.6 t/s** | 52 runs | Galaxy S25 Adreno 830 OpenCL |
| gemma-4-E4B-it | TEXT_LLM | LiteRtLlmEngine (GPU) | **15.8 t/s** | 33 runs | Galaxy S25 Adreno 830 OpenCL |
| LFM3-1.7B-QAD-Q4_0 | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **35.0 t/s** | 10 runs | Galaxy S25 SM8750 |
| LFM3-1.7B-QAD-Q4_0 + DFlash2 | TEXT_LLM | Lfm3HtpEngine (Hexagon HTP v79) | **71.9–86.5 t/s** decode, **1,189–2,058 t/s** prefill (up to **134.9 t/s** greedy bench) | 3 app runs + bench | Galaxy S25 SM8750 (`tree_size=16`, `temp=0.1, top_k=50`, 2026-12-21) |
| LFM3-Omni-2B-Q4_K_M | TEXT_LLM | LlamaEngine (GPU OpenCL) | **24.9 t/s** | 30 runs | Galaxy S25 Adreno 830 |
| LFM3-VL-2B-QAD-Q4_0 | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **30.3 t/s** | 11 runs | Galaxy S25 SM8750 |
| Bonsai-1.7B-Q1_0 | TEXT_LLM | LlamaEngine (CPU) | **25.4 t/s** | 5 runs | Galaxy S25 SM8750 |
| Ternary-Bonsai-2-2B-Q2_0 | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **24.1 t/s** | 2 runs | Galaxy S25 SM8750 |
| Ternary-Bonsai-2-2B-PTQ1_0 | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **18.7 t/s** | 1 run | Galaxy S25 SM8750 |
| Ternary-Bonsai-2-9B-PTQ1_0 | TEXT_LLM | LlamaEngine (CPU/KleidiAI) | **3.5 t/s** | 1 run | Galaxy S25 SM8750 |
| phonon-31m-en | TTS | PhononEngine (ONNX/VITS) | **RTF 0.36x** (3319 ms) | 223 runs | Galaxy S25 24kHz stream |
| phonon-40m | TTS | PhononEngine (ONNX/VITS) | **RTF 0.30x** (2599 ms) | 72 runs | Galaxy S25 24kHz stream |
| en_US-amy-medium | TTS | PiperEngine (ONNX) | **RTF 0.06x** (839 ms) | 86 runs | Galaxy S25 22kHz mono |
| sherpa-onnx-streaming-zipformer-en-20m-2023-02-17-mobile | STT | SherpaOnnxEngine | **RTF 0.03x** (231 ms) | 16 runs | Galaxy S25 NEON (zip20m_0.wav 6.6s) |
| sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile | STT | SherpaOnnxEngine | **RTF 0.08x** (522 ms) | 9 runs | Galaxy S25 NEON (zip20m_0.wav 6.6s) |
| sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06 | STT | SherpaOnnxEngine | **RTF 0.09x** (567 ms) | 18 runs | Galaxy S25 NEON (zip20m_0.wav 6.6s) |
| sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-80ms-int8 | STT | SherpaOnnxEngine | **RTF 0.15x** (1005 ms) | 9 runs | Galaxy S25 NEON (zip20m_0.wav 6.6s) |
| sherpa-onnx-x-asr-160ms-... | STT | SherpaOnnxEngine | **RTF 0.20x** (1338 ms) | 20 runs | Galaxy S25 NEON (zip20m_0.wav 6.6s) |
| sdxs-512-dreamshaper / sdxs_512_dreamshaper | TEXT_TO_IMAGE | QnnEngine (Hexagon HTP) | **0.38 s/img** (382 ms) | 74 runs | Galaxy S25 QNN W8A16 512x512 |
| k-sdm-tiny-lcm | TEXT_TO_IMAGE | QnnEngine (Hexagon HTP) | **0.37 s/img** (373 ms) | 1 run | Galaxy S25 QNN 512x512 |
| dreamshaper8_lcm | TEXT_TO_IMAGE | QnnEngine | **4.90 s/img** (4896 ms) | 23 runs | Galaxy S25 512x512 |
| stable_diffusion_v1_5 | TEXT_TO_IMAGE | QnnEngine | **12.68 s/img** (12677 ms) | 9 runs | Galaxy S25 512x512 |
| stable_diffusion_v2_1 | TEXT_TO_IMAGE | QnnEngine | **19.11 s/img** (19106 ms) | 7 runs | Galaxy S25 512x512 |
