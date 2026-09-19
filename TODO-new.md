# BindX Engineering Task Queue (`TODO.md`)

Unfinished items only. Completed items migrate to `docs/spec/SPEC_MAIN.md` and are verified in `docs/TRACE.md`[cite: [5](#cite-5)].

---

### Group 1: Audio & Voice Pipeline
- [ ] **Streaming STT in Chat Voice Loop:** Implement Sherpa-ONNX (Zipformer / RNN-T) streaming speech-to-text runtime in `:bindx-service` (`libbindx_stt.so`); set `usesHubStt=true` and retire platform `SpeechRecognizer` — `ENG-03`, `IPC-04` (Sprint 2)[cite: [1](#cite-1), [5](#cite-5), [10](#cite-10)]
- [ ] **Client-Side Silero VAD:** Embed lightweight (<2 MB) Silero VAD ONNX model into `:hub-client-sdk` to gate audio streaming and eliminate silence transmission over Binder IPC — `SPOKE-06`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Full-Duplex VoIP Speak-Over (v2):** Construct paired `AudioRecord` / `AudioTrack` pipeline under `MODE_IN_COMMUNICATION` with shared `audioSessionId`, hardware AEC, and post-AEC Silero VAD barge-in voice interruption — `SPOKE-04`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Client-Side Speaker Diarization:** Implement clustering utility in `:hub-client-sdk` to separate and tag multi-speaker audio embeddings into distinct conversation profiles — `SPOKE-06`[cite: [5](#cite-5), [10](#cite-10)]

### Group 2: Binder IPC & Multimodal Transport
- [ ] **Multimodal POSIX Token Pipes:** Implement `ParcelFileDescriptor.createPipe()` asynchronous byte streaming in `:core-aidl` and `:hub-client-sdk` for payloads exceeding 1 MB — `IPC-02`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **SharedMemory Fast Bitmap Lane:** Implement zero-copy image transport using `android.os.SharedMemory` set to `PROT_READ` for 4K video frames and camera documents — `IPC-03`[cite: [2](#cite-2), [10](#cite-10)]
- [ ] **16 kHz Audio Chunk Protocol:** Define and wire `IAudioStreamCallback` in `:core-aidl` for sliding 500ms PCM chunk transmission — `IPC-04`[cite: [2](#cite-2), [10](#cite-10)]

### Group 3: SDK Client Architecture & Session Lifecycle
- [ ] **SDK Declarative Onboarding:** Implement `AiRecipe` builder and `HubClient.ensureReady(recipe)` flow with BindX Manager modal fulfillment sheet (`org.bindx.manager.action.FULFILL_RECIPE`) and Google Play Install Referrer integration — `AST-04`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Session Minting & Branch Lineage:** Implement SDK session mint, continue, and omit-id operations across AIDL; propagate parent and branch identifiers to audit records — `SPOKE-05`[cite: [5](#cite-5)]
- [ ] **Modality Permission Defaults:** Add BindX Runtime Settings toggle allowing users to choose between granting all requested modalities by default versus prompting for each modality individually — `SEC-05`[cite: [5](#cite-5)]

### Group 4: Model Catalog, Dispatch & Storage Governance
- [ ] **Structured Model Assignment:** Implement explicit `ModelAssigned` dispatching with strict constraint filters to eliminate silent model fallback — `AST-05`[cite: [5](#cite-5)]
- [ ] **Granular Model Enablement:** Provide user-facing controls to enable/disable specific models globally and on a per-app basis — `AST-05`[cite: [5](#cite-5)]
- [ ] **Catalog Hardware-Asset UI Filtering:** Implement NPU Ready vs GGUF filtering chips with pre-download SoC recommendations in BindX Manager — `AST-05`[cite: [5](#cite-5)]

### Group 5: Native Runtimes, Schedulers & Vendor Acceleration
- [ ] **Workload Priority Scheduler:** Implement 3-tier cooperative preemption scheduler (`STREAMING_REALTIME` > `INTERACTIVE_UI` > `BATCH_BACKGROUND`) with parallel-or-serial execution, realtime foreground flags, and swipe-away demotion — `ENG-04`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Multimodal Vision Projectors:** Ingest camera frames and documents using `mmproj` vision projectors (Gemma 4 E2B, SmolVLM, Moondream) in native execution layer — `ENG-12`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **MediaTek NeuroPilot Vendor Backend:** Construct dedicated NeuroPilot runtime plugin targeting Dimensity APUs alongside existing QNN and LiteRT engines — `ENG-02`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Vector Embeddings Axis:** Support small embedding models (`all-MiniLM-L6-v2`, `bge-micro`) for local semantic search and retrieval — `ENG-10`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **Quota & Battery Guard Watchdog:** Implement thermal and battery frequency monitor in `:bindx-service` to throttle rogue spoke apps running continuous inference loops — `ENG-11`[cite: [5](#cite-5), [10](#cite-10)]

### Group 6: Agentic Automation & Action Harness
- [ ] **Standalone Harness Module:** Create isolated APK module `:ai-action-harness` (`org.bindx.harness`) to insulate core platform from Play Store accessibility scrutiny — `ACT-01`[cite: [2](#cite-2), [5](#cite-5), [10](#cite-10)]
- [ ] **Floating Overlay Pill:** Implement `SYSTEM_ALERT_WINDOW` persistent HUD with agent confidence indicators and physical Emergency Kill Switch — `ACT-02`[cite: [2](#cite-2), [10](#cite-10)]
- [ ] **Screen Ingestion Engine:** Implement screen semantic capture via Android `VoiceInteractionSession` (Assistant API), `AccessibilityNodeInfo` tree traversal, and `MediaProjection` — `ACT-03`[cite: [2](#cite-2), [10](#cite-10)]
- [ ] **Action Execution Drivers:** Implement gesture dispatch via `AccessibilityService.dispatchGesture()` and wireless ADB via local Shizuku service integration — `ACT-04`[cite: [2](#cite-2), [10](#cite-10)]

### Group 7: Platform Infrastructure & CI Maintenance
- [ ] **Re-enable Apps in CI:** Re-integrate BindX Manager (`:bindx-ui`) and Smart Notes (`:apps:smart-notes`) into GitHub Actions CI workflows — `INFRA-01`[cite: [5](#cite-5)]
- [ ] **Multi-Model Benchmark Harness:** Construct automated comparative evaluation suite in BindX Manager measuring tok/s, TTFT, and memory footprints — `ENG-13`[cite: [5](#cite-5), [10](#cite-10)]

### Group 8: Codebase Hygiene & Refactoring
- [ ] **Legacy Identifier Scrubbing:** Purge legacy `ai_hub` identifiers, SharedPreferences keys (`ai_hub_prefs`, `ai_hub_model_display_names`, `ai_hub_model_classifications`), and package aliases across platform modules — `INFRA-02`[cite: [5](#cite-5), [6](#cite-6)]

### Group 9: Deferred Backlog Wishes (Explicitly Held — Do Not Start)
- [ ] **Advanced Inspector Analytics UX:** Implement date range filters, scheduled text vs media purges, persistent aggregate statistical graphs, and audit export/import — `SPOKE-08`[cite: [5](#cite-5), [10](#cite-10)]
- [ ] **System Prompt Override Layers:** Implement per-model and per-spoke system prompt overrides with customizable precedence hierarchies — `AST-06`[cite: [5](#cite-5), [10](#cite-10)]

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`IN_PROGRESS.md`](IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`docs-new/spec/SPEC_MAIN.md`](docs-new/spec/SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`docs-new/spec/SPEC_SEC.md`](docs-new/spec/SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`docs-new/TESTING.md`](docs-new/TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`TODO-new.md`](TODO-new.md) | Engineering Task Queue & Implementation Priorities |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`docs-new/DEVICE_DEPLOY.md`](docs-new/DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`docs-new/MODEL_GUIDE.md`](docs-new/MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`docs-new/spec/SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07`](docs-new/spec/SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`docs-new/DEVICE_DEPLOY.md#5-github-releases-distribution-workflows`](docs-new/DEVICE_DEPLOY.md#5-github-releases-distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`docs-new/ROADMAP.md`](docs-new/ROADMAP.md) | Engineering Backlog & Phased Milestone History |
