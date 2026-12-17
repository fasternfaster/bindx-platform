# BindX Master Architecture Specification (`SPEC_MAIN.md`)

## 1. Architectural Mission & Core Topology
BindX enables zero-cloud on-device neural inference across Android applications while enforcing strict isolation boundaries[cite: [2](#cite-2), [3](#cite-3)]. Computation and external networking are quarantined into distinct application packages to ensure that raw user prompts, audio recordings, camera frames, and document vectors cannot physically reach the network[cite: [2](#cite-2), [3](#cite-3)]:

*   **Runtime Daemon (`org.bindx.runtime` / `:bindx-service`):** Contains zero network permissions (`android.permission.INTERNET` omitted)[cite: [2](#cite-2), [3](#cite-3)]. Executes native inference (`llama.cpp`, Sherpa-ONNX, Piper, QNN, LiteRT). Image diffusion executes on Hexagon NPU via QNN (`IMG-01`)[cite: [1](#cite-1), [2](#cite-2), [7](#cite-7), [10](#cite-10)].
*   **Manager UI (`org.bindx.manager` / `:bindx-ui`):** Possesses internet access to download weights from Hugging Face and manage cloud fallback credentials[cite: [2](#cite-2), [10](#cite-10)]. Communicates with the daemon exclusively via signature-level AIDL[cite: [2](#cite-2), [3](#cite-3)].
*   **Action Harness (`org.bindx.harness` / `:ai-action-harness`):** Quarantines elevated capabilities (`BIND_ACCESSIBILITY_SERVICE`, `SYSTEM_ALERT_WINDOW`, `PROJECT_MEDIA`) to insulate core apps from store policy friction[cite: [2](#cite-2), [10](#cite-10)].
*   **Spoke Applications (`dev.bindx:client`):** Third-party client apps connecting via standard IPC AIDL[cite: [2](#cite-2)].

```
┌────────────────────────────────────────────────────────────────────────┐
│                          Third-Party Spoke Apps                        │
│                   (Dependency: dev.bindx:client:1.0.0)                 │
└───────────────────────────────────┬────────────────────────────────────┘
│ 1. AIDL (High-Speed Binder IPC)
▼
┌────────────────────────────────────────────────────────────────────────┐
│                        App 1: BindX Service (Daemon)                   │
│                      Package: org.bindx.runtime                        │
│                    Manifest: ZERO INTERNET PERMISSION                  │
│                                                                        │
│ • Local Gatekeeper & App Consent Engine (SEC-01..03)                   │
│ • 4-Lane IPC Transport (Control, Text Pipes, Ashmem, Audio) (IPC-01..04)│
│ • Native Inference Engines (llama, Sherpa, Piper, SD, QNN) (ENG-01..06)│
│ • Additive RAM Residency, Eviction & Schedulers (RT-01, ENG-07)       │
│ • Storage Access Framework (SAF) & Metadata Parser (AST-01, AST-02)    │
└──────────────┬──────────────────────────────────────────┬──────────────┘
│ 2. Protected Signature AIDL Bridge       │ 3. Secure Action IPC
▼                                          ▼
┌──────────────────────────────┐        ┌────────────────────────────────┐
│ App 2: BindX Manager (UI)    │        │ App 3: Agentic Action Harness  │
│ Package: org.bindx.manager   │        │ Package: org.bindx.harness     │
│ Manifest: HAS INTERNET       │        │ Manifest: ACCESSIBILITY / ADB  │
│                              │        │                                │
│ • Model Catalog & Downloader │        │ • Floating Overlay Pill (Alert)│
│ • Keystore API Vault         │        │ • Accessibility Tree Parser    │
│ • Web API Gateway (SEC-04)   │        │ • MediaProjection Screenshot   │
│ • Recipe Setup (AST-04)      │        │ • Shizuku / Gesture Injection  │
└──────────────────────────────┘        └────────────────────────────────┘

[cite: [2](#cite-2), [3](#cite-3), [10](#cite-10)]
```

> **Diagram Alt-Text:**  
> A three-app modular topology on Android. Third-party spoke applications communicate across Binder IPC to App 1 (`org.bindx.runtime`), the system daemon lacking internet permissions. App 1 performs local inference across native runtimes and coordinates with App 2 (`org.bindx.manager`) via signature-only AIDL for network model downloads. App 1 coordinates with App 3 (`org.bindx.harness`) for privileged OS automation (Accessibility and MediaProjection).

---

## 2. Specification Directory Structure
The architecture is formally organized into 12 modular domain specifications and 3 companion operational guides:

| Domain | Specification Document | Core Focus Areas |
| :--- | :--- | :--- |
| **Security & Isolation** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet kernel sandbox, cryptographic auth, dynamic modality consent, cloud bridge, Google Play safeguards. |
| **IPC Transport** | [`SPEC_IPC.md`](SPEC_IPC.md) | 1MB Binder ceiling bypass, POSIX pipes, SharedMemory ashmem frames, sliding audio chunks. |
| **Native Execution** | [`SPEC_ENG.md`](SPEC_ENG.md) | llama.cpp, LiteRT OpenCL, QNN DSP, Additive RAM formula, streaming memory budgets, 16KB alignment. |
| **Runtime Process & Scheduling** | [`SPEC_RUNTIME.md`](SPEC_RUNTIME.md) | Private inference worker process, priority scheduler & preemption, wake locks, watchdog throttling. |
| **Model Assets** | [`SPEC_AST.md`](SPEC_AST.md) | SAF indexing, JSON sidecars, curated suite, declarative recipes & onboarding, structured model filtering, system prompt overrides. |
| **Neural Speech Synthesis** | [`SPEC_TTS.md`](SPEC_TTS.md) | Piper ONNX runtime, streaming sentence budget, OOV linguistic safeguards, G2P phonotactics, configurable voice personas (Casual, Dev, Accessibility). |
| **Speech-to-Text Recognition** | [`SPEC_STT.md`](SPEC_STT.md) | On-device streaming Sherpa-ONNX (Zipformer/RNN-T), pack contracts, latency budgets, batch scrubber, tokenizer constraints. |
| **Full-Duplex Voice Loop** | [`SPEC_VOICE.md`](SPEC_VOICE.md) | Client `:audio-duplex` HAL pairing, hardware/software AEC, Silero VAD barge-in gating, turn state machine, waveform canvas. |
| **Conversation Inspector** | [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md) | 3-Level audit hierarchy (App Rollup, Session Browser, Turn Audit), performance profiling, markdown parity, retention lifecycle. |
| **Image Generation** | [`SPEC_IMAGE.md`](SPEC_IMAGE.md) | On-device Hexagon NPU QNN diffusion, memory staging & unload discipline, `/image` slash commands, PNG delivery. |
| **Vision Understanding** | [`SPEC_VISION.md`](SPEC_VISION.md) | Multimodal vision projectors (`mmproj`), Lane 3 SharedMemory frame streaming, linked vs decoupled tool routing, session image cache. |
| **Spoke Chat UX** | [`SPEC_SPOKE.md`](SPEC_SPOKE.md) | Non-linear tree branching, markdown/LaTeX math formatting, context anchors & speedometer, document reader skills, pipeline panel. |
| **Action Harness** | [`SPEC_ACT.md`](SPEC_ACT.md) | Quarantined accessibility module, floating HUD kill switch, screen ingestion, Shizuku ADB. |
| **Infrastructure & Hygiene** | [`SPEC_INFRA.md`](SPEC_INFRA.md) | Build, CI & sideload workflows, submodule governance, toolchain decoupling, Spotless/ktlint, KDoc, dead code, coverage, PMD CPD. |
| **Deployment & Sideloading** | [`DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical device deployment, 16 KB ELF alignment verification, shared debug signing, ADB model staging, troubleshooting. |
| **Model Acquisition** | [`MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Direct 1-click mobile starter pack downloads, installation methods A-D, sidecar JSON schemas. |
| **Image Generation Plan** | [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md) | ORT-QNN and `stable-diffusion.cpp` image engines, model roster, stage unload, and phased proof. |

---

## 2.1 Implementation & Verification Status Legend

BindX platform documentation uses Shields.io status badges to provide instant visibility into implementation state, verification maturity, and active architectural debt across specifications and traceability matrices.

### Badge Taxonomy & Governance Rules

| Badge | Type | Meaning in Platform | Governance Rule & Definition |
| :--- | :---: | :--- | :--- |
| [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md) | State | Fully Verified Runtime | Feature is fully implemented, verified via automated CI or physical device testing, and active in the platform runtime. |
| [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md) | State | Active Refactor / Partial | Actively under development, **OR active on-device via an interim/compromised workaround**. If user-facing functionality is working on-device through an ad-hoc hack (e.g. text token scraping in `INSP-04`), it **MUST NOT be labeled `Future`**. It is classified as `In Progress` undergoing active architectural refactor, paired with an `Arch Divergence` link to [`SPEC_GAP.md`](SPEC_GAP.md). |
| [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md) | State | Planned Greenfield | Feature has zero execution code in the platform runtime. (May carry preemptive spec debt under [`SPEC_GAP.md`](SPEC_GAP.md) if the target specification carries design anti-patterns). |
| [![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md) | State | Regression / Failure | Previously functional capability that is failing recent automated tests or on-device verification. Requires priority remediation. |
| [![](https://img.shields.io/badge/-CI%20Suite-2ea44f)](../TESTING.md) | Verification | Automated CI Suite | Tested on every commit via automated unit/integration suites (`JVM unit test` or automated Android test). |
| [![](https://img.shields.io/badge/-Manual%20Test-e3b341)](../TESTING.md) | Verification | Device Manual Proof | Verified manually on real physical hardware or Android emulator with documented test receipts. |
| [![](https://img.shields.io/badge/-Unverified-cf222e)](../TESTING.md) | Verification | Unverified | Not yet verified on physical hardware or lacking automated test coverage. |
| [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md) | Architecture | Target Spec Divergence | Direct link to the architectural debt entry in [`SPEC_GAP.md`](SPEC_GAP.md), documenting the divergence between the current implementation and ideal architecture, why it is compromised, and the remediation roadmap. |

> **Strict Documentation Boundary Rule:**  
> 1. All domain specifications (`SPEC_*.md`) contain strictly the **IDEAL target architecture**. They describe how interfaces, data structures, and protocols *should* behave and never restate compromised interim workarounds.  
> 2. All architectural gaps, compromises, interim regex string hacks, and phased refactoring plans live exclusively in [`SPEC_GAP.md`](SPEC_GAP.md).  
> 3. Requirements with running code on-device must be labeled `In Progress` (never `Future`) in [`TRACE.md`](../TRACE.md).  
> 4. Shields.io status badges next to requirement headings throughout SPEC documents are automatically synchronized from [`TRACE.md`](../TRACE.md) by `scripts/sync_trace_badges.py`. Do not manually update badge images in SPEC files; update `TRACE.md` instead.

---

## 3. Master Requirement Registry

> **N-Level Hierarchical Convention:** Requirements follow an extensible tree structure (`DOMAIN-NN` root -> `DOMAIN-NN.X` subsystem -> `DOMAIN-NN.X.Y` leaf component). Full granular implementation status, verification tiers, and test references for all sub-requirements are tracked in [`TRACE.md`](../TRACE.md).

### Domain: Security & Isolation (`SEC`)
*   [`SEC-01`](SPEC_SEC.md#req-sec-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-01): Zero-Internet Daemon Boundary (manifest exclusion of `INTERNET`, kernel-enforced socket block)[cite: [2](#cite-2), [3](#cite-3)].
*   [`SEC-02`](SPEC_SEC.md#req-sec-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-02): Cryptographic Calling App Verification (`Binder.getCallingUid()` and SHA-256 certificate validation)[cite: [3](#cite-3)].
*   [`SEC-03`](SPEC_SEC.md#req-sec-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-03): Dynamic Modality Consent Escalation (full-width bottom-sheet dialog; Session, 24h, or Always grants; per-app revocation)[cite: [2](#cite-2), [10](#cite-10)].
*   [`SEC-04`](SPEC_SEC.md#req-sec-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04): Signature Web API Gateway Bridge (`org.bindx.manager.permission.BIND_CLOUD`, per-app Web API Access filter on by default, privacy badging). Web adapters (`SEC-04.1` Gemini, `SEC-04.2` OpenAI-compatible, `SEC-04.3` OpenAI Responses, `SEC-04.4` Anthropic Messages, `https://` required outside local LAN) run in the manager. The daemon still has no `INTERNET` permission[cite: [3](#cite-3), [10](#cite-10)].
*   [`SEC-05`](SPEC_SEC.md#req-sec-05) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-05): Hub Modality Permission Defaults (Settings toggle for grant-all vs ask-each modality)[cite: [5](#cite-5)].
*   [`SEC-06`](SPEC_SEC.md#req-sec-06) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-06): Install-Time Opt-In Anonymous Telemetry & Hardened Model Manager Bridge (anonymized device/model performance metrics and crash logs; zero prompt/response leakage; strictly sent via Model Manager; zero internet in daemon).
*   [`SEC-07`](SPEC_SEC.md#req-sec-07) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07): SDK-Owned Permission Revoke & Re-Ask Across Modalities (SDK detects had-granted-then-revoked, re-ask popup, fail-stop so never stuck Transcribing/Generating; apps degrade via regular SDK callback only; first-launch onboarding not SDK-owned)[cite: [5](#cite-5)].
*   [`SEC-08`](SPEC_SEC.md#req-sec-08) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08): Local & LAN OpenAI-Compatible API Server (`llama-router` gateway hosted in `org.bindx.manager` FGS preserving `SEC-01` zero-internet daemon boundary; loopback & LAN with HTTPS/TLS, named clients with Keystore-encrypted viewable/copyable API keys + BindX consent, `chat/completions`, `responses`, `audio/transcriptions`, `audio/speech`, `images/generations`, opt-in audit-only Web API proxy, and self-loopback detection).

### Domain: IPC Transport Lanes (`IPC`)
*   [`IPC-01`](SPEC_IPC.md#req-ipc-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01): Control Lane Synchronous AIDL (< 1 KB payloads, state queries, cancellation)[cite: [2](#cite-2)].
*   [`IPC-02`](SPEC_IPC.md#req-ipc-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02): Text Streaming Lane via POSIX Pipes. Prompts of at least 800 KB use `promptPipe`. Token callbacks flush alone, or in a 25 ms / 4-token batch while tokens arrive inside that window[cite: [2](#cite-2), [10](#cite-10)].
*   [`IPC-03`](SPEC_IPC.md#req-ipc-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03): Vision Frame Lane via SharedMemory (`android.os.SharedMemory`, `PROT_READ`, one direct buffer per image on `InferenceRequest.frameMemories`, a `List<SharedMemory>`; canonically specified in [`SPEC_VISION.md`](SPEC_VISION.md))[cite: [2](#cite-2), [10](#cite-10)].
*   [`IPC-04`](SPEC_IPC.md#req-ipc-04) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04): Audio Chunk Lane (`IAudioStreamCallback`, 500ms sliding 16 kHz 16-bit mono PCM buffers)[cite: [2](#cite-2), [10](#cite-10)].

### Domain: Native Engine & Lifecycle (`ENG`)
*   [`ENG-01`](SPEC_ENG.md#req-eng-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-01): Direct Virtual Memory Mapping (`mmap(MAP_PRIVATE)` from uncompressed GGUF file descriptors)[cite: [2](#cite-2), [10](#cite-10)].
*   [`ENG-02`](SPEC_ENG.md#req-eng-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-02): Hardware Acceleration Backends (LiteRT OpenCL on Adreno 830, Qualcomm QNN FastRPC discovery, MediaTek NeuroPilot)[cite: [10](#cite-10)].
*   [`ENG-07`](SPEC_ENG.md#req-eng-07) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07): Additive Model Residency & 60s Idle Eviction (warm LLM + Piper co-residency; 60s idle timeout clamped 30-120s; fail-loud OrtSession invalidation on OOM; no mid-generation LLM eviction)[cite: [6](#cite-6), [8](#cite-8)].
*   [`ENG-08`](SPEC_ENG.md#req-eng-08) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-08): Android 15+ 16 KB Page Alignment (`-Wl,-z,max-page-size=16384` for `0x4000` LOAD align, `useLegacyPackaging = false`, CMake `GGML_OPENMP OFF` avoiding 4KB `libomp.so`)[cite: [6](#cite-6)].
*   [`ENG-10`](SPEC_ENG.md#req-eng-10) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-10): Vector Embeddings Axis (`all-MiniLM-L6-v2`, `bge-micro` for local semantic search)[cite: [10](#cite-10)].
*   [`ENG-13`](SPEC_ENG.md#req-eng-13) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-13): Multi-Model Benchmark Harness (Manager comparative testing for tok/s, TTFT, series load/unload, blind tests)[cite: [10](#cite-10)].
*   [`ENG-14`](SPEC_ENG.md#req-eng-14) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-14): System 1 Decision Runtime. Local Apache-2.0 Laya encoder. Modality `SYSTEM_1` returns a choice, a score, or a calibrated yes/no, not chat tokens.
*   [`ENG-16`](SPEC_ENG.md#req-eng-16) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-16): Model Tuning: Acceleration Cards & Sampling Controls.

### Domain: Runtime Process & Scheduling (`RT`)
*   [`RT-01`](SPEC_RUNTIME.md#req-rt-01) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-01): Workload Priority Scheduler & Preemption (Tiers: `STREAMING_REALTIME` > `INTERACTIVE_UI` > `BATCH_BACKGROUND`; cooperative 4-token preemption; CPU NEON pinning)[cite: [10](#cite-10)].
*   [`RT-02`](SPEC_RUNTIME.md#req-rt-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-02): Background Inference Protection (`PARTIAL_WAKE_LOCK` `bindx:inference_wakelock` preventing CEM freezer traps)[cite: [10](#cite-10)].
*   [`RT-03`](SPEC_RUNTIME.md#req-rt-03) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-03): Quota, Thermal & Battery Guard Watchdog (background throttler alerting on continuous inference loops)[cite: [10](#cite-10)].
*   [`RT-04`](SPEC_RUNTIME.md#req-rt-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04): Private inference worker process `:inference_worker`. The daemon keeps auth, audit, and public AIDL. The worker runs the native engines, writes Lane 2, and maps Lane 3. Worker death is error 510 and leaves the daemon binding up.

### Domain: Speech-to-Text Recognition (`STT`)
*   [`STT-01`](SPEC_STT.md#req-stt-01) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-stt-01): Acoustic Tokenization Standards & Linguistic Normalization (Vocabulary mapping, blank token decoding, Inverse Text Normalization, OOV subword decomposition).
*   [`STT-02`](SPEC_STT.md#req-stt-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02): Streaming Speech-to-Text (Sherpa-ONNX Zipformer / RNN-T, <250ms partial latency; batch Whisper deprecated for live voice)[cite: [1](#cite-1), [10](#cite-10)].
*   [`STT-03`](SPEC_STT.md#req-stt-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-03): Speech Input UX.
*   [`STT-04`](SPEC_STT.md#req-stt-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-04): LFM3 streaming speech-in spike. A written finding on partial transcripts from LFM3-Audio and LFM3-Omni. Building on it is STT-05.
*   [`STT-05`](SPEC_STT.md#req-stt-05) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-05): Live speech-in from a model that also chats. Partial transcripts on the Lane 4 engine slot, capability declared by the pack, one model per install instead of a second STT pack.

### Domain: Neural Speech Synthesis (`TTS`)
*   [`TTS-01`](SPEC_TTS.md#req-tts-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-01): Out-of-Vocabulary (OOV) Non-Dictionary Token Invariants & Safeguards (Hardcoded deterministic engine invariants for linguistic integrity).
*   [`TTS-02`](SPEC_TTS.md#req-tts-02) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-tts-02): Contextual Pronunciation User Preferences & Presets (Configurable settings flags and preset profiles for Casual, Developer, and Accessibility listeners).
*   [`TTS-03`](SPEC_TTS.md#req-tts-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-03): Offline Neural Speech Synthesis (Piper ONNX runtime, raw G2P prosody, warm OrtSession, sentence streaming)[cite: [6](#cite-6), [7](#cite-7), [10](#cite-10)].
*   [`TTS-04`](SPEC_TTS.md#req-tts-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-04): Mid-Gen Streaming TTS Budget (`OVERLAP`/`SERIAL`/`DEGRADED`).
*   [`TTS-05`](SPEC_TTS.md#req-tts-05) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-05): Standalone Text-to-Speech Normalization Library Architecture (Evaluation of modularizing offline speech sanitization, LaTeX math, and G2P preparation into an independent open-source Android library).
*   [`TTS-06`](SPEC_TTS.md#req-tts-06) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-tts-06): Flow-Matching Neural Speech Synthesis (Phonon / Pocket-TTS class engine family beside Piper: multi-graph model pack, state residency across sentence chunks, voice/prompt asset contract, per-engine backend and perf target).
*   [`TTS-07`](SPEC_TTS.md#req-tts-07) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-tts-07): Speech Engine Linguistic Class Stress Benchmark (measurement contract only: golden class corpus scored in `raw` mode, shared canonical normalizer feeding the text-layer golden diff and per-class ASR round-trip WER, per-engine scorecard cells, and the listening pass).

### Domain: On-Device Image Generation (`IMG`)
*   [`IMG-01`](SPEC_IMAGE.md#req-img-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01): On-Device Image Diffusion. Multi-graph pipeline executing on Qualcomm Snapdragon 8 Elite Hexagon v79 NPU via QNN (`text_encoder.bin`, `unet.bin`, `vae.bin`). Verified on Galaxy S25 Ultra via `TC-ENG-005` (latency 4.4s, peak RSS 1220 MB < 2.5 GB ceiling). Delivers valid PNG markdown data URI over AIDL token callback (canonically specified in [`SPEC_IMAGE.md`](SPEC_IMAGE.md))[cite: [10](#cite-10)].
*   [`IMG-02`](SPEC_IMAGE.md#req-img-02) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-img-02): Spoke Image Generation UX.

### Domain: Vision Understanding (`VIS`)
*   [`VIS-01`](SPEC_VISION.md#req-vis-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01): Multimodal Vision Projector Runtimes.
*   [`VIS-03`](SPEC_VISION.md#req-vis-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-03): Modality Pipeline Routing: Linked vs. Decoupled Tool Delegation.
*   [`VIS-04`](SPEC_VISION.md#req-vis-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-04): Session Image Memory & KV-Cache Prefill.
*   [`VIS-05`](SPEC_VISION.md#req-vis-05) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-05): Client Media Ingestion, Previews & Storage Invariants.

### Domain: Full-Duplex Voice Session (`VOICE`)
*   [`VOICE-01`](SPEC_VOICE.md#req-voice-01) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-01): Physical Audio I/O & Session Pairing Protocol.
*   [`VOICE-02`](SPEC_VOICE.md#req-voice-02) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-02): Acoustic Echo Cancellation (AEC) & DSP Isolation.
*   [`VOICE-03`](SPEC_VOICE.md#req-voice-03) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-03): Barge-In Gating, VAD & Turn State Machine.
*   [`VOICE-04`](SPEC_VOICE.md#req-voice-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-04): Speech Chunk Queue Synchronization & Multi-Lingual Pacing.
*   [`VOICE-05`](SPEC_VOICE.md#req-voice-05) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-05): Live Voice UI, Waveform & Exclusivity Rules.
*   [`VOICE-06`](SPEC_VOICE.md#req-voice-06) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-06): Edge Silence Suppression & Diarization.
*   [`VOICE-07`](SPEC_VOICE.md#req-voice-07) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-voice-07): End-to-End Neural Full-Duplex Audio Model Evaluation (Tyger runtime feasibility, weight conversion, and speech-to-speech mobile execution).

### Domain: Model Catalog & Asset Management (`AST`)
*   [`AST-01`](SPEC_AST.md#req-ast-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01): Storage Access Framework (SAF) Indexing (Internal app storage `file://` + external folder trees via `ACTION_OPEN_DOCUMENT_TREE`; dynamic rescan UX)[cite: [6](#cite-6), [7](#cite-7), [10](#cite-10)].
*   [`AST-02`](SPEC_AST.md#req-ast-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02): JSON Metadata Sidecars & Capability Manifest (stem-matched `.json` configs, SQLite indexing, `getSystemCapabilityManifest()` AIDL broadcast)[cite: [7](#cite-7), [10](#cite-10)].
*   [`AST-03`](SPEC_AST.md#req-ast-03) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03): Curated Mobile Starter Pack & Acquisition (<500MB verified suite, `install-and-run.bat` options `[14]` & `[15]`, Manager 1-tap download)[cite: [7](#cite-7), [10](#cite-10)].
*   [`AST-04`](SPEC_AST.md#req-ast-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04): Declarative Recipes & Seamless Onboarding (`AiRecipe` builder in SDK, `HubClient.ensureReady(recipe)`, `FULFILL_RECIPE` modal sheet, Google Play Install Referrer)[cite: [10](#cite-10)].
*   [`AST-05`](SPEC_AST.md#req-ast-05) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05): Structured Model Assignment & Filtering (`ModelAssigned` descriptors, no silent fallback, global/per-app model toggles, NPU Ready vs GGUF catalog chips with SoC recommendations)[cite: [5](#cite-5)].
*   [`AST-06`](SPEC_AST.md#req-ast-06) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-06): System Prompt Override Governance (per-model and per-spoke system prompt overrides with clear precedence)[cite: [10](#cite-10)].
*   [`AST-07`](SPEC_AST.md#req-ast-07) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-07): Central Community Metrics & Recommendation Cloud Service (anonymized performance analytics aggregation, model/app discovery recommendations, version update alerts, and predictive performance estimation).

### Domain: Spoke UX & Observability (`SPOKE`)
*   [`SPOKE-01`](SPEC_SPOKE.md#req-spoke-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01): Tree-Based Conversation Branching & Transcripts (`ConversationTree` non-linear forks, in-place edit preserving history, `< N / M >` switcher, multi-turn selectable transcripts with conversational copy attribution, session actions)[cite: [10](#cite-10)].
*   [`SPOKE-02`](SPEC_SPOKE.md#req-spoke-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02): Live UI & Context Memory Compression (sinusoidal RMS waveform, context speedometer, 1-tap compression into `Context Memory Anchor` node reclaiming 80%+ headroom, pure Kotlin syntax highlighter 18+ languages)[cite: [10](#cite-10)].
*   [`SPOKE-05`](SPEC_SPOKE.md#req-spoke-05) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-05): Session Lifecycle & Audit Lineage (session mint, continue, omit-id AIDL operations; parent/branch tracking on audit records)[cite: [5](#cite-5), [10](#cite-10)].
*   [`SPOKE-07`](SPEC_SPOKE.md#req-spoke-07) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07): Multimodal Voice HUD Action Hooks (camera capture and SAF document attachment directly from live voice overlay)[cite: [10](#cite-10)].
*   [`SPOKE-09`](SPEC_SPOKE.md#req-spoke-09) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09): Automatic Crash Logging (uncaught Java/Kotlin + native crashes for Runtime and Spoke Chat; local retain + optional export)[cite: [10](#cite-10)].
*   [`SPOKE-11`](SPEC_SPOKE.md#req-spoke-11) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-11): Context Window Management: Inference-Driven Compaction.
*   [`SPOKE-12`](SPEC_SPOKE.md#req-spoke-12) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-12): Thin scroll position indicator on vertical scroll panes and multi-line text fields. Display only. It sits in the trailing gutter and does not take touch.
*   [`SPOKE-13`](SPEC_SPOKE.md#req-spoke-13) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-13): Compact switch. One short track for every on/off control. Off is slate. On is the Inspector session-badge cyan. Visual only.
*   [`SPOKE-14`](SPEC_SPOKE.md#req-spoke-14) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-14): Load-ahead plan. Which packs Spoke asks the Hub to load, in what order, and when a reply outranks a warm-up. The load itself is IPC-01.10.
*   [`SPOKE-15`](SPEC_SPOKE.md#req-spoke-15) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-15): Toolbox indication when tools are enabled and the selected model cannot call tools. The tool icon on the card is [`AST-05.4.3`](SPEC_AST.md#req-ast-05-4-3).
*   [`SPOKE-16`](SPEC_SPOKE.md#req-spoke-16) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-16): Spoke skills on the tool loop. The guide explains Spoke Chat and BindX. The settings skill reads and writes Spoke Chat settings.
*   [`SPOKE-17`](SPEC_SPOKE.md#req-spoke-17) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-17): MCP server connections in Spoke Chat. The daemon does not open the socket. A Termux loopback script is the connection test.
*   [`SPOKE-18`](SPEC_SPOKE.md#req-spoke-18) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-18): Visual Web Page Viewing & Scrolling (`view_page`, `scroll_page`, `click_page`, `type_page`, `read_page`) for vision-capable Web API models.
*   [`SPOKE-19`](SPEC_SPOKE.md#req-spoke-19) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-19): Three-state endpoint-aware settings toggles (`off / on / local` on Chat tab, `off / on / api` on Tools tab) when Web API endpoints are available.
*   [`SPOKE-20`](SPEC_SPOKE.md#req-spoke-20) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-20): Tool token cost estimates, section `(i)` tooltips, and enabled-count badges on the Tools and Skills settings tabs.
*   [`SPOKE-21`](SPEC_SPOKE.md#req-spoke-21) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-21): Segmented context breakdown bar (blue tools/system, orange tool calls/responses, purple thinking, green user/assistant) with color legend tooltip in the Context Capacity modal.
*   [`SPOKE-22`](SPEC_SPOKE.md#req-spoke-22) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-22): System prompt hygiene keeping saved facts, tool/voice notes, and date context strictly inside the index-0 system prompt.
*   [`SPOKE-23`](SPEC_SPOKE.md#req-spoke-23) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-23): Auto-dismiss on-screen keyboard (IME) and clear focus on screen/modal transitions across Spoke Chat, BindX Manager, and BindX Runtime/Hub.
*   [`SPOKE-24`](SPEC_SPOKE.md#req-spoke-24) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-24): Cross-conversation search tool (`search_all_chats`) separate from `search_chat`.
*   [`SPOKE-25`](SPEC_SPOKE.md#req-spoke-25) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-25): Read-only phone-data tools (Contacts, Calendar), default off with per-read confirmation.
*   [`SPOKE-26`](SPEC_SPOKE.md#req-spoke-26) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-26): Chat backup and restore via SAF `.zip` archive (`Spoke_Chat_Backup_<YYYY-MM-DD>.zip`) in Settings → Chat.
*   [`SPOKE-27`](SPEC_SPOKE.md#req-spoke-27) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-27): Opt-in background generation (`FINISH_IN_BACKGROUND`) in Settings → Chat with completion and input-required notifications.
*   [`SPOKE-28`](SPEC_SPOKE.md#req-spoke-28) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28): Iterative single-file (`index.html`) interactive code canvas with file tools (`canvas_write`, `canvas_edit`, `canvas_read`, `canvas_search`, `canvas_snapshot`), per-turn working-draft versioning, permission-gated headless smoke verification, live drafting view, promoted bottom preview card with version/diff viewer and single-live-WebView policy, 1-tap "Open in Canvas", and opt-in auto-web preview setting.

### Domain: Multi-Level Conversation Inspector & Observability (`INSP`)
*   [`INSP-01`](SPEC_INSPECTOR.md#req-insp-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01): 3-Level Conversation Inspector (App Rollup -> Session Browser -> Turn Audit, `<think>` toggle, tokens/sec metrics, audio hint parsing skipping whitespace after `file:`, `recordSpokeAudit`). Audit capture is per app and off for an app authorized after [`INSP-01.4`](SPEC_INSPECTOR.md#req-insp-01-4)[cite: [6](#cite-6), [10](#cite-10)].
*   [`INSP-02`](SPEC_INSPECTOR.md#req-insp-02) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-insp-02): Advanced Inspector Analytics & Retention UX (date range filters, aggregate stats/graphs, audit export/import). Tool-call rows follow `audit_tool_retention_days` (default 1 day). Other audit rows follow `audit_retention_days` (default 14 days). `INSP-02.2` caches request files and pictures for that 14-day window and adds an Inspector preview link[cite: [10](#cite-10)].
*   [`INSP-04`](SPEC_INSPECTOR.md#req-insp-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-04): Latency Telemetry, TTFT & Performance Profiling.
*   [`INSP-05`](SPEC_INSPECTOR.md#req-insp-05) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-05): Transcript Selection, Speaker Attribution & Audio Replay.
*   [`INSP-06`](SPEC_INSPECTOR.md#req-insp-06) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-06): Image Generation Parameter Disclosure & Attachment Previews.

### Domain: Agentic Action Harness (`ACT`)
*   [`ACT-01`](SPEC_ACT.md#req-act-01) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-01): Quarantined Harness Architecture (`org.bindx.harness` isolated APK module, zero accessibility permissions in daemon/manager, signature AIDL bridge)[cite: [2](#cite-2), [10](#cite-10)].
*   [`ACT-02`](SPEC_ACT.md#req-act-02) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-02): Floating HUD Overlay & Physical Kill Switch (`SYSTEM_ALERT_WINDOW` pill displaying state machine OBSERVING/THINKING/CONFIRMING/EXECUTING, confirmation cards, instant touch kill switch)[cite: [10](#cite-10)].
*   [`ACT-03`](SPEC_ACT.md#req-act-03) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-03): Multi-Tier Screen State Ingestion (Primary: `VoiceInteractionSession` Assistant API structured nodes; Fallback: `AccessibilityNodeInfo` tree; Visual: `MediaProjection` screencast over Lane 3 SharedMemory)[cite: [10](#cite-10)].
*   [`ACT-04`](SPEC_ACT.md#req-act-04) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-04): Action Execution Drivers (Driver A: `AccessibilityService.dispatchGesture()` for taps/swipes; Driver B: Local Shizuku wireless ADB shell injection)[cite: [10](#cite-10)].

### Domain: Infrastructure & Hygiene (`INFRA`)
*   [`INFRA-01`](SPEC_INFRA.md#req-infra-01) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-01): Build, CI & Sideload Workflows.
*   [`INFRA-02`](SPEC_INFRA.md#req-infra-02) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-02): Codebase Hygiene & Canonical Identifier Standardization.
*   [`INFRA-03`](SPEC_INFRA.md#req-infra-03) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-infra-03): Large Source File Audit & Focused Split Refactor.
*   [`INFRA-04`](SPEC_INFRA.md#req-infra-04) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-04): Submodule & Upstream Dependency Governance (native engine submodules including `llama.cpp` and `stable-diffusion.cpp` are pinned to verified commits; periodic upstream upgrade cadence is strictly gated on comprehensive CI/CD builds and automated emulator/device verification tests to prevent regressions).
*   [`INFRA-05`](SPEC_INFRA.md#req-infra-05) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-05): Environment Variable & Toolchain Decoupling.
*   [`INFRA-06`](SPEC_INFRA.md#req-infra-06) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-06): Spotless + ktlint.
*   [`INFRA-07`](SPEC_INFRA.md#req-infra-07) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-07): Public / non-trivial KDoc sweep.
*   [`INFRA-08`](SPEC_INFRA.md#req-infra-08) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-08): Dead / unused code sweep.
*   [`INFRA-09`](SPEC_INFRA.md#req-infra-09) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-09): Start tracking code coverage.
*   [`INFRA-10`](SPEC_INFRA.md#req-infra-10) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-10): Pause Vulkan stable-diffusion.cpp / libbindx_sd native build.
*   [`INFRA-11`](SPEC_INFRA.md#req-infra-11) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-11): PMD CPD.
*   [`INFRA-12`](SPEC_INFRA.md#req-infra-12): Native binary provenance, prerequisite manifest, and clean-clone native build.

### Domain: Distributed Remote Runtime (`REMOTE`)
###### req-remote-01
*   [`REMOTE-01`](#req-remote-01) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-remote-01) ![](https://img.shields.io/badge/-Unverified-cf222e): BindX Distributed Remote Runtime (Standalone server hosting multiple models & modalities on high-VRAM desktop/server GPUs; dynamic VRAM-aware load/unload lifecycle; streams tokens and lifecycle events over LAN; multi-node pooling and dynamic load routing for BindX clients).
    **Tests:** Manual
    **Notes:** Standalone distributed server hosting heavy models on high-VRAM desktop GPUs with dynamic load pooling.

---

## Retired Requirement IDs

IDs merged into a surviving ID by `scripts/restructure_ids.py` (map: `docs/spec/restructure_map.csv`). Every reference was renamed to the survivor; the content lives under it.

| Retired ID | Merged into | Former title | Step |
| :--- | :--- | :--- | :--- |
| VIS-06 | VIS-01 | Multimodal Vision Projector Runtimes | vision-pilot |
| VIS-07.1 | VIS-05 | Client Media Ingestion, Previews & Storage Invariants | vision-pilot |
| VIS-07.12 | VIS-03 | Modality Pipeline Routing: Linked vs. Decoupled Tool Delegation | vision-pilot |
| VIS-07.13 | VIS-04 | Session Image Memory & KV-Cache Prefill | vision-pilot |
| VIS-07 | VIS-05 | Spoke Vision UX | vision-pilot |
| VIS-02 | IPC-03 | Lane 3: SharedMemory Frame Transport & Wire Layouts | vision-pilot |
| SPOKE-04 | VOICE-01 | Full-Duplex VoIP Audio Architecture & Barge-In | tree |
| SPOKE-04.1 | VOICE-01 | Session Pairing & Routing Protocol | tree |
| SPOKE-04.3 | VOICE-03 | Barge-In Gating & State Machine Protocol | tree |
| SPOKE-04.5 | VOICE-04 | Multi-Lingual Speech Chunk Queue Synchronization & Locale Fallback | tree |
| SPOKE-04.7 | TTS-03.5 | Markdown Table Row-by-Row Speech Formatting | tree |
| SPOKE-04.8 | TTS-03.6 | Alphanumeric Acronym & IP Address Speech Normalization | tree |
| SPOKE-06 | VOICE-06 | Client Preprocessing & Diarization | tree |
| ENG-07.2.1 | TTS-03.2 | Additive Multi-Turn Residency | tree |

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../SPRINTS.md`](../SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#req-eng-07`](SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
