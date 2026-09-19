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

### 1. Security & Authentication Test Cases (`SEC`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-SEC-001`** | Manifest Audit | Confirm zero internet permissions in daemon. | Parse packaged APK: `aapt dump permissions bindx-service.apk`. Assert `android.permission.INTERNET` is completely absent. |
| **`TC-SEC-002`** | App Authenticator | Reject callers with invalid or forged signatures. | Mock `Binder.getCallingUid()` with an untrusted certificate; assert `SecurityException` thrown and recorded in audit log. |
| **`TC-SEC-003`** | Consent Escalation | Verify dynamic prompts on new modality access. | Trigger image generation from an app authorized only for text; assert consent modal triggers and blocks IPC until approved. |
| **`TC-SEC-004`** | Cloud Bridge Perm | Ensure signature isolation on cloud gateway. | Attempt to bind to `CloudGatewayService` from a differently signed APK; assert bind rejection. |
| **`TC-SEC-005`** | Modality Defaults | Verify grant-all vs ask-each modality toggle. | Toggle `consent_default_grant_all`; assert consent sheet defaults all modalities to checked or unchecked accordingly. |

---

### 2. IPC Transport Test Cases (`IPC`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-IPC-001`** | Control AIDL | Validate state handshakes complete under 5ms. | Ping `BindXService` with `getSystemCapabilityManifest()`; verify execution latency < 5ms and return payload < 1 KB. |
| **`TC-IPC-002`** | POSIX Pipe | Stream > 2MB tokens without IPC buffer faults. | Push a synthetic 50,000-token payload via `ParcelFileDescriptor.createPipe()`; assert zero `TransactionTooLargeException`. |
| **`TC-IPC-003`** | SharedMemory | Zero-copy transfer of 4K bitmap buffers. | Map a 3840x2160 frame into `SharedMemory` with `PROT_READ`; assert read access in native service without heap allocation. |
| **`TC-IPC-004`** | Audio Chunks | Low-jitter 16 kHz PCM chunk streaming. | Stream 500ms sliding PCM buffers via `IAudioStreamCallback`; assert packet jitter < 15ms across 100 consecutive turns. |

---

### 3. Native Engine & Hardware Alignment Test Cases (`ENG`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-ENG-001`** | `mmap` Loader | Validate zero-copy virtual memory mapping. | Ingest 3.8GB GGUF model; verify resident set size (RSS) does not increase by full file size. |
| **`TC-ENG-002`** | Hardware Accel | Validate LiteRT GPU and QNN NPU routing. | Execute test broadcasts for `PREFER_GPU` and `PREFER_NPU`; verify `libOpenCL.so` loaded on Adreno and `libQnnHtp.so` on Hexagon. |
| **`TC-ENG-003`** | Streaming STT | Verify partial transcription token latency. | Stream live audio into Sherpa-ONNX Zipformer; assert partial tokens emit to voice HUD within 250ms of speech onset. |
| **`TC-ENG-004`** | Memory Stager | RAM ceiling preservation during modality switch. | Trigger BK-SDM diffusion while LLM resident; verify LLM context evicts and peak RSS stays below 2.5 GB. |
| **`TC-ENG-005`** | BK-SDM Diffusion | Generate Base64 data URIs over AIDL stream. | Dispatch text prompt to BK-SDM-Tiny LCM; verify progressive step tokens (`🎨 Step 1/4`) and valid Base64 image delivery. |
| **`TC-ENG-006`** | Piper TTS Audio | Validate warm session and sidecar deserialization. | Synthesize sentence via SAF; verify phoneme map loaded, warm session eliminates pause, and audio length matches speech. |
| **`TC-ENG-007`** | Idle Eviction | Purge native models after 60s inactivity. | Complete inference turn; assert model unloads and memory is reclaimed at $T + 60,000$ms (`model_idle_timeout_ms`). |
| **`TC-ENG-008`** | 16KB Alignment | Verify Android 15 / S25 ELF compliance. | Run `llvm-readelf -l *.so`; verify all `LOAD` segments report `Align == 0x4000`. Run `zipalign -c -P 16 -v 4 app.apk`. |
| **`TC-ENG-009`** | Wake Lock | Ensure inference survives screen sleep. | Initiate 500-token generation; force device display sleep via ADB; assert execution completes without CEM suspension. |
| **`TC-ENG-010`** | Vector Embeddings| Validate local semantic search embeddings. | Pass text to `bge-micro` / `all-MiniLM-L6-v2`; verify 384-dimensional dense float vector output within 50ms. |
| **`TC-ENG-011`** | Guard Watchdog | Throttle runaway inference loops. | Trigger continuous generation loop; assert thermal/battery watchdog asserts throttle after threshold exceeded. |
| **`TC-ENG-012`** | Vision Projector | Validate visual token evaluation (`mmproj`). | Pass camera frame and text prompt to Gemma 4 E2B `mmproj`; verify coherent multi-modal response tokens. |
| **`TC-ENG-013`** | Benchmark Harness| Execute serial comparative model benchmarks. | Run BindX Manager benchmark suite; verify serial load/unload, TTFT, tok/s, and peak RAM reports. |

---

### 4. Model Assets & Storage Test Cases (`AST`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-AST-001`** | SAF Rescan | Multi-directory dynamic discovery. | Add new external folder via SAF `ACTION_OPEN_DOCUMENT_TREE`; tap Rescan; assert newly placed GGUFs appear in catalog. |
| **`TC-AST-002`** | Sidecar Parser | JSON metadata deserialization into SQLite. | Place `.json` next to `.gguf`; assert `LocalModelEntity` parses tier, context window, engine, and modality chips. |
| **`TC-AST-003`** | ADB Ingestion | Automated starter suite acquisition. | Execute `install-and-run.bat [15]`; verify verified models and sidecars deployed to `/sdcard/Android/data/...`. |
| **`TC-AST-004`** | Recipe Onboarding| SDK declarative `AiRecipe` fulfillment. | Call `HubClient.ensureReady(recipe)` when model missing; verify `FULFILL_RECIPE` sheet opens and returns `RESULT_OK`. |
| **`TC-AST-005`** | Model Governance | Explicit model filtering and per-app toggles. | Dispatch `ModelAssigned` request; disable model in Settings; verify disabled model is rejected and never auto-assigned. |
| **`TC-AST-006`** | System Prompts | Layered system prompt override precedence. | Inject per-app and per-model system prompts; verify prompt composer applies: spoke > per-app > per-model > engine. |

---

### 5. Spoke UX & Observability Test Cases (`SPK`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-SPK-001`** | Branching Tree | Non-destructive conversational edits. | Edit turn index 3 of 10; assert sibling node created, `< 2 / 2 >` switcher rendered, original turns 4–10 intact. |
| **`TC-SPK-002`** | Context Anchor | Context compression trigger at > 70% capacity.| Inject synthetic history exceeding 70% window; trigger compression; assert `Context Memory Anchor` reclaims 80%+ space. |
| **`TC-SPK-003`** | Inspector Audit | Regex parsing of audio hints & speak controls. | Inject audit hint with whitespace (`file: ...`); verify UI extracts path and speak controls remain permanently visible. |
| **`TC-SPK-004`** | AEC Barge-In | Voice interruption halts playback without echo. | Play 80dB TTS output through speaker; utter user speech into mic; assert TTS terminates and state switches to listening. |
| **`TC-SPK-005`** | Session Lineage | Multi-turn parent/branch tracking across AIDL. | Create sub-branch in Spoke Chat; verify parent session ID and branch ID propagated to Room audit records. |
| **`TC-SPK-006`** | Client-Side VAD | Silence suppression before Binder transmission. | Stream mic audio with 3s pauses; assert client Silero VAD drops silence frames, reducing IPC bandwidth > 60%. |
| **`TC-SPK-007`** | Voice Action HUD| Attach camera capture during voice mode. | Trigger camera intent from live voice overlay; capture image; assert session stays alive and image attached to context. |
| **`TC-SPK-008`** | Analytics UX | Scheduled audit and media purge. | Set retention window to 7 days; advance clock; verify expired `tts_audio/` WAVs deleted while aggregate stats persist. |

---

### 6. Action Harness Test Cases (`ACT`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-ACT-001`** | Harness Sandbox | Isolate high-privilege accessibility permissions.| Audit `:bindx-service` and `:bindx-ui` manifests; assert zero accessibility permissions. Verify permissions exist only in `:ai-action-harness`. |
| **`TC-ACT-002`** | Floating HUD Pill| Floating HUD state transitions and kill switch.| Display `SYSTEM_ALERT_WINDOW` pill; cycle OBSERVING/THINKING/CONFIRMING/EXECUTING; tap HUD; assert gesture aborts. |
| **`TC-ACT-003`** | Screen Ingestion | Structured node extraction via Assistant API. | Trigger screen capture via `VoiceInteractionSession`; verify structured hierarchy extracted without raw video recording. |
| **`TC-ACT-004`** | Gesture Drivers | Tap and swipe simulation via Shizuku / ADB. | Dispatch `input tap 500 500` via Shizuku wireless ADB; verify click event registered on target UI element. |

---

### 7. Infrastructure & Hygiene Test Cases (`INF`)

| Test ID | Function / Area | Verification Objective | Method / Assertions |
| :--- | :--- | :--- | :--- |
| **`TC-INF-001`** | CI Distribution | Rolling Alpha and versioned Stable releases. | Trigger GitHub Actions release workflow; verify Alpha cuts `bindx-service` and `sample-spoke-chat` with shared keystore. |
| **`TC-INF-002`** | Identifier Scrub| Purge legacy `ai_hub` keys and packages. | Grep codebase for `ai_hub`; assert legacy SharedPreferences keys and package names are migrated to `bindx`. |

---

## 3. Automated Test Execution Commands (ADB Broadcasts)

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
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Adreno 830 GPU (`libOpenCL.so`) | **40–45 tok/s** | ~23 ms / token |
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Multi-core ARM CPU | **30–35 tok/s** | ~31 ms / token |
| **LiteRtLlmEngine** | `gemma-4-E2B-it.litertlm` | Hexagon NPU (compiler plugin) | **15.5 tok/s** | ~64 ms / token |
| **LlamaEngine** | `qwen2.5-0.5b-instruct-q4_k_m.gguf` | ARM NEON CPU | **80–85 tok/s** | ~12 ms / token |
| **LlamaEngine** | `Bonsai-1.7B-Q1_0.gguf` | ARM NEON CPU | **40–45 tok/s** | ~23 ms / token |
| **LlamaEngine** | `gemma-4-E2B_q4_0-it.gguf` | ARM NEON CPU | **28–35 tok/s** | ~30 ms / token |
| **PiperTtsEngine** | `en_US-ryan-medium.onnx` | ARM CPU (ONNX Runtime) | Real-time factor < 0.15 | Mid-gen streaming |
| **WhisperEngine** | `whisper-tiny.en.bin` | ARM CPU (NEON) | Batch transcription | < 1.2s per 5s audio |

---

## 5. Missing Models & Future Testing Gaps

To achieve complete automated test coverage across all mobile hardware pipelines, the following model assets are scheduled for acquisition and integration:

1.  **Ahead-of-Time (AOT) Qualcomm NPU `.litertlm` Bundle:**
    *   *Description:* A Gemma 2B/4B bundle compiled with the Qualcomm QNN converter containing embedded `TF_LITE_AUX`.
    *   *Purpose:* Benchmarks peak native Qualcomm Hexagon HTP performance vs. Adreno GPU OpenCL.
2.  **Unified Single-File QNN Context Binary (`.serialized.bin`):**
    *   *Description:* Standalone QNN 2.22 HTP v79 context graph (replacing fragmented 4-part Genie weights).
    *   *Purpose:* Validates direct `QnnEngine` execution without intermediary runtime layers.
3.  **Vision / Multimodal Model (VLM):**
    *   *Description:* SmolVLM or Moondream ONNX/LiteRT projector model (`mmproj`).
    *   *Purpose:* Exercises camera frame decoding + interleaved token generation in multi-modal pipelines.