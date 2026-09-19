# BindX Requirements Traceability Matrix (`docs/TRACE.md`)

### Status Key
*   **Impl State:** `Shipped` | `In Progress` | `Future` | `Broken/Regressed`
*   **Verification Level:** `Unverified` | `Tested Once (Manual)` | `Regression Suite (CI)`

---

| Req ID | Domain | Summary | Impl State | Verification Level | Test Case Reference | Notes / Target |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`SEC-01`** | SEC | Zero-Internet Daemon Boundary[cite: 2, 3] | `Shipped` | `Regression Suite (CI)` | `TC-SEC-001` | Verified via `aapt dump permissions`[cite: 3] |
| **`SEC-02`** | SEC | Calling App UID & Cert Authentication[cite: 3] | `Shipped` | `Regression Suite (CI)` | `TC-SEC-002` | SHA-256 fingerprint validation[cite: 3] |
| **`SEC-03`** | SEC | Dynamic Modality Consent Escalation[cite: 2, 10] | `Shipped` | `Tested Once (Manual)` | `TC-SEC-003` | Full-width translucent bottom sheet[cite: 10] |
| **`SEC-04`** | SEC | Signature Cloud Gateway Bridge[cite: 3] | `Shipped` | `Regression Suite (CI)` | `TC-SEC-004` | Secured by `BIND_CLOUD` signature perm[cite: 3] |
| **`SEC-05`** | SEC | Hub Modality Permission Defaults[cite: 5] | `Future` | `Unverified` | `TC-SEC-005` | Settings toggle: grant-all vs ask-each[cite: 5] |
| **`IPC-01`** | IPC | AIDL Synchronous Control Lane (<1KB)[cite: 2] | `Shipped` | `Regression Suite (CI)` | `TC-IPC-001` | Low-latency state handshakes[cite: 2] |
| **`IPC-02`** | IPC | Asynchronous POSIX Text Pipes[cite: 2, 10] | `In Progress` | `Tested Once (Manual)` | `TC-IPC-002` | Milestone Phase 1.1; eliminates 1MB limit[cite: 10] |
| **`IPC-03`** | IPC | SharedMemory Vision Frame Streaming[cite: 2, 10] | `Future` | `Unverified` | `TC-IPC-003` | Milestone Phase 1.2 (`PROT_READ` ashmem)[cite: 10] |
| **`IPC-04`** | IPC | Chunked Audio PCM Streaming Protocol[cite: 2, 10] | `In Progress` | `Tested Once (Manual)` | `TC-IPC-004` | Milestone Phase 1.3 (500ms sliding PCM)[cite: 2, 10] |
| **`ENG-01`** | ENG | Zero-Copy GGUF Native `mmap`[cite: 2, 10] | `Shipped` | `Regression Suite (CI)` | `TC-ENG-001` | Direct mapping from uncompressed FDs[cite: 2, 10] |
| **`ENG-02`** | ENG | Hardware Acceleration (LiteRT / QNN / APU)[cite: 10] | `Shipped` | `Tested Once (Manual)` | `TC-ENG-002` | QNN Hexagon V79, LiteRT Adreno GPU[cite: 10] |
| **`ENG-03`** | ENG | On-Device Streaming STT (Sherpa/Zipformer)[cite: 1, 10]| `In Progress`| `Unverified` | `TC-ENG-003` | Sprint 2 focus; replaces batch Whisper[cite: 1] |
| **`ENG-04`** | ENG | Workload Priority Scheduler & Staging[cite: 7, 10] | `Shipped` | `Regression Suite (CI)` | `TC-ENG-004` | LLM evicted before BK-SDM diffusion[cite: 10] |
| **`ENG-05`** | ENG | BK-SDM-Tiny LCM Diffusion Pipeline[cite: 7, 10] | `Shipped` | `Tested Once (Manual)` | `TC-ENG-005` | Generates Base64 data URIs over AIDL[cite: 10] |
| **`ENG-06`** | ENG | Piper Neural Speech Synthesis[cite: 6, 7, 10] | `Shipped` | `Tested Once (Manual)` | `TC-ENG-006` | ONNX runtime with raw G2P sidecar[cite: 6, 10] |
| **`ENG-07`** | ENG | Additive Residency & 60s Idle Eviction[cite: 6, 8] | `Shipped` | `Regression Suite (CI)` | `TC-ENG-007` | Warm models purged after 60s idle timeout[cite: 6, 8] |
| **`ENG-08`** | ENG | Android 15+ 16KB Page Alignment[cite: 6] | `Shipped` | `Regression Suite (CI)` | `TC-ENG-008` | Built with `-Wl,-z,max-page-size=16384`[cite: 6] |
| **`ENG-09`** | ENG | Background Inference Partial Wake Lock[cite: 10] | `Shipped` | `Regression Suite (CI)` | `TC-ENG-009` | Prevents Android CEM freezer traps[cite: 10] |
| **`ENG-10`** | ENG | Vector Embeddings Axis (`bge-micro`)[cite: 10] | `Future` | `Unverified` | `TC-ENG-010` | Semantic retrieval engine[cite: 10] |
| **`ENG-11`** | ENG | Quota & Battery Guard Watchdog[cite: 10] | `Future` | `Unverified` | `TC-ENG-011` | Thermal and frequency loop guard[cite: 10] |
| **`ENG-12`** | ENG | Multimodal Vision Projectors (`mmproj`)[cite: 10] | `Future` | `Unverified` | `TC-ENG-012` | Ingests camera frames and documents[cite: 10] |
| **`ENG-13`** | ENG | Multi-Model Benchmark Harness[cite: 10] | `Future` | `Unverified` | `TC-ENG-013` | BindX Manager comparative evaluator[cite: 10] |
| **`AST-01`** | AST | SAF Multi-Folder Dynamic Rescan[cite: 2, 10] | `Shipped` | `Tested Once (Manual)` | `TC-AST-001` | External folder trees & rescan UX[cite: 7, 10] |
| **`AST-02`** | AST | JSON Metadata Sidecar Deserializer[cite: 7, 10] | `Shipped` | `Regression Suite (CI)` | `TC-AST-002` | Extracts tier, modality, context window[cite: 7] |
| **`AST-03`** | AST | Automated ADB Starter Ingestion[cite: 7, 10] | `Shipped` | `Tested Once (Manual)` | `TC-AST-003` | Verified via `install-and-run.bat [15]`[cite: 7, 10] |
| **`AST-04`** | AST | Declarative Recipes & Onboarding[cite: 10] | `Future` | `Unverified` | `TC-AST-004` | `AiRecipe` + Manager fulfillment modal[cite: 10] |
| **`AST-05`** | AST | Model Assignment & Catalog Filters[cite: 5] | `Future` | `Unverified` | `TC-AST-005` | Structured `ModelAssigned`, NPU chips[cite: 5] |
| **`AST-06`** | AST | System Prompt Override Layers[cite: 10] | `Future` | `Unverified` | `TC-AST-006` | Per-model and per-spoke system prompts[cite: 5, 10] |
| **`SPOKE-01`**| SPOKE| Conversation Branching Tree Engine[cite: 10] | `Shipped` | `Regression Suite (CI)` | `TC-SPK-001` | Preserves non-linear fork state[cite: 10] |
| **`SPOKE-02`**| SPOKE| Context Speedometer & Compression[cite: 10] | `Shipped` | `Regression Suite (CI)` | `TC-SPK-002` | Anchor memory node at >70% capacity[cite: 10] |
| **`SPOKE-03`**| SPOKE| 3-Level Hierarchical Inspector[cite: 10] | `Shipped` | `Tested Once (Manual)` | `TC-SPK-003` | Latency, WAV hint spacing, `<think>`[cite: 6, 10] |
| **`SPOKE-04`**| SPOKE| Full-Duplex VoIP Speak-Over (AEC)[cite: 10] | `Future` | `Unverified` | `TC-SPK-004` | VoIP loop with HW AEC & Silero barge-in[cite: 10] |
| **`SPOKE-05`**| SPOKE| Session Lifecycle & Lineage[cite: 5, 10] | `Future` | `Unverified` | `TC-SPK-005` | Session mint/fork IDs, ancestor cards[cite: 5, 10] |
| **`SPOKE-06`**| SPOKE| Edge VAD & Speaker Diarization[cite: 10] | `Future` | `Unverified` | `TC-SPK-006` | Client Silero VAD & embedding cluster[cite: 10] |
| **`SPOKE-07`**| SPOKE| Multimodal Voice Action Hooks[cite: 10] | `Future` | `Unverified` | `TC-SPK-007` | Camera and doc pickers on voice HUD[cite: 10] |
| **`SPOKE-08`**| SPOKE| Advanced Inspector Analytics UX[cite: 10] | `Future` | `Unverified` | `TC-SPK-008` | Date filters, purge schedules, graphs[cite: 10] |
| **`ACT-01`** | ACT | Quarantined Action Harness Module[cite: 2, 10] | `Future` | `Unverified` | `TC-ACT-001` | Standalone `:ai-action-harness` APK[cite: 2, 10] |
| **`ACT-02`** | ACT | Floating Overlay Pill & Kill Switch[cite: 2, 10] | `Future` | `Unverified` | `TC-ACT-002` | `SYSTEM_ALERT_WINDOW` state HUD[cite: 10] |
| **`ACT-03`** | ACT | Structured Screen Node Ingestion[cite: 10] | `Future` | `Unverified` | `TC-ACT-003` | Assistant API & accessibility trees[cite: 10] |
| **`ACT-04`** | ACT | Shizuku / Accessibility Input Injection[cite: 2, 10] | `Future` | `Unverified` | `TC-ACT-004` | Gesture dispatch & wireless ADB shell[cite: 10] |
| **`INFRA-01`**| INFRA| Build, CI & Sideload Distribution[cite: 5, 6, 9] | `Shipped` | `Regression Suite (CI)` | `TC-INF-001` | Alpha/Stable APK workflows, shared debug[cite: 6, 9] |
| **`INFRA-02`**| INFRA| Codebase Hygiene & Identifier Scrub[cite: 5, 6] | `In Progress`| `Tested Once (Manual)` | `TC-INF-002` | Purging legacy `ai_hub` references[cite: 5, 6] |