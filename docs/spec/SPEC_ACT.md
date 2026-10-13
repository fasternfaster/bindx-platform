# Specification: Agentic Action Harness (`ACT`)

## ACT-01 Modular Risk Quarantine
###### req-act-01
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-01) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ACT-001`](../TESTING.md#6-action-harness-test-cases-act)
**Notes:** Standalone `:ai-action-harness` APK[cite: [2](../TRACE.md#cite-2)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
**Summary:** Quarantined Action Harness Module
Android accessibility services, screen projection, and gesture injection present significant security and compliance risks under Google Play policies:
*   **Dedicated Application Boundary:** Privileged automation capabilities are strictly quarantined in a standalone package: `org.bindx.harness` (`:ai-action-harness`).
*   **Isolation Guarantee:** The inference daemon (`org.bindx.runtime`) and manager UI (`org.bindx.manager`) maintain zero elevated accessibility, overlay, or screen-capture permissions, completely insulating core applications from store policy friction or bans.
*   **Signature IPC Bridge:** The action harness communicates with the runtime daemon over an isolated, signature-secured AIDL channel (`android:protectionLevel="signature"`).

---

## ACT-02 Floating Action HUD & Emergency Kill Switch
###### req-act-02
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-02) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ACT-002`](../TESTING.md#6-action-harness-test-cases-act)
**Notes:** `SYSTEM_ALERT_WINDOW` state HUD[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
**Summary:** Floating Overlay Pill & Kill Switch
When agentic automation is active, user transparency and physical override controls are mandatory:
*   **Floating Overlay Pill (`SYSTEM_ALERT_WINDOW`):** A persistent interactive floating pill displays the agent's real-time state machine:
    *   `OBSERVING`: Ingesting screen hierarchy or visual frame.
    *   `THINKING`: Native LLM parsing intent and selecting UI targets.
    *   `CONFIRMING`: Surfacing human-in-the-loop approval dialog.
    *   `EXECUTING`: Dispatching gestures or shell commands.
*   **Hardware / Touch Kill Switch:** Tapping the floating HUD immediately sends a hard interrupt signal across IPC, halting active gesture execution and aborting the action sequence.
*   **Non-Bypassable Confirmation Cards:** High-risk actions (financial transactions, settings changes, messaging) present explicit on-screen cards (`[Approve]`, `[Skip]`, `[Abort]`) that cannot be dismissed automatically by the agent.

---

## ACT-03 Multi-Tier Screen State Ingestion Pipeline
###### req-act-03
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ACT-003`](../TESTING.md#6-action-harness-test-cases-act)
**Notes:** Assistant API & accessibility trees[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Structured Screen Node Ingestion
The harness converts device display state into structured semantic tokens for the model:
*   **Primary Path (Structured Node Capture):** Integrates with Android's `VoiceInteractionSession` (Assistant API) to extract semantic accessibility hierarchies with bounding boxes and text labels without capturing raw video frames.
*   **Secondary Path (Accessibility Tree):** Fallback capture utilizing `AccessibilityNodeInfo` tree traversal to index clickable bounds, focusable elements, and view IDs.
*   **Visual Path (`MediaProjection`):** Virtual display screencast capture used when structured accessibility trees are obscured (e.g. games, custom graphic views, SurfaceViews). Rendered frames are passed to the daemon via Lane 3 SharedMemory (`android.os.SharedMemory`) for multimodal evaluation (`mmproj`; canonically specified in [`SPEC_VISION.md`](SPEC_VISION.md)).

---

## ACT-04 Action Execution Drivers
###### req-act-04
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-act-04) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ACT-004`](../TESTING.md#6-action-harness-test-cases-act)
**Notes:** Gesture dispatch & wireless ADB shell[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
**Summary:** Shizuku / Accessibility Input Injection
*   **Standard Driver (Accessibility):** Dispatches gesture traces (taps, swipes, long presses) via `AccessibilityService.dispatchGesture()` using `GestureDescription.Builder`.
*   **Power / Developer Driver (Shizuku):** Bridges local Shizuku service integration to execute low-latency shell input commands (`input tap X Y`, `input swipe X1 Y1 X2 Y2`, `input keyevent KEYCODE`) over wireless ADB permissions without requiring root access.
