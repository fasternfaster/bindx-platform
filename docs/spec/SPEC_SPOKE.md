# Specification: Spoke UX, Observability & Voice Duplex (`SPOKE`)

This document defines the user experience, conversation graph engine, full-duplex VoIP audio pipeline, multi-level audit transparency, and multimodal pipeline interaction models for Spoke applications (e.g., `org.bindx.chat`).

## SPOKE-01 Conversational UX & State Engine
###### req-spoke-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Non-linear MessageNode conversation trees with editing forks and branch navigation.
Conversations are modeled as acyclic directed trees, with text selection and attribution, drawer session actions, streaming reactivity, tree management, search, follow-the-stream scroll and a turn watchdog.
**Summary:** Conversation Branching Tree Engine & Transcripts

### SPOKE-01.1 Non-Linear Tree Branching
###### req-spoke-01-1
[![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-spoke-01-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Regressed (Lev 2026-10-06): after regenerate/edit the chat view shows follow-ons from the prior sibling path as if they belonged to the new turn (`SPOKE-01.1.1`). Tree data must keep sibling history.
**Summary:** `ConversationTree` Non-Linear Fork State & Switcher
Conversations are modeled as acyclic directed trees rather than flat linear lists:
*   **Data Structure:** Every turn is a `MessageNode(nodeId, parentId, childrenIds, role, content, metadata)`.
*   **Non-Destructive Edits:** Editing an earlier prompt creates a new sibling fork under the same `parentId`, leaving the original branch intact.

#### SPOKE-01.1.1 Active Branch Path Display on Regenerate/Edit
###### req-spoke-01-1-1
[![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-spoke-01-1-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Defect: regenerate/edit is a new sibling branch; do not delete tree nodes. Chat view must show only the active path; navigate siblings via `< N / M >`.
*   **Active Branch Path Display on Regenerate/Edit ([`SPOKE-01.1.1`](#req-spoke-01-1-1)):** Regenerating an assistant turn, or editing a prompt and regenerating, creates a **new sibling branch** under the same parent. Do **not** delete or prune follow-on messages from the conversation tree; prior branch history remains intact as siblings. The chat transcript must show only the **active branch path** (ancestors plus descendants of the newly selected turn). Follow-ons that belong to a different sibling path must not appear as if they were children of the new turn. Users navigate between all retained branches with the existing `< N / M >` switcher controls.

```mermaid
graph TD
    Node1["Node 1: User Prompt"] --> Node2["Node 2: Assistant Reply A"]
    Node1 --> Node3["Node 3: Assistant Reply B (Forked Edit)"]
    Node2 --> Node4["Node 4: User Follow-up A"]
    Node3 --> Node5["Node 5: User Follow-up B"]
```

### SPOKE-01.2 Text Selection & Conversational Attribution
###### req-spoke-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Enables text selection across transcript bubbles and code cards.
**Summary:** Universal Text Selection (`SelectionContainer`)
*   **Universal Selection Container ([`SPOKE-01.2`](#req-spoke-01-2)):** Message bubbles across transcripts, code cards, and inspector panels wrap selectable spans inside Compose `SelectionContainer` so users can highlight, select, and copy arbitrary text fragments directly.

#### SPOKE-01.2.1 Gated Drag Attribution
###### req-spoke-01-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Injects User/Model headers across multi-bubble drag; raw for single; DisableSelection on collapsed details.
**Summary:** Multi-Bubble Conversational Attribution & Gated Selection
*   **Gated Drag Attribution ([`SPOKE-01.2.1`](#req-spoke-01-2-1)):**
    *   **Visual Purity:** Chat bubbles never display `"User:"` or model attribution names on-screen.
    *   **Multi-Bubble Drag Serialization:** Dragging selection across multiple distinct bubbles injects conversational speaker headers (`"User:"` or `"<model name>:"`) before each turn chunk, separated by `\n\n`.
    *   **Single-Bubble Copy:** Selecting text inside a single bubble copies raw text without injected speaker headers.
    *   **Collapsible Content Protection:** Collapsed secondary elements (such as thinking blocks or audio badges) are wrapped in `DisableSelection` to prevent accidental inclusion during drag gestures; expanded elements remain selectable.

#### SPOKE-01.2.2 Scrolled Selection Retention
###### req-spoke-01-2-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Retains selection handles when scrolled off-screen; persistent bottom dock.
**Summary:** Full Conversation Scrolled Selection Retention
*   **Scrolled Selection Retention ([`SPOKE-01.2.2`](#req-spoke-01-2-2)):** Active transcript items remain in composition via scrollable layouts so active selection handles persist without being cleared or dropped when scrolled off-screen. The `ChatInputDock` is anchored via `Scaffold(bottomBar = { ... })` with IME and navigation insets, preventing displacement by scrolling or keyboard appearance.

### SPOKE-01.3 Drawer Session Actions
###### req-spoke-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Consolidated ellipsis popup menu & full transcript branch serialization.
**Summary:** Drawer Session Ellipsis Actions (`Copy all text`, `Rename`, `Delete`)
*   **Drawer Session Actions ([`SPOKE-01.3`](#req-spoke-01-3)):** In the Spoke Chat session drawer, individual actions are consolidated into an overflow ellipsis (`...`) popup menu offering **"Copy all text"**, **"Rename"**, and **"Delete"**. Tapping "Copy all text" serializes the full active branch with conversational speaker attribution (`User:` / `<model name>:`) to the system clipboard with toast confirmation.

### SPOKE-01.4 Streaming Response Reactivity & Recomposition Synchronization
###### req-spoke-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Propagates text deltas and complete events to displayMessages Compose state immediately without history switch. Phone verified (Lev 2026-10-04).
*   **Streaming Response Reactivity & Recomposition Synchronization ([`SPOKE-01.4`](#req-spoke-01-4)):** Real-time text token deltas, thinking buffers, and `InferenceEvent.Complete` triggers propagate through Compose observable state on `displayMessages` immediately, preventing hangs where the modality indicator or message bubble remains stuck in "Generating" until manually navigating historical chats.

### SPOKE-01.5 Conversation Tree Management
###### req-spoke-01-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-01-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Future (Lev 2026-10-06): view conversation tree; rename, delete, or prune branches; pin branches to the history list.
**Summary:** Conversation Tree Management (View, Rename, Delete, Prune, Pin)
*   **Conversation Tree Management ([`SPOKE-01.5`](#req-spoke-01-5)):** Allow viewing the full conversation tree and managing branches: rename, delete, or prune branches, and pin selected branches to the session history list for quick recall.

### SPOKE-01.6 Search Conversations
###### req-spoke-01-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-01-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Future (Lev 2026-10-06): search conversations by message content or session name.
**Summary:** Search Conversations by Content or Name
*   **Search Conversations ([`SPOKE-01.6`](#req-spoke-01-6)):** Allow searching conversations by message content or session name from the history drawer / session list.

### SPOKE-01.7 Follow-the-stream scroll
###### req-spoke-01-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Lev 2026-10-08: while tokens stream, keep the bottom in view if the user is already following it. A manual scroll-up holds position. 2026-10-09: while following, the live timer stays put as lines are added; the growth is taken in the same layout pass. JVM: `FollowStreamTest`. Phone check is still open.
**Summary:** Follow-the-stream transcript scroll
*   **Follow-the-stream scroll ([`SPOKE-01.7`](#req-spoke-01-7)):** While an assistant turn is streaming, the transcript keeps the newest text in view. Each token, thinking delta, or growth of that bubble scrolls to the bottom when the user is already following the bottom. A manual scroll upward leaves the position alone until the user returns to the bottom. While that follow is on, the live in-bubble timer stays in one place as lines are added. The new height is added to the scroll offset in that same layout pass, so the timer does not jump down and then back up.

### SPOKE-01.8 Liveness-gated turn watchdog
###### req-spoke-01-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-8) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Override Lev 2026-10-08: a live load, think, or reply outruns the 300s text, 120s vision, and 60s image walls. Cancel only after the silence window with no heartbeat, token, partial, thinking, or diffusion progress. Do not tear down the worker. Phone: long paste died before the first token; some long replies were cut off.
*   **Liveness-gated turn watchdog ([`SPOKE-01.8`](#req-spoke-01-8)):** While the inference worker is alive, Spoke does not abort the turn and does not tear the worker down. Alive means a fresh worker heartbeat ([`IPC-01.2.1`](SPEC_IPC.md#req-ipc-01-2-1)), token, partial, thinking output, or diffusion progress. A long prompt that has not produced a first token yet, and a long reply that is still generating, both run to completion. That outruns the text 300s wall, the vision-describe 120s wall, and the image 60s wall. Spoke cancels only after silence: no heartbeat, token, partial, thinking, or diffusion progress for the existing idle window (35s on text and vision describe; the image idle value already in `InferenceCoordinator`). The 5s client-stall pipe write timeout and the 60s idle eviction between requests stay. Phone 2026-10-08: a long pasted query was cut off before the first token, and some long replies were cut off mid-answer.

---

## SPOKE-02 Live UI & Context Memory Compression
###### req-spoke-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Real-time context gauge and on-device semantic memory compression.
The chat UI covers components and theme styling, markdown and math rendering, the context speedometer, inference-driven context compaction, greetings, ambient visuals, badge pruning and the voice waveform.

### SPOKE-02.1 UI Components & Theme Styling
###### req-spoke-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** VS Code Dark+ tokenization across 18+ programming languages.
**Summary:** Pure Kotlin Syntax Highlighter (18+ Languages)
*   **Pure Kotlin Syntax Highlighter ([`SPOKE-02.1`](#req-spoke-02-1)):** High-performance lexer tokenizes 18+ programming languages (Kotlin, Java, Python, TypeScript, JavaScript, C, C++, Rust, Go, SQL, Bash, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP) into Compose `AnnotatedString` using the VS Code Dark+ color palette, complete with language badges, 1-tap clipboard copy, and horizontal scrolling.

### SPOKE-02.2 Markdown Heading Theming
###### req-spoke-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Markdown heading styles inherit onSurface to guarantee dark mode contrast.
**Summary:** Markdown Heading Theming (`###` Dark Mode Fix)
*   **Markdown Heading Theming ([`SPOKE-02.2`](#req-spoke-02-2)):** `MarkdownText` heading styles (`#`, `##`, `###`) inherit `MaterialTheme.colorScheme.onSurface` (or explicitly `#E0E0E0` / `#FFFFFF` in dark mode) to avoid contrast drops or hardcoded black text on dark backgrounds.

### SPOKE-02.3 Context Speedometer Gauge
###### req-spoke-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Phone 2026-10-08: compress lowered the gauge from 15% to 8%. The earlier "did not drop" note is withdrawn. Streaming throttle still publishes during a turn.
**Summary:** Context Speedometer Real-Time Gauge (>70% Warning)
*   **Context Speedometer Gauge ([`SPOKE-02.3`](#req-spoke-02-3)):** Live token utilization gauge bound to the active model's context window (`maxContextTokens`), triggering an amber/red warning at $>70\%$ capacity. The gauge **must** update incrementally as tokens stream into the active Spoke Chat turn (not only on turn completion), so long responses show rising utilization in real time. A context compress snaps `liveContextTokens` to `calculateActiveTokens()` in that same action. That count starts at the last `Context Memory Anchor`, so the turns still visible above the anchor do not raise the gauge. The number shown drops when the counted suffix is smaller. Phone 2026-10-08: compress lowered the shown context from 15% to 8%. The earlier report that the gauge did not move is withdrawn.

### SPOKE-02.4 Inference-Driven Context Compaction
###### req-spoke-02-4
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-02-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** On-device static Context Memory Anchor is in the product; LLM summary is still the target. The collapsed same-thread anchor passed on the phone (`SPOKE-02.4.1`).
**Summary:** Inference-Driven Context Compaction (LLM Memory Anchor)
*   **Inference-Driven Context Compaction ([`SPOKE-02.4`](#req-spoke-02-4)):** Tapping the gauge triggers semantic compaction: replacing naive truncation with an on-device inference prompt (`prompt = "Summarize the preceding conversation into a dense memory anchor..."`) that summarizes ancestral history into a dense `Context Memory Anchor` node (`route = "Context Memory Anchor"`), reclaiming $\ge 80\%$ context headroom without hard clipping. The on-device control already writes a static `Context Memory Anchor` (not the LLM summary) on the same thread, collapsed by default ([`SPOKE-02.4.1`](#req-spoke-02-4-1)). That collapsed thread passed on the phone.

#### SPOKE-02.4.1 Non-destructive memory anchor
###### req-spoke-02-4-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-4-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Phone 2026-10-08: one thread, faint collapsed "Context compressed" row, scrolling up shows the last turn. Gauge still drops. JVM: `ConversationTreeCompressTest`. 2026-10-09: an expanded anchor hides a leading Context Memory Anchor line when the header already says that. JVM: `ThinkingDisclosureTest`. That heading hide is not phone-checked.
**Summary:** Single-thread collapsed memory anchor
*   **Non-destructive memory anchor ([`SPOKE-02.4.1`](#req-spoke-02-4-1)):** Compressing inserts the `Context Memory Anchor` as the next message on the same thread, after the turns it summarizes. Earlier messages stay on that thread. The transcript is one scroll, so the user moves up to read the last thing said. The anchor is collapsed by default to a faint one-line "Context compressed" row. Tapping it expands the summary. Hide collapses it again. Compress does not add a root and does not require `< N / M >`. This replaces the earlier branch view, where the compressed transcript was only the anchor and the header switcher selected the previous root. A trailing user turn that has no reply moves under the anchor on this same thread and keeps its id, so the next reply still sees it. Later replies stay on this thread below the anchor. The gauge and the model prompt count and include only from the last anchor downward. A chat already saved with the anchor as its own root is folded back under the previous thread when the session opens, and that fold is saved. On an expanded anchor, a leading "Context Memory Anchor" line is hidden in the body when the bubble header already says that. Phone 2026-10-08: the first compress wiped the thread, and the branch-switcher build still hid the old turns. The single collapsed thread then passed on the phone.

### SPOKE-02.5 Header Greeting & Name Preferences
###### req-spoke-02-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Removes possessive apostrophes and provides local preference name editing.
**Summary:** Header Greeting & Name Formatting (Possessive Fix)
*   **Header Greeting & Name Preferences ([`SPOKE-02.5`](#req-spoke-02-5)):** Greeting logic formats display names cleanly without possessive apostrophes (e.g., "Good morning, Lev"). An overflow "Edit name" dialog (*"What should Spoke Chat call you?"*) stores custom naming in local preferences (`spoke_chat_prefs`) without requiring account access or OS contact permissions. Reverting to device name is supported.

### SPOKE-02.6 Welcome Ambient Gradient
###### req-spoke-02-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Idle background green radial gradient fading to dark on first message.
**Summary:** Welcome Ambient Gradient & Entrance Pulse Animation
*   **Welcome Ambient Gradient ([`SPOKE-02.6`](#req-spoke-02-6)):** Idle chat background features a subtle green radial/vertical gradient (similar to Gemini's ambient blue) with an entrance pulse animation, fading smoothly to neutral dark (`#121212`) when the first turn starts.

### SPOKE-02.7 Badge Pruning & Decluttering
###### req-spoke-02-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prunes chip clutter above composer to primary model/voice indicators.
**Summary:** Composer Badge Pruning & Expandable Metadata Row
*   **Badge Pruning & Decluttering ([`SPOKE-02.7`](#req-spoke-02-7)):** Chips above the message composer retain only primary session state (active model chip and voice status); secondary runtime metadata moves into an expandable drawer/info row.

### SPOKE-02.8 Continuous Voice Waveform Canvas
###### req-spoke-02-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Multi-layer sinusoidal Canvas waveform responding dynamically to mic RMS.
**Summary:** Continuous Sinusoidal Voice Waveform Canvas HUD
*   **Continuous Voice Waveform Canvas ([`SPOKE-02.8`](#req-spoke-02-8)):** Full-screen dynamic sinusoidal multi-layer waveform rendered in Compose `Canvas` reacting in real-time to microphone RMS amplitude.

### SPOKE-02.9 Inline Math & LaTeX Symbol Glyph Rendering
###### req-spoke-02-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-9) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Parses math delimiters ($...$, $$...$$, \(...\), \[...\]), nested fractions, roots, matrices, and LaTeX/KaTeX/MathJax symbols into Unicode glyphs and Compose BaselineShift typography (Sprint 8 Tasks 26 & 27).
**Summary:** Inline Math Delimiters & LaTeX Symbol Glyph Rendering
*   **Inline Math & LaTeX Symbol Glyph Rendering ([`SPOKE-02.9`](#req-spoke-02-9)):** `MarkdownText` inline parser unwraps inline math expressions bounded by `$...$` and `$$...$$`, converts common LaTeX mathematical operators (`\times` -> `×`, `\approx` -> `≈`, `\cdot` -> `·`, `\le` / `\leq` -> `≤`, `\ge` / `\geq` -> `≥`, `\pm` -> `±`, `\degree` -> `°`, and Greek letters) into Unicode glyph symbols, and renders full LaTeX, KaTeX, and MathJax block and inline mathematical formulas (fractions `\frac{a}{b}`, square roots `\sqrt{x}`, summations `\sum`, integrals `\int`, matrices, and delimiters `$$...$$`, `$...$`, `\(...\)`, `\[...\]`) across chat bubbles. Markdown tables (`|:--- |:---`) render as bordered, horizontally scrollable grids; `_`/`_{}` subscripts (math-only) and `^`/`^{}` superscripts convert across all multi-character sequences (e.g. $H_2O$, $CO_2$, $10^{22}$, $x_{12}$) without cutting off after the first character or leaving stray braces; extended operator/logic glyphs are mapped; and math nested inside `**bold**` / `*italic*` is parsed so no literal `$` appears.

### SPOKE-02.10 HTML Block & Interactive Canvas Preview
###### req-spoke-02-10
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-10) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
*   **HTML Block & Interactive Canvas Preview ([`SPOKE-02.10`](#req-spoke-02-10)):** When a reply contains HTML (including interactive canvas), Spoke offers **Code** vs **Preview**. Preview uses a hardware-accelerated **WebView** (or WebLayer) in the chat stream or an adjacent split panel (system Chromium: `rAF`, Canvas 2D, WebGL). Untrusted HTML/JS loads only in a **sandboxed iframe** with `sandbox="allow-scripts"` only (omit `allow-same-origin` → opaque/null origin); block cookie / `localStorage` / parent-DOM access. Canvas demos use a standard HTML5 document with `canvas#stage` plus the model script inside that iframe. Tracked in Sprint 20 (carried from Sprint 8); not a Compose HTML/CSS/JS engine.

---

## SPOKE-04 Full-Duplex VoIP Audio Architecture & Barge-In
###### req-spoke-04
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** VoIP duplex loop with hardware AEC, transient suppression, and Silero barge-in. Shipped recursive compound G2P ("spacetime"). Phone defects (Lev 2026-10-04) remediated in code (Sprint 8 Task 19): scientific notation powers without ^2 collision ("5.3 x10^22" -> "five point three times ten to the twenty-two"), decimal normalization ("5.3" -> "five point three"), large numbers with scale words ("100,000,000,000,000" -> "one hundred trillion"), colon pause tokens, pause animation halt, and newline pause boundaries; verified via CI unit tests, awaiting phone re-verification.
**Summary:** Full-Duplex VoIP Speak-Over (AEC)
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

### SPOKE-04.1 Session Pairing & Routing Protocol
###### req-spoke-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Paired AudioRecord and AudioTrack using shared audioSessionId. Phone volume buttons control active live-voice TTS through `STREAM_VOICE_CALL`; verified by Lev (2026-10-09).
**Summary:** VoIP Audio Routing & Session (`MODE_IN_COMMUNICATION`)

### SPOKE-04.2 Encapsulation in `:audio-duplex`
###### req-spoke-04-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Hardware reference loop achieving >=15 dB echo attenuation.
**Summary:** System AcousticEchoCanceler & NoiseSuppressor Hook
*   **Encapsulation in `:audio-duplex`:** All Android hardware HAL and telephony routing logic is isolated in `:audio-duplex` under `VoipSessionManager`:
    *   **Audio Mode:** Sets `AudioManager.mode = MODE_IN_COMMUNICATION` and `speakerphoneOn = true` (or routes to Bluetooth SCO/headset).
    *   **Focus:** Acquires audio focus using `USAGE_VOICE_COMMUNICATION`.
    *   **Session Pairing ([`SPOKE-04.1`](#req-spoke-04-1)):** Pairs `AudioRecord` (16 kHz 16-bit linear mono) and `AudioTrack` with an identical `audioSessionId`.
    *   **Hardware DSP Attachment ([`SPOKE-04.2`](#req-spoke-04-2)):** Attaches system `AcousticEchoCanceler` and `NoiseSuppressor` to the shared session ID.
    *   **Software AEC Fallback:** If `AcousticEchoCanceler.isAvailable() == false` (e.g. emulators or budget chipsets lacking hardware DSP AEC), routes playback and capture PCM through embedded WebRTC AEC3 software fallback.
*   **Direct Synthesis Playback:** Synthesized BindX TTS plays as raw PCM written directly to the paired `AudioTrack`. Platform `android.speech.tts.TextToSpeech` is always a row in [`STT-03.15`](SPEC_STT.md#req-stt-03-15), playing only when selected.
*   **Streaming Synthesis Fallback Synchronization ([`SPOKE-04.1`](#req-spoke-04-1)):** In `TtsPlayback`, chunked neural Piper synthesis streams into an ordered `PlaybackItem` event queue. When an on-device chunk fails (e.g. unsupported Cyrillic/multilingual script or null payload), the producer drains remaining text into a fallback event and enqueues it. The consumer completes playing any active `MediaPlayer`/`AudioTrack` WAV chunks before initiating platform `TextToSpeech` on the fallback text. Defensive mutual exclusion resets any active media player before platform speech begins, eliminating dual/overlapping playback and premature audio focus abandonment.
    *   *Natural Inter-Sentence Pacing:* Between consecutive spoken sentence items, `TtsPlayback` inserts a 250–350ms silence pause before dispatching the next `MediaPlayer` playback or platform speech utterance, preventing rushed, unnatural pacing.
*   **Sample Rate Matching:** Maintains identical 16 kHz sample rates across input and output. Rebuilds the audio session upon routing changes (e.g., speaker to Bluetooth).
*   **Continuous Mic Capture:** Never stops or pauses `AudioRecord` when TTS begins playback; stopping capture destabilizes hardware echo cancellation reference loops.
*   **Architectural Dependency ([`STT-02`](SPEC_STT.md#req-stt-02), [`IPC-04`](SPEC_IPC.md#req-ipc-04)):** The VoIP AEC pipeline is tightly coupled to the streaming STT loop to eliminate acoustic feedback where the microphone captures speakerphone TTS and transcribes its own output.
*   **Replay Isolation:** Tapping the speaker icon on chat transcript cards executes one-shot playback; it remains completely isolated from the duplex VoIP state machine.
*   **Acoustic Isolation Requirement:** Hardware AEC must achieve $\ge 15\text{ dB}$ attenuation on physical devices (`TC-SPK-004`). Emulators lack physical acoustic coupling and report `AcousticEchoCanceler.isAvailable() == false`, verified via WebRTC AEC3 fallback and headless byte-stream testing.
*   **Deferred Numeric Gate:** `TEST_AEC_ECHO_ISOLATION` attach path is verified on SM-S938U; measured `deltaDb>=15` remains open and is carried to Sprint 18.

### SPOKE-04.3 Barge-In Gating & State Machine Protocol
###### req-spoke-04-3
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Transient suppression (150-250ms) + 200-300ms continuous speech gate to halt TTS.
**Summary:** Post-AEC Silero VAD Barge-In Interrupt Loop

### SPOKE-04.4 Client-Side `BargeInCoordinator`
###### req-spoke-04-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Interim voice interruption active until full hardware AEC loop deploys.
**Summary:** Tap-to-Stop Voice Interruption (Interim Strategy)
*   **Client-Side `BargeInCoordinator`:** Encapsulated in `:audio-duplex`:
    *   **Post-AEC Silero VAD ([`SPOKE-04.3`](#req-spoke-04-3)):** Consumes post-AEC PCM through client-side Silero VAD (v5, ~2 MB).
    *   **Transient Suppression Gate:** Drops audio events during the first 150–250ms of TTS playback to prevent acoustic onset false-triggers.
    *   **Sustained Energy Gate:** Requires 200–300ms of continuous post-AEC speech energy via Silero VAD before asserting barge-in.
    *   **Interrupt Execution:** On confirmed barge-in: instantly flushes `AudioTrack` buffer, cancels active generation via `bindxClient.cancelInference()`, resets STT recognition state, and transitions immediately to `LISTENING`.
    *   **Atomic State Machine:** Governed by an `AtomicInteger` turn counter: `IDLE -> LISTENING -> THINKING -> SPEAKING`. Stale turn callbacks are dropped.
*   **Interim Tap-to-Stop Strategy ([`SPOKE-04.4`](#req-spoke-04-4)):** Tap-to-stop voice interruption is active until the full hardware AEC VoIP loop is deployed.

### SPOKE-04.5 Multi-Lingual Speech Chunk Queue Synchronization & Locale Fallback
###### req-spoke-04-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prevents sentence channel drop races and routes multi-language chunks cleanly through platform TTS fallback. Segments mixed-language sentences by script so foreign words route to platform TTS without skipping words (`TC-SPK-004`).
*   **Multi-Lingual Speech Chunk Queue Synchronization & Locale Fallback ([`SPOKE-04.5`](#req-spoke-04-5)):** Synchronizes sentence chunk synthesis across language boundaries. Prevents race conditions during engine fallback where unsupported phoneme chunks cause the sentence channel to drop subsequent chunks, routing unsupported languages cleanly through platform `TextToSpeech` without skipping sentences.
    *   *Intra-Sentence Mixed Script Segmentation ([`SPOKE-04.5`](#req-spoke-04-5)):* Segments mixed-language sentences at script boundaries (e.g., Russian Cyrillic words within Latin English sentences) into script-homogeneous fragments via `SpeechTextSanitizer.segmentByScript` and `splitSentencesAndScripts`. Latin spans stream through Piper neural TTS while Cyrillic/non-Latin spans route directly to platform `TextToSpeech` with auto-detected locale (`Locale("ru")`, etc.) without skipping words, preserving natural 300ms inter-sentence pacing.
    *   *Speech Sanitization, Normalization & Pacing ([`SPOKE-04`](#req-spoke-04), [`SPOKE-04.1`](#req-spoke-04-1)):* `EnglishG2P` resolves English compound terms (e.g. `spacetime` -> `space-time`, `wormhole`, `timescale`) via recursive subword decomposition without hardcoded UI dictionaries. `SpeechTextSanitizer` expands decimals (e.g. `5.3` -> "five point three"), large numbers with commas or trailing zeros (e.g. `100,000,000,000,000` -> "one hundred trillion"), scientific notation with positive/negative exponents and ASCII/LaTeX multiplication (e.g. `5.3 x10^22` -> "five point three times ten to the twenty-two", `$10^{-35}$` / `10⁻³⁵` -> "ten to the negative thirty-five"), and Unicode superscripts (`⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻`). `TtsPlayback` inserts a natural 300ms pause (`INTER_SENTENCE_PAUSE_MS = 300L`) between consecutive sentence chunks and treats linebreaks as pause boundaries.

### SPOKE-04.6 Expanded Thinking Bubble Speech Synthesis Inclusion
###### req-spoke-04-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Synthesizes thinking process before answer when manual speak is triggered on expanded thinking bubble. Phone verified (Lev 2026-10-04); note: pacing between sentences needs pause. 2026-10-09: a finished thinking block collapses to the faint chevron row, stays open while thinking runs, and a tap expands it. Read-aloud includes thinking only while that block is expanded. A leading Thinking Process line is hidden when the header already says that. JVM: `ThinkingDisclosureTest`. The collapse is not phone-checked.
*   **Expanded Thinking Bubble Speech Synthesis Inclusion ([`SPOKE-04.6`](#req-spoke-04-6)):** When triggering manual speech synthesis via the chat message "Read aloud" speaker button, if the thinking bubble is expanded, sanitized thinking reasoning is synthesized and played before the assistant answer. After thinking finishes and the answer starts, that block collapses to the same faint chevron row as "Context compressed". It stays open while thinking is still running. A tap expands it, and collapsing it returns to that faint row. A leading "Thinking Process" line is hidden in the thinking body, and in the answer, when that header already says it. Read-aloud includes thinking only while the block is expanded.

### SPOKE-04.7 Markdown Table Row-by-Row Speech Formatting
###### req-spoke-04-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Preserves text in table rows; strips delimiters and joins cells with commas and period row endings. Phone verified (Lev 2026-10-05).
*   **Markdown Table Row-by-Row Speech Formatting ([`SPOKE-04.7`](#req-spoke-04-7)):** Preserves textual contents inside markdown tables during speech synthesis (`Option A`). Separator rows (`|---|---|`) and structural pipe characters are stripped, while cell contents within header and data rows are joined with natural comma prosody and terminated by period boundaries, reading table data row-by-row without losing tabular information.

### SPOKE-04.8 Alphanumeric Acronym & IP Address Speech Normalization
###### req-spoke-04-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Phone 2026-10-08: `(555) 123-4567` and `192.168.1.1` both matched. Address is "one nine two point one six eight point one point one."
*   **Alphanumeric Acronym & IP Address Speech Normalization ([`SPOKE-04.8`](#req-spoke-04-8)):** Generalizes acronym detection to treat mixed alphanumeric tokens (e.g. `IPv4`, `IPv6`, `MP3`, `4K`, `3D`) as acronyms with letter-by-letter and digit pronunciation without hardcoded dictionaries. Normalizes IPv4 address octets digit-by-digit with the word "point" and no comma between octets (e.g., `"one nine two point one six eight point one point one."`).

### SPOKE-04.9 Spoke Regenerate Active TTS Immediate Cancellation
###### req-spoke-04-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-9) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Halts active TTS playback and purges pending audio chunks when turn regeneration or new message occurs. Verified in VoicePlaybackCoordinatorTest.
*   **Spoke Regenerate Active TTS Immediate Cancellation ([`SPOKE-04.9`](#req-spoke-04-9)):** Immediately halts active TTS playback and purges in-flight synthesized sentence chunks via `audioAssistant.stopPlayback()` whenever turn regeneration is initiated or a new turn is submitted in Spoke Chat.

---

## SPOKE-05 Attachment Preservation on Branching
###### req-spoke-05
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-005`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** AIDL session lifecycle primitives and mid-session model switch history cards.
**Summary:** Session Lifecycle & Lineage
*   **Attachment Preservation on Branching ([`SPOKE-05`](#req-spoke-05), [`VIS-07.2`](SPEC_VISION.md#req-vis-07-2)):** Forking or editing a prompt that has attachments preserves those attached media items (e.g. photos/documents) on the branched node by default, ensuring multi-modal turns retain their attached frames upon re-execution.
*   **Inline Branch Switcher:** Assistant turns with multiple alternatives render an inline branch selector (`< N / M >`) to toggle between branches.

### Session Lifecycle, Diarization, Analytics & Crash Logging ([`SPOKE-05`](#req-spoke-05)..[`SPOKE-09`](#req-spoke-09))

### SPOKE-05.1 Session Lineage & Model Switching
###### req-spoke-05-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-005`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) [`GAP-IPC-05`](SPEC_GAP.md#gap-ipc-05) \|Propagates parent and branch session identifiers into audit tables with authoritative caller UID and package namespacing.
**Summary:** Session Mint, Continue & Authoritative Namespacing

### SPOKE-05.2 Lifecycle Primitives & Authoritative Namespacing
###### req-spoke-05-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-005`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Collapses ancestral turns into context card when switching models mid-chat.
**Summary:** Mid-Session Model Switch Ancestral Context Card
*   **Lifecycle Primitives & Authoritative Namespacing ([`SPOKE-05.1`](#req-spoke-05-1)):** Exposes session mint and continue operations over AIDL, propagating parent and branch IDs to audit tables. To prevent cross-app collision or takeover, the daemon enforces authoritative session key namespacing: `CanonicalSessionId = "${callingUid}:${callingPackage}:${clientSessionId}"`. Turns submitted without a session ID are automatically minted a unique ephemeral key (`ephemeral-${UUID.randomUUID()}`), deprecating un-namespaced omit-ID pooling into empty-string audit sinkholes.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) Active implementation divergence (un-namespaced raw client session IDs and shared empty sinkhole) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ipc-05).
*   **Mid-Session Model Switch Context Card ([`SPOKE-05.2`](#req-spoke-05-2)):** Switching models mid-chat collapses prior history into a card: `(Previous context from other model)`.

#### Multimodal Voice HUD & Attachment Ingestion ([`VIS-07.1`](SPEC_VISION.md#req-vis-07-1), [`VIS-07.2`](SPEC_VISION.md#req-vis-07-2))

*   **Multimodal Voice Hooks ([`VIS-07.1`](SPEC_VISION.md#req-vis-07-1)):** Camera capture or SAF attachment (`ACTION_OPEN_DOCUMENT`) during voice overlay preserves session state. Attached images are scaled client-side to the **active model's visual budget** (Gemma soft-token budgets per [`VIS-07.1.1`](SPEC_VISION.md#req-vis-07-1-1); other towers retain their native patch ceilings) before Lane 3 dispatch ($\le 42\text{ MB}$ for 10 frames). Detailed specifications are canonically defined in [`SPEC_VISION.md#61-multimodal-voice-hud--attachment-hooks-spoke-071`](SPEC_VISION.md#req-vis-07).
*   **Attached Photo Thumbnails ([`VIS-07.2`](SPEC_VISION.md#req-vis-07-2)):** Displays inline thumbnail previews of attached photos in message bubbles while cached in app-private storage (`attachments/`). Manages pre-send draft composer preview chips, EXIF orientation correction, and display name extraction. Detailed specifications are canonically defined in [`SPEC_VISION.md#62-attached-photo-thumbnails--composer-draft-chip-spoke-072`](SPEC_VISION.md#req-vis-07).

##### Spoke Image Generation Controls & Actions ([`IMG-02.3`](SPEC_IMAGE.md#req-img-02-3)..[`IMG-02.11`](SPEC_IMAGE.md#req-img-02-11))

> [!NOTE]
> All Spoke Chat image generation controls, composer slash commands (`/image`, `/draw` - [`IMG-02.3`](SPEC_IMAGE.md#req-img-02-3)), parameter customization ([`IMG-02.4`](SPEC_IMAGE.md#req-img-02-4)), timeout & retry policy ([`IMG-02.5`](SPEC_IMAGE.md#req-img-02-5)), context token sanitization ([`IMG-02.6`](SPEC_IMAGE.md#req-img-02-6)), interactive viewer & specs ([`IMG-02.7`](SPEC_IMAGE.md#req-img-02-7)), window insets ([`IMG-02.8`](SPEC_IMAGE.md#req-img-02-8)), clipboard sharing ([`IMG-02.9`](SPEC_IMAGE.md#req-img-02-9)), image bubble action gating ([`IMG-02.10`](SPEC_IMAGE.md#req-img-02-10)), and post-generation CHUNK accounting ([`IMG-02.11`](SPEC_IMAGE.md#req-img-02-11)) have been consolidated into the dedicated specification: [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

---

## SPOKE-06 Client Preprocessing & Diarization
###### req-spoke-06
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-06) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Client-side audio silence suppression and multi-speaker profile clustering.
Audio is preprocessed on the client before it reaches the daemon: edge silence suppression and speaker diarization.
**Summary:** Edge VAD & Speaker Diarization

### SPOKE-06.1 Edge Silence Suppression
###### req-spoke-06-1
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-06-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Drops silence buffers client-side to minimize IPC overhead.
**Summary:** Client-Side Silero VAD Silence Suppression

### SPOKE-06.2 Edge Silence Suppression
###### req-spoke-06-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-06-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Clusters audio embeddings to distinguish speakers in multi-party audio.
**Summary:** Client-Side Audio Embedding Speaker Diarization
*   **Edge Silence Suppression ([`SPOKE-06.1`](#req-spoke-06-1)):** Client SDK Silero VAD in `:hub-client-sdk` filters mic silence before Binder dispatch, dropping inactive buffers.
*   **Speaker Diarization ([`SPOKE-06.2`](#req-spoke-06-2)):** Clusters audio embeddings to label speakers ("Speaker 1", "Speaker 2"). Evaluates native lightweight C++ runtimes including [`parakeet.cpp`](https://github.com/mudler/parakeet.cpp) for offline speaker embedding extraction, diarization clustering, and persistent speaker name recall/registry in conversational and meeting apps (`:apps:smart-notes`).

<a id="43-multimodal-voice-hud--image-actions-spoke-071spoke-0711" name="43-multimodal-voice-hud--image-actions-spoke-071spoke-0711"></a>

---

## SPOKE-07 Spoke Top Bar Chrome & Document Reader Skill
###### req-spoke-07
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Camera and SAF attachments over Lane 3 SharedMemory; verified on device.
**Summary:** Multimodal Voice Action Hooks
```mermaid
flowchart TD
    TopBar["Spoke Top Bar (Displays Text Engine Display Name Only)"]
    TopBar --> TapPanel["Tap Model Name: Opens Full-Screen Pipeline Panel"]
```

*   **Top Bar & Parking Strip Chrome:** Top bar displays the center text engine name only. Active inference modalities park on the fixed-size parking strip pill ([`ENG-02.8`](SPEC_ENG.md#req-eng-02-8)).

*Pipeline panel layout ([`VIS-07.12`](SPEC_VISION.md#req-vis-07-12)) is in [`SPEC_VISION.md`](SPEC_VISION.md#req-vis-07-13) §4.4, vision link/decouple routing in §4 and §2.3 ([`VIS-07.12.1`](SPEC_VISION.md#req-vis-07-12-1)), remembered pictures ([`VIS-07.13`](SPEC_VISION.md#req-vis-07-13)) in §5. Speech-in, long-audio chunking and platform speech cards ([`STT-03.14`](SPEC_STT.md#req-stt-03-14), [`STT-03.14.1`](SPEC_STT.md#req-stt-03-14-1), [`STT-03.15`](SPEC_STT.md#req-stt-03-15)) are in [`SPEC_STT.md`](SPEC_STT.md#req-stt-03) §5.*

### SPOKE-07.16 Spoke Chat Document Cache & Tool-Calling Reader Skill
###### req-spoke-07-16
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-16) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Client-side document cache and on-demand tool reader skills avoiding context overflows.
*   **Spoke Chat Document Cache & Tool-Calling Reader Skill ([`SPOKE-07.16`](#req-spoke-07-16)):** Implements a client-side document cache and skill execution engine in Spoke Chat for attached files (PDF, TXT, MD, CSV, DOCX). Attached documents are parsed and cached in app-private storage (`attachments/docs/`). Rather than naively concatenating full document contents into the prompt (which overflows constrained mobile LLM context windows), Spoke Chat registers tool-calling skills (`read_document_chunk(doc_id, offset, limit)`, `search_document(doc_id, query)`). The model issues structured tool calls during reasoning turns, and Spoke Chat executes the tool locally, returning the extracted text chunks into the conversation stream.
    *   *Architectural Boundary (Spoke App vs. BindX Service):* Skill definition, tool schema registration, and skill execution are managed **client-side within Spoke Chat**, not inside `:bindx-service`. This preserves the daemon's Zero-Internet boundary ([`SEC-01`](SPEC_SEC.md#req-sec-01)), avoids bloat and complex IPC proxying for custom app skills, and allows spoke apps to implement custom domain-specific tools (calculators, local file readers, authenticated web APIs) without platform privileges.

---

## SPOKE-09 Retention, Attachments & Crash Diagnostics
###### req-spoke-09
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** 
**Notes:** Local on-device uncaught exception and native crash ring buffer with optional export.
**Summary:** Automatic Crash Logging
*Inspector retention and analytics ([`INSP-02`](SPEC_INSPECTOR.md#req-insp-02)) are specified in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md#req-insp-02) §9.*
*   **Advanced Analytics & Retention UX ([`INSP-02.1`](SPEC_INSPECTOR.md#req-insp-02-1)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02) and [`SPEC_INSPECTOR.md#6-latency-telemetry-ttft--performance-profiling-spoke-033-spoke-0331`](SPEC_INSPECTOR.md#req-insp-01-3).
*   **Request Attachment Cache & Thumbnails ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-01-8) and [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02).
*   **Inspector Cached Photo Thumbnail Preview ([`INSP-02.2.1`](SPEC_INSPECTOR.md#req-insp-02-2-1)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-01-8).

### SPOKE-09.1 Automatic Crash Logging
###### req-spoke-09-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** 
**Notes:** On-device ring buffer in private storage; zero automatic cloud telemetry.
**Summary:** Runtime + Spoke Chat Crash Capture & Optional Export
*   **Automatic Crash Logging ([`SPOKE-09.1`](#req-spoke-09-1)):** Captures uncaught Kotlin/Java exceptions and native crashes for Runtime and Spoke Chat into an on-device ring buffer under private storage, with optional Inspector export and zero automatic network uploads.

---

## SPOKE-10 Composer Long-Press Paste Support
###### req-spoke-10
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-10) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Enables clipboard paste action in composer long-press context menu.
*   **Composer Long-Press Paste Support ([`SPOKE-10`](#req-spoke-10)):** Compose `TextField` selection manager enables Paste on long-press alongside Copy and Cut.

---

## 3-Level Conversation Inspector

*Specified in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md#req-insp-01) ([`INSP-01`](SPEC_INSPECTOR.md#req-insp-01)); this section is the Spoke-side summary.*

The BindX Conversation Inspector provides a chat-first 3-level audit inspection interface inside the BindX Manager UI (`org.bindx.manager` / `:bindx-ui`), giving complete transparency into on-device inference latency, tokens, memory, and privacy across all connected spoke applications.

> [!NOTE]
> Detailed specifications for the 3-Level Conversation Inspector and audit observability are canonically defined in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md):
> *   **Level 1 App Rollup Table & Permission Visibility ([`INSP-01.1`](SPEC_INSPECTOR.md#req-insp-01-1)):** [`SPEC_INSPECTOR.md#2-level-1-app-sessions-permission-visibility-spoke-031`](SPEC_INSPECTOR.md#req-insp-01-1)
> *   **Level 2 Session Browser & Hierarchical Navigation ([`INSP-01.1.1`](SPEC_INSPECTOR.md#req-insp-01-1-1), [`INSP-01.1.2`](SPEC_INSPECTOR.md#req-insp-01-1-2)):** [`SPEC_INSPECTOR.md#3-level-2-session-browser--hierarchical-navigation-spoke-0311-spoke-0312`](SPEC_INSPECTOR.md#req-insp-01-1-1)
> *   **Level 3 Turn Audit Transcript Spine & Filter Chips ([`INSP-01.2`](SPEC_INSPECTOR.md#req-insp-01-2), [`INSP-01.2.1`](SPEC_INSPECTOR.md#req-insp-01-2-1), [`INSP-01.2.2`](SPEC_INSPECTOR.md#req-insp-01-2-2)):** [`SPEC_INSPECTOR.md#4-level-3-turn-audit-transcript-spine--filter-chips-spoke-032-spoke-0321-spoke-0322`](SPEC_INSPECTOR.md#req-insp-01-2)
> *   **Transcript Typography, Markdown Engine & Disclosure UI ([`INSP-01.2.3`](SPEC_INSPECTOR.md#req-insp-01-2-3) - [`INSP-01.2.6`](SPEC_INSPECTOR.md#req-insp-01-2-6)):** [`SPEC_INSPECTOR.md#5-transcript-typography-markdown--disclosure-components-spoke-0323---spoke-0326`](SPEC_INSPECTOR.md#req-insp-01-2-3)
> *   **Latency Telemetry, TTFT & Performance Profiling ([`INSP-01.3`](SPEC_INSPECTOR.md#req-insp-01-3), [`INSP-01.3.1`](SPEC_INSPECTOR.md#req-insp-01-3-1)):** [`SPEC_INSPECTOR.md#6-latency-telemetry-ttft--performance-profiling-spoke-033-spoke-0331`](SPEC_INSPECTOR.md#req-insp-01-3)
> *   **Transcript Selection, Speaker Attribution & Audio Replay ([`INSP-01.4`](SPEC_INSPECTOR.md#req-insp-01-4), [`INSP-01.4.1`](SPEC_INSPECTOR.md#req-insp-01-4-1), [`INSP-01.5`](SPEC_INSPECTOR.md#req-insp-01-5), [`INSP-01.6`](SPEC_INSPECTOR.md#req-insp-01-6)):** [`SPEC_INSPECTOR.md#7-transcript-selection-speaker-attribution--audio-replay-spoke-034-spoke-0341-spoke-035-spoke-036`](SPEC_INSPECTOR.md#req-insp-01-4)
> *   **Image Parameter Disclosure & Attachment Previews ([`INSP-01.8`](SPEC_INSPECTOR.md#req-insp-01-8), [`INSP-01.9`](SPEC_INSPECTOR.md#req-insp-01-9)):** [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-01-8)

## Data Ownership & Retention Architecture (Spoke vs. Hub)

### Data Partitioning & Ownership Boundaries

*   **Spoke Chat Ownership:**
    *   Owns conversation trees, edits, message text, and transcripts.
    *   Regenerates TTS speech on-demand; never archives synthesized audio files.
    *   **Never stores user voice prompts:** Microphone PCM is discarded immediately after transcription; utterances exist solely as text nodes.
*   **BindX Daemon Ownership & Pruning:**
    *   Owns system audit records (`inference_audit_logs`), TTS audio artifacts (`tts_audio/`), optional retained voice audio (`stt_audio/`), and request attachment caches (`attachment_cache/`).
    *   Daemon audit logging, configurable retention windows (`audit_retention_days`), and Keep User Voice privacy settings are canonically defined in [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02).
*   **Platform Speech Privacy Warnings:** When using platform speech engines, Spoke Chat surfaces dialogs and persistent badges warning that audio or transcripts may leave the device.
