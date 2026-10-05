# Specification: Multi-Level Conversation Inspector & Observability (`INSP`)

> [!NOTE]
> **Specification Status: Draft / Skeleton**  
> This specification is an active draft skeleton. Its canonical requirements will be populated by extracting and consolidating Conversation Inspector and platform audit specifications from:
> *   [`SPEC_SPOKE.md#2-3-level-conversation-inspector-spoke-03`](SPEC_SPOKE.md#2-3-level-conversation-inspector-spoke-03) (Level 1 App Rollup, Level 2 Session Browser, Level 3 Turn Audit, latency profiling, raw toggle: legacy `SPOKE-03.1`..`SPOKE-03.9`).
> *   [`SPEC_SPOKE.md#45-retention-attachments--crash-diagnostics-spoke-08-spoke-09`](SPEC_SPOKE.md#45-retention-attachments--crash-diagnostics-spoke-08-spoke-09) (Advanced analytics, attachment cache, thumbnail previews: legacy `SPOKE-08.1`, `SPOKE-08.2`, `SPOKE-08.2.1`).
> *   [`SPEC_SPOKE.md#5-data-ownership--retention-architecture-spoke-vs-hub`](SPEC_SPOKE.md#5-data-ownership--retention-architecture-spoke-vs-hub) (Data ownership boundaries, retention lifecycle, Keep User Voice setting).

## 1. Architectural Mission & 3-Level Audit Topology

The BindX Conversation Inspector provides a chat-first 3-level audit inspection interface inside the BindX Manager UI (`org.bindx.manager` / `:bindx-ui`), giving complete transparency into on-device inference latency, tokens, memory, and privacy across all connected spoke applications.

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

---

## 2. Specification Structure & Canonical Requirements

### 2.1 Level 1 App Rollup Table & Permission Visibility (`INSP-01`)
*   **App Rollup Table:** Displays connected applications sorted by activity, surfacing launcher icons, message counts, session counts, granted modalities, and last-used timestamps.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.2 Level 2 Session Browser & Hierarchical Navigation (`INSP-02`)
*   **Session Identification:** Collapsible session list with name, start time, ID, and turn counts.
*   **Hierarchical Back Navigation:** Sticky/animating headers and Android `BackHandler` integration for seamless drill-down (Turn Audit $\rightarrow$ Session List $\rightarrow$ Apps Rollup).
*   *(Detailed requirements and parameters to be populated).*

---

### 2.3 Level 3 Turn Audit Transcript & Filtering (`INSP-03`)
*   **Primary Spine:** `TEXT_LLM` bubbles form the core audit spine, attaching audio chunks to assistant bubbles and voice metadata to user turns.
*   **Layer Filter Chips:** Granular filtering for `<think>` reasoning, system prompts, voice artifacts, and generated images.
*   **System Prompt Deduplication:** Suppresses identical consecutive system instructions within an audited session.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.4 Transcript Typography, Markdown & Disclosure Components (`INSP-04`)
*   **Visual Parity:** Renders markdown and math glyphs via shared `CommonMarkdownRenderer` for complete visual parity with Spoke Chat.
*   **Unified Disclosure UI:** Modality icons, character badges, and chevron disclosure headers.
*   **Raw / Unformatted Response Toggle:** Switcher between formatted markdown and raw monospaced token strings for debugging.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.5 Latency Telemetry & Performance Profiling (`INSP-05`)
*   **Model Loading vs. Generation Breakdown:** Disaggregates cold load duration from generation latency, reporting true tok/s and TTFT.
*   **Responsive Metrics Layout:** Mobile-friendly responsive wrapping for tok/s, load ms, gen ms, and token counts.
*   **Time-Series Performance Graphs:** Historical `ModelPerfSample` trend analytics stored in Room.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.6 Transcript Selection & Audio Replay Extraction (`INSP-06`)
*   **Transcript Selection Container:** Selectable text spans with conversational speaker headers (`User:` / `<Model>:`) on multi-turn copy.
*   **Structured Audio Entities:** Audio playback binding to typed URI fields in `InferenceAuditEntity` rather than regex parsing.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.7 Advanced Analytics, Retention Policies & Storage Pruning (`INSP-07`)
*   **Configurable Retention Window:** Automatic pruning lifecycle (`audit_retention_days`) for audit DB rows, audio artifacts, and cached attachments.
*   **Keep User Voice (Opt-In):** Explicit privacy setting to redact or retain mic STT audio on disk.
*   **Audit Export/Import:** JSON audit export and diagnostic analytics.
*   *(Detailed requirements and parameters to be populated).*
