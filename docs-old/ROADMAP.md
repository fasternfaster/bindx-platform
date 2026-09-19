# BindX Android: Future Roadmap & Engineering Task Backlog

**Do not implement from this file.** What to do today: [`IN_PROGRESS.md`](../IN_PROGRESS.md) + [`TODO.md`](../TODO.md). Capabilities: [`SPECIFICATION.md`](SPECIFICATION.md). This is a **phase archive**.

## Current priority stack (2026-09-14)

| Rank | Focus | Roadmap / SPEC |
|------|--------|----------------|
| **Now** | Merge Inspector/voice branch when approved | Phase 9.1–9.3 done on `feat/inspector-compact-voice` |
| **P1** | Hub on-device STT in Chat voice (retire platform STT) | 2.2 / 8.4 · SPEC §20 |
| **P1** | Binder pipe / SharedMemory / audio chunk lanes (for vision & live STT) | Phase 1 |
| **P2** | Silero VAD in SDK | Phase 4.1 |
| **P2** | Vision mmproj + camera/doc | 6.2 / 8.3 |
| **P3** | Recipe `ensureReady` + Play bootstrap | 3.3–3.5 · Phase 10.3 |
| **P4** | Duplex VoIP AEC speak-over | 9.4 · §23 |
| **P4** | Scheduler tiers + STT preemption | Phase 10.1 · §25 |
| **P5** | BindX Manager CI + multi-model benchmark | 9.6 · §24 |
| **Shipped** | Qualcomm QNN / Hexagon V79 vendor backend & FastRPC discovery | Phase 10.2 · SPEC §25 |
| **P5** | MediaTek NeuroPilot vendor backend | Phase 10.2 · SPEC §25 |
| **P6** | Harness, embeddings, diarization, watchdogs | Phases 4.2, 5, 6.4–6.5 |
| **Later** | Inspector analytics wishes | 9.5 · §22 |

Completed phases/tasks stay below for history; open work is checked `[ ]` and ranked above.

**Execution plan:** focused sprints with exit criteria and effort estimates → [`docs/SPRINTS.md`](SPRINTS.md).

---

## Phase 1: IPC Transport Lanes & 1MB Binder Hardening

Standard Android Binder fails with `TransactionTooLargeException` when payloads near 1 MB. This milestone ensures high-throughput multimodal data flow across all data types.

- [ ] **Task 1.1: POSIX Pipe Streaming for Multimodal Input (`ParcelFileDescriptor.createPipe()`)**
  - Add image/large file ingestion to `:core-aidl` using `ParcelFileDescriptor`.
  - In `:hub-client-sdk`, implement streaming byte pumps for large files (>1 MB) through an anonymous POSIX pipe.
  - In `:bindx-service`, read directly from the pipe FD to prevent memory duplication and Binder transaction buffer exhaustion.
- [ ] **Task 1.2: SharedMemory Lane for Fast Bitmaps (`android.os.SharedMemory`)**
  - Add zero-copy image transport using `android.os.SharedMemory`.
  - Set `PROT_READ` permissions before passing the descriptor across Binder to `:bindx-service`.
- [ ] **Task 1.3: Audio Streaming Protocol (16 kHz 16-bit Mono Chunks)**
  - Define `IAudioStreamCallback` in `:core-aidl` accepting chunked 1–2 second buffers (~32 KB/sec) for real-time speech-to-text.

---

## Phase 2: Native Engine Integration & Sequential RAM Staging

Transition from mock/stub engine layers to production-grade C++ execution runtimes.

- [x] **Task 2.1: Production `llama.cpp` Runtime Integration** *(Completed)*
  - Integrated `llama.cpp` as a Git submodule in `bindx-service/src/main/cpp/llama.cpp`.
  - CMakeLists.txt configured with `-O3 -DNDEBUG`, AVX2/FMA/F16C SIMD intrinsics for x86_64 emulator, and ARM NEON for `arm64-v8a`.
  - Native engine maps GGUF weights directly via `mmap(MAP_PRIVATE)` from detached file descriptors.
  - Streaming token emission loop through JNI token callback to Kotlin AIDL service.
- [ ] **Task 2.2: Production Hub STT (`whisper.cpp` / Sherpa-ONNX) + Chat voice routing** *(P1)*
  - Hub already indexes Whisper models; Chat still uses platform `SpeechRecognizer`.
  - Wire recognition through Hub STT, set `usesHubStt=true`, keep privacy notify only for true platform fallback.
  - Support GGML Whisper (`tiny.en`, `base.en`, `small`) and/or Sherpa streaming later.
- [x] **Task 2.3: Sequential Memory Stager & RAM Governor** *(Completed)*
  - Implemented serial execution staging between modalities (LLM $\leftrightarrow$ Diffusion) in `BindXService` and `LifecycleManager`.
  - Automatically unloads native LLM weights and evicts resident context before running diffusion inference, preserving the strict 2.5GB mobile RAM ceiling.
- [x] **Task 2.4: Small (<500MB) Text-to-Image Pipeline (BK-SDM-Tiny LCM)** *(Completed)*
  - Ingested 320MB pruned Stable Diffusion UNet + TAESD decoder.
  - Progressive token emission loop (`⚡ Init`, `🎨 Step 1/4`, `🧠 Step 2/4`, `✨ Step 3/4`, `🖼️ Step 4/4`).
  - Base64 data URI image delivery (`![alt](data:image/png;base64,...)`) over AIDL Binder stream, eliminating scoped storage cross-package permission barriers.
  - Inline Compose preview rendering in Spoke Chat via `ImagePreviewCard`.
- [x] **Task 2.5:** *(Merged into 2.2 — do not duplicate.)*
- [x] **Task 2.6: Production `Piper` Neural TTS Runtime Integration** *(Completed)*
  - `PiperTtsEngine` ONNX + phoneme JSON (content://), G2P prosody, warm OrtSession, single-flight, mid-generation sentence streaming, Hub audit WAV under `tts_audio/`.

---

## Phase 3: Declarative Recipe Flow, Dynamic Dispatcher & Storage Management

Allow third-party spoke apps to declare model prerequisites declaratively without hardcoding file names or interacting with the BindX Manager directly.

- [x] **Task 3.1: Curated Mobile Starter Pack (<500MB) & 1-Click Acquisition** *(Completed)*
  - Created [docs/MODEL_GUIDE.md](file:///C:/Users/levst/source/repos/bindx-platform/docs/MODEL_GUIDE.md) with direct 1-click links for Qwen 2.5 0.5B (398MB), BK-SDM-Tiny LCM (320MB), Whisper Tiny STT (75MB), and Piper en_US TTS (35MB).
  - Added option `[15] Download & Push Mobile Starter Pack` in `install-and-run.bat` with automated `curl` and ADB deployment.
  - Added `⚡ Starter Suite` UI in BindX and BindX Manager curated catalog.
- [x] **Task 3.2: Dynamic Modality-Specific Consent Escalation** *(Completed)*
  - Updated `AppAuthenticator` and `BindXService` to dynamically request user consent when an already-approved app requests a new modality (e.g. `TEXT_TO_IMAGE`).
  - Merged granted capabilities into `AuthorizedApp` upon approval with full-width Hugging Face task badges.
- [ ] **Task 3.3: Declarative `AiRecipe` & `HubClient.ensureReady(recipe)`**
  - Define `AiRecipe` builder in `:hub-client-sdk`: `requiredModality`, `minTier`, `suggestedModelId`, `callingAppName`, `purpose`.
  - Provide `HubClient.ensureReady(recipe)` that checks Hub status and hands off to BindX Manager with a pre-configured receipt.
- [ ] **Task 3.4: "Fulfill Recipe" Modal Sheet in `:bindx-ui`**
  - Implement `org.bindx.manager.action.FULFILL_RECIPE` intent handler.
  - Launch a focused modal setup sheet showing calling app name, purpose, recommended model size, and `[ Download & Continue ]`.
  - When download completes, register with BindX, call `setResult(RESULT_OK)` and `finish()` to drop user back into spoke app.
- [ ] **Task 3.5: Google Play Install Referrer Integration**
  - In `:hub-client-sdk`, encode recipe parameters into the Play Store URI referrer if BindX Manager is missing.
  - In `:bindx-ui`, query `InstallReferrerClient` on first launch to immediately pop the recipe setup sheet.
- [ ] **Task 3.6: Model Metadata Sidecars & Composite Capability Broadcast (AIDL)**
  - In `:bindx-service`, scan `.json` sidecars or extract `.gguf` headers into internal SQLite schema (model ID, engine, RAM MB, capability scores 0–100).
  - Expose `getSystemCapabilityManifest(): CapabilityManifest` across AIDL so spoke apps dynamically adapt UI based on installed modalities.
- [x] **Task 3.7: First-Time Setup Flow ("Quick Starter" vs "Go for Broke") & Live Marketplace** *(Completed)*
  - **Quick Starter ("Blue Pill")**: 1-tap download of SmolLM2 360M or Qwen 2.5 0.5B (~240 MB) for instant onboarding.
  - **Full Power Suite ("Red Pill")**: 1-tap batch download of text, speech, and embeddings models.
  - **Custom Marketplace**: Live Hugging Face Hub browser with search and filter chips in BindX Manager.
- [x] **Task 3.8: Model Storage Management (View & Delete in Both Apps)** *(Completed)*
  - **In `:bindx-service`**: Dashboard section listing installed models with disk sizes, hardware tuning sheet, and a Delete button with confirmation dialog.
  - **In `:bindx-ui`**: Installed Models tab with live disk usage and 1-tap deletion to reclaim storage.

---

## Phase 4: Edge Voice Activity Detection (VAD) in Client SDK

Prevent microphone silence from streaming over Binder IPC to save CPU and battery.

- [ ] **Task 4.1: Silero VAD Integration in `:hub-client-sdk`**
  - Embed lightweight Silero VAD (<2 MB ONNX model) into `:hub-client-sdk`.
  - Filter audio streams locally inside the spoke app process, only transmitting active speech frames across Binder to `:bindx-service`.
- [ ] **Task 4.2: Client-Side Speaker Diarization Clustering**
  - Provide a helper utility in `:hub-client-sdk` to cluster speaker voice embeddings into named profiles ("Speaker 1", "Speaker 2").

---

## Phase 5: App 3 — Agentic Action Harness (`com.bindx.harness`)

Build the standalone execution arm for on-device screen inspection and agentic automation.

- [ ] **Task 5.1: Create Module `:ai-action-harness`**
  - Separate APK module isolated from `:bindx-service` and `:bindx-ui` to insulate the core platform from Google Play accessibility policy changes.
- [ ] **Task 5.2: Floating HUD Overlay (`SYSTEM_ALERT_WINDOW`)**
  - Persistent interactive floating pill displaying agent state, current intent, and action confidence.
  - Physical Emergency Kill Switch & action confirmation cards (`[Approve]`, `[Skip]`, `[Abort]`).
- [ ] **Task 5.3: Screen Ingestion Pipeline**
  - Primary: Android `VoiceInteractionSession` (Assistant API) for structured accessibility node capture without broad screen recording.
  - Fallback: `MediaProjection` (virtual display screencast) or `AccessibilityNodeInfo` tree capture.
- [ ] **Task 5.4: Action Execution Drivers**
  - Driver A: `AccessibilityService.dispatchGesture()` for touch simulation.
  - Driver B: Wireless ADB via local Shizuku service integration for developer power mode.

---

## Phase 6: Extended Modalities & Enterprise Governance

- [x] **Task 6.1: Text-to-Speech (TTS) via Piper** *(Completed — see 2.6)*
- [ ] **Task 6.2: Vision / Multimodal Projector Pipeline**
  - Support multimodal vision projectors (e.g. `mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream, MiniCPM-V).
  - Ingest camera frames and documents directly while in voice and chat mode.
- [x] **Task 6.3: Small Text-to-Image Generation (< 500 MB)** *(Completed baseline — BK-SDM-Tiny LCM; see 2.4. SDXS-500M still optional.)*
- [ ] **Task 6.4: Vector Embeddings Axis**
  - Support small embedding models (e.g. `all-MiniLM-L6-v2`, `bge-micro`) for local semantic search.
- [ ] **Task 6.5: Quota & Battery Guard Watchdog**
  - Implement background thermal / frequency throttler in `:bindx-service` to alert users if a rogue spoke app initiates continuous inference loops.

---

## Phase 7: Conversational UX, Branching & Transparency *(Recently Completed)*

- [x] **Task 7.1: Tree-Based Conversation Branching (`ConversationTree`)**
  - Non-linear tree structure supporting edits at any turn without history loss.
  - Interactive branch switcher `< N / M >` on assistant turns.
- [x] **Task 7.2: Pure Kotlin Multi-Language Syntax Highlighter**
  - Built-in `SyntaxHighlighter` rendering 18+ programming languages with VS Code Dark+ color palette in Compose `AnnotatedString`.
  - Rounded code card with language label, 1-tap copy, and horizontal scrolling.
- [x] **Task 7.3: Gemini Live-Style Continuous Voice Mode**
  - Full-screen dynamic sinusoidal multi-layer waveform responding to microphone RMS.
  - Live model status indicator, context speedometer gauge, and interruption protocol.
  - Multimodal camera and document attachment action hooks during live voice sessions.
- [x] **Task 7.4: Context Speedometer & Lossless Memory Compression**
  - Real-time token usage meter with visual warning threshold (> 70%).
  - 1-tap semantic compression into `Context Memory Anchor` node to reclaim 80%+ context headroom.
- [x] **Task 7.5: 3-Level Hierarchical Conversation Inspector**
  - App Rollup Table $\rightarrow$ Session Browser $\rightarrow$ Turn-by-Turn Chat Audit with thinking trace `<think>` toggle.
  - Cleaned up inspector card header (removed redundant status badge in favor of clean chevron).
  - Voice filter = details only (expanded when on); speak bar always when audio exists; launching-app icon on session header; platform STT audit via `recordSpokeAudit`.
- [x] **Task 7.6: Connected Applications Shelf & Manager**
  - Dashboard shelf displaying real launcher icons of connected spoke apps.
  - Full-screen "Manage Connected Apps" screen with permission revocation and quota management.
- [x] **Task 7.7: Strict Single-Hub Routing & Privacy Badging**
  - Removed client-side cloud bypass from Spoke Chat; all model discovery and routing strictly flow through BindX.
  - Subtle badging (`🛡️ On-Device 100% Private` vs `☁️ Internet / Cloud`) across all views.
- [x] **Task 7.8: Fast ADB Model Transfer in `install-and-run.bat`**
  - Added 1-tap push utility for local GGUF models and metadata sidecars from PC / LM Studio to emulator.
- [x] **Task 7.9: Zero-Trust Security, Full-Width Consent Modal & Dual Prompting**
  - Zero-preset security: new connections immediately dispatch foreground authorization and high-priority heads-up notification.
  - Modernized `Theme.BindX.Dialog` to full-width translucent window, eliminating ~320dp width restriction and text wrapping.
  - Clean revocation by package name that immediately deletes credentials and blocks subsequent IPC until re-consented.
- [x] **Task 7.10: Multi-Model Mid-Session Switching & Collapsible Ancestral Context Inspection**
  - Enabled switching text models mid-session with full ancestral conversation context preservation.
  - Implemented `parsePromptContext()` in BindX to isolate previous model turns into a collapsible card: `(Previous context from other model)` (collapsed by default, expandable for complete audit visibility).
- [x] **Task 7.11: Unified Model Storage Management & Rescan UX**
  - Consolidated multiple disparate storage buttons into a single organized "Model Storage Directories" section with active counts, 1-tap Add Folder, and Rescan.

---

## Phase 8: Multi-Capable Local Inference Engine (LM Studio for Mobile)

Transform BindX into a multi-modal, multi-model execution hub allowing parallel threads and diverse modalities within a single application/session:

- [ ] **Task 8.1: Parallel Multi-Modality Threading & Cooperative Execution**
  - Establish dedicated background worker thread pools for non-interfering modalities (e.g. streaming audio recording while text inference generates).
  - Implement cooperative task scheduling to maintain responsive UI while running heavy compute jobs.
- [x] **Task 8.2: Small (< 500 MB) On-Device Diffusion / Image Generation** *(Completed baseline — BK-SDM-Tiny LCM / 2.4)*
- [ ] **Task 8.3: Multimodal Camera & Document Ingestion in Live Voice**
  - Implement camera capture intent handler in Spoke Chat triggered directly from the voice overlay HUD.
  - Implement SAF document picker intent handler (`ACTION_OPEN_DOCUMENT`) for text/code attachments during speech.
  - Connect vision projector (`mmproj` / SmolVLM) in BindX's native runtime to analyze visual tokens alongside spoken prompts.
- [ ] **Task 8.4: Embedded On-Device Speech-to-Text in Chat voice path** *(P1 — same as 2.2)*
  - Hub may already load Whisper; Chat must call Hub STT instead of platform SpeechRecognizer.
- [x] **Task 8.5: Offline Text-to-Speech Synthesis (`Piper` TTS)** *(Completed — 2.6)*
- [x] **Task 8.6: Multi-Directory External SAF Indexing & Direct LM Studio Model Ingestion** *(Completed baseline — Model Storage Directories / rescan / ADB push; nested auto-discover polish optional)*

---

## Phase 9: Data Ownership, Inspector Transparency & Voice Duplex (2026-09)

- [x] **Task 9.1: Spoke vs Hub data ownership** *(Completed)* — Chat = text + regenerate TTS; Hub = configurable audit retention; Keep user voice; `recordSpokeAudit`. See SPEC §20.
- [x] **Task 9.2: Inspector chat-first + voice chrome** — compact filters; speak bar always when TTS/STT attached; Voice filter = details only; full chunk text; STT `stt_audio/` retain + tokens/sec. See SPEC §14 / §20.
- [x] **Task 9.3: Interim voice interrupt** — tap-to-stop only; no speak-over until duplex/AEC (SPEC §12).
- [ ] **Task 9.4: Smooth duplex / speak-over (v2)** *(P4)* — **after** other modalities and core stability. See design notes below and SPEC §12 / §23.
  - Not `SpeechRecognizer` + `TextToSpeech` + LLM — those hide the audio path; echo cancel and barge-in stay unreliable.
  - Target: **VoIP call to a local brain** — always-on capture, one playback path, AEC between them, state machine that can kill TTS mid-sentence.
  - Galaxy S25 class: Samsung HW AEC + 8 Elite can run small streaming ASR + 1–3B Q LLM + Piper/Kokoro if heavy models are not concurrent.

- [ ] **Task 9.5: Inspector future analytics & retention UX** *(Later / §22)* (SPEC §22) — date filters; scheduled text vs media purge; metadata stats/graphs that survive routine purge; export/import. Backlog only.

- [ ] **Task 9.6: BindX Manager multi-model benchmark**

- [ ] **Task 9.7: System prompt override by model and by app** *(Later / §26)* — per-model + per-spoke layers; precedence TBD. Backlog only.
 *(P5 / §24)* (SPEC §24) — multi-select same modality; shared input; series load/unload; optional blind test; sortable metrics (length / speed / TTFT); TTS side-by-side listen. Backlog only until BindX Manager is re-enabled.

### Task 9.4 design notes (dev guidance — do not start yet)

**Architecture (PCM duplex):**
```
Speaker → AudioTrack (USAGE_VOICE_COMMUNICATION) ── reference PCM ──┐
                                                                    ▼
Mic → AudioRecord (VOICE_COMMUNICATION, 16 kHz mono) → HW AEC (+ optional WebRTC AEC3)
      → Silero VAD → BARGE-IN (if SPEAKING) / streaming STT (if LISTENING)
      → LLM stream → sentence splitter → streaming TTS PCM → same AudioTrack
```
Keep mic open the entire session. **Never** stop `AudioRecord` when TTS starts (breaks AEC / OEM-specific failures).

**Audio path (hard part) — before creating record/play:**
1. `AudioManager.mode = MODE_IN_COMMUNICATION`; `speakerphoneOn = true` (or headset)
2. Audio focus with `USAGE_VOICE_COMMUNICATION`
3. One `AudioRecord` + one `AudioTrack` sharing `audioSessionId`
4. Attach `AcousticEchoCanceler` + `NoiseSuppressor` to that session
5. Play TTS **only** as PCM on that `AudioTrack` — not `android.speech.tts.TextToSpeech`
6. Match 16 kHz in/out; delay estimate ~20–80 ms; rebuild session after route changes (speaker↔BT)
7. Software fallback: feed exact PCM written to AudioTrack as AEC reference into WebRTC AEC3 (HW AEC has no public TTS-buffer hook). `USAGE_MEDIA` / Music stream → AEC often does nothing. `AudioSource.MIC` without communication mode will hear the speaker (self-talk).

**Barge-in (do not run full STT on echo):**
- VAD (Silero v5 ~2 MB) on **post-AEC** mic while TTS plays
- Ignore first ~150–250 ms after TTS start; require ~200–300 ms continuous speech energy (optional residual-echo check)
- On trigger: flush AudioTrack, cancel TTS + LLM token loop, reset ASR, enter LISTENING
- Do **not** send raw pre-AEC audio into Whisper/Parakeet during playback (feedback loop)
- Energy-on-mic without AEC false-triggers every sentence; ducking ≠ AEC

**State machine:** `IDLE → LISTENING → THINKING → SPEAKING` with barge-in back to LISTENING. Keep VAD in THINKING. One generation id (`AtomicInteger`); stale callbacks discarded.

**Hot-path models (fit S25; pause STT decode if RAM spikes):**
| Role | Pick | Notes |
|------|------|--------|
| VAD | Silero v5 | Always-on |
| Streaming STT | Parakeet-EOU 120M / Zipformer stream (~50–150 MB) | Partials + EOU; Whisper = batch polish only |
| LLM | Q4/Q5 1–3B via llama.cpp / ExecuTorch / QNN | Short spoken sentences, no markdown |
| TTS | Piper (snappy) or Kokoro (slower) | Sentence-stream; don't wait for full LLM answer |

Reference stack: [soniqo/speech-android](https://github.com/soniqo/speech-android) (VAD→Parakeet→small LLM→Pocket/Kokoro + barge-in). Thread budget example: STT 2 / LLM 3–4 / TTS 2.

**Latency target:** time-to-first-audio ~0.8–1.5 s after user stops (endpoint 0.4–0.7 + STT final 0.1–0.3 + LLM first sentence 0.3–0.8 + TTS first sentence 0.2–0.5 Piper). Speak first clause ASAP; keep replies 1–3 short sentences.

**Implementation order (saves months):**
1. Full-duplex PCM loop, no ML — play tone, record, plot residual after AEC. Fix routing before any models.
2. Silero VAD + stop playback on speech (prove barge-in).
3. Streaming STT on AEC'd stream — must not transcribe TTS.
4. Sentence-streaming TTS from canned text.
5. Insert LLM last. If step 1 fails on speakerphone, develop on wired headset first.

**Anti-patterns:** `TextToSpeech.speak()` + `SpeechRecognizer` with mic muted during playback; ducking instead of AEC; Whisper-large in live loop; restarting `AudioRecord` every turn; TTS on media stream.

---

## Phase 10: Inference Scheduler, Vendor Backends & Frictionless Bootstrap (Deferred)

Architecture guidance recorded 2026-09-14. **Do not start until Hub + Spoke Chat core is stable** and Phase 9 duplex/Inspector backlog is sequenced. Instincts on workload prioritization and hardware motivation are right; each has an Android-specific catch.

### Task 10.1: Workload priority tiers (not naive FIFO)
- [ ] **Three hard tiers** for Hub scheduling:
  - `STREAMING_REALTIME` — live STT, live camera / vision frames
  - `INTERACTIVE_UI` — chat generation, keyboard suggestions
  - `BATCH_BACKGROUND` — indexing, offline embedding, file processing
- Priority flags solve ~80% of batch-vs-UI cases (e.g. hold photo-embedding until the user stops typing).
- **Serialization trap:** audio cannot wait in a FIFO behind a 7B text job. STT at 16 kHz either buffers huge PCM (lag dump) or drops frames (accuracy ruin). “Please wait 6s for the text model” is unacceptable for mic.
- **Architecture fix — preemption over pure serialization:**
  - Batch vs batch may stay serial.
  - Live STT/vision need cooperative preemption / time-slicing: run LLM in short chunks (e.g. ~4 tokens), yield ~20 ms for STT to drain the latest audio frame buffer.
  - If the NPU driver cannot context-switch: keep heavy non-preemptible work on GPU/NPU; force lightweight streaming STT onto high-efficiency CPU (NEON) while LLM holds GPU/NPU.

### Task 10.2: Silicon vendors — moat vs. generic runtime
- [x] **Qualcomm Hexagon HTP / QNN Integration:** *(Completed)*
  - Implemented `QnnEngine` in `:bindx-service` with `libbindx_qnn.so` and dynamic `libQnnHtp.so` symbol resolution.
  - Implemented `resolveFastRpcSearchPaths(context)` targeting device vendor partition (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`) and configured `ADSP_LIBRARY_PATH` strictly prior to native loading.
  - Preserved single-APK architecture (`bindx-service-debug.apk`) without split overhead.
- [ ] **MediaTek NeuroPilot Backend:** *(Planned)*
  - Dedicated NeuroPilot runtime plugin alongside Vulkan/CPU for Dimensity APUs.

### Task 10.3: Frictionless Hub dependency / bootstrap
- [ ] Biggest drop-off is “install this other APK from GitHub/Play first.” Mainstream users leave.
- Patterns (align with existing `AiRecipe` / `HubClient.ensureReady` / Play referrer work in Phase 3):
  1. **Deep-link bootstrap intent** — on AIDL `serviceNotFound`, bottom sheet: “This app uses BindX for on-device AI. Tap to enable.” → single Play / F-Droid install intent.
  2. **Passive capability + graceful degradation** — SDK returns Connected / NotInstalled(+installIntent) / Busy; spoke chooses prompt-install, wait, or remote fallback without crashing.
  3. **Decoupled engine updates** — spoke APKs stay tiny (few MB); shared Hub/runtime absorbs model engines. Storage barely moves when users install multiple AI utilities → word-of-mouth distribution.
- Third-party spokes must never hard-require a manual Hub sideload as the happy path.

### Summary checklist
- Priority levels: `STREAMING_REALTIME` > `INTERACTIVE_UI` > `BATCH_BACKGROUND`.
- NPU isolation: heavy non-preemptible on GPU/NPU; CPU for streaming audio when HW preemption missing.
- Vendor showcasing: QNN shipped; NeuroPilot plugin planned.
- Bootstrap: one-tap install sheet + graceful SDK states; tiny spoke APKs.

---

## Phase 11: Modular Multi-Engine Runtime & Acceleration Tiers *(Completed)*

Isolate third-party and proprietary runtimes into dedicated submodules, expose explicit hardware acceleration selection, and manage background execution lifecycles.

- [x] **Task 11.1: Multi-Engine Decoupling (`:bindx-common` & `:engine-litert`)**
  - Extracted core engine contracts (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`, `UriUtils`) into `:bindx-common`.
  - Isolated Google LiteRT-LM runtime into `:engine-litert`, preventing experimental Kotlin 2.3 metadata leakage into the base application.
  - Enabled direct linker permission for OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`.
- [x] **Task 11.2: Hardware Acceleration Preference Cards & Dynamic Residency Switching**
  - Added user-facing selection cards (`AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY`) in the Model Tuning Sheet.
  - Persisted user preference via `ModelTuningPrefs`.
  - Updated `InferencePipeline` and `LifecycleManager` to track active hardware targets and dynamically evict/reload the model on preference change without waiting for the 60s idle timeout.
- [x] **Task 11.3: FastRPC Search Path Resolution & Zero-Bloat Single APK**
  - Implemented `QnnEngine.resolveFastRpcSearchPaths(context)` targeting system vendor partition (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`).
  - Injected `ADSP_LIBRARY_PATH` strictly prior to native library initialization.
  - Restored clean, single-APK workflow (`bindx-service-debug.apk`) by decommissioning unnecessary dynamic feature split overhead.
- [x] **Task 11.4: Background Inference Protection via Partial Wake Locks**
  - Integrated `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) in `LifecycleManager` and `BindXService` during active generation to prevent Android CEM freezer traps when the screen turns off.


