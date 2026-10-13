# Specification: Multi-Level Conversation Inspector & Observability (`INSP`)

## INSP-01 Architectural Mission & 3-Level Audit Topology
###### req-insp-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Chat-first 3-level audit transparency: App Rollup -> Sessions -> Turn Audit.
**Summary:** 3-Level Hierarchical Inspector
The BindX Conversation Inspector provides a chat-first 3-level audit inspection interface inside the BindX Manager UI (`org.bindx.manager` / `:bindx-ui`), giving complete transparency into on-device inference latency, tokens, memory, and privacy across all connected spoke applications[cite: [2](#cite-2), [3](#cite-3)].

As on-device AI applications expand across text, voice, vision, and diffusion modalities, platform-wide observability must decouple audit records from client application sandboxes. The Conversation Inspector operates directly against the BindX Daemon's local Room audit database (`inference_audit_logs`), enforcing authoritative auditing even when client apps crash, terminate, or discard their volatile UI state[cite: [2](#cite-2), [10](#cite-10)].

```
┌────────────────────────────────────────────────────────┐
│ Level 1: App Sessions (full-size; not collapsible)     │
│ Icon, name, session/message/token badges; ⋯ sort/clear │
├────────────────────────────────────────────────────────┤
│ Level 2: Sessions (← app · count · ⋯)                  │
│ Title, ID, date, tokens, msg count; ⋯ copy/delete/pin  │
├────────────────────────────────────────────────────────┤
│ Level 3: Transcript (← title · count · copy/del/filter)│
│ LazyColumn turns only; filters drawer; fixed turn dock │
└────────────────────────────────────────────────────────┘
```

```mermaid
flowchart TD
    subgraph Level1["Level 1: App Sessions (INSP-V1 / INSP-01.1)"]
        Apps["App Sessions (full-size panel)<br/>• Title: App Sessions + ⋯ Clear all / Sort by<br/>• Icon, name, session/message/token badges<br/>• Package UID & granted modalities"]
    end

    subgraph Level2["Level 2: Sessions Drill (INSP-V2 / INSP-01.1.1)"]
        Sessions["One header + session list (no Card-in-Card)<br/>• ← app name · session count · ⋯<br/>• Title, ID, date, tokens, msg count<br/>• Per-card ⋯ Copy / Delete / Pin (INSP-01.1.2)"]
    end

    subgraph Level3["Level 3: Turn Audit Transcript (INSP-V3 - INSP-V6)"]
        direction TB
        Spine["Primary TEXT_LLM Transcript Spine (INSP-01.2)"]
        FilterChips["Compact filters drawer (Think, System, Voice, Images, Fmt/Raw)"]
        UnifiedUI["Fixed turn metrics dock + disclosure UI (INSP-01.1.2, INSP-01.3.1)"]
        MarkdownMath["Common Markdown & Inline Math Parity (INSP-01.2.3)"]
        RawToggle["Fmt/Raw in filters drawer (INSP-01.2.6 docking)"]
        MediaPanel["Image Generation Parameter Bag & Cache Previews (INSP-01.8, INSP-02.2.1)"]
    end

    Apps -->|"Drill Down"| Sessions
    Sessions -->|"Drill Down"| Level3
```

### INSP-01.1 Level 1: App Sessions & Permission Visibility
###### req-insp-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Connected apps overview and collapsible session history cards.
**Summary:** Level 1 App Rollup Table & Level 2 Session Browser
The top-level inspector view aggregates activity across all client applications bound to the platform daemon:

*   **App Sessions ([`INSP-01.1`](#req-insp-01-1)):** Top Inspector panel titled **App Sessions** (Sprint 9 redesign): full-size (not collapsible), one header + app list, no Card-in-Card nesting. Header ⋯ overflow provides **Clear all** and **Sort by** (latest | alphabetic | # messages | # tokens). App cards keep icon, name, and badges for sessions / messages / tokens, plus granted modalities (Text, Audio, Vision, Image).
*   **Package Authentication & UID Verification:** Package identity is verified authoritatively at the Binder IPC boundary via `Binder.getCallingUid()` and package manager signature validation ([`SEC-01`](SPEC_SEC.md#req-sec-01), [`SEC-02`](SPEC_SEC.md#req-sec-02)), preventing unauthorized spoofing of client application identities in audit cards.

#### INSP-01.1.1 Level 2: Session Browser & Hierarchical Navigation
###### req-insp-01-1-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-1-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Session counts, collapsible title previews, and untruncated expanded views. Session title and header are the first line (first sentence) of the user prompt: attached-image markdown and the `System:` scaffold, including Spoke Chat's appended describe-image paragraph, are split out via `splitSystemScaffold` and shown in the system box, not the user bubble (Sprint 8 Task 28). Phone verified (Lev 2026-10-05).
**Summary:** Inspector Session Counting & Context Identification

#### INSP-01.1.2 Fixed Headers & System Back Navigation
###### req-insp-01-1-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-1-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Sprint 9 Tasks 1-4 shipped (2026-10-06): one fixed header + one list per drill level; title **App Sessions**; no top-panel collapse; transcript filters drawer + metrics dock; system `BackHandler` walks Transcript -> Sessions -> Apps. Hide-on-scroll optional / not required for this redesign.
**Summary:** Sticky Header, Scroll-Aware App Bar & System `BackHandler`
Drilling into an application opens the session browser, organizing execution history by conversation threads:

*   **Session Identification ([`INSP-01.1.1`](#req-insp-01-1-1)):** The header dynamically reports `"X sessions across Y apps"`. Sessions are individually collapsible sections displaying display title, start timestamp, canonical session ID, and total turn counts. In the collapsed state, long titles are rendered as a single-line truncated preview; when expanded, the card displays the full untruncated session title across multiple lines without displacing badges, chevrons, or action controls. When a prompt contains an attached image, the title generator strips the prepended `![Attached Image](file:///...)` markdown link and any preceding `System: ...` scaffold, ensuring the session header and preview display only the first sentence of the actual user prompt.
*   **Fixed Headers & System Back Navigation ([`INSP-01.1.2`](#req-insp-01-1-2)):** Sprint 9 redesign (Lev-approved): **one fixed header + one list per drill level**. Sessions header shows ← app name · session count · ⋯ (clear app, etc.). Session cards retain title, **ID**, date, tokens, and message count; per-card ⋯ offers **Copy**, **Delete**, and **Pin to top / Unpin**. Hooks Android `BackHandler` so system back walks Turn Audit → Sessions → App Sessions instead of exiting the dashboard. Hide-on-scroll is optional and not required for this redesign.

### INSP-01.2 Level 3: Turn Audit Transcript Spine & Filter Chips
###### req-insp-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Transcript spine with Think, System, and Voice filter chips and permanent audio controls.
**Summary:** Level 3 Chat-First Transcript Spine & Filter Chips

#### INSP-01.2.1 Session System Prompt Deduplication
###### req-insp-01-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Suppresses redundant unchanged system prompt chips on subsequent session turns.

#### INSP-01.2.2 Images (`#CE93D8` / `INSP-01.2.2`)
###### req-insp-01-2-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Images filter chip (off = all images collapse to a 44dp thumbnail + expand arrow, no footer; tap thumbnail = fullscreen, arrow = expand) plus per-image collapse chevron in inspector transcript (Sprint 8 Task 29). Phone verified (Lev 2026-10-05).
**Summary:** Inspector Rich Media Image Filter Chip & Transcript Collapse
The deepest inspection level displays full multi-modal conversation turns:

*   **Primary Spine ([`INSP-01.2`](#req-insp-01-2)):** `TEXT_LLM` bubbles form the transcript spine. Consecutive TTS audio chunks attach directly to the related assistant bubble (`sessionId`); STT attaches as preceding voice metadata on user turns.
*   **Transcript chrome docking (Sprint 9 / [`INSP-01.1.2`](#req-insp-01-1-2)):** Fixed header (← session title · msg count · copy · delete · filters drawer). Only the turns `LazyColumn` scrolls; ≤1 bubble surface nesting. Fixed dock holds turn metrics / delete for the focused turn. Image media row keeps chevron / Info / copy / download ([`INSP-01.9`](#req-insp-01-9)).
*   **Layer Filters (drawer, not horizontal chip strip):** Filters that do not fit the header move into a compact drawer, including **Fmt/Raw** ([`INSP-01.2.6`](#req-insp-01-2-6) docking).
    *   **Think (`#FFD54F`):** Toggles visibility of native `<think>` reasoning traces.
    *   **System (`#80D8FF`):** Toggles system instructions. Consecutive identical system prompts within a session are deduplicated ([`INSP-01.2.1`](#req-insp-01-2-1)).
    *   **Voice (`#81C784`):** Default **OFF** (hides timing panels and model tags; playback/speak controls remain visible). **ON** expands full spoken chunks, WAV file paths, and chunk durations.
    *   **Images (`#CE93D8` / [`INSP-01.2.2`](#req-insp-01-2-2)):** Toggles visibility of inline generated and attached images. When collapsed, renders a compact thumbnail or single-line badge with tap-to-expand chevron, preventing large images from dominating vertical transcript scroll.
*   **Permanent Playback Controls:** Play, pause, and restart controls for attached audio are never hidden by filter chips.
*   **Session System Prompt Deduplication ([`INSP-01.2.1`](#req-insp-01-2-1)):** When consecutive turns within an audited session share an unchanged system prompt, the system instructions chip is suppressed on subsequent turns to reduce visual clutter.

#### INSP-01.2.3 Transcript Typography, Markdown & Disclosure Components
###### req-insp-01-2-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Renders markdown and inline/block math in Inspector Level 3 Turn Audit bubbles via CommonMarkdownRenderer and MathSymbolFormatter (Sprint 8 Tasks 26 & 27).
**Summary:** Inspector Markdown & Math Transcript Rendering

#### INSP-01.2.4 Unified Inspector Collapsible Disclosure UI
###### req-insp-01-2-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Standardizes header row, count badge, and expand chevrons across system instructions, previous context, and thinking. Phone verified (Lev 2026-10-04).
*   **Unified Inspector Collapsible Disclosure UI ([`INSP-01.2.4`](#req-insp-01-2-4)):** Standardizes all collapsible disclosure sections in `InspectorTurnItem` (System Instructions, Previous Context, Thinking Process) to use a unified header row design with modality icons, item/character count badges, and expand/collapse chevrons (`ExpandMore` / `ExpandLess`), deprecating mismatched text-only buttons.

#### INSP-01.2.5 Flattened Inspector Image Container & Header Cleanliness
###### req-insp-01-2-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Removes 4-level deep container nesting and redundant image icon before clock emoji. Phone verified (Lev 2026-10-04); media specs text truncation under image icon remediated and verified with attachment cache previews (Sprint 8 Task 20).
*   **Flattened Inspector Image Container & Header Cleanliness ([`INSP-01.2.5`](#req-insp-01-2-5)):** Flattens the 4-level deep container nesting around image thumbnails in the Inspector to reclaim horizontal width on mobile viewports. Removes redundant `Icons.Default.Image` preceding the clock emoji in image specifications headers. Media specs text directly beneath thumbnail cards (e.g., `"15.2s • 512x512 px PNG • ..."`) wraps responsively across lines without horizontal ellipsis truncation. Prompt bubble width is widened to 340dp for clean thumbnail display without text clipping.
*   **Raw / Unformatted Response Inspection Toggle ([`INSP-01.2.6`](#req-insp-01-2-6)):** Fmt/Raw toggle shipped (formatting **ON by default** via shared `CommonMarkdownRenderer`; raw mode shows exact unformatted tokens in monospace). Sprint 9 docking relocates the control into the compact filters drawer (no horizontal chip strip) alongside Think/System/Voice/Images, paired with the fixed turn-metrics dock ([`INSP-01.1.2`](#req-insp-01-1-2)).

#### INSP-01.2.6 Raw / Unformatted Response Inspection Toggle
###### req-insp-01-2-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-2-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Toggle shipped (Fmt default ON). Sprint 9 docking: relocate Fmt/Raw into compact filters drawer (no horizontal chip strip); pair with fixed turn-metrics dock (`INSP-01.1.2`).
Visual parity between Spoke Chat and the Inspector guarantees that audited output represents exact user experience:

*   **Inspector Markdown Transcript Rendering ([`INSP-01.2.3`](#req-insp-01-2-3)):** Message text and thinking traces in Inspector Level 3 Turn Audit render markdown and inline/block math via shared `:bindx-common` [`CommonMarkdownRenderer`](../../bindx-common/src/main/kotlin/org/bindx/runtime/common/ui/markdown/CommonMarkdownRenderer.kt) and [`MarkdownParser`](../../bindx-common/src/main/kotlin/org/bindx/runtime/common/ui/markdown/MarkdownParser.kt), guaranteeing visual parity, heading typography, scrollable tables, copyable code cards, and LaTeX/KaTeX/MathJax math glyphs with Spoke Chat.

### INSP-01.3 Latency Telemetry, TTFT & Performance Profiling
###### req-insp-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Delivered out-of-band via typed InferenceStats parcelable on IInferenceCallback.onComplete.|Surfaces cold model load time separately from generation; TPS uses generation duration only.
**Summary:** Model Loading & Swap Latency Metrics (`isColdLoad = true`)

#### INSP-01.3.1 Responsive Performance Stats Layout
###### req-insp-01-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-3-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Wraps/stacks load, gen, tok/s, and token counters cleanly on mobile screen widths without truncation. Phone verified (Lev 2026-10-04).
**Summary:** Responsive Performance Stats Multi-Row Layout
Accurate performance metrics require isolating model loading from active generation:

*   **Model Loading vs. Generation Latency ([`INSP-01.3`](#req-insp-01-3)):** Displays cold model load duration separately from generation (e.g., `Load: 1.24s • Gen: 2.10s • ⚡ 15.2 t/s`). Generation tok/s excludes load duration. Time-to-First-Token (TTFT) is generation-relative.
    *   **Typed Envelope Delivery:** Latency and timing breakdowns (`loadMs`, `generationMs`, `ttftMs`, `isColdLoad`) are delivered exclusively out-of-band via typed fields in `InferenceStats` over `IInferenceCallback.onComplete(stats)`, maintaining a clean token pipe.
    *   **Bubble Latency Presentation:** Inspector and Spoke bubbles render separate cold-load duration (`Load: 1.24s • Gen: 2.10s • ⚡ 15.2 t/s`) whenever `loadDurationMs > 0`.
*   **Responsive Performance Stats Layout ([`INSP-01.3.1`](#req-insp-01-3-1)):** Refactors inspector performance statistics (load duration, generation latency, tokens per second, prompt and completion token counts) into a responsive, wrapped or stacked 2-row layout that fits cleanly on mobile screens without truncation or horizontal clipping.

#### INSP-01.3.2 Live load-then-generate timer
###### req-insp-01-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-3-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 2026-10-09: the live line uses the same subtle Load / Gen metrics style. Load shows only after a load phase on that turn. Gen counts beside a frozen load time, then this turn's tokens per second. Numbers move at most ten times a second. While the turn is generating, including regenerate, the finished metrics line stays hidden. JVM: `BubbleTurnTimerTest`. Phone check is still open.
*   **Live load-then-generate timer ([`INSP-01.3.2`](#req-insp-01-3-2)):** The in-bubble live line uses the same subtle `Load:` / `Gen:` style as the finished metrics (`Load: 1.24s • Gen: 2.10s • ⚡ 15.2 t/s`). `Load:` counts only after this turn reports a load phase (weights, shaders, or warmup), and it is omitted when the model was already resident. On `STATUS_GENERATING` or the first token, a shown load time freezes and `Gen:` counts beside it until the turn finishes. Once tokens stream, the line adds this turn's tokens per second (tokens sent so far divided by generating time so far). The numbers refresh at most ten times a second. While the turn is still generating, including a regenerate, the finished metrics line stays hidden, so only the live line is on screen. The parking strip ([`ENG-02.8`](SPEC_ENG.md#req-eng-02-8)) stays the modality icon and is not this timer.
*   **Room Time-Series Performance Graphs ([`INSP-02.1`](#req-insp-02-1), [`ENG-13`](SPEC_ENG.md#req-eng-13)):** Persists historical `ModelPerfSample` records in Room storage for interactive latency and tok/s trend analytics in BindX Manager and Inspector.

### INSP-01.4 Transcript Selection, Speaker Attribution & Audio Replay
###### req-insp-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Selectable debug views with speaker attribution during multi-turn copy.
**Summary:** Selectable Inspector Transcript (`SelectionContainer`)

#### INSP-01.4.1 Cross-Session Selection Attribution & Single Copy Button
###### req-insp-01-4-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-4-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Injects session boundary headers during cross-session selection copy.

### INSP-01.5 Typed Audio Replay Binding
###### req-insp-01-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) [`GAP-ENG-02`](SPEC_GAP.md#gap-eng-02) \|Hub Inspector speak/replay controls bind to the typed `audioUri` column; the `file:` regex path parser is deleted. Phone re-check pending.
**Summary:** Hub Inspector Typed Audio Replay & Replay Control Protection

### INSP-01.6 Mic Exclusivity Rule & Platform Logging
###### req-insp-01-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prevents competing AudioRecord capture while Android SpeechRecognizer is active.
**Summary:** Mic Exclusivity Rule & Platform Logging (`recordSpokeAudit`)
Audited transcripts support deep text selection, attribution, and audio playback:

*   **Transcript Container Selection ([`INSP-01.4`](#req-insp-01-4)):** Raw prompts, token breakdowns, and debug JSON are selectable in Compose `SelectionContainer`. Expanded thinking and voice details participate in selection, while collapsed chips are excluded via `DisableSelection`. Multi-turn selection applies conversational speaker attribution headers upon clipboard copy (`User:` / `<Model Name>:`).
*   **Cross-Session Selection Attribution & Single Copy Button ([`INSP-01.4.1`](#req-insp-01-4-1)):** Single-session copy retains conversational speaker attribution (`User:\n...\n\n<Model Name>:\n...`). Copying across session boundaries injects headers with the full session title: `Session: <name> (ID: <id>, <timestamp>)`. Duplicate card-level copy buttons are removed in favor of a single copy button per session.
*   **Typed Audio Replay Binding ([`INSP-01.5`](#req-insp-01-5)):** In the target architecture, audio playback and replay controls bind directly to the typed `audioUri` / `audioBytes` columns on `InferenceAuditLog` (TTS output or retained STT input), eliminating fragile Hub Inspector regex parsing over audit transcripts. A missing file shows "Audio expired"; there is no fallback search of `tts_audio/` / `stt_audio/`.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) Remaining burn-down (typed columns replacing regex parsing over `[WAV Audio: N bytes, file: ...]` strings, pending phone re-check) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-eng-02).
*   **Mic Exclusivity Rule & Platform Logging ([`INSP-01.6`](#req-insp-01-6)):** Client applications must never open an `AudioRecord` instance while Android's `SpeechRecognizer` is active (competing capture steals hardware mic). Platform turns log transcripts via `HubClient.recordSpokeAudit()`.

### INSP-01.8 Image Generation Parameter Disclosure & Attachment Previews
###### req-insp-01-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Persists and displays applied diffusion settings (steps, CFG, seed, neg) in Level 3.
**Summary:** Inspector Image Generation Settings Disclosure

### INSP-01.9 Image Panel Details Affordance
###### req-insp-01-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Sprint 8 Task 30. Details control uses Material `Icons.Default.Info` (not chevron); collapse keeps KeyboardArrow/chevron. Clarified (Lev 2026-10-06).
**Summary:** Image Panel Details Affordance (Chat + Inspector)

### INSP-01.10 Inspector History Deletion
###### req-insp-01-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-01-10) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** User-initiated deletion of single turns, sessions, or all Inspector history; Room rows first, then referenced media inside Hub-owned dirs only (`AuditDeletion`, `AuditDeletionTest`).
**Summary:** Inspector History Deletion (Turn, Session, All)
*   **Scope:** User-initiated deletion of Inspector history: a single turn, a whole session, or everything, without wiping app data or cache.
*   **Order of deletion:** `AuditDeletion` deletes the Room audit rows first, then best-effort removes the media files those rows referenced, but only inside Hub-owned directories (app cache, files and external files).
*   **Bounded deletes:** `InferenceAuditDao.deleteLogsByIds` deletes individual turns and sessions; callers chunk the id list (500 per statement) to stay under SQLite's bind limit.
*   **UI hooks:** `InspectorAuditActions` provides the deletion hooks to the Inspector tree (`ConversationInspectorTreeCard`). The hooks are null outside the Hub app (previews, tests).
*   **Verification:** `AuditDeletionTest` checks that only referenced files inside the owned roots are selected for removal.

---

## INSP-02 Data Ownership, Audit Logging & Retention Lifecycle
###### req-insp-02
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-insp-02) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-008`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Date filters, purge schedules, aggregate graphs, and JSON audit export/import.
BindX keeps clear data boundaries between client apps and the platform audit log, with automated retention and pruning, advanced analytics and retention controls, and a request attachment cache with thumbnails.
**Summary:** Advanced Inspector Analytics UX

### Data Partitioning & Ownership Boundaries

BindX enforces clear data boundaries between client applications and the platform runtime:

```mermaid
flowchart LR
    subgraph SpokeApp["Spoke Chat App (org.bindx.chat)"]
        Transcripts["Conversation Trees & Message History"]
        LiveTTS["On-Demand TTS Playback (No WAV archiving)"]
        MicDiscard["Immediate Mic PCM Discard (Zero prompt audio saved)"]
    end

    subgraph HubRuntime["BindX Daemon (org.bindx.runtime)"]
        AuditLog["Audit Database (Room inference_audit_logs)"]
        TTSRetention["TTS Output Artifacts (tts_audio/)"]
        STTRetention["stt_audio/ (Retained ONLY if Keep User Voice is ON)"]
        AttachmentCache["Request File Cache (attachment_cache/)"]
    end

    Transcripts -->|"Audit metadata via AIDL"| AuditLog
```

*   **Spoke Chat Ownership:**
    *   Owns conversation trees, edits, message text, and transcripts.
    *   Regenerates TTS speech on-demand; never archives synthesized audio files.
    *   **Never stores user voice prompts:** Microphone PCM is discarded immediately after transcription; utterances exist solely as text nodes.
*   **BindX Daemon Ownership:**
    *   Owns system audit records: prompt tokens, completion tokens, latency, routes, and TTS audio artifacts under `tts_audio/`.
    *   Owns request attachment cache under `attachment_cache/`.

### Automated Retention & Pruning Lifecycle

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

*   **Configurable Retention Window (`audit_retention_days`):** Configurable retention (default 14 days, 0 = forever) automatically prunes Room audit records, audio artifacts, and cached attachments.
*   **Keep User Voice (Opt-In):** Explicit setting (default **OFF**). When disabled, the daemon redacts mic/STT audio from disk. When enabled, recordings are kept in `stt_audio/session_<id>.wav` for debugging replay, offline tuning, and barge-in threshold calibration.
*   **Advanced Analytics & Retention UX ([`INSP-02.1`](#req-insp-02-1)):** Inspector exposes date range filters, scheduled purge policies, aggregate token/latency graphs, and JSON audit export/import.

### INSP-02.1 Advanced Analytics & Retention UX
###### req-insp-02-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-insp-02-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-008`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Scheduled audit retention and media purge filters.
**Summary:** Date Range Filters, Purge Schedules & Room Export

### INSP-02.2 Request Attachment Cache & Thumbnails
###### req-insp-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-009`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Caches request files/pictures to daemon attachment_cache/ for 14-day retention window; Inspector link opens file. Verified in AuditRetentionAttachmentTest and TextInferencePathHandoffTest.
**Summary:** Request File Cache & Inspector Preview Link

#### INSP-02.2.1 Inspector Cached Photo Thumbnail Preview
###### req-insp-02-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-02-2-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-009`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Inline thumbnail previews in Inspector turn audit decoded from cached file URI without cross-app storage permission failures. Verified in AuditRetentionAttachmentTest and TextInferencePathHandoffTest.
Inspection of visual modalities requires transparency into applied diffusion parameters and input images:

*   **Applied Diffusion Settings Disclosure ([`INSP-01.8`](#req-insp-01-8)):** For `TEXT_TO_IMAGE` turns, the Inspector displays the applied (resolved) parameter bag: steps, CFG scale, seed, negative prompt, `inspectAllSteps`, and resolution (fixed 512×512 on current QNN/SD), reflecting post-Hub governance values (not raw ask).
*   **Image Panel Details Affordance ([`INSP-01.9`](#req-insp-01-9)):** Generated and user-uploaded/attached image panels in Spoke Chat and BindX Inspector Level 3 Turn Audit expose a **details** control that discloses applied settings. The details control **must** use a distinct Info `(i)` icon (or equivalent non-chevron glyph), not a second chevron that collides visually with collapse (`ExpandMore` / `ExpandLess`, which may use different colors but remain chevron-shaped). Collapse keeps the chevron; details uses Info. Generated panels disclose applied diffusion parameters (steps, CFG scale, seed, negative prompt). User-uploaded and attached panels disclose image source (Camera vs. Gallery), file name, resolution dimensions, file size in KB, and storage URI. Loading preview placeholders use fixed bounding boxes to prevent layout shifts.
*   **Request Attachment Cache & Thumbnails ([`INSP-02.2`](#req-insp-02-2)):** When an inference turn conveys attached media via Lane 3 SharedMemory (`request.frameMemory`), BindX Runtime (`:bindx-service`) persists an independent copy of the frame to its local cache (`attachment_cache/req_<requestId>.jpg`) under its own 14-day retention governance (`audit_retention_days`). Decouples Inspector media rendering from Spoke Chat's app-private storage sandbox. Pruning affects only attachments, leaving `litert_cache/`, `tts_audio/`, and `stt_audio/` intact. The Inspector provides preview links and inline thumbnails ([`INSP-02.2.1`](#req-insp-02-2-1)).
*   **Inspector Cached Photo Thumbnail Preview ([`INSP-02.2.1`](#req-insp-02-2-1)):** Inline thumbnail previews in Inspector Level 3 Turn Audit decoded from cached file URI without cross-app storage permission failures. Tapping the thumbnail launches the full-screen interactive viewer.

---

## INSP-03 Audit Audio Storage with Typed Room Columns
###### req-insp-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-insp-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-006`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) [`GAP-ENG-02`](SPEC_GAP.md#gap-eng-02) \|TTS/STT audit rows store the WAV as typed `audioUri`/`audioBytes` columns (Room v9); no `[WAV Audio: …]` text. Phone re-check pending.
Audit audio is saved under `tts_audio/` and referenced from typed Room columns rather than text tags.
**Summary:** Audit Audio Storage (`tts_audio/`) with Typed Room Columns

---

## ASCII Wireframes (Lev-approved, Sprint 9)

Canonical layout sketches for the Inspector UI redesign. Principle: **one fixed header + one list per drill level**. No collapse on the Apps panel. No Card-in-Card nesting. Navigation: Apps → Sessions → Transcript; system Back walks the hierarchy ([`INSP-01.1.2`](#req-insp-01-1-2)).

### Principle

```
┌──────────────────────────────────────┐
│  HEADER (fixed)                    ⋯ │
├──────────────────────────────────────┤
│  LIST (scrolls)                      │
│  ┌────────────────────────────────┐  │
│  │ card                           │  │
│  └────────────────────────────────┘  │
│  ┌────────────────────────────────┐  │
│  │ card                           │  │
│  └────────────────────────────────┘  │
└──────────────────────────────────────┘
  No collapse on Apps. No Card-in-Card.
```

### Level 1 — App Sessions

* Title: **App Sessions** (not "Conversation Inspector").
* Full-size panel (not collapsible).
* Header ⋯: **Clear all**; **Sort by** latest | alphabetic | # messages | # tokens.
* App cards: icon, name, badges for sessions / messages / tokens.

```
┌──────────────────────────────────────────┐
│  App Sessions                          ⋯ │  ← Clear all | Sort by…
│                                          │     latest | alpha | #msgs | #tokens
├──────────────────────────────────────────┤
│  ┌────────────────────────────────────┐  │
│  │ [icon] Spoke Chat                  │  │
│  │        ●3 sess  ●48 msgs  ●12.4k t │  │
│  └────────────────────────────────────┘  │
│  ┌────────────────────────────────────┐  │
│  │ [icon] Notes                       │  │
│  │        ●1 sess  ●6 msgs   ●890 t   │  │
│  └────────────────────────────────────┘  │
│  … full-size panel (not collapsible) …   │
└──────────────────────────────────────────┘
```

### Level 2 — Sessions

* One header: ← app name · session count · ⋯ (clear app, etc.).
* Cards keep title, **ID**, date, tokens, msg count.
* Per-card ⋯: **Copy**, **Delete**, **Pin to top / Unpin**.

```
┌──────────────────────────────────────────┐
│  ← Spoke Chat · 3 sessions             ⋯ │  ← clear app, etc.
├──────────────────────────────────────────┤
│  ┌────────────────────────────────────┐  │
│  │ 📌 What is this photo showing?   ⋯ │  │  ← Copy | Delete | Unpin
│  │ ID: a1b2…  2026-10-06  1.2k tok    │  │
│  │ 12 msgs                            │  │
│  └────────────────────────────────────┘  │
│  ┌────────────────────────────────────┐  │
│  │ Draft: morning summary           ⋯ │  │  ← Copy | Delete | Pin
│  │ ID: c3d4…  2026-10-05  420 tok     │  │
│  │ 4 msgs                             │  │
│  └────────────────────────────────────┘  │
└──────────────────────────────────────────┘
  Keep ID / date / tokens / msg count on every card.
```

### Level 3 — Transcript

* Fixed header: ← session title · msg count · copy · delete · filters drawer.
* Only the turns `LazyColumn` scrolls; ≤1 bubble surface nesting.
* Filters (incl. **Fmt/Raw**) in a compact drawer — no horizontal chip strip.
* Fixed dock for focused-turn metrics / delete.
* Image media row: chevron / Info / copy / download ([`INSP-01.9`](#req-insp-01-9)).

```
┌──────────────────────────────────────────┐
│  ← What is this photo… · 12  📋 🗑  ☰   │  ← fixed header
│                                      │     copy · delete · filters drawer
├──────────────────────────────────────────┤
│  │ (only turns LazyColumn scrolls) │     │
│  │  ┌─ user ─────────────────────┐ │     │
│  │  │ What is this photo…        │ │     │
│  │  │ ┌ image ───────────────┐   │ │     │
│  │  │ │ [thumb]  ∨  (i) 📋 ⬇ │   │ │     │
│  │  │ └──────────────────────┘   │ │     │
│  │  └────────────────────────────┘ │     │
│  │  ┌─ assistant ────────────────┐ │     │
│  │  │ A red bicycle parked…      │ │     │
│  │  └────────────────────────────┘ │     │
│  │  …                                │     │
├──────────────────────────────────────────┤
│  DOCK  Load 1.2s · Gen 2.1s · ⚡15 t/s 🗑 │  ← fixed turn metrics / delete
└──────────────────────────────────────────┘

Filters drawer (☰) — not a horizontal chip strip:
┌─────────────────┐
│ Think    ○/●    │
│ System   ○/●    │
│ Voice    ○/●    │
│ Images   ○/●    │
│ Fmt/Raw  ●/○    │
└─────────────────┘
```

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy (`TC-SPK-003`, `TC-SPK-009`) |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../SPRINTS.md`](../SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#req-eng-07`](SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
