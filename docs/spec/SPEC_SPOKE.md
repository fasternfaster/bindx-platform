# Specification: Spoke UX, Observability & Voice Duplex (`SPOKE`)

This document defines the user experience, conversation graph engine, full-duplex VoIP audio pipeline, multi-level audit transparency, and multimodal pipeline interaction models for Spoke applications (e.g., `org.bindx.chat`).

---

## 1. Conversational UX & State Engine (`SPOKE-01`, `SPOKE-02`)

### 1.1 Non-Linear Tree Branching (`SPOKE-01.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-1)
Conversations are modeled as acyclic directed trees rather than flat linear lists:
*   **Data Structure:** Every turn is a `MessageNode(nodeId, parentId, childrenIds, role, content, metadata)`.
*   **Non-Destructive Edits:** Editing an earlier prompt creates a new sibling fork under the same `parentId`, leaving the original branch intact.
*   **Attachment Preservation on Branching (`SPOKE-05` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05), `SPOKE-07.2`):** Forking or editing a prompt that has attachments preserves those attached media items (e.g. photos/documents) on the branched node by default, ensuring multi-modal turns retain their attached frames upon re-execution.
*   **Inline Branch Switcher:** Assistant turns with multiple alternatives render an inline branch selector (`< N / M >`) to toggle between branches.

```mermaid
graph TD
    Node1["Node 1: User Prompt"] --> Node2["Node 2: Assistant Reply A"]
    Node1 --> Node3["Node 3: Assistant Reply B (Forked Edit)"]
    Node2 --> Node4["Node 4: User Follow-up A"]
    Node3 --> Node5["Node 5: User Follow-up B"]
```

### 1.2 Text Selection & Conversational Attribution (`SPOKE-01.2`)
*   **Universal Selection Container (`SPOKE-01.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2) Message bubbles across transcripts, code cards, and inspector panels wrap selectable spans inside Compose `SelectionContainer` so users can highlight, select, and copy arbitrary text fragments directly.
*   **Gated Drag Attribution (`SPOKE-01.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-1)
    *   **Visual Purity:** Chat bubbles never display `"User:"` or model attribution names on-screen.
    *   **Multi-Bubble Drag Serialization:** Dragging selection across multiple distinct bubbles injects conversational speaker headers (`"User:"` or `"<model name>:"`) before each turn chunk, separated by `\n\n`.
    *   **Single-Bubble Copy:** Selecting text inside a single bubble copies raw text without injected speaker headers.
    *   **Collapsible Content Protection:** Collapsed secondary elements (such as thinking blocks or audio badges) are wrapped in `DisableSelection` to prevent accidental inclusion during drag gestures; expanded elements remain selectable.
*   **Scrolled Selection Retention (`SPOKE-01.2.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-2) Active transcript items remain in composition via scrollable layouts so active selection handles persist without being cleared or dropped when scrolled off-screen. The `ChatInputDock` is anchored via `Scaffold(bottomBar = { ... })` with IME and navigation insets, preventing displacement by scrolling or keyboard appearance.
*   **Drawer Session Actions (`SPOKE-01.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-3) In the Spoke Chat session drawer, individual actions are consolidated into an overflow ellipsis (`...`) popup menu offering **"Copy all text"**, **"Rename"**, and **"Delete"**. Tapping "Copy all text" serializes the full active branch with conversational speaker attribution (`User:` / `<model name>:`) to the system clipboard with toast confirmation.
*   **Streaming Response Reactivity & Recomposition Synchronization (`SPOKE-01.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-4) Real-time text token deltas, thinking buffers, and `InferenceEvent.Complete` triggers propagate through Compose observable state on `displayMessages` immediately, preventing hangs where the modality indicator or message bubble remains stuck in "Generating" until manually navigating historical chats.

### 1.3 UI Components & Theme Styling (`SPOKE-02.1`..`SPOKE-02.9`)
*   **Pure Kotlin Syntax Highlighter (`SPOKE-02.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-1) High-performance lexer tokenizes 18+ programming languages (Kotlin, Java, Python, TypeScript, JavaScript, C, C++, Rust, Go, SQL, Bash, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP) into Compose `AnnotatedString` using the VS Code Dark+ color palette, complete with language badges, 1-tap clipboard copy, and horizontal scrolling.
*   **Markdown Heading Theming (`SPOKE-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-2) `MarkdownText` heading styles (`#`, `##`, `###`) inherit `MaterialTheme.colorScheme.onSurface` (or explicitly `#E0E0E0` / `#FFFFFF` in dark mode) to avoid contrast drops or hardcoded black text on dark backgrounds.
*   **Context Speedometer Gauge (`SPOKE-02.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-3) Live token utilization gauge bound to the active model's context window (`maxContextTokens`), triggering an amber/red warning at $>70\%$ capacity.
*   **Inference-Driven Context Compaction (`SPOKE-02.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-4) Tapping the gauge triggers semantic compaction: replacing naive truncation with an on-device inference prompt (`prompt = "Summarize the preceding conversation into a dense memory anchor..."`) that summarizes ancestral history into a dense `Context Memory Anchor` node (`route = "Context Memory Anchor"`), reclaiming $\ge 80\%$ context headroom without hard clipping.
*   **Header Greeting & Name Preferences (`SPOKE-02.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-5) Greeting logic formats display names cleanly without possessive apostrophes (e.g., "Good morning, Lev"). An overflow "Edit name" dialog (*"What should Spoke Chat call you?"*) stores custom naming in local preferences (`spoke_chat_prefs`) without requiring account access or OS contact permissions. Reverting to device name is supported.
*   **Welcome Ambient Gradient (`SPOKE-02.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-6) Idle chat background features a subtle green radial/vertical gradient (similar to Gemini's ambient blue) with an entrance pulse animation, fading smoothly to neutral dark (`#121212`) when the first turn starts.
*   **Badge Pruning & Decluttering (`SPOKE-02.7`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-7) Chips above the message composer retain only primary session state (active model chip and voice status); secondary runtime metadata moves into an expandable drawer/info row.
*   **Continuous Voice Waveform Canvas (`SPOKE-02.8`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-8) Full-screen dynamic sinusoidal multi-layer waveform rendered in Compose `Canvas` reacting in real-time to microphone RMS amplitude.
*   **Inline Math & LaTeX Symbol Glyph Rendering (`SPOKE-02.9`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-9) `MarkdownText` inline parser unwraps inline math expressions bounded by `$...$`, converts common LaTeX mathematical operators (`\times` -> `×`, `\approx` -> `≈`, `\cdot` -> `·`, `\le` / `\leq` -> `≤`, `\ge` / `\geq` -> `≥`, `\pm` -> `±`, `\degree` -> `°`, and Greek letters) into Unicode glyph symbols, ensuring consistent mathematical readability across chat bubbles. Markdown tables (`|:--- |:---`) render as bordered, horizontally scrollable grids; `_`/`_{}` subscripts (math-only) and `^{}` superscripts convert to Unicode without stray braces; extended operator/logic glyphs are mapped; and math nested inside `**bold**` / `*italic*` is parsed so no literal `$` appears.

---

## 2. 3-Level Conversation Inspector (`SPOKE-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03)

BindX provides a chat-first 3-level audit inspection interface to inspect privacy, latency, and tokens:

```
┌────────────────────────────────────────────────────────┐
│ Level 1: App Rollup Table                              │
│ Connected apps, permissions, session counts, icons     │
├────────────────────────────────────────────────────────┤
│ Level 2: Session Browser                               │
│ Collapsible sessions, timestamps, IDs, turn counts     │
├────────────────────────────────────────────────────────┤
│ Level 3: Turn Audit & Chat-First Transcript            │
│ LLM Spine, TTFT/TPS metrics, Think tags, Audio links   │
└────────────────────────────────────────────────────────┘
```

### 2.1 Level 1 & 2: App Rollup Table & Session Browser (`SPOKE-03.1`)
*   **App Rollup Table (`SPOKE-03.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1) Displays connected applications sorted by activity, surfacing launcher icons, message counts, session counts, granted modalities, and last-used timestamps.
*   **Session Identification (`SPOKE-03.1.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1-1) Header reports `"X sessions across Y apps"`. Sessions are individually collapsible sections displaying name, start time, ID, and turn counts. In the collapsed state, the title is displayed as a single-line truncated preview; when expanded, it renders the full untruncated session title across multiple lines without displacing badges or action controls.
*   **Sticky Header & System Back Navigation (`SPOKE-03.1.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-03-1-2) Solves deep-drill navigation friction in Conversation Inspector. The app/session navigation header remains sticky or dynamically animates (hides on downward scroll to optimize reading viewport, immediately reappears on upward scroll) with a visible Back button. Hooks Android `BackHandler` so system back gestures navigate up the hierarchy (Turn Audit -> Sessions List -> Apps Rollup) instead of exiting the dashboard.

### 2.2 Level 3: Turn Audit Transcript & Filtering (`SPOKE-03.2`)
*   **Primary Spine (`SPOKE-03.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2) `TEXT_LLM` bubbles form the transcript spine. Consecutive TTS audio chunks attach directly to the related assistant bubble (`sessionId`); STT attaches as preceding voice metadata on user turns.
*   **Layer Filter Chips:**
    *   **Think Chip (`#FFD54F`):** Toggles visibility of native `<think>` reasoning traces.
    *   **System Chip (`#80D8FF`):** Toggles system instructions. Consecutive identical system prompts within a session are deduplicated (`SPOKE-03.2.1`).
    *   **Voice Chip (`#81C784`):** Default **OFF** (hides timing panels and model tags; playback/speak controls remain visible). **ON** expands full spoken chunks, WAV file paths, and chunk durations.
    *   **Images Chip (`#CE93D8`):** (`SPOKE-03.2.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-03-2-2)) Toggles visibility of inline generated and attached images. When collapsed, renders a compact thumbnail or single-line badge with tap-to-expand chevron, preventing large images from dominating vertical transcript scroll.
*   **Permanent Playback Controls:** Play, pause, and restart controls for attached audio are never hidden by filter chips.
*   **Session System Prompt Deduplication (`SPOKE-03.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-1) When consecutive turns within an audited session share an unchanged system prompt, the system instructions chip is suppressed on subsequent turns to reduce visual clutter.
*   **Inspector Markdown Transcript Rendering (`SPOKE-03.2.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-3) Message text and thinking traces in Inspector Level 3 Turn Audit render markdown and inline math via shared `:bindx-common` [`CommonMarkdownRenderer`](../../bindx-common/src/main/kotlin/org/bindx/runtime/common/ui/markdown/CommonMarkdownRenderer.kt) and [`MarkdownParser`](../../bindx-common/src/main/kotlin/org/bindx/runtime/common/ui/markdown/MarkdownParser.kt), guaranteeing visual parity, heading typography, scrollable tables, copyable code cards, and LaTeX math glyphs with Spoke Chat.
*   **Unified Inspector Collapsible Disclosure UI (`SPOKE-03.2.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-4) Standardizes all collapsible disclosure sections in `InspectorTurnItem` (System Instructions, Previous Context, Thinking Process) to use a unified header row design with modality icons, item/character count badges, and expand/collapse chevrons (`ExpandMore` / `ExpandLess`), deprecating mismatched text-only buttons.
*   **Flattened Inspector Image Container & Header Cleanliness (`SPOKE-03.2.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-5) Flattens the 4-level deep container nesting around image thumbnails in the Inspector to reclaim horizontal width on mobile viewports. Removes redundant `Icons.Default.Image` preceding the clock emoji in image specifications headers.
    *   *Media Specs Layout:* Text directly beneath the thumbnail card (e.g. `"15.2s • 512x512 px PNG • ..."`) wraps responsively across lines without horizontal ellipsis truncation (awaiting verification via Task 20).
*   **Raw / Unformatted Response Inspection Toggle (`SPOKE-03.2.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-6) Inspector Level 3 Turn Audit provides a formatting toggle button on the bottom right of the assistant card's tokens row (`Tokens: # in / # out`), allowing users to switch between formatted markdown and raw unformatted token responses. Formatting is enabled **ON by default** (rendering headers, code blocks, tables, and math glyphs via shared `CommonMarkdownRenderer`, while stripping redundant model-generated "Thinking Process:" headings). When toggled to raw mode, the card renders the exact unformatted string returned from inference in a monospaced view, preserving all delimiters and token fragments for verification and audit.
*   **Model Loading vs. Generation Latency (`SPOKE-03.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-3) Displays cold model load duration separately from generation (e.g., `Load: 1.24s • Gen: 2.10s • ⚡ 15.2 t/s`). Generation tok/s excludes load duration. TTFT is generation-relative.
    *   **Typed Envelope Delivery:** Latency and timing breakdowns (`loadMs`, `generationMs`, `ttftMs`, `isColdLoad`) are delivered exclusively out-of-band via typed fields in `InferenceStats` over `IInferenceCallback.onComplete(stats)`, maintaining a clean token pipe.
    *   **Bubble Latency Presentation:** Spoke chat bubbles render separate cold-load duration (`Load: 1.24s • Gen: 2.10s • ⚡ 15.2 t/s`) whenever `loadDurationMs > 0`.
    *   **Responsive Performance Stats Layout (`SPOKE-03.3.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-3-1) Refactors inspector performance statistics (load duration, generation latency, tokens per second, prompt and completion token counts) into a responsive, wrapped or stacked layout that fits cleanly on mobile screens without truncation or horizontal clipping.
    *   **Room Time-Series Performance Graphs (`SPOKE-08.1`, `ENG-13`):** Persists historical `ModelPerfSample` records in Room storage for interactive latency and tok/s trend analytics in BindX Manager and Inspector.
*   **Transcript Container Selection (`SPOKE-03.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-4) Raw prompts, token breakdowns, and debug JSON are selectable in `SelectionContainer`. Expanded thinking and voice details participate in selection, while collapsed chips are excluded via `DisableSelection`. Multi-turn selection applies conversational speaker attribution headers upon clipboard copy.
*   **Cross-Session Selection Attribution & Single Copy Button (`SPOKE-03.4.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-4-1) Single-session copy retains conversational speaker attribution (`User:\n...\n\n<Model Name>:\n...`). Copying across session boundaries injects headers with the full session title: `Session: <name> (ID: <id>, <timestamp>)`. Duplicate card-level copy buttons are removed in favor of a single copy button per session.
*   **Audio Hint Path Extraction (`SPOKE-03.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-5) In the target architecture, audio playback and replay controls bind directly to typed URI and size fields in `InferenceAuditEntity` or turn metadata models, eliminating fragile client regex parsing over conversational transcripts.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) Active implementation divergence (regex parsing over `[WAV Audio: N bytes, file: ...]` strings vs. structured entity fields) is tracked in [`SPEC_GAP.md#gap-eng-02`](SPEC_GAP.md#gap-eng-02).
*   **Mic Exclusivity Rule (`SPOKE-03.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-6) Client applications must never open an `AudioRecord` instance while Android's `SpeechRecognizer` is active (competing capture steals hardware mic). Platform turns log transcripts via `HubClient.recordSpokeAudit()`.
*   **Composer Long-Press Paste Support (`SPOKE-03.7`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-03-7) Compose `TextField` selection manager enables Paste on long-press alongside Copy and Cut.

### 2.3 Image Parameter Disclosure & Chevron Panels (`SPOKE-03.8`, `SPOKE-03.9`)
*   **Applied Diffusion Settings Disclosure (`SPOKE-03.8`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-8) For `TEXT_TO_IMAGE` turns, the Inspector displays the applied (resolved) parameter bag: steps, CFG scale, seed, negative prompt, `inspectAllSteps`, and resolution (fixed 512×512 on current QNN/SD), reflecting post-Hub governance values (not raw ask).
*   **Image Panel Details Chevron (`SPOKE-03.9`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-9) Generated and user-uploaded image panels in Spoke Chat and BindX Inspector expose a details chevron. Generated panels show applied diffusion parameters. User-uploaded panels show image source (Camera vs. Gallery) and folder/filename. Loading preview placeholders use fixed bounding boxes to prevent layout shifts.

---

## 3. Full-Duplex VoIP Audio Architecture & Barge-In (`SPOKE-04`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04)

Standard Android `TextToSpeech` and `SpeechRecognizer` hide internal audio pipelines, making reliable acoustic echo cancellation (AEC) and low-latency barge-in impossible. BindX establishes a strict boundary separating **Physical Audio I/O** from **Pure Neural Inference**:
1. **Physical Audio I/O & Duplex Management:** Encapsulated entirely client-side in a dedicated helper library (`:audio-duplex`), managing all Android hardware HAL sessions, acoustic echo cancellation, and barge-in gating.
2. **Pure Neural Transform Engine:** The BindX Runtime Daemon (`:bindx-service`) and Inference Worker (`:inference_worker`) operate strictly as pure DSP and neural transform engines ($\text{PCM in} \rightarrow \text{Text out}$; $\text{Text in} \rightarrow \text{PCM out}$). They touch zero Android hardware audio APIs (`AudioRecord`, `AudioTrack`, `AudioManager`, `AcousticEchoCanceler`, `NoiseSuppressor`).
3. **Circular SharedMemory Audio Transport:** Replaces double-hop Binder parcels with a circular `SharedMemory` ring buffer (~64 KB) supervised by the daemon.

```mermaid
flowchart TD
    subgraph HardwareHAL["Device Audio Hardware (HAL)"]
        Speaker["Speakerphone / Headset"]
        Mic["Microphone (Hardware Input)"]
    end

    subgraph ClientDuplex[":audio-duplex Client Helper Library"]
        direction TB
        VoipMgr["VoipSessionManager<br/>• MODE_IN_COMMUNICATION<br/>• USAGE_VOICE_COMMUNICATION focus<br/>• Paired AudioRecord/AudioTrack (16 kHz mono)<br/>• Hardware AEC & NoiseSuppressor hook<br/>• WebRTC AEC3 software fallback"]
        BargeCoord["BargeInCoordinator<br/>• Post-AEC Silero VAD (v5 ONNX)<br/>• 150-250ms transient suppression window<br/>• 200-300ms sustained speech gate<br/>• Atomic turn counter & state machine"]
        TrackFlush["Track Flush & Cancellation<br/>• AudioTrack.flush()<br/>• bindxClient.cancelInference()<br/>• State -> LISTENING"]
    end

    subgraph DaemonAudit["BindX Daemon (:bindx-service) [Supervisor & Audit]"]
        RingSuper["SharedMemory Ring Buffer Supervisor<br/>• Holds Read/Write descriptor (~64 KB)<br/>• Passes Read-Only descriptor to Worker<br/>• advanceAudioWritePointer() index pings (<1 KB AIDL)<br/>• Real-time byte metrics & WAV retention dumps"]
    end

    subgraph WorkerCompute["Inference Worker (:inference_worker) [Pure Compute]"]
        SherpaEng["SherpaSttEngine (Pure Transform)<br/>• Consumes raw PCM from Read-Only Ashmem<br/>• Direct ByteBuffer access (0 Android audio APIs)"]
        PiperEng["PiperTtsEngine (Pure Transform)<br/>• Synthesizes raw PCM to Lane 2 pipe<br/>• Zero Android audio APIs"]
    end

    Mic --> VoipMgr
    VoipMgr --> BargeCoord
    BargeCoord -->|"Barge-In Asserted"| TrackFlush
    TrackFlush -.->|"cancelInference()"| RingSuper
    VoipMgr -->|"Direct PCM Frame Write"| RingSuper
    VoipMgr <-.->|"Shared audioSessionId"| VoipMgr
    PiperEng -->|"Lane 2 Streamed PCM"| VoipMgr
    VoipMgr --> Speaker
    RingSuper -->|"Direct Read-Only Ashmem"| SherpaEng
```

### 3.1 Session Pairing & Routing Protocol (`SPOKE-04.1`, `SPOKE-04.2`)
*   **Encapsulation in `:audio-duplex`:** All Android hardware HAL and telephony routing logic is isolated in `:audio-duplex` under `VoipSessionManager`:
    *   **Audio Mode:** Sets `AudioManager.mode = MODE_IN_COMMUNICATION` and `speakerphoneOn = true` (or routes to Bluetooth SCO/headset).
    *   **Focus:** Acquires audio focus using `USAGE_VOICE_COMMUNICATION`.
    *   **Session Pairing (`SPOKE-04.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-1) Pairs `AudioRecord` (16 kHz 16-bit linear mono) and `AudioTrack` with an identical `audioSessionId`.
    *   **Hardware DSP Attachment (`SPOKE-04.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-2) Attaches system `AcousticEchoCanceler` and `NoiseSuppressor` to the shared session ID.
    *   **Software AEC Fallback:** If `AcousticEchoCanceler.isAvailable() == false` (e.g. emulators or budget chipsets lacking hardware DSP AEC), routes playback and capture PCM through embedded WebRTC AEC3 software fallback.
*   **Direct Synthesis Playback:** Synthesized BindX TTS plays as raw PCM written directly to the paired `AudioTrack`. Platform `android.speech.tts.TextToSpeech` is always a row in `SPOKE-07.15`, playing only when selected.
*   **Streaming Synthesis Fallback Synchronization (`SPOKE-04.1`):** In `TtsPlayback`, chunked neural Piper synthesis streams into an ordered `PlaybackItem` event queue. When an on-device chunk fails (e.g. unsupported Cyrillic/multilingual script or null payload), the producer drains remaining text into a fallback event and enqueues it. The consumer completes playing any active `MediaPlayer`/`AudioTrack` WAV chunks before initiating platform `TextToSpeech` on the fallback text. Defensive mutual exclusion resets any active media player before platform speech begins, eliminating dual/overlapping playback and premature audio focus abandonment.
    *   *Natural Inter-Sentence Pacing:* Between consecutive spoken sentence items, `TtsPlayback` inserts a 250–350ms silence pause before dispatching the next `MediaPlayer` playback or platform speech utterance, preventing rushed, unnatural pacing.
*   **Sample Rate Matching:** Maintains identical 16 kHz sample rates across input and output. Rebuilds the audio session upon routing changes (e.g., speaker to Bluetooth).
*   **Continuous Mic Capture:** Never stops or pauses `AudioRecord` when TTS begins playback; stopping capture destabilizes hardware echo cancellation reference loops.
*   **Architectural Dependency (`ENG-03`, `IPC-04`):** The VoIP AEC pipeline is tightly coupled to the streaming STT loop to eliminate acoustic feedback where the microphone captures speakerphone TTS and transcribes its own output.
*   **Replay Isolation:** Tapping the speaker icon on chat transcript cards executes one-shot playback; it remains completely isolated from the duplex VoIP state machine.
*   **Acoustic Isolation Requirement:** Hardware AEC must achieve $\ge 15\text{ dB}$ attenuation on physical devices (`TC-SPK-004`). Emulators lack physical acoustic coupling and report `AcousticEchoCanceler.isAvailable() == false`, verified via WebRTC AEC3 fallback and headless byte-stream testing.
*   **Deferred Numeric Gate:** `TEST_AEC_ECHO_ISOLATION` attach path is verified on SM-S938U; measured `deltaDb>=15` remains open and is carried to Sprint 15.

### 3.2 Barge-In Gating & State Machine Protocol (`SPOKE-04.3`, `SPOKE-04.4`)
*   **Client-Side `BargeInCoordinator`:** Encapsulated in `:audio-duplex`:
    *   **Post-AEC Silero VAD (`SPOKE-04.3`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04-3) Consumes post-AEC PCM through client-side Silero VAD (v5, ~2 MB).
    *   **Transient Suppression Gate:** Drops audio events during the first 150–250ms of TTS playback to prevent acoustic onset false-triggers.
    *   **Sustained Energy Gate:** Requires 200–300ms of continuous post-AEC speech energy via Silero VAD before asserting barge-in.
    *   **Interrupt Execution:** On confirmed barge-in: instantly flushes `AudioTrack` buffer, cancels active generation via `bindxClient.cancelInference()`, resets STT recognition state, and transitions immediately to `LISTENING`.
    *   **Atomic State Machine:** Governed by an `AtomicInteger` turn counter: `IDLE -> LISTENING -> THINKING -> SPEAKING`. Stale turn callbacks are dropped.
*   **Interim Tap-to-Stop Strategy (`SPOKE-04.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-4) Tap-to-stop voice interruption is active until the full hardware AEC VoIP loop is deployed.
*   **Multi-Lingual Speech Chunk Queue Synchronization & Locale Fallback (`SPOKE-04.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-5) Synchronizes sentence chunk synthesis across language boundaries. Prevents race conditions during engine fallback where unsupported phoneme chunks cause the sentence channel to drop subsequent chunks, routing unsupported languages cleanly through platform `TextToSpeech` without skipping sentences.
    *   *Intra-Sentence Mixed Script Segmentation (`SPOKE-04.5`):* Segments mixed-language sentences at script boundaries (e.g., Russian Cyrillic words within Latin English sentences) into script-homogeneous fragments via `SpeechTextSanitizer.segmentByScript` and `splitSentencesAndScripts`. Latin spans stream through Piper neural TTS while Cyrillic/non-Latin spans route directly to platform `TextToSpeech` with auto-detected locale (`Locale("ru")`, etc.) without skipping words, preserving natural 300ms inter-sentence pacing.
    *   *Speech Sanitization, Normalization & Pacing (`SPOKE-04`, `SPOKE-04.1`):* `EnglishG2P` resolves English compound terms (e.g. `spacetime` -> `space-time`, `wormhole`, `timescale`) via recursive subword decomposition without hardcoded UI dictionaries. `SpeechTextSanitizer` expands decimals (e.g. `5.3` -> "five point three"), large numbers with commas or trailing zeros (e.g. `100,000,000,000,000` -> "one hundred trillion"), scientific notation with positive/negative exponents and ASCII/LaTeX multiplication (e.g. `5.3 x10^22` -> "five point three times ten to the twenty-two", `$10^{-35}$` / `10⁻³⁵` -> "ten to the negative thirty-five"), and Unicode superscripts (`⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻`). `TtsPlayback` inserts a natural 300ms pause (`INTER_SENTENCE_PAUSE_MS = 300L`) between consecutive sentence chunks and treats linebreaks as pause boundaries.
*   **Expanded Thinking Bubble Speech Synthesis Inclusion (`SPOKE-04.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-6) When triggering manual speech synthesis via the chat message "Read aloud" speaker button, if the thinking bubble is expanded, sanitized thinking reasoning is synthesized and played before the assistant answer.
*   **Markdown Table Row-by-Row Speech Formatting (`SPOKE-04.7`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-04-7) Preserves textual contents inside markdown tables during speech synthesis (`Option A`). Separator rows (`|---|---|`) and structural pipe characters are stripped, while cell contents within header and data rows are joined with natural comma prosody and terminated by period boundaries, reading table data row-by-row without losing tabular information.
*   **Alphanumeric Acronym & IP Address Speech Normalization (`SPOKE-04.8`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-04-8) Generalizes acronym detection to treat mixed alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) as acronyms with letter-by-letter and digit pronunciation without hardcoded dictionaries. Normalizes IPv4 address octets digit-by-digit with comma pauses between octets (e.g., `"one nine two, dot one six eight, dot one, dot one."` - `Option A`) to eliminate monotone slurring.
*   **Spoke Regenerate Active TTS Immediate Cancellation (`SPOKE-04.9`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-04-9) Immediately halts active TTS playback and purges in-flight synthesized sentence chunks via `audioAssistant.stopPlayback()` whenever turn regeneration is initiated or a new turn is submitted in Spoke Chat.

---

## 4. Session Lifecycle, Diarization, Analytics & Crash Logging (`SPOKE-05`..`SPOKE-09`)

### 4.1 Session Lineage & Model Switching (`SPOKE-05.1`, `SPOKE-05.2`)
*   **Lifecycle Primitives & Authoritative Namespacing (`SPOKE-05.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-1) Exposes session mint and continue operations over AIDL, propagating parent and branch IDs to audit tables. To prevent cross-app collision or takeover, the daemon enforces authoritative session key namespacing: `CanonicalSessionId = "${callingUid}:${callingPackage}:${clientSessionId}"`. Turns submitted without a session ID are automatically minted a unique ephemeral key (`ephemeral-${UUID.randomUUID()}`), deprecating un-namespaced omit-ID pooling into empty-string audit sinkholes.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) Active implementation divergence (un-namespaced raw client session IDs and shared empty sinkhole) is tracked in [`SPEC_GAP.md#gap-ipc-05`](SPEC_GAP.md#gap-ipc-05).
*   **Mid-Session Model Switch Context Card (`SPOKE-05.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-2) Switching models mid-chat collapses prior history into a card: `(Previous context from other model)`.

### 4.2 Client Preprocessing & Diarization (`SPOKE-06.1`, `SPOKE-06.2`)
*   **Edge Silence Suppression (`SPOKE-06.1`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-06-1) Client SDK Silero VAD in `:hub-client-sdk` filters mic silence before Binder dispatch, dropping inactive buffers.
*   **Speaker Diarization (`SPOKE-06.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-06-2) Clusters audio embeddings to label speakers ("Speaker 1", "Speaker 2"). Evaluates native lightweight C++ runtimes including [`parakeet.cpp`](https://github.com/mudler/parakeet.cpp) for offline speaker embedding extraction, diarization clustering, and persistent speaker name recall/registry in conversational and meeting apps (`:apps:smart-notes`).

### 4.3 Multimodal Voice HUD & Image Actions (`SPOKE-07.1`..`SPOKE-07.11`)
*   **Multimodal Voice Hooks (`SPOKE-07.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-1) Camera capture or SAF attachment (`ACTION_OPEN_DOCUMENT`) during voice overlay preserves session state. To conserve mobile RAM and memory bus bandwidth, attached images are scaled client-side to the active vision model's patch ceiling (max 1024px on the long edge, $\le 4.2\text{ MB}$ per frame) before packing into dynamically sized Lane 3 `SharedMemory` ($\le 42\text{ MB}$ for 10 frames), or passed as compressed JPEG/WebP streams via `ParcelFileDescriptor` (~1.5–2 MB per frame). In-tree turn caps at 10 attachments and avoids allocating static 331 MB buffers. Verified on device with Gemma 4 GGUF/mmproj and LiteRT.
*   **Attached Photo Thumbnails (`SPOKE-07.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-2) Displays inline thumbnail previews of attached photos in message bubbles while cached in app-private storage (`attachments/`). Picked image streams are copied from transient `content://` URIs upon selection into private storage with persistent `file://` URIs to ensure reliable rendering across session reloads and process recreation. If pruned or evicted, falls back to a compact chip with filename and MIME type.
    *   *Pre-Send Draft Attachment Preview:* When attaching an image from camera or gallery, a draft thumbnail preview chip renders immediately in the composer input dock before pressing Send, confirming selection visually.
    *   *EXIF Orientation Correction:* Bitmap decoders inspect `ExifInterface.TAG_ORIENTATION` and apply corrective rotation matrices, ensuring vertical photos from the gallery do not render rotated sideways.
    *   *Original Filename Display:* The media card extracts and displays the original user-facing display name (`OpenableColumns.DISPLAY_NAME`) instead of exposing the internal private GUID-prepended cache filename (`<uuid>_name.jpg`).
*   **Slash Command & Intent Dispatch (`SPOKE-07.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-3) Composer supports `/image <prompt>` and `/draw <prompt>` with inline flags (`--steps`, `--cfg`, `--seed`, `--neg`), routing to `Modality.TEXT_TO_IMAGE`. Natural language prompts trigger a two-stage intent agent to extract positive and negative prompts.
*   **Image Generation Parameter Customization (`SPOKE-07.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-4) Pre-send parameter dialogs and slash command help popup allow tuning dials (steps, CFG scale, seed, negative prompt).
*   **Image Generation Timeout & Retry (`SPOKE-07.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-5) Sets a 60-second timeout for `TEXT_TO_IMAGE`; never auto-retries diffusion. Slash commands apply only to the composer turn that contains them. Automatic `TEXT_LLM` retry applies only to actual failures; completed turns are not re-sent. Inspector records every run.
*   **Context Token Sanitization (`SPOKE-07.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-6) Generated images contribute a flat 10 tokens to `calculateActiveTokens()`; historical images serialize into prompts as `[Generated Image: "$alt"]` rather than Base64 blobs. ChatScreen gauge dynamically binds active model's `contextWindow`.
*   **Interactive Image Viewer & Metrics (`SPOKE-07.7`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-7) Preview cards show dimensions, size (`%d×%d PNG • %d KB`), and generation latency (`⏱️ %.1fs`). Full-screen dark viewer supports saving to `Pictures/BindX` via MediaStore and clipboard copy via FileProvider.
*   **Image Preview Navigation Insets (`SPOKE-07.8`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-8) Fullscreen preview dialog applies window insets (`navigationBarsPadding()` / system bars) so Save and Copy actions remain accessible above system bars.
*   **Clipboard Cross-App Paste Compatibility (`SPOKE-07.9`):** [![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-spoke-07-9) Copied images must use `FileProvider` with `FLAG_GRANT_READ_URI_PERMISSION` and standard `image/png` MIME types for external app paste compatibility.
*   **Image-Only Bubble Action Gating (`SPOKE-07.10`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-10) Assistant turn action bars hide Speak and Replay on image-only bubbles, keeping Copy and Retry.
*   **Follow-Up Turn CHUNK Accounting (`SPOKE-07.11`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-11) Inbound token pipe drain asserts completion tokens against actual written `0x01` CHUNK frames (`PipedCallback.chunksWritten`), preventing false truncation error 508 on text turns following image generation. RAM-aware residency unloads diffusion before `TEXT_LLM` only when free RAM cannot fit the next load (`ENG-07.2`). 508 remains a real truncate error.

### 4.4 Modality Pipeline Routing & Decoupled Tool Delegation (`SPOKE-07.12`..`SPOKE-07.15`)

```mermaid
flowchart TD
    TopBar["Spoke Top Bar (Displays Text Engine Display Name Only)"]
    TopBar --> TapPanel["Tap Model Name: Opens Full-Screen Pipeline Panel"]
```

```mermaid
flowchart TD
    subgraph PipelinePanel["Full-Screen Pipeline Panel"]
        SpeechIn["Speech-In Slot (Streaming STT / Batch STT / Platform)"]
        VisionSlot["Vision Slot (Integrated Multimodal vs. Decoupled Tool)"]
        TextCenter["Center Slot: Primary Text Engine"]
        SpeechOut["Speech-Out Slot (Piper TTS / Platform TTS)"]
        ImageGen["Image Gen Slot (Dedicated QNN / SD Engine)"]

        SpeechIn --> TextCenter
        VisionSlot --> TextCenter
        TextCenter --> SpeechOut
        TextCenter --> ImageGen
    end

    subgraph VisionExecution["Vision Execution Routing"]
        Linked["Linked Multimodal (e.g., Gemma 4 + mmproj)<br/>Frames sent directly; describe in think tags"]
        Decoupled["Decoupled Tool Delegation<br/>Vision model describes photo -> Text model answers from text"]
    end

    VisionSlot --> Linked
    VisionSlot --> Decoupled
```

*   **Top Bar & Parking Strip Chrome:** Top bar displays the center text engine name only. Active inference modalities park on the fixed-size parking strip pill (`ENG-02.8`).
*   **Pipeline Panel Layout (`SPOKE-07.12`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-07-12)
    *   **Top Section:** Speech-In and Vision slots.
    *   **Center Section:** Selected primary Text LLM engine.
    *   **Bottom Section:** Speech-Out and Image Generation slots.
    *   **Card Styling:** Shared model cards with gray `#242424` fill and 1 dp outline; only the active slot retains a modality-colored outline (`#333333` for others). Native row detail is `"Included modality"` or `"Included modality • NK ctx"` in slot color.
    *   **Multimodal Link Prompts:** Unlinked vision or speech-in card shows italic amber *"Use multimodal link?"* before tier. Tapping that card or Decouple opens that slot's picker. Picking center model links it; picking another model unlinks. Linked satellite is hidden, and center card shows integrated line with no image count or audio duration.
    *   **Thinking Block Styling:** Markdown renders inside think blocks; blank lines stay inside open blocks. Image attachment does not toast; composer chip serves as confirmation. Document attachment toasts file size.
*   **Vision Link vs. Decouple Routing (`SPOKE-07.12`):**
    *   **Linked Multimodal:** Center model has native vision capabilities (`LocalModelEntity.pairedProjectorUriString`). Frames are sent directly to the center model; system instructions direct it to describe the scene in thinking tags and answer in output.
    *   **Decoupled Tool Delegation (Two-Pass Request):** If center model is text-only, an attached photo routes first to the vision model with instructions to describe the image. The resulting text descriptions are injected into the text model's prompt without passing raw frames. Assistant turn bubble heading renders `Name · Vision`. Spoke shows a single notification naming both models (noting if vision file is larger than text file).
    *   **Vision GPU Affordance & Timeout Resilience (`SPOKE-07.12.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-12-1) Calibrates memory affordance checks and execution timeouts so vision models like Gemma 4 E2B allocate on GPU rather than dropping to slow CPU inference, preventing premature 30s cancellation during two-pass decoupled turn execution.
*   **Remembered Pictures in Sessions (`SPOKE-07.13`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-13) Attached photos and text files are prefilled into the KV cache of that session (`ENG-15.6`). Subsequent questions on that session send text only while the cache is valid. A silent read uses the same `sessionId` without clearing the cache. Image copies follow `SPOKE-08.2` (14-day retention).
*   **Speech-In Transcription Tool (`SPOKE-07.14`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-14) Separates Streaming STT from Batch STT (Whisper) with a 30-second scrubber, hold-for-review composer drafting, and text card audio toggle. Detailed specifications are canonically defined in [`SPEC_STT.md#5-batch-transcription-vs-live-voice--audio-scrubber-spoke-0714-spoke-07141`](SPEC_STT.md#5-batch-transcription-vs-live-voice--audio-scrubber-spoke-0714-spoke-07141) and [`SPEC_STT.md#6-spoke-dictation-hold-for-review--composer-staging-spoke-0714-spoke-0715`](SPEC_STT.md#6-spoke-dictation-hold-for-review--composer-staging-spoke-0714-spoke-0715).
*   **Sequential Long Audio Chunking (`SPOKE-07.14.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-14-1) Splits audio exceeding 30 seconds into sequential 30-second mono 16 kHz float32 chunks without inter-chunk KV clearing. Detailed specifications are canonically defined in [`SPEC_STT.md#5-batch-transcription-vs-live-voice--audio-scrubber-spoke-0714-spoke-07141`](SPEC_STT.md#5-batch-transcription-vs-live-voice--audio-scrubber-spoke-0714-spoke-07141).
*   **Platform Speech Cards (`SPOKE-07.15`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-15) Speech-In and Speech-Out pickers always offer the platform recognizer (`SpeechRecognizer`) and synthesizer (`TextToSpeech`) with privacy warning notices. Detailed STT routing is canonically defined in [`SPEC_STT.md#6-spoke-dictation-hold-for-review--composer-staging-spoke-0714-spoke-0715`](SPEC_STT.md#6-spoke-dictation-hold-for-review--composer-staging-spoke-0714-spoke-0715).
*   **Spoke Chat Document Cache & Tool-Calling Reader Skill (`SPOKE-07.16`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-16) Implements a client-side document cache and skill execution engine in Spoke Chat for attached files (PDF, TXT, MD, CSV, DOCX). Attached documents are parsed and cached in app-private storage (`attachments/docs/`). Rather than naively concatenating full document contents into the prompt (which overflows constrained mobile LLM context windows), Spoke Chat registers tool-calling skills (`read_document_chunk(doc_id, offset, limit)`, `search_document(doc_id, query)`). The model issues structured tool calls during reasoning turns, and Spoke Chat executes the tool locally, returning the extracted text chunks into the conversation stream.
    *   *Architectural Boundary (Spoke App vs. BindX Service):* Skill definition, tool schema registration, and skill execution are managed **client-side within Spoke Chat**, not inside `:bindx-service`. This preserves the daemon's Zero-Internet boundary (`SEC-01`), avoids bloat and complex IPC proxying for custom app skills, and allows spoke apps to implement custom domain-specific tools (calculators, local file readers, authenticated web APIs) without platform privileges.

### 4.5 Retention, Attachments & Crash Diagnostics (`SPOKE-08`, `SPOKE-09`)
*   **Advanced Analytics & Retention UX (`SPOKE-08.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-08-1) Inspector exposes date range filters, scheduled purge policies, aggregate token/latency graphs, and JSON audit export/import.
*   **Request Attachment Cache & Thumbnails (`SPOKE-08.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-08-2) Request attachments (Lane 3 frames, documents) are stored in the Runtime cache (`attachment_cache/`) and pruned according to `audit_retention_days` (default 14 days, 0 = keep forever). Pruning affects only attachments, leaving `litert_cache/`, `tts_audio/`, and `stt_audio/` intact. The Inspector provides preview links and inline thumbnails (`SPOKE-08.2.1`).
*   **Inspector Cached Photo Thumbnail Preview (`SPOKE-08.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-08-2-1) Inline thumbnail previews in Inspector Level 3 Turn Audit with tap-to-expand while the cached attachment exists on disk.
*   **Automatic Crash Logging (`SPOKE-09.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09-1) Captures uncaught Kotlin/Java exceptions and native crashes for Runtime and Spoke Chat into an on-device ring buffer under private storage, with optional Inspector export and zero automatic network uploads.

---

## 5. Data Ownership & Retention Architecture (Spoke vs. Hub)

### 5.1 Data Partitioning & Ownership Boundaries

```mermaid
flowchart LR
    subgraph SpokeApp["Spoke Chat App (org.bindx.chat)"]
        Transcripts["Conversation Trees & Message History"]
        LiveTTS["On-Demand TTS Playback (No WAV archiving)"]
        MicDiscard["Immediate Mic PCM Discard (Zero prompt audio saved)"]
    end

    subgraph HubRuntime["BindX Daemon (org.bindx.runtime)"]
        AuditLog["Audit Database (Room AuditLogEntity)"]
        TTSRetention["TTS Output Artifacts (tts_audio/)"]
        STTRetention["stt_audio/ (Retained ONLY if Keep User Voice is ON)"]
        AttachmentCache["Request File Cache (attachment_cache/)"]
    end

    Transcripts -->|"Audit metadata via AIDL"| AuditLog
```

### 5.2 Automated Retention & Pruning Lifecycle

```mermaid
flowchart TD
    subgraph RetentionSources["Daemon Artifacts Subject to Retention Policy"]
        DB["Room Audit Database Records"]
        TTS["TTS Output Artifacts (tts_audio/)"]
        STT["STT Audio (stt_audio/ - Opt-In)"]
        Attach["Request File Cache (attachment_cache/)"]
    end

    RetentionSources -->|"audit_retention_days (Default 14 days, 0 = Keep Forever)"| PruneCycle["Prune Expired DB Rows,<br/>Audio WAVs & Cached Images"]
```

*   **Spoke Chat Ownership:**
    *   Owns conversation trees, edits, message text, and transcripts.
    *   Regenerates TTS speech on-demand; never archives synthesized audio files.
    *   **Never stores user voice prompts:** Microphone PCM is discarded immediately after transcription; utterances exist solely as text nodes.
*   **BindX Daemon Ownership:**
    *   Owns system audit records: prompt tokens, completion tokens, latency, routes, and TTS audio artifacts under `tts_audio/`.
*   **Configurable Retention Window:** Configurable retention (`audit_retention_days`, default 14 days, 0 = forever) automatically prunes Room audit records, audio artifacts, and cached attachments.
*   **Keep User Voice (Opt-In):** Explicit setting (default **OFF**). When disabled, the daemon redacts mic/STT audio from disk. When enabled, recordings are kept in `stt_audio/` for debugging replay.
*   **Platform Speech Privacy Warnings:** When using platform speech engines, Spoke Chat surfaces dialogs and persistent badges warning that audio or transcripts may leave the device.
