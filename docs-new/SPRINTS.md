# BindX Sprint Backlog & Execution (`SPRINTS.md`)

## Sprint 1 Retrospective (Closed 2026-09-15)
*   **Delivered:**
    *   3-Level Conversation Inspector with compact audio bars and `<think>` toggles (`SPOKE-03`)[cite: [10](#cite-10)].
    *   Interim voice interrupt (tap-to-stop) (`SPOKE-04`)[cite: [10](#cite-10)].
    *   Qualcomm Hexagon HTP / QNN backend integration with FastRPC vendor path discovery (`ENG-02`)[cite: [10](#cite-10)].
    *   LiteRT Adreno GPU engine integration achieving 42.9 tok/s (`ENG-02`)[cite: [10](#cite-10)].
*   **Rejections & Incidents:**
    *   *Live Whisper STT Rejected:* Batch `whisper_full` rejected due to lack of streaming partials, 30s+ hangs, and unresponsive mic-stop controls[cite: [1](#cite-1)].
    *   *Mitigation:* Reverted Chat voice to platform `SpeechRecognizer` (`usesHubStt=false`) with user privacy notice[cite: [1](#cite-1)].

---

## Active Sprint: Sprint 2 — Streaming On-Device STT & Speech Loop
*   **Status:** IN PROGRESS (Primary Focus)[cite: [1](#cite-1)]
*   **Target Requirements:** `ENG-03`, `IPC-04`, `SPOKE-03`[cite: [1](#cite-1), [10](#cite-10)]
*   **Effort Estimate:** 5 Days

### Candidate Streaming Engine Architecture Evaluation
*(Note: Do NOT use `whisper.cpp` batch `whisper_full` for interactive live voice)*

| Engine | Architecture | Target Latency | Why |
| :--- | :--- | :--- | :--- |
| **Sherpa-ONNX Zipformer** (Preferred Default) | RNN-T / Zipformer | ~100–200 ms | Frame-by-frame streaming, ONNX Runtime, lightweight mobile footprint. |
| **Moonshine** | Streaming Encoder-Decoder | ~150–250 ms | Whisper-class English accuracy, lower compute requirements. |
| **Vosk** | Kaldi TDNN | ~200 ms | Instant partials out of the box, no external runtime dependencies. |
| **Picovoice Cheetah** | Proprietary Acoustic Model | < 600 ms | Commercial alternative; requires commercial license. |

### Tasks
1.  Embed Sherpa-ONNX streaming runtime (Zipformer / RNN-T) into `:bindx-service` native layers (`libbindx_stt.so`) (`ENG-03`)[cite: [1](#cite-1), [10](#cite-10)].
2.  Wire `IAudioStreamCallback` in `:core-aidl` to receive sliding 500ms 16 kHz PCM chunk buffers from the client (`IPC-04`)[cite: [2](#cite-2), [10](#cite-10)].
3.  Re-route Spoke Chat voice loop to BindX Runtime, asserting `usesHubStt=true` and retiring platform `SpeechRecognizer` (`ENG-03`)[cite: [1](#cite-1), [10](#cite-10)].
4.  Preserve audio file hint spacing format (`[WAV Audio: N bytes, file: /data/user/0/.../stt_audio/...wav]`) for Inspector replay (`SPOKE-03`)[cite: [6](#cite-6)].

### Exit Criteria
*   Partial transcription tokens emit to Spoke Chat voice HUD within 250ms of speech onset[cite: [1](#cite-1)].
*   Tapping mic-stop terminates transcription immediately without background hangs[cite: [1](#cite-1)].
*   Zero platform `SpeechRecognizer` fallbacks during local execution[cite: [1](#cite-1)].

---

## Sprint 3: IPC Transport Hardening & 1MB Binder Bypass
*   **Status:** QUEUED
*   **Target Requirements:** `IPC-01`, `IPC-02`, `IPC-03`, `IPC-04`[cite: [2](#cite-2), [10](#cite-10)]
*   **Effort Estimate:** 4 Days

### Tasks
1.  Implement `ParcelFileDescriptor.createPipe()` asynchronous byte streaming in `:core-aidl` and `:hub-client-sdk` for text payloads > 1 MB (`IPC-02`)[cite: [10](#cite-10)].
2.  Implement `android.os.SharedMemory` set to `PROT_READ` for zero-copy camera frame passing (`IPC-03`)[cite: [2](#cite-2), [10](#cite-10)].
3.  Execute stress tests with synthetic 50,000 token prompts; assert zero `TransactionTooLargeException` events (`IPC-02`)[cite: [10](#cite-10)].

### Exit Criteria
*   Payloads exceeding 2 MB stream successfully between `:hub-client-sdk` and `:bindx-service` across all Android 8.0+ targets[cite: [2](#cite-2), [10](#cite-10)].

---

## Sprint 4: Declarative Recipes & Seamless Onboarding
*   **Status:** QUEUED
*   **Target Requirements:** `AST-04`, `SPOKE-06`[cite: [10](#cite-10)]
*   **Effort Estimate:** 6 Days

### Tasks
1.  Embed lightweight Silero VAD (<2 MB ONNX) in `:hub-client-sdk` to filter silence before Binder transmission (`SPOKE-06`)[cite: [10](#cite-10)].
2.  Expose `AiRecipe` builder and `HubClient.ensureReady(recipe)` in client SDK (`AST-04`)[cite: [10](#cite-10)].
3.  Implement `org.bindx.manager.action.FULFILL_RECIPE` modal setup sheet in BindX Manager with 1-tap download (`AST-04`)[cite: [10](#cite-10)].
4.  Implement `InstallReferrerClient` handling for automated onboarding when manager is missing (`AST-04`)[cite: [10](#cite-10)].

### Exit Criteria
*   Spoke apps initialize without hardcoded model strings, prompting users to install required capabilities if absent[cite: [10](#cite-10)].
*   Client silence filtering drops mic bandwidth by >60% during speech pauses[cite: [10](#cite-10)].

---

## Sprint 5: Multimodal Projectors & Vision Ingestion
*   **Status:** QUEUED
*   **Target Requirements:** `ENG-12`, `IPC-03`, `SPOKE-07`[cite: [2](#cite-2), [10](#cite-10)]
*   **Effort Estimate:** 7 Days

### Tasks
1.  Support `mmproj` models (Gemma 4 E2B, SmolVLM, Moondream) in `llama.cpp` native runner (`ENG-12`)[cite: [10](#cite-10)].
2.  Implement camera capture and SAF document attachment directly from the Spoke Chat live voice overlay HUD (`SPOKE-07`)[cite: [10](#cite-10)].
3.  Pipe live camera frames through Lane 3 SharedMemory directly into native vision projector memory (`IPC-03`)[cite: [2](#cite-2), [10](#cite-10)].

### Exit Criteria
*   Spoke Chat can capture a photo during live voice mode and analyze visual tokens with end-to-end local generation[cite: [10](#cite-10)].

---

## Sprint 6: VoIP Full-Duplex Audio & Barge-In v2
*   **Status:** QUEUED
*   **Target Requirements:** `SPOKE-04`[cite: [10](#cite-10)]
*   **Effort Estimate:** 8 Days

### Tasks
1.  Pair `AudioRecord` and `AudioTrack` under `MODE_IN_COMMUNICATION` with shared `audioSessionId` (`SPOKE-04`)[cite: [10](#cite-10)].
2.  Bind system `AcousticEchoCanceler` and `NoiseSuppressor` to the session; eliminate `android.speech.tts.TextToSpeech` in live duplex (`SPOKE-04`)[cite: [10](#cite-10)].
3.  Direct post-AEC PCM into Silero VAD; implement 200ms initial ignore window and 250ms sustained speech gate to abort active TTS (`SPOKE-04`)[cite: [10](#cite-10)].

### Exit Criteria
*   User can interrupt the assistant naturally while speech plays over the phone speaker at 80% volume without feedback loops[cite: [10](#cite-10)].

---

## Sprint 7: Workload Scheduler & Cooperative Preemption
*   **Status:** QUEUED
*   **Target Requirements:** `ENG-04`[cite: [10](#cite-10)]
*   **Effort Estimate:** 5 Days

### Tasks
1.  Implement `STREAMING_REALTIME`, `INTERACTIVE_UI`, and `BATCH_BACKGROUND` priorities in `LifecycleManager` (`ENG-04`)[cite: [10](#cite-10)].
2.  Time-slice heavy LLM matrix multiplications into ~4 token blocks, yielding ~20ms computation intervals for real-time STT frame draining (`ENG-04`)[cite: [10](#cite-10)].
3.  Pin streaming STT to high-efficiency CPU cores (ARM NEON) when non-preemptible NPU jobs occupy the accelerator (`ENG-04`)[cite: [10](#cite-10)].

### Exit Criteria
*   Microphone audio frames experience zero frame drop or buffer overflow while background text generation runs at peak capacity[cite: [10](#cite-10)].

---

## Sprint 8: MediaTek APU & Benchmark Suite
*   **Status:** QUEUED
*   **Target Requirements:** `ENG-02`, `ENG-13`, `AST-05`[cite: [5](#cite-5), [10](#cite-10)]
*   **Effort Estimate:** 6 Days

### Tasks
1.  Implement dedicated MediaTek NeuroPilot runtime plugin targeting Dimensity APUs (`ENG-02`)[cite: [10](#cite-10)].
2.  Construct multi-model benchmark test harness in BindX Manager measuring tok/s, TTFT, and RAM consumption (`ENG-13`)[cite: [10](#cite-10)].
3.  Add hardware-asset catalog filtering chips (`NPU Ready` vs `GGUF`) with pre-download SoC recommendations (`AST-05`)[cite: [5](#cite-5)].

### Exit Criteria
*   Automated benchmark report outputs comparative tok/s and TTFT metrics across CPU, GPU, and NPU targets[cite: [10](#cite-10)].

---

## Sprint 9: Agentic Action Harness
*   **Status:** QUEUED
*   **Target Requirements:** `ACT-01`, `ACT-02`, `ACT-03`, `ACT-04`[cite: [2](#cite-2), [10](#cite-10)]
*   **Effort Estimate:** 10 Days

### Tasks
1.  Scaffold isolated `:ai-action-harness` APK (`org.bindx.harness`) (`ACT-01`)[cite: [2](#cite-2), [10](#cite-10)].
2.  Implement `SYSTEM_ALERT_WINDOW` floating HUD with interactive kill switch and confirmation cards (`ACT-02`)[cite: [10](#cite-10)].
3.  Ingest screen semantics via `VoiceInteractionSession` and `AccessibilityNodeInfo` (`ACT-03`)[cite: [10](#cite-10)].
4.  Implement gesture injection via `AccessibilityService.dispatchGesture()` and local Shizuku wireless ADB (`ACT-04`)[cite: [10](#cite-10)].

### Exit Criteria
*   Harness executes multi-step on-screen navigation actions from parsed model instructions with instant kill-switch reliability[cite: [10](#cite-10)].

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../IN_PROGRESS.md`](../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`spec/SPEC_MAIN.md`](spec/SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`spec/SPEC_SEC.md`](spec/SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`TESTING.md`](TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../TODO-new.md`](../TODO-new.md) | Engineering Task Queue & Implementation Priorities |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`DEVICE_DEPLOY.md`](DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`MODEL_GUIDE.md`](MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`spec/SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07`](spec/SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`DEVICE_DEPLOY.md#5-github-releases-distribution-workflows`](DEVICE_DEPLOY.md#5-github-releases-distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`ROADMAP.md`](ROADMAP.md) | Engineering Backlog & Phased Milestone History |
