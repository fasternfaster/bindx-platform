# BindX Platform: Requirements Traceability Matrix (RTM)

### Verification Key
*   **Impl State:** `Shipped` | `In Progress` | `Future` | `Broken/Regressed`
*   **Verification Level:** `Regression Suite (CI)` | `Tested Once (Manual)` | `Unverified`

---

| Req ID | Domain | Summary | Impl State | Verification Level | Test Case Reference | Notes / Target Milestone |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
|**`SEC-01`**|SEC| Zero-Internet Daemon Boundary[cite: [2](#cite-2), [3](#cite-3)] |`Shipped`|`Regression Suite (CI)`|[`TC-SEC-001`](TESTING.md#1-security--authentication-test-cases-sec)| Verified via `aapt dump permissions`[cite: [3](#cite-3)] |
|**`SEC-02`**|SEC| Calling App UID & Cert Authentication[cite: [3](#cite-3)] |`Shipped`|`Regression Suite (CI)`|[`TC-SEC-002`](TESTING.md#1-security--authentication-test-cases-sec)| SHA-256 fingerprint validation[cite: [3](#cite-3)] |
|**`SEC-03`**|SEC| Dynamic Modality Consent Escalation[cite: [2](#cite-2), [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-SEC-003`](TESTING.md#1-security--authentication-test-cases-sec)| Full-width translucent bottom sheet[cite: [10](#cite-10)] |
|**`SEC-04`**|SEC| Signature Cloud Gateway Bridge[cite: [3](#cite-3)] |`Shipped`|`Regression Suite (CI)`|[`TC-SEC-004`](TESTING.md#1-security--authentication-test-cases-sec)| Secured by `BIND_CLOUD` signature permission[cite: [3](#cite-3)] |
|**`SEC-05`**|SEC| Hub Modality Permission Defaults[cite: [5](#cite-5)] |`Future`|`Unverified`|[`TC-SEC-005`](TESTING.md#1-security--authentication-test-cases-sec)| Settings toggle: grant-all vs ask-each[cite: [5](#cite-5)] |
|**`IPC-01`**|IPC| AIDL Synchronous Control Lane (<1KB)[cite: [2](#cite-2)] |`Shipped`|`Regression Suite (CI)`|[`TC-IPC-001`](TESTING.md#2-ipc-transport-test-cases-ipc)| Low-latency state handshakes (<5ms)[cite: [2](#cite-2)] |
|**`IPC-02`**|IPC| Asynchronous POSIX Text Pipes[cite: [2](#cite-2), [10](#cite-10)] |`In Progress`|`Tested Once (Manual)`|[`TC-IPC-002`](TESTING.md#2-ipc-transport-test-cases-ipc)| Milestone Phase 1.1; eliminates 1MB limit[cite: [10](#cite-10)] |
|**`IPC-03`**|IPC| SharedMemory Vision Frame Streaming[cite: [2](#cite-2), [10](#cite-10)] |`Future`|`Unverified`|[`TC-IPC-003`](TESTING.md#2-ipc-transport-test-cases-ipc)| Milestone Phase 1.2 (`PROT_READ` ashmem)[cite: [10](#cite-10)] |
|**`IPC-04`**|IPC| Chunked Audio PCM Streaming Protocol[cite: [2](#cite-2), [10](#cite-10)] |`In Progress`|`Tested Once (Manual)`|[`TC-IPC-004`](TESTING.md#2-ipc-transport-test-cases-ipc)| Milestone Phase 1.3 (500ms sliding PCM)[cite: [2](#cite-2), [10](#cite-10)] |
|**`ENG-01`**|ENG| Zero-Copy GGUF Native `mmap`[cite: [2](#cite-2), [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-ENG-001`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Direct mapping from uncompressed FDs[cite: [2](#cite-2), [10](#cite-10)] |
|**`ENG-02`**|ENG| Hardware Acceleration (LiteRT / QNN / APU)[cite: [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-ENG-002`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| QNN Hexagon V79, LiteRT Adreno GPU[cite: [10](#cite-10)] |
|**`ENG-03`**|ENG| On-Device Streaming STT (Sherpa/Zipformer)[cite: [1](#cite-1), [10](#cite-10)] |`In Progress`|`Unverified`|[`TC-ENG-003`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Sprint 2 focus; replaces batch Whisper[cite: [1](#cite-1)] |
|**`ENG-04`**|ENG| Workload Priority Scheduler & Staging[cite: [7](#cite-7), [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-ENG-004`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| LLM evicted before BK-SDM diffusion[cite: [10](#cite-10)] |
|**`ENG-05`**|ENG| BK-SDM-Tiny LCM Diffusion Pipeline[cite: [7](#cite-7), [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-ENG-005`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Generates Base64 data URIs over AIDL[cite: [10](#cite-10)] |
|**`ENG-06`**|ENG| Piper Neural Speech Synthesis[cite: [6](#cite-6), [7](#cite-7), [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-ENG-006`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| ONNX runtime with raw G2P sidecar[cite: [6](#cite-6), [10](#cite-10)] |
|**`ENG-07`**|ENG| Additive Residency & 60s Idle Eviction[cite: [6](#cite-6), [8](#cite-8)] |`Shipped`|`Regression Suite (CI)`|[`TC-ENG-007`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Warm models purged after 60s idle timeout[cite: [6](#cite-6), [8](#cite-8)] |
|**`ENG-08`**|ENG| Android 15+ 16KB Page Alignment[cite: [6](#cite-6)] |`Shipped`|`Regression Suite (CI)`|[`TC-ENG-008`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Built with `-Wl,-z,max-page-size=16384`[cite: [6](#cite-6)] |
|**`ENG-09`**|ENG| Background Inference Partial Wake Lock[cite: [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-ENG-009`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Prevents Android CEM freezer traps[cite: [10](#cite-10)] |
|**`ENG-10`**|ENG| Vector Embeddings Axis (`bge-micro`)[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-ENG-010`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Semantic retrieval engine[cite: [10](#cite-10)] |
|**`ENG-11`**|ENG| Quota & Battery Guard Watchdog[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-ENG-011`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Thermal and frequency loop guard[cite: [10](#cite-10)] |
|**`ENG-12`**|ENG| Multimodal Vision Projectors (`mmproj`)[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-ENG-012`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| Ingests camera frames and documents[cite: [10](#cite-10)] |
|**`ENG-13`**|ENG| Multi-Model Benchmark Harness[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-ENG-013`](TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)| BindX Manager comparative evaluator[cite: [10](#cite-10)] |
|**`AST-01`**|AST| SAF Multi-Folder Dynamic Rescan[cite: [2](#cite-2), [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-AST-001`](TESTING.md#4-model-assets--storage-test-cases-ast)| External folder trees & rescan UX[cite: [7](#cite-7), [10](#cite-10)] |
|**`AST-02`**|AST| JSON Metadata Sidecar Deserializer[cite: [7](#cite-7), [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-AST-002`](TESTING.md#4-model-assets--storage-test-cases-ast)| Extracts tier, modality, context window[cite: [7](#cite-7)] |
|**`AST-03`**|AST| Automated ADB Starter Ingestion[cite: [7](#cite-7), [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-AST-003`](TESTING.md#4-model-assets--storage-test-cases-ast)| Verified via `install-and-run.bat [15]`[cite: [7](#cite-7), [10](#cite-10)] |
|**`AST-04`**|AST| Declarative Recipes & Onboarding[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-AST-004`](TESTING.md#4-model-assets--storage-test-cases-ast)| `AiRecipe` + Manager fulfillment modal[cite: [10](#cite-10)] |
|**`AST-05`**|AST| Model Assignment & Catalog Filters[cite: [5](#cite-5)] |`Future`|`Unverified`|[`TC-AST-005`](TESTING.md#4-model-assets--storage-test-cases-ast)| Structured `ModelAssigned`, NPU chips[cite: [5](#cite-5)] |
|**`AST-06`**|AST| System Prompt Override Layers[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-AST-006`](TESTING.md#4-model-assets--storage-test-cases-ast)| Per-model and per-spoke system prompts[cite: [5](#cite-5), [10](#cite-10)] |
|**`SPOKE-01`**|SPOKE| Conversation Branching Tree Engine[cite: [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-SPK-001`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Preserves non-linear fork state[cite: [10](#cite-10)] |
|**`SPOKE-02`**|SPOKE| Context Speedometer & Compression[cite: [10](#cite-10)] |`Shipped`|`Regression Suite (CI)`|[`TC-SPK-002`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Anchor memory node at >70% capacity[cite: [10](#cite-10)] |
|**`SPOKE-03`**|SPOKE| 3-Level Hierarchical Inspector[cite: [10](#cite-10)] |`Shipped`|`Tested Once (Manual)`|[`TC-SPK-003`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Latency, WAV hint spacing, `<think>`[cite: [6](#cite-6), [10](#cite-10)] |
|**`SPOKE-04`**|SPOKE| Full-Duplex VoIP Speak-Over (AEC)[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-SPK-004`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| VoIP loop with HW AEC & Silero barge-in[cite: [10](#cite-10)] |
|**`SPOKE-05`**|SPOKE| Session Lifecycle & Lineage[cite: [5](#cite-5), [10](#cite-10)] |`Future`|`Unverified`|[`TC-SPK-005`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Session mint/fork IDs, ancestor cards[cite: [5](#cite-5), [10](#cite-10)] |
|**`SPOKE-06`**|SPOKE| Edge VAD & Speaker Diarization[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-SPK-006`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Client Silero VAD & embedding cluster[cite: [10](#cite-10)] |
|**`SPOKE-07`**|SPOKE| Multimodal Voice Action Hooks[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-SPK-007`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Camera and doc pickers on voice HUD[cite: [10](#cite-10)] |
|**`SPOKE-08`**|SPOKE| Advanced Inspector Analytics UX[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-SPK-008`](TESTING.md#5-spoke-ux--observability-test-cases-spk)| Date filters, purge schedules, graphs[cite: [10](#cite-10)] |
|**`ACT-01`**|ACT| Quarantined Action Harness Module[cite: [2](#cite-2), [10](#cite-10)] |`Future`|`Unverified`|[`TC-ACT-001`](TESTING.md#6-action-harness-test-cases-act)| Standalone `:ai-action-harness` APK[cite: [2](#cite-2), [10](#cite-10)] |
|**`ACT-02`**|ACT| Floating Overlay Pill & Kill Switch[cite: [2](#cite-2), [10](#cite-10)] |`Future`|`Unverified`|[`TC-ACT-002`](TESTING.md#6-action-harness-test-cases-act)| `SYSTEM_ALERT_WINDOW` state HUD[cite: [10](#cite-10)] |
|**`ACT-03`**|ACT| Structured Screen Node Ingestion[cite: [10](#cite-10)] |`Future`|`Unverified`|[`TC-ACT-003`](TESTING.md#6-action-harness-test-cases-act)| Assistant API & accessibility trees[cite: [10](#cite-10)] |
|**`ACT-04`**|ACT| Shizuku / Accessibility Input Injection[cite: [2](#cite-2), [10](#cite-10)] |`Future`|`Unverified`|[`TC-ACT-004`](TESTING.md#6-action-harness-test-cases-act)| Gesture dispatch & wireless ADB shell[cite: [10](#cite-10)] |
|**`INFRA-01`**|INFRA| Build, CI & Sideload Distribution[cite: [5](#cite-5), [6](#cite-6), [9](#cite-9)] |`Shipped`|`Regression Suite (CI)`|[`TC-INF-001`](TESTING.md#7-infrastructure--hygiene-test-cases-inf)| Alpha/Stable APK workflows, shared debug[cite: [6](#cite-6), [9](#cite-9)] |
|**`INFRA-02`**|INFRA| Codebase Hygiene & Identifier Scrub[cite: [5](#cite-5), [6](#cite-6)] |`In Progress`|`Tested Once (Manual)`|[`TC-INF-002`](TESTING.md#7-infrastructure--hygiene-test-cases-inf)| Purging legacy `ai_hub` references[cite: [5](#cite-5), [6](#cite-6)] |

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
