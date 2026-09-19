# BindX Engineering Roadmap & Phase Archive (`ROADMAP.md`)

## 1. Priority Stack & Scheduling Tiers
1.  **Tier 1: Streaming Realtime (`STREAMING_REALTIME`):** Sherpa-ONNX streaming STT, VAD, and live vision frames[cite: [1](#cite-1), [10](#cite-10)]. Must preempt long matrix jobs via 20ms time-slices or execute on dedicated CPU NEON cores[cite: [10](#cite-10)].
2.  **Tier 2: Interactive UI (`INTERACTIVE_UI`):** Conversational LLM generation, syntax highlighting, and UI state updates[cite: [10](#cite-10)].
3.  **Tier 3: Batch Background (`BATCH_BACKGROUND`):** Document embedding, image diffusion, catalog indexing, and benchmark suites[cite: [10](#cite-10)].

---

## 2. Engineering Backlog & Phased Implementation History

### Phase 1: IPC Transport Lanes & 1MB Binder Hardening (`IPC-01`..`IPC-04`)
*   `Task 1.1`: POSIX Pipe Streaming (`ParcelFileDescriptor.createPipe()`) for large text payloads in `:core-aidl` and `:hub-client-sdk` (`IPC-02`)[cite: [10](#cite-10)].
*   `Task 1.2`: SharedMemory Lane (`android.os.SharedMemory`) set to `PROT_READ` for zero-copy 4K bitmaps (`IPC-03`)[cite: [2](#cite-2), [10](#cite-10)].
*   `Task 1.3`: Audio Streaming Protocol (`IAudioStreamCallback`) transmitting sliding 500ms 16 kHz PCM buffers (~32 KB/sec) (`IPC-04`)[cite: [2](#cite-2), [10](#cite-10)].

### Phase 2: Native Engine Integration & Sequential RAM Staging (`ENG-01`, `ENG-03`..`ENG-06`)
*   [x] `Task 2.1`: Production `llama.cpp` Runtime Integration (submodule in `bindx-service/src/main/cpp/llama.cpp`, `-O3`, NEON/AVX2 intrinsics, direct `mmap`) (`ENG-01`)[cite: [10](#cite-10)].
*   [ ] `Task 2.2`: Production Hub STT (Sherpa-ONNX Zipformer / RNN-T) + Chat voice routing; deprecate platform `SpeechRecognizer` (`usesHubStt=true`) (`ENG-03`)[cite: [1](#cite-1), [10](#cite-10)].
*   [x] `Task 2.3`: Sequential Memory Stager & RAM Governor (strict 2.5 GB mobile RAM ceiling, automatic LLM context eviction prior to diffusion) (`ENG-04`, `ENG-07`)[cite: [7](#cite-7), [10](#cite-10)].
*   [x] `Task 2.4`: Text-to-Image Pipeline (BK-SDM-Tiny LCM 320MB UNet + TAESD decoder, progressive emission tokens `⚡ Init`, `🎨 Step 1/4`, Base64 data URIs) (`ENG-05`)[cite: [7](#cite-7), [10](#cite-10)].
*   [x] `Task 2.5`: *(Merged into Task 2.2 — do not duplicate.)*[cite: [10](#cite-10)]
*   [x] `Task 2.6`: Production `Piper` Neural TTS Runtime (ONNX runtime, raw G2P prosody, warm OrtSession, sentence streaming, audit WAV under `tts_audio/`) (`ENG-06`)[cite: [6](#cite-6), [10](#cite-10)].

### Phase 3: Declarative Recipe Flow, Dynamic Dispatcher & Storage (`AST-01`..`AST-05`)
*   [x] `Task 3.1`: Curated Mobile Starter Pack (<500MB) & 1-Click Acquisition (`install-and-run.bat [15]`; direct download links in [`MODEL_GUIDE.md`](MODEL_GUIDE.md)) (`AST-03`)[cite: [7](#cite-7), [10](#cite-10)].
*   [x] `Task 3.2`: Dynamic Modality-Specific Consent Escalation (`Theme.BindX.Dialog` full-width window, session/24h/always options) (`SEC-03`)[cite: [2](#cite-2), [10](#cite-10)].
*   [ ] `Task 3.3`: Declarative `AiRecipe` & `HubClient.ensureReady(recipe)` builder in SDK (`AST-04`)[cite: [10](#cite-10)].
*   [ ] `Task 3.4`: "Fulfill Recipe" Modal Sheet (`org.bindx.manager.action.FULFILL_RECIPE`) in BindX Manager (`AST-04`)[cite: [10](#cite-10)].
*   [ ] `Task 3.5`: Google Play Install Referrer Integration for recipe parameters (`AST-04`)[cite: [10](#cite-10)].
*   [ ] `Task 3.6`: Model Metadata Sidecars (`.json`) & Capability Manifest Broadcast across AIDL (`AST-02`)[cite: [10](#cite-10)].
*   [x] `Task 3.7`: First-Time Setup Flow ("Blue Pill" vs "Red Pill") & Live Hugging Face Marketplace (`AST-03`)[cite: [10](#cite-10)].
*   [x] `Task 3.8`: Model Storage Management (view disk sizes, tuning sheet, 1-tap delete) (`AST-01`)[cite: [10](#cite-10)].

### Phase 4: Edge Voice Activity Detection (VAD) & Diarization (`SPOKE-06`)
*   [ ] `Task 4.1`: Silero VAD Integration (<2 MB ONNX) in `:hub-client-sdk` to eliminate mic silence streaming over Binder (`SPOKE-06`)[cite: [10](#cite-10)].
*   [ ] `Task 4.2`: Client-Side Speaker Diarization clustering audio embeddings into named profiles (`SPOKE-06`)[cite: [10](#cite-10)].

### Phase 5: Isolated Agentic Action Harness (`ACT-01`..`ACT-04`)
*   [ ] `Task 5.1`: Standup `:ai-action-harness` Module (`org.bindx.harness`) to insulate core from store policy scrutiny (`ACT-01`)[cite: [2](#cite-2), [10](#cite-10)].
*   [ ] `Task 5.2`: Floating HUD Overlay (`SYSTEM_ALERT_WINDOW`) with physical Emergency Kill Switch (`ACT-02`)[cite: [10](#cite-10)].
*   [ ] `Task 5.3`: Screen State Ingestion Pipeline via `VoiceInteractionSession`, `AccessibilityNodeInfo`, and `MediaProjection` (`ACT-03`)[cite: [10](#cite-10)].
*   [ ] `Task 5.4`: Action Execution Drivers via `AccessibilityService.dispatchGesture()` and Shizuku wireless ADB (`ACT-04`)[cite: [10](#cite-10)].

### Phase 6: Extended Modalities & Governance (`ENG-10`..`ENG-12`)
*   [x] `Task 6.1`: Neural TTS via Piper (`ENG-06`)[cite: [10](#cite-10)].
*   [ ] `Task 6.2`: Vision Projector Pipeline (`mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream) (`ENG-12`)[cite: [10](#cite-10)].
*   [x] `Task 6.3`: Small Text-to-Image Generation (BK-SDM-Tiny LCM) (`ENG-05`)[cite: [10](#cite-10)].
*   [ ] `Task 6.4`: Vector Embeddings Axis (`all-MiniLM-L6-v2`, `bge-micro`) (`ENG-10`)[cite: [10](#cite-10)].
*   [ ] `Task 6.5`: Quota & Battery Guard Watchdog (`ENG-11`)[cite: [10](#cite-10)].

### Phase 7: Conversational UX, Branching & Transparency (`SPOKE-01`..`SPOKE-03`, `SEC-03`)
*   [x] `Task 7.1`: Tree-Based Branching (`ConversationTree`, `< N / M >` switcher) (`SPOKE-01`)[cite: [10](#cite-10)].
*   [x] `Task 7.2`: Pure Kotlin Syntax Highlighter (18+ languages, VS Code Dark+ palette) (`SPOKE-02`)[cite: [10](#cite-10)].
*   [x] `Task 7.3`: Continuous Sinusoidal RMS Voice Mode HUD (`SPOKE-02`)[cite: [10](#cite-10)].
*   [x] `Task 7.4`: Context Speedometer & Lossless Memory Anchor Compression (`SPOKE-02`)[cite: [10](#cite-10)].
*   [x] `Task 7.5`: 3-Level Hierarchical Conversation Inspector (`<think>` toggle, tokens/sec, whitespace fix) (`SPOKE-03`)[cite: [6](#cite-6), [10](#cite-10)].
*   [x] `Task 7.6`: Connected Applications Shelf & Manager screen (`SEC-03`)[cite: [10](#cite-10)].
*   [x] `Task 7.7`: Single-Hub Routing & Privacy Badging (`🛡️ Private` vs `☁️ Cloud`) (`SEC-04`)[cite: [10](#cite-10)].
*   [x] `Task 7.8`: ADB Model Transfer utilities in `install-and-run.bat` (`AST-03`)[cite: [10](#cite-10)].
*   [x] `Task 7.9`: Zero-Trust Security, Heads-Up Prompts & Revocation (`SEC-02`, `SEC-03`)[cite: [10](#cite-10)].
*   [x] `Task 7.10`: Mid-Session Switching with Collapsible Context Card (`SPOKE-05`)[cite: [10](#cite-10)].
*   [x] `Task 7.11`: Unified Model Storage Management & Dynamic Rescan UX (`AST-01`)[cite: [10](#cite-10)].

### Phase 8: Multi-Capable Inference Engine (`ENG-03`, `ENG-12`, `SPOKE-07`)
*   [ ] `Task 8.1`: Dedicated Background Worker Thread Pools for non-interfering modalities (`ENG-04`)[cite: [10](#cite-10)].
*   [x] `Task 8.2`: Small On-Device Diffusion Baseline (`ENG-05`)[cite: [10](#cite-10)].
*   [ ] `Task 8.3`: Camera & Document Ingestion in Live Voice Overlay (`ENG-12`, `SPOKE-07`)[cite: [10](#cite-10)].
*   [ ] `Task 8.4`: Embedded On-Device STT in Chat Voice Path (`ENG-03`)[cite: [10](#cite-10)].
*   [x] `Task 8.5`: Offline TTS Synthesis via Piper (`ENG-06`)[cite: [10](#cite-10)].
*   [x] `Task 8.6`: Multi-Directory External SAF Indexing (`AST-01`)[cite: [10](#cite-10)].

### Phase 9: Data Ownership, Voice Duplex & Analytics (`SPOKE-03`, `SPOKE-04`, `SPOKE-08`, `ENG-13`)
*   [x] `Task 9.1`: Data Ownership (Chat = text + regenerate TTS; Hub = audit retention, `Keep user voice`, `recordSpokeAudit`) (`SPOKE-03`)[cite: [10](#cite-10)].
*   [x] `Task 9.2`: Inspector Chat-First UI (compact filters, full chunk text, tokens/sec) (`SPOKE-03`)[cite: [10](#cite-10)].
*   [x] `Task 9.3`: Interim Voice Interrupt (tap-to-stop active; no speak-over until duplex AEC) (`SPOKE-04`)[cite: [10](#cite-10)].
*   [ ] `Task 9.4`: Full-Duplex VoIP Audio Architecture & Barge-In v2 (`SPOKE-04`)[cite: [10](#cite-10)].
*   [ ] `Task 9.5`: Inspector Analytics UX (date range filters, scheduled purge, stats/graphs, export/import) (`SPOKE-08`)[cite: [10](#cite-10)].
*   [ ] `Task 9.6`: Multi-Model Benchmark Suite in BindX Manager (`ENG-13`)[cite: [10](#cite-10)].
*   [ ] `Task 9.7`: System Prompt Override Governance by model and by app (`AST-06`)[cite: [10](#cite-10)].

### Phase 10: Inference Schedulers, Silicon Vendors & Bootstrap (`ENG-02`, `ENG-04`, `AST-04`)
*   [ ] `Task 10.1`: Workload Priority Tiers (`STREAMING_REALTIME` > `INTERACTIVE_UI` > `BATCH_BACKGROUND`) with 4-token preemption time-slicing and CPU NEON pinning (`ENG-04`)[cite: [10](#cite-10)].
*   [x] `Task 10.2A`: Qualcomm Hexagon HTP / QNN Integration (`libbindx_qnn.so`, dynamic `libQnnHtp.so`, FastRPC vendor path discovery `/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`, `ADSP_LIBRARY_PATH`) (`ENG-02`)[cite: [10](#cite-10)].
*   [ ] `Task 10.2B`: MediaTek NeuroPilot Backend Plugin for Dimensity APUs (`ENG-02`)[cite: [10](#cite-10)].
*   [ ] `Task 10.3`: Frictionless Hub Bootstrap (deep-link bootstrap intent, graceful degradation, decoupled engine updates) (`AST-04`)[cite: [10](#cite-10)].

### Phase 11: Modular Multi-Engine Runtimes & Acceleration (`ENG-02`, `ENG-08`, `ENG-09`)
*   [x] `Task 11.1`: Multi-Engine Decoupling (`:bindx-common` contracts; LiteRT-LM runtime in `:engine-litert`, OpenCL direct linkage, 42.9 tok/s on Adreno 830) (`ENG-02`)[cite: [10](#cite-10)].
*   [x] `Task 11.2`: Hardware Tuning Cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) and dynamic reload without waiting for 60s idle (`ENG-02`, `ENG-07`)[cite: [10](#cite-10)].
*   [x] `Task 11.3`: FastRPC Search Path Resolution & Single-APK Architecture (`ENG-02`)[cite: [10](#cite-10)].
*   [x] `Task 11.4`: Background Inference Protection via Partial Wake Locks (`bindx:inference_wakelock`) (`ENG-09`)[cite: [10](#cite-10)].
*   [x] `Task 11.5`: Android 15 16KB Page Alignment & Deployment Verification (see [`DEVICE_DEPLOY.md`](DEVICE_DEPLOY.md)) (`ENG-08`).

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
