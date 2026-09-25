# Specification: Spoke UX, Observability & Voice Duplex (`SPOKE`)

## 1. Conversational UX & State Engine (`SPOKE-01`, `SPOKE-02`)
*   **Tree-Based Branching (`SPOKE-01.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-1) `ConversationTree` maintains conversational turns as non-linear graphs. Every message is a `MessageNode` containing `nodeId`, `parentId`, and `childrenIds`. Editing an earlier prompt creates an alternative branch without destroying subsequent history. Branch points display an inline switcher (`< N / M >`) on assistant turns for seamless branch navigation.
*   **Text Selection & Clipboard Action (`SPOKE-01.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2) Message bubble specifications for both user and assistant turns mandate selectable spans across transcripts, code blocks, and conversation inspector entries to ensure users can highlight, select, and copy arbitrary text fragments directly.
    *   **Invisible Multi-Bubble Conversational Attribution & Gated Selection (`SPOKE-01.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-1) Chat bubble UI must never display "User:" or model attribution labels on screen. When text selection spans across multiple distinct bubbles, clipboard serialization automatically injects `"User:"` or `"<model name>:"` line headers before each turn chunk (separated by `\n\n`). When selecting within a single bubble, text is copied raw without any injected attribution. Collapsed secondary content (such as thinking traces or voice chips) is gated inside `DisableSelection` to prevent accidental inclusion in drag selections, while expanded details remain selectable.
    *   **Full Conversation Scrolled Selection Retention (`SPOKE-01.2.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-2-2) Transcript rendering maintains active turns in composition (via scrollable column layout) so that selection ranges and handles persist without being cleared or dropped when scrolled off-screen, enabling full-conversation drag or "Select All" actions. The bottom action bar (`ChatInputDock`) is anchored via `Scaffold(bottomBar = { ... })` with IME and navigation bar insets, ensuring persistent docking that cannot be displaced by transcript expansion or scrolling.
*   **Drawer Session Actions (Ellipsis Menu & Full Transcript Copy) (`SPOKE-01.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-01-3) In the Spoke Chat session drawer, individual Edit and Delete action buttons are consolidated into an overflow ellipsis (`...`) popup menu offering **"Copy all text"**, **"Rename"**, and **"Delete"**. Tapping "Copy all text" extracts the full active conversation branch, formats each turn with speaker attribution (`User:` / `<model name>:`), and copies it to the system clipboard with toast confirmation.
*   **Pure Kotlin Syntax Highlighter (`SPOKE-02.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-1) `SyntaxHighlighter` tokenizes 18+ programming languages (Kotlin, Java, Python, JavaScript, TypeScript, C, C++, Rust, Go, SQL, Bash, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP) into Compose `AnnotatedString` with `SpanStyle` styling using the VS Code Dark+ color palette. Rendered inside rounded code cards with language badges, 1-tap clipboard copy, and horizontal scrolling.
*   **Markdown Heading Theming (`###` Dark Mode Fix) (`SPOKE-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-2) `MarkdownText` heading styles (`#`, `##`, `###`) must inherit `MaterialTheme.colorScheme.onSurface` (or explicitly set to `#E0E0E0` / `#FFFFFF` in dark themes) rather than defaulting to hardcoded black or un-themed colors, preventing contrast failures in dark mode.
*   **Context Speedometer Real-Time Gauge (`SPOKE-02.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-3) Displays real-time token utilization against the active context limit (`maxContextTokens`), triggering a visual warning at > 70% capacity.
*   **Inference-Driven Context Compaction (`SPOKE-02.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-4) Tapping the gauge executes semantic compression: replacing naive string truncation or heuristic clipping with an explicit on-device inference prompt (`prompt = "Summarize the preceding conversation into a dense memory anchor..."`). The resulting summary replaces older turns as the `Context Memory Anchor` node (`route = "Context Memory Anchor"`), reclaiming 80%+ context headroom.
*   **Greeting & Name Formatting (`SPOKE-02.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-5) Header greeting template logic parses the user profile display name cleanly without appending possessive apostrophes (e.g., render `"Good morning, Lev"` instead of `"Good morning, Lev's"`). Users can customize their preferred name via a subtle ellipsis overflow menu on the greeting header ("Edit name" dialog: *"What should Spoke Chat call you?"*), persisting locally in `spoke_chat_prefs` without requiring account access or contact permissions. Reverting to device name is supported.
*   **Welcome Gradient & Pulse Animation (`SPOKE-02.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-6) The idle Spoke Chat background features a subtle green radial/vertical gradient (similar to Gemini's ambient blue) with a subtle entrance pulse animation on initial app launch. Upon dispatching the first message, it animates smoothly back to solid neutral dark/black (`#121212`).
*   **Badge Pruning & Decluttering (`SPOKE-02.7`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-02-7) Standardizes and reduces chip clutter above the message composer. Retains only primary session state (active model chip and voice status); prunes secondary runtime metadata chips into an expandable info row.
*   **Continuous Voice HUD (`SPOKE-02.8`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-02-8) Full-screen dynamic sinusoidal multi-layer waveform rendered in Jetpack Compose `Canvas` reacting in real time to microphone RMS amplitude.

---

## 2. 3-Level Conversation Inspector (`SPOKE-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03)
BindX provides a chat-first 3-level audit inspection interface:
*   **Level 1 & Level 2 App Rollup Table & Session Browser (`SPOKE-03.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1) Collapsible card of connected applications sorted by recent activity (message counts, sessions, last used, granted modalities), with visual conversation sessions and the **launching app's launcher icon**.
    *   **Inspector Session Counting & Identification (`SPOKE-03.1.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-1-1) The Conversation Inspector card header displays total session count across connected applications (`"X sessions across Y apps"`). Within the session browser, each session is an identifiable, individually collapsible section preserving its session name, start timestamp, session ID, and turn counts. In the collapsed state, the session name is displayed as a single-line truncated preview; when expanded, it renders the full untruncated session title across multiple lines without displacing metadata badges or action controls.
*   **Level 3 (Chat-First Transcript) (`SPOKE-03.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2)
    *   `TEXT_LLM` is the primary transcript spine (user and assistant bubbles).
    *   Consecutive TTS sentence chunks attach directly to the related assistant text bubble (same `sessionId`).
    *   STT attaches as optional preceding voice metadata on user turns.
    *   **Filter Chips:** Single row for **Think** (`#FFD54F`), **System** (`#80D8FF`), and **Voice** (`#81C784`). Selected chip hides that layer.
    *   **Voice OFF (Default):** Hides all TTS/STT text chrome (model tags, timing panels). **Speak and replay controls remain permanently visible** on turns with attached audio.
    *   **Voice ON:** Expands all TTS/STT details (full spoken chunk text, file paths, duration, tokens/sec).
    *   **Speak Controls Always Visible:** Play, pause, and restart controls for attached audio must never be hidden by filter toggles.
    *   **Session System Prompt Deduplication (`SPOKE-03.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-2-1) When consecutive turns within an audited session share an unchanged system prompt, the system instructions chip is suppressed on subsequent turns to reduce visual clutter.
*   **Model Loading & Swap Latency Metrics (`SPOKE-03.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-03-3) In Level 3 Turn Audit stats, when an inference request incurs a cold model load or engine reload (modality switch, delegate swap), report `isColdLoad = true` and display the load duration separately (e.g., `Load: 1,240 ms | Gen: 42.1 tok/s | TTFT: 310 ms`).
*   **Selectable Inspector Transcript (`SPOKE-03.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-4) Raw prompt, token breakdown, and debug JSON views in the Inspector wrap contents in selectable containers for easy debugging copy-paste. In Level 3 Turn Audit, expanded thinking and voice details participate in selection, whereas collapsed chips are excluded via `DisableSelection`. Multi-turn selection applies conversational speaker attribution headers upon clipboard copy.
    *   **Cross-Session Selection & Attribution (`SPOKE-03.4.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-4-1) Single-session copy retains conversational speaker attribution (`User:\n...\n\n<Model Name>:\n...`). Copying a whole session or dragging selection across multiple sessions injects session boundary headers with the full untruncated session title (`Session: <name> (ID: <id>, <timestamp>)`) before each session's turns. Duplicate card-level copy buttons are removed in favor of a single copy button per session.
*   **Inspector Audio Hint Regex (`SPOKE-03.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-5) STT audit entries format as `[WAV Audio: N bytes, file: /data/user/0/.../stt_audio/...wav]`. Path extraction regexes must skip the space after `file:`; otherwise, Inspector fails to locate the WAV and hides the replay button.
*   **Mic Exclusivity Rule & Platform Turn Logging (`SPOKE-03.6`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-6) Client apps must never open a parallel `AudioRecord` while Android's `SpeechRecognizer` is listening (competing capture steals the hardware mic and breaks recognition). Platform turns log transcripts via `HubClient.recordSpokeAudit`.

---

## 3. Full-Duplex VoIP Audio Architecture & Barge-In (`SPOKE-04`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04)
Standard Android `TextToSpeech` and `SpeechRecognizer` hide the internal audio pipeline, making reliable acoustic echo cancellation (AEC) and barge-in impossible. BindX models interactive voice as a real-time VoIP connection to an on-device brain:

```
Speaker -> AudioTrack (USAGE_VOICE_COMMUNICATION) -- Hardware Reference Loop --+
|                                                                              |
Mic -> AudioRecord (VOICE_COMMUNICATION, 16kHz mono) -> Hardware AEC <---------+
|
+--> Silero VAD (Post-AEC) -> Barge-In Trigger (Cancels TTS & LLM instantly)
+--> Streaming STT (Sherpa Zipformer) -> LLM -> Splitter -> Streaming TTS
```

> **Diagram Alt-Text:**  
> VoIP full-duplex audio loop. Speaker output from AudioTrack feeds into hardware echo canceler as reference. Microphone input is cleaned by AEC, directed to Silero VAD for barge-in detection, and streamed to Sherpa-ONNX STT while the mic remains continuously open.

### Audio Initialization & Routing Protocol (`SPOKE-04.1`, `SPOKE-04.2`)
1.  Set `AudioManager.mode = MODE_IN_COMMUNICATION` and enable `speakerphoneOn = true` (or route to headset).
2.  Acquire audio focus using `USAGE_VOICE_COMMUNICATION`.
3.  Pair `AudioRecord` and `AudioTrack` using the identical `audioSessionId` (`SPOKE-04.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-1)).
4.  Attach system `AcousticEchoCanceler` and `NoiseSuppressor` directly to that shared session ID (`SPOKE-04.2` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-2)).
5.  Synthesized TTS must play exclusively as raw PCM written to that `AudioTrack` (never `android.speech.tts.TextToSpeech`).
6.  Maintain identical 16 kHz sample rates across input and output. Rebuild the audio session upon routing changes (e.g. speaker to Bluetooth).
7.  **Never stop or restart `AudioRecord` when TTS begins playback.** Stopping capture destabilizes hardware echo cancelers.
8.  *Software Fallback:* If hardware AEC is unavailable on budget chipsets, route the playback PCM into WebRTC AEC3.
9.  *Architectural Dependency (`ENG-03`, `IPC-04`):* The VoIP AEC pipeline is tightly coupled to the streaming STT loop (Sprint 2) to eliminate acoustic feedback where the microphone captures speakerphone TTS and transcribes its own output.
10. *Transcript Text Replay Isolation:* Clicking the speaker icon on a chat transcript message card performs one-shot audio playback. It is fully isolated from the interactive VoIP duplex session state machine (mic is closed, no duplex state entered).
11. *Physical Hardware Verification Requirement:* Hardware AEC acoustic isolation ($\ge 15\text{ dB}$ attenuation) requires physical hardware DSP support and must be validated on a physical device. Emulators lack physical acoustic coupling and typically report `AcousticEchoCanceler.isAvailable() == false`, requiring graceful fallback testing on emulator and acoustic isolation verification on physical hardware.
12. *Deferred numeric gate (non-blocker):* TEST_AEC_ECHO_ISOLATION attach path is verified on SM-S938U; measured `deltaDb>=15` remains open (capture returned silence floor) and is carried to Sprint 14 with Step 2.5.

### Barge-In & State Machine Protocol (`SPOKE-04.3`, `SPOKE-04.4`)
*   **Post-AEC VAD (`SPOKE-04.3`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04-3) Direct post-AEC PCM into Silero VAD (v5, ~2 MB).
*   **Transient Suppression:** Disregard audio events during the first 150-250ms of TTS playback to prevent acoustic onset false-triggers.
*   **Sustained Energy Gate:** Require 200-300ms of continuous speech energy before asserting a barge-in event.
*   **Interrupt Execution:** Instantly flush the `AudioTrack` buffer, cancel the native LLM token generation loop, reset STT state, and transition to `LISTENING`.
*   **State Machine:** `IDLE -> LISTENING -> THINKING -> SPEAKING`. Single generation counter (`AtomicInteger`); stale callbacks are discarded.
*   **Interim Strategy (`SPOKE-04.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-04-4) Tap-to-stop voice interruption is active until the full hardware AEC VoIP loop is deployed.

---

## 4. Session Lifecycle, Diarization, Analytics & Crash Logging (`SPOKE-05`..`SPOKE-09`)
*   **Session Lifecycle & Lineage (`SPOKE-05.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-1) Exposes session mint, continue, and omit-id operations across AIDL, propagating parent and branch identifiers into audit tables.
*   **Mid-Session Model Switch Context Card (`SPOKE-05.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-05-2) Mid-session model switching parses previous history into a collapsible card: `(Previous context from other model)`.
*   **Client-Side Audio Preprocessing (`SPOKE-06.1` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-06-1), `SPOKE-06.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-06-2)):** Integrates client-side Silero VAD in `:hub-client-sdk` to filter mic silence before Binder transmission (`SPOKE-06.1`), and provides clustering utilities to classify audio embeddings into speaker profiles ("Speaker 1", "Speaker 2") (`SPOKE-06.2`).
*   **Multimodal Voice Action Hooks (`SPOKE-07.1`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-07-1) From the live voice overlay, a camera capture or a SAF document (`ACTION_OPEN_DOCUMENT`) leaves the session up. The composer can take a photo or pick a gallery image the same way. One image is kept. On the next chat request it is oriented, scaled inside 3840×2160, and placed on `InferenceRequest.frameMemory` as tightly packed RGBA_8888. The call stays on the modality it already used. A text document is still inlined into the prompt. The resident `libmtmd` tensor does not read that frame yet (`ENG-12.3`).
*   **Advanced Analytics & Retention UX (`SPOKE-08.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-08-1) Scheduled text vs media purges, persistent aggregate statistical graphs, and full audit export/import.
*   **Request file cache and Inspector link (`SPOKE-08.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-08-2) Files and pictures sent through BindX (a Lane 3 frame, or a document on the request) are copied into a dedicated directory under the BindX Runtime app cache. They follow the existing audit retention window (`audit_retention_days`, default 14 days, `0` = keep forever). Android may also evict that cache under storage pressure. The prune deletes only that attachment directory. It leaves `litert_cache/`, `tts_audio/`, and `stt_audio/` alone. Mic audio stays on Keep User Voice (default off). The audit row stores the cache path, and the Inspector shows a link that opens the file for preview.
*   **Automatic Crash Logging (`SPOKE-09.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-09-1) Capture uncaught Java/Kotlin exceptions and native crashes for BindX Runtime and Spoke Chat into a local on-device store (ring buffer / files under app private storage), with optional Inspector export. Does not require network; respects privacy (no automatic cloud upload). Deferred — not part of the active voice bug sprint.

---

## 5. Data Ownership & Retention Policy (Spoke vs Hub)
Spoke applications and BindX choose independently how they retain user data:
*   **Spoke Chat (`org.bindx.chat`):**
    *   Owns text conversation trees and persistence of chat transcripts.
    *   Regenerates TTS on-demand for assistant message playback; does not archive synthesized WAV files.
    *   **Never stores user voice prompts:** Microphone WAV/PCM is discarded immediately after transcription; utterances become text nodes only.
*   **BindX Daemon (`org.bindx.runtime`):**
    *   Owns the audit trail for transparency and debugging: prompts, responses, routes, tokens, latency, and (when retained) TTS audio artifacts under `tts_audio/`.
    *   **Configurable Retention Window:** User-configurable retention (in days; `0` = keep forever) prunes Room audit records and expired audio files (`tts_audio/`, `stt_audio/`). The same window prunes cached request files and pictures once `SPOKE-08.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-08-2) is in place.
    *   **Keep User Voice (Opt-In):** Explicit setting (default **OFF**). When off, the daemon redacts mic/STT audio payloads from audit records. When enabled, mic audio is retained in `stt_audio/` with file hints for Inspector replay.
    *   **Platform Speech Privacy Notification:** Whenever STT or TTS utilizes device platform engines (Google / Samsung), Spoke Chat must notify the user (dialog + persistent badge) that audio or transcripts may leave the device.
