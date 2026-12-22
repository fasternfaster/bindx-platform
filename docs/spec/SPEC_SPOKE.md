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
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Non-destructive conversation branching with editing forks and `< N / M >` sibling navigation verified on device.
**Summary:** `ConversationTree` Non-Linear Fork State & Switcher
Conversations are modeled as acyclic directed trees rather than flat linear lists:
*   **Data Structure:** Every turn is a `MessageNode(nodeId, parentId, childrenIds, role, content, metadata)`.
*   **Non-Destructive Edits:** Editing an earlier prompt creates a new sibling fork under the same `parentId`, leaving the original branch intact.

#### SPOKE-01.1.1 Active Branch Path Display on Regenerate/Edit
###### req-spoke-01-1-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-1-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Regenerate/edit creates sibling branches without deleting prior nodes; transcript renders active path only, verified on device.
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

#### SPOKE-01.2.3 Quote Selected Passage from Assistant Bubble
###### req-spoke-01-2-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Inline Quote action on selected assistant text; inserts compact removable quote token at cursor in composer without pasting raw text.
**Summary:** Quote Selected Passage from Assistant Bubble
*   **Quote Selected Passage ([`SPOKE-01.2.3`](#req-spoke-01-2-3)):** Selecting text inside an assistant chat bubble offers a **Quote** action alongside Copy. Tapping **Quote** inserts a compact, removable inline quote token/pill (e.g., truncated `"quote…"` pill) directly at the user's cursor position inside the composer text entry area rather than pasting raw text or stacking a separate bar above the composer. Users can type around or backspace/dismiss inline quote tokens (supporting one or more quotes in a message). On send, the user message bubble renders the compact inline quote pill(s) (collapsible/expandable on tap so it does not flood the transcript), while the full quoted passage text is expanded in the prompt sent to the model.

#### SPOKE-01.2.4 Speak Selected Text Passage
###### req-spoke-01-2-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Selection menu offers a speaker icon to synthesize and speak only the selected passage; uses the existing bubble bottom Stop control.
**Summary:** Speak Selected Text Passage
*   **Speak Selected Passage ([`SPOKE-01.2.4`](#req-spoke-01-2-4)):** Selecting text inside a chat bubble offers a **Speak** (speaker icon) action alongside Copy and Quote. Tapping it synthesizes and speaks only the selected passage through the active TTS engine and speech sanitizer, using the existing Stop control at the bottom of that chat bubble to stop playback as usual.

#### SPOKE-01.2.5 Copy Formatted Markdown from Bubble Overflow
###### req-spoke-01-2-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Chat bubble overflow menu adds "Copy formatted" to copy raw Markdown formatting to the clipboard.
**Summary:** Copy Formatted Markdown from Bubble Overflow
*   **Copy Formatted ([`SPOKE-01.2.5`](#req-spoke-01-2-5)):** The chat bubble overflow menu offers a **"Copy formatted"** option that preserves Markdown formatting (headings, lists, tables, code fences, links, inline emphasis) on the clipboard, alongside standard plain-text copy.

### SPOKE-01.3 Drawer Session Actions
###### req-spoke-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Consolidated ellipsis popup menu & full transcript branch serialization.
**Summary:** Drawer Session Ellipsis Actions (`Copy all text`, `Rename`, `Delete`)
*   **Drawer Session Actions ([`SPOKE-01.3`](#req-spoke-01-3)):** In the Spoke Chat session drawer, individual actions are consolidated into an overflow ellipsis (`...`) popup menu (also opened by long-pressing a chat row) offering **"View Tree"**, **"Copy all text"**, **"Rename"**, **"Delete"**, and **"Select to delete..."**. Tapping **"Copy all text"** serializes the full active branch with conversational speaker attribution (`User:` / `<model name>:`) to the system clipboard with toast confirmation. Tapping **"Select to delete..."** enters multi-select delete mode, placing checkboxes next to all chats in the list with top **Delete** / **Cancel** buttons and a **Select all** / **Clear all** toggle.

### SPOKE-01.4 Streaming Response Reactivity & Recomposition Synchronization
###### req-spoke-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Propagates text deltas and complete events to displayMessages Compose state immediately without history switch. Phone verified (2026-10-04).
*   **Streaming Response Reactivity & Recomposition Synchronization ([`SPOKE-01.4`](#req-spoke-01-4)):** Real-time text token deltas, thinking buffers, and `InferenceEvent.Complete` triggers propagate through Compose observable state on `displayMessages` immediately, preventing hangs where the modality indicator or message bubble remains stuck in "Generating" until manually navigating historical chats.

### SPOKE-01.5 Conversation Tree Management
###### req-spoke-01-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 2). Conversation tree viewer with branch rename, delete, prune, and pin to drawer (`ConversationTreeManagementTest`, `ConversationTreeLayoutTest`).
**Summary:** Conversation Tree Management (View, Rename, Delete, Prune, Pin)
*   **Conversation Tree Management ([`SPOKE-01.5`](#req-spoke-01-5)):** Allow viewing the full conversation tree and managing branches: rename, delete, or prune branches, and pin selected branches to the session history list for quick recall (with a direct unpin action on each pinned entry). Tapping a prompt or response in the tree view opens that branch and scrolls the top of the tapped message into view. The tree view can also be opened by pinching to zoom out on a conversation transcript, indents only at branch points (linear continuations stay at the parent's indent level), enforces a minimum card width with horizontal panning when deep branch nesting exceeds the viewport, and provides a per-node collapse/expand chevron next to the options overflow menu.

### SPOKE-01.6 Search Conversations
###### req-spoke-01-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 3). Drawer search across conversation titles and messages with thinking/tool filters and in-message match highlighting (`ConversationSearchTest`, `SearchHighlightTest`).
**Summary:** Search Conversations by Content or Name
*   **Search Conversations ([`SPOKE-01.6`](#req-spoke-01-6)):** Allow searching conversations by message content or session name from the history drawer / session list. Base64 image payloads and image URLs are excluded from keyword matching; only image description (`alt`) text is matched. The search box includes an options overflow to include or exclude thinking blocks and tool results (both excluded by default). Selecting a search hit opens the matching session/branch, auto-expands any containing thinking or tool block, scrolls the matched snippet into view, and applies a subtle 5-second highlight to the matched text and section.

### SPOKE-01.7 Follow-the-stream scroll
###### req-spoke-01-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 2026-10-08: while tokens stream, keep the bottom in view if the user is already following it. A manual scroll-up holds position. 2026-10-09: while following, the live timer stays put as lines are added; the growth is taken in the same layout pass. JVM: `FollowStreamTest`. Phone check 2026-11-11.
**Summary:** Follow-the-stream transcript scroll
*   **Follow-the-stream scroll ([`SPOKE-01.7`](#req-spoke-01-7)):** While an assistant turn is streaming, the transcript keeps the newest text in view. Each token, thinking delta, or growth of that bubble scrolls to the bottom when the user is already following the bottom. A manual scroll upward leaves the position alone until the user returns to the bottom. While that follow is on, the live in-bubble timer stays in one place as lines are added. The new height is added to the scroll offset in that same layout pass, so the timer does not jump down and then back up.

### SPOKE-01.8 Liveness-gated turn watchdog
###### req-spoke-01-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Override 2026-10-08: a live load, think, or reply outruns the 300s text, 120s vision, and 60s image walls. Cancel only after the silence window with no heartbeat, token, partial, thinking, or diffusion progress. Do not tear down the worker. Phone: long paste died before the first token; some long replies were cut off. An open Web API call is the same kind of alive: its heartbeat, including a prompt-read count, keeps the silence window from cancelling the turn.
*   **Liveness-gated turn watchdog ([`SPOKE-01.8`](#req-spoke-01-8)):** While the inference worker is alive, Spoke does not abort the turn and does not tear the worker down. Alive means a fresh worker heartbeat ([`IPC-01.2.1`](SPEC_IPC.md#req-ipc-01-2-1)), token, partial, thinking output, or diffusion progress. An open Web API call is alive on that same heartbeat, including while the server is only reading the prompt, and a prompt-read count on the beat is activity too. A long prompt that has not produced a first token yet, and a long reply that is still generating, both run to completion. That outruns the text 300s wall, the vision-describe 120s wall, and the image 60s wall. Spoke cancels only after silence: no heartbeat, token, partial, thinking, or diffusion progress for the existing idle window (35s on text and vision describe; the image idle value already in `InferenceCoordinator`). The 5s client-stall pipe write timeout and the 60s idle eviction between requests stay. Phone 2026-10-08: a long pasted query was cut off before the first token, and some long replies were cut off mid-answer.

### SPOKE-01.9 Composer Long-Press Paste Support
###### req-spoke-01-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 2026-10-21: Paste already appears beside Copy and Cut when the clipboard has text. No code change.
*   **Composer Long-Press Paste Support ([`SPOKE-01.9`](#req-spoke-01-9)):** Compose `TextField` selection manager enables Paste on long-press alongside Copy and Cut.

### SPOKE-01.10 User stop keeps the partial reply
###### req-spoke-01-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-10) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 2026-10-15: Stop must not replace a partial answer with the stop line. JVM: `StoppedGenerationTest`. Phone check 2026-11-11.
**Summary:** User Stop Keeps the Partial Reply
*   **User stop keeps the partial reply ([`SPOKE-01.10`](#req-spoke-01-10)):** When the user stops a text or vision turn, Spoke keeps the answer tokens and the thinking text already on that bubble. It appends `(Generation stopped)` after the partial answer. A turn with no answer yet is that line alone, and its thinking block stays open. The bubble is not an error. A stopped image turn that has no saved file drops the preview link and shows the stop line, because those preview files are deleted. Calling stop again does not stack the line.

### SPOKE-01.11 Auto-generated Session Titles
###### req-spoke-01-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-11) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** One-shot pre-turn session naming (`SessionTitleGenerator`, `SessionTitleGeneratorTest`). Audited (`silent = false`); controlled by Settings → Chat → **Auto-name chats** (default on).
**Summary:** Auto-generated Session Titles from Opening Message
*   **Auto-generated Session Titles ([`SPOKE-01.11`](#req-spoke-01-11)):** On the opening message of a new chat (`title == "New Chat"`), Spoke Chat immediately sets the truncated prompt fallback title and, when **Settings → Chat → Auto-name chats** (default on, `spoke_chat_prefs` key `auto_name_chats`) is enabled, runs a fast one-shot naming turn (`sessionId = null`, `silent = false` so BindX Inspector always records an audit row, no tools, `maxThoughtTokens = 0`, `thoughtTier = "off"`, `temperature = 0.2`, `maxTokens = 48`) **before** the main conversation prompt starts so it never displaces or invalidates the main chat's KV cache. Text messages (including image-generation prompts and text+attachment messages) name from the prompt text; picture-only opening messages send a fast 512px thumbnail to a vision-capable model (falling back to attachment filenames if none is available). The prompt requests strict JSON (`{"title": "..."}`) in 3–7 sentence-case words matching the user's language; parsing tolerates markdown fences and stray `<think>` tags, strips filler punctuation/`Title:` prefixes, ignores errors/timeouts by keeping the fallback title, and never overwrites a manual rename made in the meantime.

#### Hardware Cascade Logic

1.  **`AUTO` (Default):**
    *   `.litertlm` bundles: inspects binary for ahead-of-time (AOT) Qualcomm subgraphs (`TF_LITE_AUX`). If present, routes to Hexagon NPU. If absent, routes to Adreno GPU via OpenCL. NPU and GPU both require the [`ENG-01.3.2`](SPEC_ENG.md#req-eng-01-3-2) free-RAM check. A skipped accelerator continues to CPU. A thrown NPU or GPU delegate recycles the worker and fails the turn ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)).
    *   `.gguf` weights: routes to multi-core NEON CPU (`LlamaEngine`).
    *   `.serialized.bin` contexts: routes to Hexagon HTP NPU (`QnnEngine`).
2.  **`PREFER_GPU`:** Targets Qualcomm Adreno GPU OpenCL kernels directly (`libOpenCL.so` / MLDrift). Bypasses NPU. Attempted when [`ENG-01.3.2`](SPEC_ENG.md#req-eng-01-3-2) allows it (`!lowMemory`; weight-file size does not skip). A low-memory skip selects CPU. A thrown GPU delegate recycles the worker and does not load CPU in that turn ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)).
3.  **`PREFER_NPU`:** Targets Qualcomm Hexagon Tensor Processor (HTP). Minimizes power and thermal draw. NPU and the GPU fallback use the same [`ENG-01.3.2`](SPEC_ENG.md#req-eng-01-3-2) free-RAM check. A skipped tier continues. A thrown NPU or GPU delegate recycles the worker and does not load CPU in that turn ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)).
4.  **`CPU_ONLY`:** Disables all hardware delegates; forces execution onto ARM NEON CPU cores.

#### Snapdragon 8 Elite (SM8750 Baseline) Benchmark Matrix

| Format | Engine Implementation | Runtime Module | Primary Hardware Target | Acceleration Preference | SM8750 Throughput / Latency | Tested Models |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`.litertlm`** | `LiteRtLlmEngine` (LiteRT-LM 0.17+) | `:engine-litert` | Qualcomm Adreno 830 GPU (`libOpenCL.so`) | `AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY` | **42.9 tok/s** (~23 ms/tok) on GPU; **31.7 tok/s** on CPU; **15.5 tok/s** on NPU compiler plugin | `gemma-4-E2B-it.litertlm`, `gemma-4-E4B-it.litertlm` |
| **`.gguf`** | `LlamaEngine` (native `bindx_llama`) | `:bindx-service` | Multi-core ARM CPU (NEON / KleidiAI) | `AUTO`, `CPU_ONLY` | **81.8 tok/s** (Qwen 0.5B); **28-35 tok/s** (Gemma 2B Q4_0); **45 tok/s** (Bonsai 1.7B) | `qwen2.5-0.5b-instruct-q4_k_m.gguf`, `gemma-4-E2B_q4_0-it.gguf`, `Bonsai-1.7B-Q1_0.gguf` |
| **`.serialized.bin`** | `QnnEngine` (QNN 2.22 SDK) | `:bindx-service` | Qualcomm Hexagon HTP v79 NPU | `PREFER_NPU`, `AUTO` | Direct NPU execution (< 15 ms latency) | Qualcomm AI Hub QNN Context Binaries |
| **`.onnx` (TTS)** | `PiperTtsEngine` (ONNX Runtime) | `:bindx-service` | ARM CPU / NNAPI | Default | Real-time factor < 0.15 (mid-gen streaming) | `piper-en_US-lessac-low.onnx`, `en_US-ryan-medium.onnx` |
| **`.bin` (STT)** | `WhisperEngine` (`whisper.cpp`) | `:bindx-service` | ARM CPU (NEON) | Default | Batch transcription < 1.2s per 5s audio | `whisper-tiny.en.bin` |

---

## SPOKE-02 Message Rendering
###### req-spoke-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Real-time context gauge and on-device semantic memory compression.
The chat UI covers components and theme styling, markdown and math rendering, the context speedometer, inference-driven context compaction, greetings, ambient visuals, badge pruning and the voice waveform. Chat markdown renders markdown formatting of all kinds. A construct that does not render, including `\underline{...}`, is a defect of this requirement.

### SPOKE-02.1 UI Components & Theme Styling
###### req-spoke-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** VS Code Dark+ tokenization across 18+ programming languages, compact/scrollable long code blocks (`> 12` lines, `240.dp` cap, independent vertical scroll with scroll indicator, bottom Expand/Collapse bar with auto-scroll to card top on collapse, two-finger pinch-to-expand/collapse, fullscreen code viewer), and Spoke Settings Display tab **Generated code** (`Compact` / `Full`, default `Compact`) with `(i)` tooltip.
**Summary:** Pure Kotlin Syntax Highlighter (18+ Languages)
*   **Pure Kotlin Syntax Highlighter ([`SPOKE-02.1`](#req-spoke-02-1)):** High-performance lexer tokenizes 18+ programming languages (Kotlin, Java, Python, TypeScript, JavaScript, C, C++, Rust, Go, SQL, Bash, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP) into Compose `AnnotatedString` using the VS Code Dark+ color palette, complete with language badges, 1-tap clipboard copy, horizontal scrolling, fullscreen code viewing, and compact independently-scrollable long code blocks (`> 12` lines) with a bottom Expand/Collapse bar (auto-scrolling to the card top on collapse) and two-finger pinch-to-expand/collapse, controlled by the Display tab **Generated code** (`Compact` / `Full`, default `Compact`) setting.

#### SPOKE-02.1.1 Code Block Line Wrapping Option
###### req-spoke-02-1-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-1-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Optional line wrapping in code blocks so horizontal scrolling is optional.
**Summary:** Code Block Line Wrapping Option
*   **Code Block Line Wrapping ([`SPOKE-02.1.1`](#req-spoke-02-1-1)):** Code blocks provide an option to wrap long lines so horizontal scrolling is optional (available as a wrap toggle on code block headers and/or a Display settings default), preserving syntax highlighting, compact/expandable height behavior, and fullscreen code viewing.

### SPOKE-02.2 Markdown Heading Theming
###### req-spoke-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Markdown heading styles inherit onSurface to guarantee dark mode contrast.
**Summary:** Markdown Heading Theming (`###` Dark Mode Fix)
*   **Markdown Heading Theming ([`SPOKE-02.2`](#req-spoke-02-2)):** `MarkdownText` heading styles (`#`, `##`, `###`) inherit `MaterialTheme.colorScheme.onSurface` (or explicitly `#E0E0E0` / `#FFFFFF` in dark mode) to avoid contrast drops or hardcoded black text on dark backgrounds.

### SPOKE-02.9 Inline Math & LaTeX Symbol Glyph Rendering
###### req-spoke-02-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-9) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Parses math delimiters ($...$, $$...$$, \(...\), \[...\]), nested fractions, roots, matrices, and LaTeX/KaTeX/MathJax symbols into Unicode glyphs and Compose BaselineShift typography (Sprint 8 Tasks 26 & 27).
**Summary:** Inline Math Delimiters & LaTeX Symbol Glyph Rendering
*   **Inline Math & LaTeX Symbol Glyph Rendering ([`SPOKE-02.9`](#req-spoke-02-9)):** `MarkdownText` inline parser unwraps inline math expressions bounded by `$...$` and `$$...$$`, converts common LaTeX mathematical operators (`\times` -> `×`, `\approx` -> `≈`, `\cdot` -> `·`, `\le` / `\leq` -> `≤`, `\ge` / `\geq` -> `≥`, `\pm` -> `±`, `\degree` -> `°`, and Greek letters) into Unicode glyph symbols, and renders full LaTeX, KaTeX, and MathJax block and inline mathematical formulas (fractions `\frac{a}{b}`, square roots `\sqrt{x}`, summations `\sum`, integrals `\int`, matrices, and delimiters `$$...$$`, `$...$`, `\(...\)`, `\[...\]`) across chat bubbles. Markdown tables (`|:--- |:---`) render as bordered, horizontally scrollable grids; `_`/`_{}` subscripts (math-only) and `^`/`^{}` superscripts convert across all multi-character sequences (e.g. $H_2O$, $CO_2$, $10^{22}$, $x_{12}$) without cutting off after the first character or leaving stray braces; extended operator/logic glyphs are mapped; and math nested inside `**bold**` / `*italic*` is parsed so no literal `$` appears.

### SPOKE-02.10 HTML Block & Interactive Canvas Preview
###### req-spoke-02-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-10) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22. Shared sandboxed WebView host in :bindx-common (HtmlPreviewSandbox, HtmlPreviewWebView, HtmlPreviewCard, FullscreenHtmlPreviewViewer) wired in Spoke Chat and Inspector with Preview-only Back/Forward/Reload controls and fullscreen viewer. JVM: HtmlPreviewSandboxTest (5/5), CodeBlockCompactnessTest (4/4), SettingsSkillTest (10/10), SettingsSearchTest (6/6). Phone verified (SM_S938U, 2026-11-22).
*   **HTML Block & Interactive Canvas Preview ([`SPOKE-02.10`](#req-spoke-02-10)):** When a reply contains HTML (including interactive canvas), Spoke offers **Code** vs **Preview**, plus Preview-only **Back / Forward / Reload** controls and a **Fullscreen** preview overlay. Preview uses a hardware-accelerated **WebView** in the chat stream and Inspector (system Chromium: `rAF`, Canvas 2D, WebGL). Untrusted HTML/JS loads only in a **sandboxed iframe** with `sandbox="allow-scripts"` only (omit `allow-same-origin` → opaque/null origin); block cookie / `localStorage` / parent-DOM access. Canvas demos use a standard HTML5 document with `canvas#stage` plus the model script inside that iframe; not a Compose HTML/CSS/JS engine. Preview defaults to offline-only (`connect-src 'none'`); when external web references (e.g. CDN scripts such as `three.js`) are detected or blocked, an in-canvas overlay banner surfaces the blocked hostnames with **Allow web** (opt-in HTTPS-only subresources inside the same `sandbox="allow-scripts"` iframe, top-level navigation still blocked) and **Open in browser** (serves the HTML from an ephemeral `127.0.0.1` loopback server directly to the device browser without manual file saving).

### SPOKE-02.11 Agent Turn Engine Status & Phase Progress Display
###### req-spoke-02-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-11) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 1). Surfaces concrete engine phase strings ("Loading weights...", "Compiling shaders...", "Warming up...") on the empty generating bubble (`MessageNodeBubbleStatusTest`, `TurnPhasesTest`). A Web API turn that is only reading the prompt says "Reading prompt..." and, when the server reports it, the tokens read so far. That count arrives on the liveness heartbeat and does not start a new phase.
**Summary:** Agent Turn Engine Status & Phase Progress Display
*   **Concrete Engine Phase Status ([`SPOKE-02.11`](#req-spoke-02-11)):** During model initialization, weight memory mapping ([`ENG-01.1`](SPEC_ENG.md#req-eng-01-1)), Vulkan/OpenCL shader compilation ([`ENG-01.3.5`](SPEC_ENG.md#req-eng-01-3-5)), NPU context preparation ([`ENG-02.2`](SPEC_ENG.md#req-eng-02-2)), and prefill warm-up, the agent turn renders explicit, informative status strings (*"Loading model weights..."*, *"Compiling shaders..."*, *"Warming up engine..."*) directly within the message bubble / status slot. A Web API turn does not warm a local engine. While that turn is waiting on the server to read the prompt, the bubble says *"Reading prompt..."*, and adds `processed/total` when the server reports how far the read has gone. This replaces whimsical cycling placeholder words (*"Imagining..."*, *"Painting canvas..."*, *"Thinking..."*) with precise system state transparency during engine preparation phases, transitioning to active generation once first tokens or partials stream.

### SPOKE-02.12 Collapsed Thinking Header
###### req-spoke-02-12
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-12) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** A bold step is its own line, so the closed header shows that line once the model moves on, and leaves out a sentence that is still being written. The header then reads Thinking plus the seconds when the pass finishes. The separate bold-delimiter parser is retired. JVM: TranscriptProgressTest.
**Summary:** Collapsed thinking header
*   **Collapsed header ([`SPOKE-02.12`](#req-spoke-02-12)):** While a thought is streaming and the block is closed, the header is the latest finished top-level beat: a Markdown `#` heading, a leading `**bold**` heading/lead, or the opening finished sentence of a new paragraph. Continuation sentences within a paragraph, indented sub-bullets, and non-bold bullet lines are skipped so collapsed thinking and the Working row only surface high-level beats. The line still being written stays off the header. A line that does not fit ends in an ellipsis. When that pass finishes, the header is Thinking plus that pass's seconds (`Thinking 1.50s`). A zero clock is Thinking. A fast stream holds the sentence so it can be read, then jumps to the latest finished one. Tapping the row opens the full thought.
*   **Expand thinking:** The Chat setting opens each thought and leaves it open, including while Default mode shows the short Working row. Off starts each thought closed.
*   **Working row:** Default mode collapses a tool turn into one faint Working row with the time beside it, and Worked when the turn finishes. While it is running and closed, the last three finished lines sit under it. Each finished sentence is its own line, so the next sentence shifts all three. A sentence still being written is left out. A tool step or a finished thought shows at once. A fast stream holds the lines briefly, then jumps to the newest three. Verbose mode shows each thought and tool step. Each thinking pass in a tool loop is its own disclosure. A later think block does not replace the earlier one. Each pass keeps its own Gen time. The first tool call starts Working from the original send. When the answer finishes, that timer reads Worked and is the wall clock of the whole job.

#### SPOKE-02.12.1 Surface `generate_image` Output with Final Answer
###### req-spoke-02-12-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-12-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Generated images from `generate_image` render inline with the final answer in Default mode instead of staying hidden inside the collapsed Working/Worked disclosure.
**Summary:** Surface `generate_image` Output with Final Answer
*   **Surface `generate_image` Output ([`SPOKE-02.12.1`](#req-spoke-02-12-1)):** When Spoke Chat is in Default mode (collapsed Working/Worked row) and the `generate_image` tool ([`IMG-02.3.3`](SPEC_IMAGE.md#req-img-02-3-3)) runs during a tool turn, the generated image is promoted and rendered inline with the assistant's final answer at the end of the turn rather than hidden inside the collapsed Working/Worked disclosure. The tool-call metadata remains inspectable when expanding the Worked disclosure (or in Verbose mode).

#### SPOKE-02.12.2 Memory Written Card
###### req-spoke-02-12-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-12-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shows a visible "Memory Written" card in the chat turn whenever memory is saved.
**Summary:** Memory Written Card
*   **Memory Written Card ([`SPOKE-02.12.2`](#req-spoke-02-12-2)):** Whenever a memory is written during a chat turn (e.g., via the `remember` tool), Spoke Chat renders a visible **"Memory Written"** card in the chat turn (not hidden inside a collapsed Working/Worked disclosure) summarizing the saved memory entry so the user can immediately verify or undo/manage it.

### SPOKE-02.13 Mermaid Diagrams
###### req-spoke-02-13
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-13) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. Bundled Mermaid 12.3.0 renders in an opaque sandboxed iframe with no network fetch, fullscreen pan/zoom, and error+source fallback; also added `\underline{...}` rendering and `sub`/`sup` speech spacing. JVM: `MermaidRenderingTest` 6/0, `MarkdownTextTest` 19/0, `InlineMarkdownLinkTest` 3/0, `SpeechTextSanitizerTest` 48/0, `PiperTtsEngineConfigTest` 7/0. Screens were not opened.
**Summary:** Render mermaid fences, with pan and zoom
*   **Mermaid diagrams ([`SPOKE-02.13`](#req-spoke-02-13)):** A fenced block whose info string is `mermaid` renders as a diagram in the chat bubble. The renderer is the Mermaid.js build bundled with the app and implements the diagram types and directives of that build, not a BindX subset. It does not fetch a script. The view is sandboxed the same way as [`SPOKE-02.10`](#req-spoke-02-10): no parent DOM, no cookies, no storage, and no network. Tapping the rendered diagram pans and zooms it. A diagram that fails to parse shows the error and the source. The fence is not replaced with a blank. Other fences stay code blocks.

### SPOKE-02.14 Shared Markdown Formatter: Broader Markdown, Block Math, HTML/SVG & Incremental Streaming Render
###### req-spoke-02-14
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-14) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shared `:bindx-common` formatter: blockquotes, rules, task lists, nested lists, link-address confirmation, block math, HTML/SVG, and incremental tail-only streaming re-parse.
**Summary:** Shared Markdown Formatter (Broader Markdown, Block Math, HTML/SVG & Incremental Streaming)
*   **Broader Markdown Constructs ([`SPOKE-02.14`](#req-spoke-02-14)):** The shared markdown formatter (`:bindx-common`, used by Spoke Chat and Inspector) supports blockquotes (`>`), horizontal rules (`---` / `***`), task lists (`- [ ]` / `- [x]`), nested lists (ordered and unordered), and tappable links that display the full target URL for user confirmation before opening.
*   **Block Math & HTML/SVG Rendering:** Block math (`$$...$$`, `\[...\]`, building on [`SPOKE-02.9`](#req-spoke-02-9)) and HTML/SVG blocks (fenced `html` / `svg` and inline `<svg>...</svg>` rendered in the sandboxed preview host of [`SPOKE-02.10`](#req-spoke-02-10)) render reliably without falling back to raw markup.
*   **Incremental Streaming Render:** During live token streaming, the parser splits finished top-level blocks from the trailing unfinished block and re-parses only from the last unfinished block onward instead of re-parsing the entire message on every token.

#### SPOKE-02.14.1 Interactive Markdown Tables: Copy Icon & Column Sorting
###### req-spoke-02-14-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-14-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Markdown tables show a separate Copy icon and allow sorting by tapping column headers.
**Summary:** Interactive Markdown Tables (Copy Icon & Column Sorting)
*   **Table Copy & Column Sorting ([`SPOKE-02.14.1`](#req-spoke-02-14-1)):** Rendered Markdown tables display a dedicated **Copy** icon button to copy the table contents directly. Tapping a column header sorts the table rows by that column (cycling ascending → descending → original order with a visual sort-direction indicator, sorting numerically when column values are numeric and lexicographically otherwise).

---

## SPOKE-05 Session Lineage
###### req-spoke-05
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-05) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-005`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** AIDL session lifecycle primitives. Emulator 2026-10-20 (`TC-SPK-005`).
**Summary:** Session Lifecycle & Lineage
*   **Attachment Preservation on Branching ([`SPOKE-05`](#req-spoke-05), [`VIS-05.3`](SPEC_VISION.md#req-vis-05-3)):** Forking or editing a prompt that has attachments preserves those attached media items (e.g. photos/documents) on the branched node by default, ensuring multi-modal turns retain their attached frames upon re-execution.
*   **Inline Branch Switcher:** Assistant turns with multiple alternatives render an inline branch selector (`< N / M >`) to toggle between branches.

### Session Lifecycle, Diarization, Analytics & Crash Logging ([`SPOKE-05`](#req-spoke-05)..[`SPOKE-09`](#req-spoke-09))

### SPOKE-05.1 Session Lineage & Model Switching
###### req-spoke-05-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-05-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-005`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Propagates parent and branch session identifiers into audit tables with authoritative caller UID and package namespacing. Emulator 2026-10-20 (`TC-SPK-005`).
**Summary:** Session Mint, Continue & Authoritative Namespacing
*   **Lifecycle Primitives & Authoritative Namespacing ([`SPOKE-05.1`](#req-spoke-05-1)):** Exposes session mint and continue operations over AIDL, propagating parent and branch IDs to audit tables. To prevent cross-app collision or takeover, the daemon enforces authoritative session key namespacing: `CanonicalSessionId = "${callingUid}:${callingPackage}:${clientSessionId}"`. Turns submitted without a session ID are automatically minted a unique ephemeral key (`ephemeral-${UUID.randomUUID()}`), deprecating un-namespaced omit-ID pooling into empty-string audit sinkholes. `parentSessionId` and `branchId` ride on the inference request; the daemon canonicalizes `parentSessionId` the same way as `sessionId`, stores `branchId` as sent, and a `branchId` with no parent is `ERROR_FORBIDDEN` and writes no audit row.

#### Multimodal Voice HUD & Attachment Ingestion ([`VIS-05`](SPEC_VISION.md#req-vis-05), [`VIS-05.3`](SPEC_VISION.md#req-vis-05-3))

*   **Multimodal Voice Hooks ([`VIS-05`](SPEC_VISION.md#req-vis-05)):** Camera capture or SAF attachment (`ACTION_OPEN_DOCUMENT`) during voice overlay preserves session state. Attached images are scaled client-side to the **active model's visual budget** (Gemma soft-token budgets per [`VIS-05.1`](SPEC_VISION.md#req-vis-05-1); other towers retain their native patch ceilings) before Lane 3 dispatch ($\le 42\text{ MB}$ for 10 frames). Detailed specifications are canonically defined in [`SPEC_VISION.md#61-multimodal-voice-hud--attachment-hooks-spoke-071`](SPEC_VISION.md#req-vis-05).
*   **Attached Photo Thumbnails ([`VIS-05.3`](SPEC_VISION.md#req-vis-05-3)):** Displays inline thumbnail previews of attached photos in message bubbles while cached in app-private storage (`attachments/`). Manages pre-send draft composer preview chips, EXIF orientation correction, and display name extraction. Detailed specifications are canonically defined in [`SPEC_VISION.md#62-attached-photo-thumbnails--composer-draft-chip-spoke-072`](SPEC_VISION.md#req-vis-05).

##### Spoke Image Generation Controls & Actions ([`IMG-02.3`](SPEC_IMAGE.md#req-img-02-3)..[`IMG-02.12`](SPEC_IMAGE.md#req-img-02-12))

> [!NOTE]
> All Spoke Chat image generation controls, composer slash commands (`/image`, `/draw` - [`IMG-02.3`](SPEC_IMAGE.md#req-img-02-3)), parameter customization ([`IMG-02.4`](SPEC_IMAGE.md#req-img-02-4)), timeout & retry policy ([`IMG-02.5`](SPEC_IMAGE.md#req-img-02-5)), context token sanitization ([`IMG-02.6`](SPEC_IMAGE.md#req-img-02-6)), interactive viewer & specs ([`IMG-02.7`](SPEC_IMAGE.md#req-img-02-7)), window insets ([`IMG-02.8`](SPEC_IMAGE.md#req-img-02-8)), clipboard sharing ([`IMG-02.9`](SPEC_IMAGE.md#req-img-02-9)), pasting a clipboard image into the composer ([`IMG-02.12`](SPEC_IMAGE.md#req-img-02-12)), image bubble action gating ([`IMG-02.10`](SPEC_IMAGE.md#req-img-02-10)), and post-generation CHUNK accounting ([`IMG-02.11`](SPEC_IMAGE.md#req-img-02-11)) have been consolidated into the dedicated specification: [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

---

## SPOKE-07 Spoke Chat Chrome & Theming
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

*   **Top Bar & Parking Strip Chrome:** Top bar displays the center text engine name only with a cloud indicator pill for Web API providers. Active inference modalities park on the fixed-size parking strip pill ([`SPOKE-07.1`](#req-spoke-07-1)).

*Pipeline panel layout ([`VIS-03`](SPEC_VISION.md#req-vis-03)) is in [`SPEC_VISION.md`](SPEC_VISION.md#req-vis-04) §4.4, vision link/decouple routing in §4 and §2.3 ([`VIS-03.1`](SPEC_VISION.md#req-vis-03-1)), remembered pictures ([`VIS-04`](SPEC_VISION.md#req-vis-04)) in §5. Speech-in, long-audio chunking and platform speech cards ([`STT-03.14`](SPEC_STT.md#req-stt-03-14), [`STT-03.14.1`](SPEC_STT.md#req-stt-03-14-1), [`STT-03.15`](SPEC_STT.md#req-stt-03-15)) are in [`SPEC_STT.md`](SPEC_STT.md#req-stt-03) §5.*

### SPOKE-07.1 Spoke Status Chrome Parking Strip
###### req-spoke-07-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** Manual
**Notes:** Shipped product: resident-only single combined fixed-size pill outside model dropdown; client-side SWAPPING (from+to, 2.5s VoxelMorphEngine) on modality flip; bubble modality icon (green privacy badge removed); Tune lab kept. Hub phases come from shipped `onStatusUpdate` (`IPC-01.2`); first Lane 2 token/partial may promote GENERATING when it races ahead of code 4 (not from mic/TTS/client flags). Same-modality load unloads then loads one icon. Code 3 clocks the warmup laser. Modality-tap residency explainer (`ModalityExplainerDialog.kt`) shipped 2026-11-22 (`SpokeParkingSlotsTest`). Website HTML demo cancelled (2026-11-23). Hub Runtime does not sell this chrome. Selector is the text engine name only (`VIS-03`). Vision bubble heading is `Name · Vision`. Web API models render a cloud indicator pill inside the top-bar selector (blue when connected, red when degraded) and virtual resident modalities with a blue outline (`#80D8FF`) across all parking states.
**Summary:** Spoke Status Chrome Parking Strip (outside model selector)
*   **Spoke Status Chrome Parking Strip ([`SPOKE-07.1`](#req-spoke-07-1)):** Product chrome on the Spoke chat top bar **outside** the model-name dropdown (selector shows the text engine name only ([`VIS-03`](SPEC_VISION.md#req-vis-03)). The label stays on that text engine while a decoupled vision tool call is in flight). **Resident-only** slots for active inference modalities (typically one = the modality currently generating); not a permanent five-icon shelf. Rendered as a **single combined pill** with **fixed size** (does not grow on morph). When no in-flight Hub status is set, client-side modality flips (`TEXT_LLM` ↔ `TEXT_TO_IMAGE` / `VISION` / `STT` / `TTS`) emit `SWAPPING` with from+to slots for a **2.5s** `VoxelMorphEngine` corridor morph inside the pill. Generating modality comes from request routing. Icons may slide apart (Compose corridor gaps) when multi-resident; voxel morph runs in the active slot or corridor. No phase-word labels on the chrome itself. Inside the top bar model pill, when a Web API model is selected, a 4.dp rounded surface displays `Icons.Default.Cloud` with a white icon (`Color.White`) across all states, with a blue background and border (`#10283A`, `#1E88E5`) if connected, an amber/yellow background and border (`#FFB74D` with 15% / 50% alpha) while checking/unknown, and red (`#3E1A1A`, `#E53935`) if degraded or unavailable. Modalities provided virtually via Web API (reported with `WEB_API:` prefix from daemon `getResidentModalities()`) remain parked as loaded after generation completes and are rendered with a 1.dp blue outline (`#80D8FF`) across all parking states (IDLE, WARMING_UP, GENERATING, LOADING_WEIGHTS). Bubble headings show a **modality icon**; the green privacy badge is removed from bubble chrome. An in-flight `onStatusUpdate` ([`IPC-01.2`](SPEC_IPC.md#req-ipc-01-2) / [`IPC-01.9`](SPEC_IPC.md#req-ipc-01-9)) wins for the turn: a cross-modality code 1 uses that pair for the same 2.5s morph, then holds the destination slot loading until code 3 or 4. A same-modality code 1 keeps one icon and unloads it for 2.5s, then loads it for 2.5s, then holds the assembled icon until code 3 or 4. Code 3 clocks the warmup laser until code 4 replaces it. Hub `InferenceStatus` is the parking source of truth; when Lane 2 delivers the first streamed token/partial before Lane 1 status code 4, the client may promote parking to `GENERATING` (stream deduction, not invention). Do **not** invent `GENERATING` from mic-on/hold/VAD, local TTS playback, or client turn flags (`isGenerating`). Hub Runtime is a daemon and does **not** advertise this chrome as product UX; engine-side `HubModelChromeBus` stays in-process and does not cross Binder. Manager Tune lab remains for knobs. A vision turn reports modality `VISION` on the status detail and the parking icon even when the model's catalog primary is `TEXT_LLM`. While a turn is in flight the model pill keeps the text engine name. The parking icon follows the request in flight, including `VISION` on a decoupled describe call. While a tool call is in flight for a tool-capable model, the strip also shows and animates the tools icon ([`AST-05.4.3`](SPEC_AST.md#req-ast-05-4-3)); loading, warming up, and ordinary replies do not show it. That icon is not a resident engine. The assistant bubble heading for a vision turn is `Name · Vision`. **Future:** legend / animated explainer on modality-icon tap (load/unload/parallel). **Future:** HTML lab multi-slot parking if needed for the website (app-side layout is authoritative).

### SPOKE-07.2 Header Greeting & Name Preferences
###### req-spoke-07-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Removes possessive apostrophes and provides local preference name editing.
**Summary:** Header Greeting & Name Formatting (Possessive Fix)
*   **Header Greeting & Name Preferences ([`SPOKE-07.2`](#req-spoke-07-2)):** Greeting logic formats display names cleanly without possessive apostrophes (e.g., "Good morning, Alex"). An overflow "Edit name" dialog (*"What should Spoke Chat call you?"*) stores custom naming in local preferences (`spoke_chat_prefs`) without requiring account access or OS contact permissions. Reverting to device name is supported.

### SPOKE-07.3 Generating Aurora & Atmospheric Themes
###### req-spoke-07-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Updated 2026-12-16. Adds 27 curated atmospheric background themes ordered dark-to-light (`Abyss`, `Obsidian`, `Trench`, `Pine`, `Nebula`, `Borealis`, `Plum`, `Ember`, `Solstice`, `Twilight`, `Mahogany`, `Studio`, `Fjord`, `Glacier`, `Horizon`, `Daybreak`, `Overcast`, `Meadow`, `Seafoam`, `Citrine`, `Lichen`, `Wisteria`, `Terracotta`, `Sandstone`, `Marigold`, `Rosewater`, `Linen`) with Shuffle, DataStore persistence, multi-column swatch grids, adaptive Light/Dark polarity across Spoke Chat, and theme-adaptive Generating Aurora.
**Summary:** Atmospheric Background Themes, Theme-Adaptive Aurora & Polarity
*   **Atmospheric Background Themes ([`SPOKE-07.3`](#req-spoke-07-3)):** Spoke Chat renders a multi-layered ambient backdrop (`AtmosphericBackground`) behind the chat feed using `Modifier.drawBehind` (vertical 2- or 3-stop gradient, radial ambient halo at `(0.65w, 0.25h)` with `0.75 * maxDimension` radius, and anti-banding 2% AGSL noise on API 33+ or native `Paint` dithering on API 26–32), animating color transitions over `350ms`. Twenty-seven presets are included (`abyss`, `obsidian`, `trench`, `pine`, `nebula`, `borealis`, `plum`, `ember`, `solstice`, `twilight`, `mahogany`, `studio`, `fjord`, `glacier`, `horizon`, `daybreak`, `overcast`, `meadow`, `seafoam`, `citrine`, `lichen`, `wisteria`, `terracotta`, `sandstone`, `marigold`, `rosewater`, `linen`), ordered dark-to-light, persisted in Jetpack `DataStore<Preferences>` and defaulting to `abyss` in system dark mode or `daybreak` in light mode. The active theme's `isDark` polarity adapts `MaterialTheme`, `LocalSpokeColors`, `LocalContentColor`, system bars, bubbles, composer, drawer, settings, and dialogs for WCAG AA contrast. On a new empty chat, a compact circular gradient swatch pill appears in the top bar to the left of the Tools icon and hides once messages exist; tapping it opens a 3-column popover grid with all 27 swatches and a **Shuffle** button. Settings → **Display** renders the same `AtmosphericBackground` and includes a 4-column **Background theme** grid next to **Background animations**.
*   **Generating Aurora ([`SPOKE-07.3`](#req-spoke-07-3)):** Aurora starts when the user presses Send, before the modality is classified, and stays up through model loading, warming up, and reading/prefill for text, vision, and image turns. As soon as generation starts (first text/thinking token, tool round, or image diffusion step), the aurora fades out to reveal the atmospheric theme and stays off for the remainder of the turn (including across subsequent multi-round tool calls). Aurora adapts its palette and scrim to the active atmospheric theme (cyan/green on cool dark themes, warm coral/gold on `Mahogany`, and soft translucent shimmer over light themes). On API 33 and above the aurora is AGSL; below API 33 it shows a static vertical wash. Chat & Model Settings has a **Background animations** switch, on by default; turning it off keeps the atmospheric theme static without composing the aurora shader.

#### SPOKE-07.3.1 Typing Prism
###### req-spoke-07-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-3-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Override 2026-11-25. Typing Prism is disabled while entering text in the composer so the background stays black. `PrismBackground.kt` is retained in the codebase for potential future voice mode use.
**Summary:** Typing Prism Background (Disabled for Typing)
*   **Typing Prism ([`SPOKE-07.3.1`](#req-spoke-07-3-1)):** Entering text in the composer keeps the chat background solid black; no prism shader is composed while typing. The AGSL volumetric prism shader (`PrismBackground.kt`) remains in the codebase for potential future voice-mode integration.

### SPOKE-07.4 Badge Pruning & Decluttering
###### req-spoke-07-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Cancelled / reverted (2026-11-23): composer badge pruning is not needed.
**Summary:** Composer Badge Pruning & Expandable Metadata Row (Cancelled)
*   **Badge Pruning & Decluttering ([`SPOKE-07.4`](#req-spoke-07-4)):** Cancelled (2026-11-23, reverted and not needed).

---

## SPOKE-09 Retention, Attachments & Crash Diagnostics
###### req-spoke-09
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** 
**Notes:** Local on-device uncaught exception and native crash ring buffer with optional export.
**Summary:** Automatic Crash Logging
*Inspector retention and analytics ([`INSP-02`](SPEC_INSPECTOR.md#req-insp-02)) are specified in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md#req-insp-02) §9.*
*   **Advanced Analytics & Retention UX ([`INSP-02.1`](SPEC_INSPECTOR.md#req-insp-02-1)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02) and [`SPEC_INSPECTOR.md#6-latency-telemetry-ttft--performance-profiling-spoke-033-spoke-0331`](SPEC_INSPECTOR.md#req-insp-04).
*   **Request Attachment Cache & Thumbnails ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-06) and [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02).
*   **Inspector Cached Photo Thumbnail Preview ([`INSP-02.2.1`](SPEC_INSPECTOR.md#req-insp-02-2-1)):** Detailed specifications are canonically defined in [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-06).

### SPOKE-09.1 Automatic Crash Logging
###### req-spoke-09-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** 
**Notes:** On-device ring buffer in private storage; zero automatic cloud telemetry.
**Summary:** Runtime + Spoke Chat Crash Capture & Optional Export
*   **Automatic Crash Logging ([`SPOKE-09.1`](#req-spoke-09-1)):** Captures uncaught Kotlin/Java exceptions and native crashes for Runtime and Spoke Chat into an on-device ring buffer under private storage, with optional Inspector export and zero automatic network uploads.

---

## SPOKE-11 Context Window Management: Inference-Driven Compaction
###### req-spoke-11
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-11) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** On-device static Context Memory Anchor is in the product; LLM summary is still the target. The collapsed same-thread anchor passed on the phone (`SPOKE-11.1`).
**Summary:** Inference-Driven Context Compaction (LLM Memory Anchor)
*   **Inference-Driven Context Compaction ([`SPOKE-11`](#req-spoke-11)):** Tapping the gauge triggers semantic compaction: replacing naive truncation with an on-device inference prompt (`prompt = "Summarize the preceding conversation into a dense memory anchor..."`) that summarizes ancestral history into a dense `Context Memory Anchor` node (`route = "Context Memory Anchor"`), reclaiming $\ge 80\%$ context headroom without hard clipping. The on-device control already writes a static `Context Memory Anchor` (not the LLM summary) on the same thread, collapsed by default ([`SPOKE-11.1`](#req-spoke-11-1)). That collapsed thread passed on the phone.

### SPOKE-11.1 Non-destructive memory anchor
###### req-spoke-11-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-11-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Phone 2026-10-08: one thread, faint collapsed "Context compressed" row, scrolling up shows the last turn. Gauge still drops. JVM: `ConversationTreeCompressTest`. 2026-10-09: an expanded anchor hides a leading Context Memory Anchor line when the header already says that. JVM: `ThinkingDisclosureTest`. That heading hide is not phone-checked.
**Summary:** Single-thread collapsed memory anchor
*   **Non-destructive memory anchor ([`SPOKE-11.1`](#req-spoke-11-1)):** Compressing inserts the `Context Memory Anchor` as the next message on the same thread, after the turns it summarizes. Earlier messages stay on that thread. The transcript is one scroll, so the user moves up to read the last thing said. The anchor is collapsed by default to a faint one-line "Context compressed" row. Tapping it expands the summary. Hide collapses it again. Compress does not add a root and does not require `< N / M >`. This replaces the earlier branch view, where the compressed transcript was only the anchor and the header switcher selected the previous root. A trailing user turn that has no reply moves under the anchor on this same thread and keeps its id, so the next reply still sees it. Later replies stay on this thread below the anchor. The gauge and the model prompt count and include only from the last anchor downward. A chat already saved with the anchor as its own root is folded back under the previous thread when the session opens, and that fold is saved. On an expanded anchor, a leading "Context Memory Anchor" line is hidden in the body when the bubble header already says that. Phone 2026-10-08: the first compress wiped the thread, and the branch-switcher build still hid the old turns. The single collapsed thread then passed on the phone.

### SPOKE-11.2 Context Speedometer Gauge
###### req-spoke-11-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-11-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Verified on device with LiteRT and GGUF Gemma 4: the gauge updates in real time during the turn, including thinking tokens. A compress asks the runtime to count the suffix from the anchor and snaps in the same action.
**Summary:** Context Speedometer Real-Time Gauge (>70% Warning)
*   **Context Speedometer Gauge ([`SPOKE-11.2`](#req-spoke-11-2)):** Live token utilization gauge bound to the active model's context window (`maxContextTokens`), triggering an amber/red warning at $>70\%$ capacity. The number on the gauge is the runtime context token count ([`ENG-01.4`](SPEC_ENG.md#req-eng-01-4)). Spoke does not divide text by 4, does not count Lane 2 writes, and does not add a per-image constant. The gauge updates as the runtime pushes that count during the turn, including while thinking tokens occupy the cache, not only when the turn completes. The count starts at the last `Context Memory Anchor`, so turns still visible above the anchor do not raise the gauge. A compress asks the runtime to count that suffix and snaps `liveContextTokens` to the returned count in the same action. The number shown drops when the counted suffix is smaller. Phone 2026-10-08: compress lowered the shown context from 15% to 8%.

### SPOKE-11.3 Compaction Prompt And Preserved Steps
###### req-spoke-11-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-11-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. `CompactionSplitTest` passed 6/0. Screens were not opened.
**Summary:** Compaction prompt and preserved steps on the Chat settings tab
*   **Compaction prompt and preserved steps ([`SPOKE-11.3`](#req-spoke-11-3)):** Spoke Chat settings, on the Chat tab, edits one compaction prompt and one preserved-step count. They are app settings. They are not fields on the model tuner and they are not stored per model. The compaction request uses the active model. A Web API compaction is a normal Web API turn and keeps the cloud chip. The default prompt is `Summarize the preceding conversation into a dense memory anchor. Keep the decisions, names, numbers, and open questions needed to continue. Drop greetings and repeated wording.` A blank saved prompt uses that default. The first sentence is the prompt named in [`SPOKE-11`](#req-spoke-11). Preserved steps is an integer from 0 to 32, default 0. A step is one transcript message. When the count is `N`, the `N` most recent messages other than the anchor stay verbatim under the anchor and are left out of the summary. The trailing user turn with no reply still moves under the anchor and is not consumed by `N` ([`SPOKE-11.1`](#req-spoke-11-1)). The gauge and the model prompt still start at the last anchor.

---

## SPOKE-12 Scroll Position Indicator
###### req-spoke-12
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-12) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Display only. The mark sits in the trailing gutter. A lazy list uses each row's measured height. Scrolling stays on the content, and follow-the-stream ([`SPOKE-01.7`](#req-spoke-01-7)) is unchanged.
**Summary:** Thin Scroll Position Indicator
A thin indicator on the trailing edge of a vertical scroll pane or a multi-line text field shows how far through the content the viewport is. On a screen pane the mark sits in the gutter at the screen edge. On a dialog, sheet, or menu it sits in that pane's gutter, and it does not cover cards or badges.
*   **Scroll position indicator ([`SPOKE-12`](#req-spoke-12)):** Spoke Chat, the Hub, the Inspector, and Model Manager draw one shared indicator on every vertical scroll pane and every multi-line text field. It sits in the trailing gutter: at the screen edge on a screen pane, and at the pane edge on a dialog, sheet, or menu. It does not cover cards or badges. It is thin and low contrast. It shows the fraction of the content currently in view, so a long chat shows how far down the reader is. It stays visible while the content is taller than the pane, and it is hidden when the content fits. A lazy list sizes that fraction from each row's measured height, so one tall row does not shrink the mark. It does not take touch or pointer input. Scrolling stays on the content. A single-line field does not draw it. Follow-the-stream ([`SPOKE-01.7`](#req-spoke-01-7)) is unchanged.

---

## SPOKE-13 Compact Switch
###### req-spoke-13
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-13) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Visual only. Each switch keeps the behavior already specified for that control.
**Summary:** Compact Themed Switch
Every on/off switch uses one short track. Off is slate. On is the same cyan as the Inspector session badges.
*   **Compact switch ([`SPOKE-13`](#req-spoke-13)):** Spoke Chat, the Hub, the Inspector, Model Manager, and Smart Notes use one compact switch for every on/off control. The track is short. Off is slate. On is the same cyan as the Inspector session badges. The change is visual. It does not change what a switch does: modality kill switches ([`SEC-05`](SPEC_SEC.md#req-sec-05)), the installed-model enable switch, audit capture, Keep User Voice, and the other existing toggles keep their specified behavior.

---

## SPOKE-14 Load-Ahead Plan
###### req-spoke-14
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-14) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Order matters more than eagerness. The text model is the reply's own load, so it goes first and a chat turn never cancels it. A model change inside the modality pipeline waits until the pipeline closes.
**Summary:** Which packs Spoke asks the Hub to load, and when
Opening Spoke, resuming it, the model list arriving, finishing a turn, or leaving the modality pipeline all ask the Hub to load what the next tap will need ([`IPC-01.10`](SPEC_IPC.md#req-ipc-01-10)). Changing a model while that pipeline is open saves the selection and does not start a load.

*   **The plan ([`SPOKE-14`](#req-spoke-14)):** three steps, in this order. The selected text model. Then speech-in on that same pack when the pack itself hears, so the audio encoder is built before the microphone opens ([`STT-05.1`](SPEC_STT.md#req-stt-05-1)). Then the auto-speak voice, last, and only when auto-speak is on and the voice is a BindX voice rather than a platform one ([`STT-03.15`](SPEC_STT.md#req-stt-03-15) keeps the platform row offered; it is never a load).
*   **One plan at a time ([`SPOKE-14`](#req-spoke-14)):** a plan is skipped while a reply is generating, unless the change that scheduled it made the load necessary — opening, resuming, leaving the modality pipeline, and the model list arriving force it, and the end of a turn does not. A plan is remembered by its steps and its auto-speak setting, so a refresh that changes nothing loads nothing, and a plan that supersedes a running one replaces it rather than queueing behind it. While the modality pipeline is open, a changed plan cancels the load already running and waits. Closing the pipeline asks once. Opening it does not cancel a load of the model that is still selected.
*   **A reply outranks a warm-up ([`SPOKE-14`](#req-spoke-14)):** starting a chat turn drops a speech-in or speech-out load so the reply is not stuck behind it, and leaves a text load alone, because that load is the reply's own load. A step that fails clears the phase it was reporting and the plan carries on with the next step. Nothing retries by itself: the next open, resume, or model change asks again.

---

## SPOKE-15 Toolbox When The Model Cannot Call Tools
###### req-spoke-15
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-15) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. `ToolLoopTest` passed 13/0 and `CodeSandboxTest` passed 10/0. Screens were not opened.
**Summary:** Toolbox shows that the selected model cannot call tools
The toolbox shows when tools are enabled and the selected text model cannot call tools. The turn does not offer tools.
*   **Toolbox indication ([`SPOKE-15`](#req-spoke-15)):** When a tool is enabled and the selected text model cannot call tools, the toolbox control says this model cannot use tools. The saved switches stay. The turn sends no tool schemas. When tools are off, the control does not show that warning. When the model can call tools, the control does not show it either. Capability uses the same rule as the tool icon ([`AST-05.4.3`](SPEC_AST.md#req-ast-05-4-3)). Until that fact is known, the control does not claim the model lacks tools.

---

## SPOKE-16 Spoke Skills
###### req-spoke-16
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-16) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. SpokeSkillsCrudTest passed 5/0. Screens were not opened.
**Summary:** Skills tab in Spoke settings
Spoke Chat settings has a Skills tab. A skill is a package the tool loop can offer. The guide and the settings skill are rows on that tab, with any skill the user adds.
*   **Skills ([`SPOKE-16`](#req-spoke-16)):** Spoke Chat settings has a Skills tab beside the other settings tabs. A skill has a name, a short description, and the text or actions it contributes. The user can add a skill, edit those fields, and remove a skill. Spoke offers an enabled skill through the same tool loop as the other tools. The daemon does not load or run a skill ([`ENG-10.4`](SPEC_ENG.md#req-eng-10-4), [`SEC-01`](SPEC_SEC.md#req-sec-01)).

### SPOKE-16.1 Guide Skill
###### req-spoke-16-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-16-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. Bundled `/skills/bindx_guide.md`, `OfferedTool`/`DynamicTool` seam, and `SpokeSkills` store (default on when tools master switch is on). `GuideSkillTest` passed 9/0 (`SpokeToolsTest` 11/0, `ToolLoopTest` 13/0, `ResultCapsTest` 3/0). Screens were not opened.
**Summary:** Skill that explains Spoke Chat and BindX
*   **Guide skill ([`SPOKE-16.1`](#req-spoke-16-1)):** The guide skill returns bundled text that explains the user-facing features, capabilities, and settings of Spoke Chat and of BindX. The text ships in the app. The skill does not fetch it and does not read private planning notes. It takes no arguments. It defaults on when the tools master switch is on. It is a row on the Skills tab and can be edited or removed there.

### SPOKE-16.2 Spoke Settings Skill
###### req-spoke-16-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-16-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. `SpokeSkills` seed v2 adds default-off `spoke_settings` (`SkillKind.SETTINGS`), `SettingsSkill`, `SpokeSettingsPort`/`PrefsSpokeSettingsPort`, `InferenceCoordinator` dispatch, and `ChatViewModel`/`ChatScreen`/`MainActivity` confirmation gates. SettingsSkillTest passed 8/0 (`GuideSkillTest` 9/0, `SpokeToolsTest` 11/0, `ToolLoopTest` 13/0). Screens were not opened.
**Summary:** Skill that reads and writes Spoke Chat settings
*   **Spoke settings skill ([`SPOKE-16.2`](#req-spoke-16-2)):** The settings skill reads the Spoke Chat settings the settings sheet already shows, and writes the ones that sheet already writes, through the same preferences. It defaults off. It does not change Hub, Model Manager, authorization, or another app. Turning on Web access still shows the explainer. A location or folder grant still uses the system permission or picker. The skill cannot skip those. It is a row on the Skills tab and can be edited or removed there.

---

## SPOKE-17 MCP Server Connections
###### req-spoke-17
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-17) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-19. `WebAddress.isLoopback`, `McpAddressPolicy`, `McpStore`, `McpJsonRpcClient`/`HttpMcpTransport`, `McpManager`, `McpSettingsSection` in Tools tab, and `ChatViewModel`/`InferenceCoordinator` tool-loop & audit wiring (`:bindx-service` untouched). McpConnectionsTest passed 8/0 (`SpokeToolsTest` 11/0, `ToolLoopTest` 13/0, `WebToolsTest` 35/0). Screens were not opened.
**Summary:** Spoke connects to MCP servers and offers their tools
Spoke Chat connects to MCP servers and offers their tools on the tool loop. The daemon stays off the network.
*   **MCP connections ([`SPOKE-17`](#req-spoke-17)):** Spoke Chat stores named MCP connections. Each connection is an MCP HTTP JSON-RPC base URL. `http://` is allowed only for a loopback or LAN host, the same host rule as [`SEC-04.8`](SPEC_SEC.md#req-sec-04-8). Any other host requires `https://`. A connection that is not loopback is offered only while Web access is on. Loopback does not require Web access. The daemon does not open the socket ([`SEC-01`](SPEC_SEC.md#req-sec-01)). A connected server's tools appear in the Tools section, labeled with the server name, sorted alphabetically by tool name, each defaulting off. An enabled tool joins the same tool loop. A disconnected server shows as disconnected and its tools are not offered. A tool call is audited with the other tool rows when that app's capture is on.

### SPOKE-17.1 Termux Loopback MCP Fixture
###### req-spoke-17-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-17-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** A script the user runs in Termux. It is not installed with Spoke.
**Summary:** Loopback MCP server for a Termux connection test
*   **Termux fixture ([`SPOKE-17.1`](#req-spoke-17-1)):** A small MCP HTTP server script runs in Termux on loopback and exposes one tool with a fixed result. Spoke connects to that URL with Web access off and completes one call to that tool. The script is not part of the Spoke APK.

---

## SPOKE-18 Visual Web Page Viewing & Scrolling
###### req-spoke-18
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-18) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** In progress 2026-11-20. Web API vision-capable center models first (`chosenModel.isCloud && centerSeesImages`).
**Summary:** Vision-capable models render a web page in a WebView and scroll down
Spoke Chat offers `view_page`, `scroll_page`, `click_page`, and `type_page` to vision-capable Web API chat models when Web access is on.
*   **Visual page render, scroll, click & type ([`SPOKE-18`](#req-spoke-18)):** `view_page` renders a web page in an offscreen Chromium `WebView` (`900x1440` viewport) with images enabled, captures the current viewport as an image, and returns page metadata (URL, title, viewport dimensions, `scroll_y`, `page_height`, `can_scroll_down`) along with the screenshot attached to the next tool-loop pass. `scroll_page` scrolls the active rendered `WebView` down or up by viewport screens and returns the new viewport screenshot and updated scroll metadata. `click_page(x, y)` takes normalized `0..1000` coordinates, maps them to the `900x1440` viewport, dispatches a touch click (`ACTION_DOWN`/`ACTION_UP`) on the active `WebView`, waits for either in-place DOM updates or triggered page navigation (still subject to `WebAddress` host/scheme refusal), and returns the updated viewport screenshot and metadata (plus a UI-only `debugImageUri` with a red-X marker at the clicked spot). `type_page(text, key, clear)` sends text and/or a key press (`Enter`, `Tab`, `Backspace`, `Escape`, `ArrowDown`, `ArrowUp`, `Space`) to the focused element on the active `WebView` and returns the updated viewport screenshot and metadata without reloading; `read_page` also reads the live rendered DOM text from the active `WebView` when its URL matches without reloading. `view_page` lives under the Web toolbox category, defaults off, and uses `ApprovalPolicy.DYNAMIC_NETWORK` with the same `WebAddress` host/scheme rules as `open_page`; `scroll_page`, `click_page`, and `type_page` follow `view_page` (`ApprovalPolicy.AUTO`, hidden from Settings) and require an already-viewed page in the active turn. All four tools are offered only when Web access is on and the active chat model is a vision-capable Web API model (`centerSeesImages && !localModel`).

---

## SPOKE-19 Three-State Endpoint-Aware Settings Toggles
###### req-spoke-19
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-19) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Three-state toggles (`off / on / local` and `off / on / api`) when Web API endpoints are available
When Web API endpoints are reported as available, eligible Spoke Chat settings upgrade from a binary `off / on` `CompactSwitch` ([`SPOKE-13`](#req-spoke-13)) to a three-state toggle. When no Web API endpoints are available, those controls remain binary `off / on` switches.
*   **Endpoint-aware three-state control ([`SPOKE-19`](#req-spoke-19)):** A shared three-state segmented/cycle toggle is used for settings whose UX or performance cost differs between on-device local models and remote Web API models. Existing binary `on` / `off` saved values map cleanly to the new state without breaking preference persistence or the Spoke settings skill ([`SPOKE-16.2`](#req-spoke-16-2)).

### SPOKE-19.1 Chat Tab Three-State Toggles (`off / on / local`)
###### req-spoke-19-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-19-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** `Verbose transcript` and `Expand thinking` use `off / on / local`
*   **Chat visibility toggles ([`SPOKE-19.1`](#req-spoke-19-1)):** On the Spoke Chat settings **Chat** tab, `Verbose transcript` and `Expand thinking` ([`SPOKE-02.12`](#req-spoke-02-12)) use `off / on / local` when Web API endpoints are available. `local` enables the behavior during turns on local on-device models (where slower generation benefits from progress visibility) and disables it on Web API models (where fast streaming produces excessive visual churn).

### SPOKE-19.2 Tools Tab Three-State Toggles (`off / on / api`)
###### req-spoke-19-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-19-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Tools tab toggles use `off / on / api`
*   **Tools tab toggles ([`SPOKE-19.2`](#req-spoke-19-2)):** On the Spoke Chat settings **Tools** tab, all toggles (the top-level `Tools` master toggle, category/gate toggles, and individual tool toggles) use `off / on / api` when Web API endpoints are available. `api` enables the tool or gate only when the active turn uses a Web API model, and omits those tool definitions on local models so on-device models do not lose responsiveness prefilling large tool schemas. The Tools tab also displays the currently loaded model's `LOCAL` / `API` status and name alongside an `Effective` toggle that previews which tools, gates, MCP tools, section counts, and token costs are active for that loaded model. The top-bar quick tools drawer reflects the effective active state for the currently loaded model (`LOCAL` vs `API`), and toggling `Tools` or a category (`Workspace`, `Web`, `Code`, `Canvas`) ON from the quick drawer overrides `API`-only settings to `ON`, ensures `Tools` master is `ON`, and unlocks core category tools (`web_search` and `open_page` for `Web`, etc.) in one tap.

### SPOKE-19.3 Skills Tab Three-State Toggles (`off / on / api`)
###### req-spoke-19-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-19-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (`SpokeSkillsCrudTest`).
**Summary:** Skills tab toggles use `off / on / api`
*   **Skills tab toggles ([`SPOKE-19.3`](#req-spoke-19-3)):** On the Spoke Chat settings **Skills** tab ([`SPOKE-16`](#req-spoke-16)), the top-level `Skills` master toggle and every individual skill card toggle use `off / on / api` when Web API endpoints are available, falling back to binary `off / on` when none are available. `api` offers and executes the skill only when the active turn uses a Web API model, and omits it on local on-device models.

---

## SPOKE-20 Tool Token Cost Estimates, Section Tooltips & Settings Tab Badges
###### req-spoke-20
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-20) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Per-tool and per-section token cost estimates, info tooltips, and enabled-count badges on Tools and Skills tabs
Spoke Chat settings surfaces the prompt-size cost of enabled tools and skills so users can see why large toolsets slow down local prefill.

### SPOKE-20.1 Tool & Skill Cost Estimates And Info Tooltips
###### req-spoke-20-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-20-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Estimated token cost per tool, per section, per MCP connection, per skill card, and on top-level Tools and Skills toggles with info tooltips
*   **Tool & skill cost & tooltips ([`SPOKE-20.1`](#req-spoke-20-1)):** Each individual tool row in Settings (including each MCP server tool row) displays an estimated token cost for enabling that tool definition. Each collapsible tool section heading (`General`, `Memory`, `Workspace`, `Web Access`) retains its enabled count (e.g., `5/5`) and adds an `(i)` info tooltip icon plus the character or token count of the included tools in that section, and each MCP connection ([`SPOKE-17`](#req-spoke-17)) displays the total token/character cost of its enabled tools. The top-level `Tools` toggle row displays the total estimated token cost of all enabled tools (built-in and MCP) and an `(i)` info tooltip explaining the responsiveness impact of adding tools (especially on local models, where large initial reads can cause apparent freezes) and warning that adding duplicate tools via MCP can be wasteful. On the **Skills** tab ([`SPOKE-16`](#req-spoke-16)), each skill card displays the estimated token cost of enabling that skill, and a top-level `Skills` toggle row displays the combined estimated token cost of all enabled skills along with an `(i)` info tooltip explaining the prompt-size impact of enabled skills.

### SPOKE-20.2 Tools And Skills Tab Count Badges
###### req-spoke-20-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-20-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Number badges on the Tools and Skills settings tabs
*   **Settings tab badges ([`SPOKE-20.2`](#req-spoke-20-2)):** In Spoke Chat settings, the **Tools** tab displays a number badge counting all enabled tools, and the **Skills** tab ([`SPOKE-16`](#req-spoke-16)) displays a number badge counting all enabled skills.

### SPOKE-20.3 Tiered Tool Discovery & Context-Gated Follower Tools
###### req-spoke-20-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-20-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-12-21 (`ef9197ea`).
**Summary:** Context-gated follower tools (Tier 0) and on-demand `load_tools` schema discovery (Tier 2) to minimize local prefill cost without toggling tools off
*   **Tier 0 (Context-Gated Follower Tools):** Follower tools are omitted (0 tokens) until their prerequisite chat/turn state exists: `search_page`/`read_page` (requires an opened page in the branch), `canvas_edit`/`canvas_read` (requires an active canvas draft/version), and `scroll_page`/`click_page`/`type_page` (requires an active `view_page` in the turn), alongside existing document and image zoom gates.
*   **Tier 1 & Tier 2 Partitioning (`load_tools`):** Controlled by Settings → Tools → **Deferred tool discovery** (`LocalScopeToggle`: `Off / Local / Always`, default `Local`). When active and enabled tools exceed the activation threshold (`> 6` tools or `> 1000` schema tokens), Tier 1 core tools (`clock`, `calculator`, `search_chat`, `web_search`, `open_page`, `ask_user`, and active Tier 0 tools) plus `load_tools` stay in `toolsJson`, while Tier 2 tools (Workspace, Code, Phone data, Memory management, `web_request`, `canvas_write`, `generate_image`, Skills, and MCP/Platform tools) appear as a 1-line summary catalog in the system prompt. Calling `load_tools(names/query)` returns full JSON schemas in the tool output (keeping `toolsJson` immutable on local models for KV prefix reuse) and does not count toward `maxRounds` (separate cap of 3 discovery calls per turn).
*   **Self-Healing & Strict Gating:** If a model calls an enabled Tier 2 tool directly, `ToolCallGate` allows valid calls and returns the full schema on missing/invalid required arguments; disabled, API-only, and gated-off tools remain strictly denied and never appear in the catalog or `load_tools`.

---

## SPOKE-21 Context Capacity Segmented Breakdown Bar
###### req-spoke-21
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-21) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 36 closed).
**Summary:** Segmented progress bar and color legend tooltip in the Context Capacity modal
The Context Capacity popup dialog ([`ENG-16.3.5`](SPEC_ENG.md#req-eng-16-3-5)) visualizes how the active context window is divided across prompt and turn categories.
*   **Segmented context bar ([`SPOKE-21`](#req-spoke-21)):** Directly beneath the `Used: <N> / <M> tokens (<P>%)` line in the Context Capacity modal, Spoke draws a segmented horizontal progress bar with four color-coded sections: **blue** for tool definitions and system prompt, **orange** for tool calls and their responses, **purple** for thinking, and **green** for user prompts and assistant answers. An `(i)` info tooltip beside or near the bar explains the color legend. The overall `Used` count remains anchored to the runtime context token count ([`SPOKE-11.2`](#req-spoke-11-2)).

---

## SPOKE-22 System Prompt Hygiene: Saved Facts & Date Context
###### req-spoke-22
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-22) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (`EnginePromptTest`, `SpokeToolsTest`, `ChatMemoryToolsTest`, `DocumentToolsTest`, `StreamInferenceCharacterizationTest`).
**Summary:** Keep saved facts, tool/voice notes, and date context strictly inside the index-0 system prompt
*   **No `\n\n` leak into user turn 1 ([`SPOKE-22`](#req-spoke-22)):** Saved facts (`RememberedFacts`), voice-mode hints (`PromptCoordinator`), API-only tool notes (`ApiOnlyToolsPrompt`), and date context live strictly inside the `system` role. Flat-prompt serialization (`EnginePrompt.join` and `InferenceTurnText.buildFullContextPrompt`) collapses blank lines inside the system block to single newlines so no system text splits past the first `\n\n` delimiter into the first user turn.
*   **Date in system prompt instead of per-turn user timestamps:** Per-turn `Current time:` stamping is removed from user turns. When **Include time** is enabled, Spoke appends `Current date: YYYY-MM-DD (Weekday), TZ.` to the index-0 system prompt so KV-cache prefixes stay warm across same-day turns while exact time-of-day queries use the `clock` tool.
*   **Multi-day conversation resume:** When resuming a conversation whose earliest turn was on an earlier local date, the index-0 system prompt states both dates (`This conversation started on YYYY-MM-DD (Weekday). Current date: YYYY-MM-DD (Weekday), TZ.`) instead of injecting a mid-conversation `system` role message, preserving compatibility with strict local chat templates.

---

## SPOKE-23 Auto-Dismiss On-Screen Keyboard on Screen Transitions
###### req-spoke-23
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-23) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Spoke Chat, BindX Manager, and BindX Runtime/Hub dismiss IME and clear focus when navigation hides the active text input.
**Summary:** Auto-Dismiss On-Screen Keyboard (IME) on Screen Transitions
Spoke Chat, BindX Manager (`org.bindx.manager`), and BindX Runtime/Hub (`org.bindx.runtime`) automatically hide the on-screen keyboard (IME) and clear text focus whenever navigation moves the active text input out of view.
*   **Screen & Modal Transitions ([`SPOKE-23`](#req-spoke-23)):** Applies when switching screens, changing tabs, opening settings, tapping model details, or presenting a modal/sheet that covers or replaces the focused input. Back navigation then operates predictably on the visible screen without leaving a stale IME open.

---

## SPOKE-24 Cross-Conversation Search Tool (`search_all_chats`)
###### req-spoke-24
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-24) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Separate built-in tool from `search_chat`; default off; searches all local conversations client-side.
**Summary:** Cross-Conversation Search Tool (`search_all_chats`)
Spoke Chat provides a separate built-in tool (`search_all_chats` / "Search all chats") distinct from `search_chat` ("Search this chat") so the model can search across all saved local conversations.
*   **Settings & Hygiene ([`SPOKE-24`](#req-spoke-24)):** Exposed as its own toggle in Settings → Tools (default off; respects [`SPOKE-19.2`](#req-spoke-19-2) three-state `off / on / api` when Web API endpoints are available and [`SPOKE-20.1`](#req-spoke-20-1) token-cost display). Searches stored local conversation titles and messages client-side (never leaves the phone via the tool itself; excludes base64 image payloads and URLs, matching [`SPOKE-01.6`](#req-spoke-01-6) hygiene) and returns bounded session-attributed snippets.

---

## SPOKE-25 Read-Only Phone-Data Tools (Contacts, Calendar)
###### req-spoke-25
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-25) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Decision 2026-12-08: SMS, Call Log, and Recent Photo Metadata (`READ_MEDIA_IMAGES`) omitted to preserve Play Store compliance. Default off; `ApprovalPolicy.ALWAYS_ASK` with **Allow once**, **This chat**, **Always**, or **Deny** and Settings → Tools approval management.
**Summary:** Read-Only Phone-Data Tools (Contacts, Calendar)
Spoke Chat provides opt-in, read-only client-side tools for querying local contacts and calendar events with explicit user confirmation (**Allow once**, **This chat**, **Always**, or **Deny**).
*   **Supported Read-Only Tools ([`SPOKE-25`](#req-spoke-25)):** Covers **Contacts** (`READ_CONTACTS`) and **Calendar** (`READ_CALENDAR`; `search_calendar` performs a broad search across event title, location, description, and calendar name with up to 365-day lookback/lookahead). Decision 2026-12-08: SMS (`READ_SMS`), Call Log (`READ_CALL_LOG`), and Recent Photo Metadata (`READ_MEDIA_IMAGES`) are omitted to preserve Google Play Store compliance ([`SPEC_SEC.md`](SPEC_SEC.md#google-play-compliance-safeguards)); images are attached via the system picker or camera only.
*   **Gating, Approval Choices & Settings Editor:** All tools default **off** in Settings → Tools (supporting [`SPOKE-19.2`](#req-spoke-19-2) `off / on / api`), execute strictly **client-side in Spoke Chat** (never in `:bindx-service`, preserving [`SEC-01`](SPEC_SEC.md#req-sec-01)), and enforce `ApprovalPolicy.ALWAYS_ASK` — showing an inline approval prompt describing the query with **Allow once**, **This chat**, **Always**, and **Deny** options. Saved **Always** approvals can be viewed and edited or reset to **Ask** in **Settings → Tools** (both in the **Saved tool approvals** card and inline under each phone-data tool). Runtime OS permissions are requested only when the user enables the corresponding tool, never at app launch.

---

## SPOKE-26 Chat Backup & Restore (ZIP)
###### req-spoke-26
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-26) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-001`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Settings → Chat tab SAF ZIP export/import; editable filename defaulting to `Spoke_Chat_Backup_<YYYY-MM-DD>.zip`.
**Summary:** Chat Backup & Restore (ZIP)
Spoke Chat settings (Chat tab) provides local ZIP backup and restore for saved conversations.
*   **Backup ([`SPOKE-26`](#req-spoke-26)):** Located in Settings → **Chat** tab. Exports conversation trees, message nodes, branch structure, titles/pins, and associated local attachments into a standard `.zip` archive via Android SAF (`ACTION_CREATE_DOCUMENT`, no broad storage permissions per [`SPEC_SEC.md`](SPEC_SEC.md#google-play-compliance-safeguards)). Allows the user to edit the filename, defaulting to `Spoke_Chat_Backup_<YYYY-MM-DD>.zip`.
*   **Restore:** Imports a backup `.zip` via SAF (`ACTION_OPEN_DOCUMENT`), validates archive schema/integrity before mutating local state, and restores conversations cleanly without corrupting existing chats (handling ID collisions or merge/replace explicitly).

---

## SPOKE-27 Background Generation & Completion Notifications
###### req-spoke-27
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-27) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Decision 2026-12-08: Keeps `RT-01.4`/`RT-02` strict (`FINISH_IN_BACKGROUND` with no wake lock or daemon elevation); notifies on reply finish or user-input wait.
**Summary:** Background Generation & Completion Notifications
Spoke Chat settings (Chat tab) includes an opt-in background-generation toggle that lets long-running turns continue via `FINISH_IN_BACKGROUND` ([`RT-01.4`](SPEC_RUNTIME.md#req-rt-01-4)) when the user leaves or swipes away, raising a notification when the reply finishes or needs user input.
*   **Settings & Strict Lifecycle ([`SPOKE-27`](#req-spoke-27)):** Located in Settings → **Chat** tab, **off by default** (default keeps `STOP_WHEN_BACKGROUNDED` per [`RT-01.4`](SPEC_RUNTIME.md#req-rt-01-4)). Decision 2026-12-08: Keeps [`RT-01.4`](SPEC_RUNTIME.md#req-rt-01-4) and [`RT-02`](SPEC_RUNTIME.md#req-rt-02) strict — when enabled, Spoke Chat sends `FINISH_IN_BACKGROUND` (`BACKGROUND_BATCH`) with **no wake lock and no daemon foreground elevation**; Android's OS app freezer or background limits may pause or stop the turn (in which case the turn surfaces a clear retryable status).
*   **Completion & Input-Required Notifications:** While the process remains alive in the background, Spoke Chat raises a local Android notification (requesting `POST_NOTIFICATIONS` on API 33+ when the setting is turned on) when the reply finishes or when the turn pauses waiting for user input (e.g., tool approval or `ask_user`), and tapping the notification returns to that conversation.

---

## SPOKE-28 Iterative Interactive Code Canvas & Tool-Driven Preview
###### req-spoke-28
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-12-16. Phone verified (SM_S938U, 2026-12-16). Single-file (`index.html`) v1 with branch-isolated per-turn working-draft versioning, optional `canvas_snapshot` for multi-variation turns, permission-gated headless smoke verification, live drafting code view, promoted bottom preview card with fixed-height Preview/Code/Diff tabs, header `Web: On` pill & Open-in-browser control, fullscreen version/diff viewer, earlier-turn version chips, single-live-WebView policy, 1-tap "Open in Canvas", opt-in auto-web preview setting, and Dark/Light/Background code block theme with VS Code Light+ highlighting.
**Summary:** Iterative Interactive Code Canvas & Tool-Driven Preview
Spoke Chat provides a per-chat, tool-driven interactive code canvas (`index.html` in v1) so models can draft and iteratively patch HTML/CSS/JS demos using familiar file tools without regenerating the full document on every turn, while users inspect live tool drafting, flip through versioned snapshots and diffs, and run previews cleanly in the sandboxed WebView host ([`SPOKE-02.10`](#req-spoke-02-10)).

### SPOKE-28.1 Single-File Canvas Store, Working Draft & Per-Turn Versioning
###### req-spoke-28-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** App-private chat-scoped single-file (`index.html`) canvas with `canvas_write`, `canvas_edit`, and `canvas_read`.
**Summary:** Canvas Store, File Tools & Working-Draft Per-Turn Versioning
*   **App-Private Single-File Store & Toolset (`SPOKE-28.1`):** Each chat owns an isolated app-private single-file (`index.html`) canvas store backed by immutable revision snapshots (`v1`, `v2`, `v3`, …). Canvas tools use `ApprovalPolicy.AUTO` (no access to SAF/user disk files), expose a separate `Canvas` quick-drawer toggle alongside `Workspace`, `Web`, and `Code`, and follow the `off / on / api` toolbox/settings pattern ([`SPOKE-19.2`](#req-spoke-19-2)):
    *   `canvas_write(content, label?)` — creates the initial draft or replaces the working draft.
    *   `canvas_edit(old_text, new_text, replace_all?)` — applies targeted exact-passage patches reusing `WorkspaceTools` matching semantics and line-numbered mismatch feedback.
    *   `canvas_read(offset?, limit?, version?)` — returns line-numbered slices of the current canvas or an earlier committed version.
*   **Working-Draft Per-Turn Versioning & Branch Isolation:** All `canvas_write` and `canvas_edit` calls within a turn mutate an in-turn working draft; when the turn finishes, if the draft changed relative to the latest committed version on that conversation branch, Spoke commits it as a single version increment (`v(N+1)`). Canvas visibility is strictly scoped to the active branch's ancestor messages (`ConversationTree.ancestorNodeIds`): editing an earlier prompt (including the first turn) creates a branch that sees only canvas versions committed strictly before that branch point (none when branching from the first turn), forks its working draft and diffs from that ancestor revision, and displays branch-local `v1..vK` numbering when switching branches.
*   **Compact Context Hygiene:** Tool responses stay compact (line counts and edit delta rather than echoing full files). When a chat has an active canvas, a concise single-line active-canvas header is included in turn context so follow-up turns know the live version and line count without retaining stale full-file drafts in the prompt.

### SPOKE-28.2 Headless Smoke Verification & Permission-Gated External Resource Checks
###### req-spoke-28-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Auto headless smoke check in sandboxed WebView on write/edit; zero silent external requests—asks user permission before verifying external CDN scripts unless auto-web preview setting is on.
**Summary:** Headless Canvas Verification & Permission-Gated External Requests
*   **Self-Healing Headless Verification (`SPOKE-28.2`):** `canvas_write` and `canvas_edit` run a bounded headless smoke check in the sandboxed `HtmlPreviewWebView` (`sandbox="allow-scripts"`) capturing `window.onerror`, `unhandledrejection`, and `console.error`, returning concise diagnostics inside the tool result so the model can patch runtime/syntax errors within the same `ToolLoop` turn before committing the version.
*   **Permission-Gated External Resources:** Verification never issues silent outbound network requests. By default (`connect-src 'none'`), if external script/resource hosts (e.g. `cdn.jsdelivr.net`) are detected during verification and the user has not enabled auto-web preview (`SPOKE-28.4`), Spoke prompts the user for permission to allow external verification for those hosts (or skips external execution if declined, reporting neutrally that external hosts require user permission rather than flagging them as a code error so the model does not mistakenly strip valid external libraries).

### SPOKE-28.3 Live Drafting View, Promoted Canvas Card, Version Switcher, Diff & Single Live WebView
###### req-spoke-28-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Live code visibility during tool drafting; promoted bottom card auto-launching on zero errors; `< vN / total >` + Diff tab; earlier-turn `Canvas vK` chips; single active WebView enforcement across chat stream.
**Summary:** Live Canvas Drafting, Promoted Card, Version/Diff UX & Single-WebView Policy
*   **In-Progress Drafting Visibility (`SPOKE-28.3`):** While `canvas_write` or `canvas_edit` is streaming/executing during a turn, the user can observe the code/patch being written in real time rather than waiting blindly for tool completion.
*   **Promoted Bottom Card & Auto-Launch:** At the end of a turn that updated the canvas, the canvas `HtmlPreviewCard` is promoted to the bottom of the assistant's final answer text (following [`SPOKE-02.12.1`](#req-spoke-02-12-1)) and auto-launches directly in **Preview** mode when verification succeeds with zero errors.
*   **Version Switcher & Diff View:** The canvas card header and `FullscreenHtmlPreviewViewer` provide a `< vN / total >` version switcher (with optional variation labels) and **Preview / Code / Diff** tabs displaying the line diff against the preceding version.
*   **Earlier-Turn Snapshot Chips & Single Live WebView Policy:** Earlier turns that touched the canvas collapse to a slim `Canvas vK` chip showing what the canvas looked like at that turn; tapping a chip activates that version's preview. Whenever any WebView preview in the chat stream is activated, all other WebView cards in the stream automatically switch back to Code view or a compact card so at most one live WebView is active at a time.

### SPOKE-28.4 "Open in Canvas" Promotion & Preview Auto-Web Setting
###### req-spoke-28-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-28-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 1-tap "Open in Canvas" on fenced HTML cards; opt-in Display/Preview setting to auto-allow HTTPS subresources in sandboxed code preview without prompting.
**Summary:** Open in Canvas Action & Opt-In Preview Web Access Setting
*   **1-Tap "Open in Canvas" (`SPOKE-28.4`):** Standard fenced `html` `HtmlPreviewCard` blocks in chat expose a 1-tap **Open in Canvas** action that seeds `v1` of the chat's canvas from that block so subsequent turns can iterate on it using canvas tools.
*   **Opt-In Auto-Web Code Preview Setting:** Extends [`SPOKE-02.10`](#req-spoke-02-10) with a Spoke Chat setting (**Allow web in code preview**, default **Off**). When enabled, HTML/canvas previews and verification auto-allow HTTPS-only subresources inside the same `sandbox="allow-scripts"` iframe (opaque origin, no cookies/`localStorage`/parent DOM, top-level navigation still blocked) so CDN-backed animations render immediately without asking.

---

## 3-Level Conversation Inspector

*Specified in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md#req-insp-01) ([`INSP-01`](SPEC_INSPECTOR.md#req-insp-01)); this section is the Spoke-side summary.*

The BindX Conversation Inspector provides a chat-first 3-level audit inspection interface inside the BindX Manager UI (`org.bindx.manager` / `:bindx-ui`), giving complete transparency into on-device inference latency, tokens, memory, and privacy across all connected spoke applications.

> [!NOTE]
> Detailed specifications for the 3-Level Conversation Inspector and audit observability are canonically defined in [`SPEC_INSPECTOR.md`](SPEC_INSPECTOR.md):
> *   **Level 1 App Rollup Table & Permission Visibility ([`INSP-01.1`](SPEC_INSPECTOR.md#req-insp-01-1)):** [`SPEC_INSPECTOR.md#2-level-1-app-sessions-permission-visibility-spoke-031`](SPEC_INSPECTOR.md#req-insp-01-1)
> *   **Level 2 Session Browser & Hierarchical Navigation ([`INSP-01.3`](SPEC_INSPECTOR.md#req-insp-01-3), [`INSP-01.3.1`](SPEC_INSPECTOR.md#req-insp-01-3-1)):** [`SPEC_INSPECTOR.md#3-level-2-session-browser--hierarchical-navigation-spoke-0311-spoke-0312`](SPEC_INSPECTOR.md#req-insp-01-3)
> *   **Level 3 Turn Audit Transcript Spine & Filter Chips ([`INSP-01.2`](SPEC_INSPECTOR.md#req-insp-01-2), [`INSP-01.2.1`](SPEC_INSPECTOR.md#req-insp-01-2-1), [`INSP-01.2.2`](SPEC_INSPECTOR.md#req-insp-01-2-2)):** [`SPEC_INSPECTOR.md#4-level-3-turn-audit-transcript-spine--filter-chips-spoke-032-spoke-0321-spoke-0322`](SPEC_INSPECTOR.md#req-insp-01-2)
> *   **Transcript Typography, Markdown Engine & Disclosure UI ([`INSP-01.2.3`](SPEC_INSPECTOR.md#req-insp-01-2-3) - [`INSP-01.2.6`](SPEC_INSPECTOR.md#req-insp-01-2-6)):** [`SPEC_INSPECTOR.md#5-transcript-typography-markdown--disclosure-components-spoke-0323---spoke-0326`](SPEC_INSPECTOR.md#req-insp-01-2-3)
> *   **Latency Telemetry, TTFT & Performance Profiling ([`INSP-04`](SPEC_INSPECTOR.md#req-insp-04), [`INSP-04.1`](SPEC_INSPECTOR.md#req-insp-04-1)):** [`SPEC_INSPECTOR.md#6-latency-telemetry-ttft--performance-profiling-spoke-033-spoke-0331`](SPEC_INSPECTOR.md#req-insp-04)
> *   **Transcript Selection, Speaker Attribution & Audio Replay ([`INSP-05`](SPEC_INSPECTOR.md#req-insp-05), [`INSP-05.1`](SPEC_INSPECTOR.md#req-insp-05-1), [`INSP-05.2`](SPEC_INSPECTOR.md#req-insp-05-2), [`VOICE-05.2`](SPEC_VOICE.md#req-voice-05-2)):** [`SPEC_INSPECTOR.md#7-transcript-selection-speaker-attribution--audio-replay-spoke-034-spoke-0341-spoke-035-spoke-036`](SPEC_INSPECTOR.md#req-insp-05)
> *   **Image Parameter Disclosure & Attachment Previews ([`INSP-06`](SPEC_INSPECTOR.md#req-insp-06), [`INSP-06.1`](SPEC_INSPECTOR.md#req-insp-06-1)):** [`SPEC_INSPECTOR.md#8-image-generation-parameter-disclosure--attachment-previews-spoke-038-spoke-039-spoke-082-spoke-0821`](SPEC_INSPECTOR.md#req-insp-06)

## Data Ownership & Retention Architecture (Spoke vs. Hub)

### Data Partitioning & Ownership Boundaries

*   **Spoke Chat Ownership:**
    *   Owns conversation trees, edits, message text, and transcripts.
    *   Regenerates TTS speech on-demand; never archives synthesized audio files.
    *   **Never stores user voice prompts:** Microphone PCM is discarded immediately after transcription; utterances exist solely as text nodes.
*   **BindX Daemon Ownership & Pruning:**
    *   Owns system audit records (`inference_audit_logs`), TTS audio artifacts (`tts_audio/`), optional retained voice audio (`stt_audio/`), and request attachment caches (`attachment_cache/`).
    *   Daemon audit logging, the audit window (`audit_retention_days`, default 14 days), the tool-call window (`audit_tool_retention_days`, default 1 day), and Keep User Voice privacy settings are canonically defined in [`SPEC_INSPECTOR.md#9-data-ownership-audit-logging--retention-lifecycle-spoke-081-spoke-082-sec-01-eng-063`](SPEC_INSPECTOR.md#req-insp-02).
*   **Platform Speech Privacy Warnings:** When using platform speech engines, Spoke Chat surfaces dialogs and persistent badges warning that audio or transcripts may leave the device.
