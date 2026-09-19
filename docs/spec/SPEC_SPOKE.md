# Specification: Spoke UX, Observability & Voice Duplex (`SPOKE`)

## 1. Conversational UX & State Engine (`SPOKE-01`, `SPOKE-02`)
*   **Tree-Based Branching (`SPOKE-01`):** `ConversationTree` maintains conversational turns as non-linear graphs. Every message is a `MessageNode` containing `nodeId`, `parentId`, and `childrenIds`. Editing an earlier prompt creates an alternative branch without destroying subsequent history. Branch points display an inline switcher (`< N / M >`) on assistant turns for seamless branch navigation.
*   **Pure Kotlin Syntax Highlighter (`SPOKE-02`):** `SyntaxHighlighter` tokenizes 18+ programming languages (Kotlin, Java, Python, JavaScript, TypeScript, C, C++, Rust, Go, SQL, Bash, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP) into Compose `AnnotatedString` with `SpanStyle` styling using the VS Code Dark+ color palette. Rendered inside rounded code cards with language badges, 1-tap clipboard copy, and horizontal scrolling.
*   **Context Speedometer & Memory Compression (`SPOKE-02`):** Displays real-time token utilization against the active context limit (`maxContextTokens`). A visual warning triggers at > 70% capacity. Tapping the gauge executes 1-tap semantic compression, distilling older turns into a condensed `Context Memory Anchor` node (`route = "Context Memory Anchor"`), reclaiming 80%+ context headroom.
*   **Continuous Voice HUD (`SPOKE-02`):** Full-screen dynamic sinusoidal multi-layer waveform rendered in Jetpack Compose `Canvas` reacting in real time to microphone RMS amplitude.

---

## 2. 3-Level Conversation Inspector (`SPOKE-03`)
BindX provides a chat-first 3-level audit inspection interface:
*   **Level 1 (Application Rollup Table):** Collapsible card of connected applications sorted by recent activity (message counts, sessions, last used, granted modalities).
*   **Level 2 (Session Browser):** Visualizes distinct conversation sessions with timestamps, active model IDs, and the **launching app's launcher icon**.
*   **Level 3 (Chat-First Transcript):**
    *   `TEXT_LLM` is the primary transcript spine (user and assistant bubbles).
    *   Consecutive TTS sentence chunks attach directly to the related assistant text bubble (same `sessionId`).
    *   STT attaches as optional preceding voice metadata on user turns.
    *   **Filter Chips:** Single row for **Think** (`#FFD54F`), **System** (`#80D8FF`), and **Voice** (`#81C784`). Selected chip hides that layer.
    *   **Voice OFF (Default):** Hides all TTS/STT text chrome (model tags, timing panels). **Speak and replay controls remain permanently visible** on turns with attached audio.
    *   **Voice ON:** Expands all TTS/STT details (full spoken chunk text, file paths, duration, tokens/sec).
    *   **Speak Controls Always Visible:** Play, pause, and restart controls for attached audio must never be hidden by filter toggles.
    *   **Inspector Audio Hint Regex:** STT audit entries format as `[WAV Audio: N bytes, file: /data/user/0/.../stt_audio/...wav]`. Path extraction regexes must skip the space after `file:`; otherwise, Inspector fails to locate the WAV and hides the replay button.
    *   **Mic Exclusivity Rule:** Client apps must never open a parallel `AudioRecord` while Android's `SpeechRecognizer` is listening (competing capture steals the hardware mic and breaks recognition). Platform turns log transcripts via `HubClient.recordSpokeAudit`.

---

## 3. Full-Duplex VoIP Audio Architecture & Barge-In (`SPOKE-04`)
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

### Audio Initialization & Routing Protocol
1.  Set `AudioManager.mode = MODE_IN_COMMUNICATION` and enable `speakerphoneOn = true` (or route to headset).
2.  Acquire audio focus using `USAGE_VOICE_COMMUNICATION`.
3.  Pair `AudioRecord` and `AudioTrack` using the identical `audioSessionId`.
4.  Attach system `AcousticEchoCanceler` and `NoiseSuppressor` directly to that shared session ID.
5.  Synthesized TTS must play exclusively as raw PCM written to that `AudioTrack` (never `android.speech.tts.TextToSpeech`).
6.  Maintain identical 16 kHz sample rates across input and output. Rebuild the audio session upon routing changes (e.g. speaker to Bluetooth).
7.  **Never stop or restart `AudioRecord` when TTS begins playback.** Stopping capture destabilizes hardware echo cancelers.
8.  *Software Fallback:* If hardware AEC is unavailable on budget chipsets, route the playback PCM into WebRTC AEC3.

### Barge-In & State Machine Protocol
*   **Post-AEC VAD:** Direct post-AEC PCM into Silero VAD (v5, ~2 MB).
*   **Transient Suppression:** Disregard audio events during the first 150–250ms of TTS playback to prevent acoustic onset false-triggers.
*   **Sustained Energy Gate:** Require 200–300ms of continuous speech energy before asserting a barge-in event.
*   **Interrupt Execution:** Instantly flush the `AudioTrack` buffer, cancel the native LLM token generation loop, reset STT state, and transition to `LISTENING`.
*   **State Machine:** `IDLE -> LISTENING -> THINKING -> SPEAKING`. Single generation counter (`AtomicInteger`); stale callbacks are discarded.
*   **Interim Strategy:** Tap-to-stop voice interruption is active until the full hardware AEC VoIP loop is deployed.

---

## 4. Session Lifecycle, Diarization & Action Hooks (`SPOKE-05`..`SPOKE-08`)
*   **Session Lifecycle & Lineage (`SPOKE-05`):** Exposes session mint, continue, and omit-id operations across AIDL, propagating parent and branch identifiers into audit tables. Mid-session model switching parses previous history into a collapsible card: `(Previous context from other model)`.
*   **Client-Side Audio Preprocessing (`SPOKE-06`):** Integrates client-side Silero VAD in `:hub-client-sdk` to filter mic silence before Binder transmission, and provides clustering utilities to classify audio embeddings into speaker profiles ("Speaker 1", "Speaker 2").
*   **Multimodal Voice Action Hooks (`SPOKE-07`):** Camera capture intents and SAF document pickers (`ACTION_OPEN_DOCUMENT`) can be triggered directly from the voice overlay HUD to attach context during speech.
*   **Advanced Analytics & Retention UX (`SPOKE-08`):** Scheduled text vs media purges, persistent aggregate statistical graphs, and full audit export/import.

---

## 5. Data Ownership & Retention Policy (Spoke vs Hub)
Spoke applications and BindX choose independently how they retain user data:
*   **Spoke Chat (`org.bindx.chat`):**
    *   Owns text conversation trees and persistence of chat transcripts.
    *   Regenerates TTS on-demand for assistant message playback; does not archive synthesized WAV files.
    *   **Never stores user voice prompts:** Microphone WAV/PCM is discarded immediately after transcription; utterances become text nodes only.
*   **BindX Daemon (`org.bindx.runtime`):**
    *   Owns the audit trail for transparency and debugging: prompts, responses, routes, tokens, latency, and (when retained) TTS audio artifacts under `tts_audio/`.
    *   **Configurable Retention Window:** User-configurable retention (in days; `0` = keep forever) prunes Room audit records and expired audio files (`tts_audio/`, `stt_audio/`).
    *   **Keep User Voice (Opt-In):** Explicit setting (default **OFF**). When off, the daemon redacts mic/STT audio payloads from audit records. When enabled, mic audio is retained in `stt_audio/` with file hints for Inspector replay.
    *   **Platform Speech Privacy Notification:** Whenever STT or TTS utilizes device platform engines (Google / Samsung), Spoke Chat must notify the user (dialog + persistent badge) that audio or transcripts may leave the device.