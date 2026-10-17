# Specification: Full-Duplex VoIP Audio Architecture & Barge-In (`VOICE`)

## Architectural Mission & Duplex Voice Topology

Standard Android `TextToSpeech` and `SpeechRecognizer` obscure internal audio pipelines, making reliable acoustic echo cancellation (AEC) and low-latency barge-in impossible.

BindX establishes a strict boundary separating **Physical Audio I/O** (managed client-side in `:audio-duplex`) from **Pure Neural Inference** (managed daemon-side in `:inference_worker`):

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

    subgraph DaemonWorker["BindX Daemon & Inference Worker"]
        RingSuper["SharedMemory Ring Buffer (Lane 4)"]
        WorkerEng["Sherpa STT & Piper TTS Pure Transforms"]
    end

    Mic --> VoipMgr
    VoipMgr --> BargeCoord
    BargeCoord -->|"Barge-In Asserted"| TrackFlush
    TrackFlush -.->|"cancelInference()"| RingSuper
    VoipMgr -->|"Direct PCM Frame Write"| RingSuper
    WorkerEng -->|"Lane 2 Streamed PCM"| VoipMgr
    VoipMgr --> Speaker
    RingSuper -->|"Direct Read-Only Ashmem"| WorkerEng
```

## Specification Structure & Canonical Requirements

## VOICE-01 Physical Audio I/O & Session Pairing Protocol
###### req-voice-01
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-01) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: VoipSessionManager in code. / Paired AudioRecord and AudioTrack using shared audioSessionId. Phone volume buttons control active live-voice TTS through `STREAM_VOICE_CALL`; verified by Lev (2026-10-09). / VoIP duplex loop with hardware AEC, transient suppression, and Silero barge-in. Shipped recursive compound G2P ("spacetime"). Phone defects (Lev 2026-10-04) remediated in code (Sprint 8 Task 19): scientific notation powers without ^2 collision ("5.3 x10^22" -> "five point three times ten to the twenty-two"), decimal normalization ("5.3" -> "five point three"), large numbers with scale words ("100,000,000,000,000" -> "one hundred trillion"), colon pause tokens, pause animation halt, and newline pause boundaries; verified via CI unit tests, awaiting phone re-verification.
*   **Encapsulation in `:audio-duplex`:** All Android hardware HAL and telephony routing logic is isolated in `:audio-duplex` under `VoipSessionManager`.
*   **Audio Mode & Focus:** Sets `AudioManager.mode = MODE_IN_COMMUNICATION`, acquires `USAGE_VOICE_COMMUNICATION` audio focus.
*   **Session Pairing:** Pairs `AudioRecord` (16 kHz 16-bit mono) and `AudioTrack` with identical `audioSessionId`.

**Summary:** VoIP Audio Routing & Session (`MODE_IN_COMMUNICATION`) / Full-Duplex VoIP Speak-Over (AEC)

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

### VOICE-01.1 Encapsulation in `:audio-duplex`
###### req-voice-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Hardware reference loop achieving >=15 dB echo attenuation.
**Summary:** System AcousticEchoCanceler & NoiseSuppressor Hook
*   **Encapsulation in `:audio-duplex`:** All Android hardware HAL and telephony routing logic is isolated in `:audio-duplex` under `VoipSessionManager`:
    *   **Audio Mode:** Sets `AudioManager.mode = MODE_IN_COMMUNICATION` and `speakerphoneOn = true` (or routes to Bluetooth SCO/headset).
    *   **Focus:** Acquires audio focus using `USAGE_VOICE_COMMUNICATION`.
    *   **Session Pairing ([`VOICE-01`](#req-voice-01)):** Pairs `AudioRecord` (16 kHz 16-bit linear mono) and `AudioTrack` with an identical `audioSessionId`.
    *   **Hardware DSP Attachment ([`VOICE-01.1`](#req-voice-01-1)):** Attaches system `AcousticEchoCanceler` and `NoiseSuppressor` to the shared session ID.
    *   **Software AEC Fallback:** If `AcousticEchoCanceler.isAvailable() == false` (e.g. emulators or budget chipsets lacking hardware DSP AEC), routes playback and capture PCM through embedded WebRTC AEC3 software fallback.
*   **Direct Synthesis Playback:** Synthesized BindX TTS plays as raw PCM written directly to the paired `AudioTrack`. Platform `android.speech.tts.TextToSpeech` is always a row in [`STT-03.15`](SPEC_STT.md#req-stt-03-15), playing only when selected.
*   **Streaming Synthesis Fallback Synchronization ([`VOICE-01`](#req-voice-01)):** In `TtsPlayback`, chunked neural Piper synthesis streams into an ordered `PlaybackItem` event queue. When an on-device chunk fails (e.g. unsupported Cyrillic/multilingual script or null payload), the producer drains remaining text into a fallback event and enqueues it. The consumer completes playing any active `MediaPlayer`/`AudioTrack` WAV chunks before initiating platform `TextToSpeech` on the fallback text. Defensive mutual exclusion resets any active media player before platform speech begins, eliminating dual/overlapping playback and premature audio focus abandonment.
    *   *Natural Inter-Sentence Pacing:* Between consecutive spoken sentence items, `TtsPlayback` inserts a 250–350ms silence pause before dispatching the next `MediaPlayer` playback or platform speech utterance, preventing rushed, unnatural pacing.
*   **Sample Rate Matching:** Maintains identical 16 kHz sample rates across input and output. Rebuilds the audio session upon routing changes (e.g., speaker to Bluetooth).
*   **Continuous Mic Capture:** Never stops or pauses `AudioRecord` when TTS begins playback; stopping capture destabilizes hardware echo cancellation reference loops.
*   **Architectural Dependency ([`STT-02`](SPEC_STT.md#req-stt-02), [`IPC-04`](SPEC_IPC.md#req-ipc-04)):** The VoIP AEC pipeline is tightly coupled to the streaming STT loop to eliminate acoustic feedback where the microphone captures speakerphone TTS and transcribes its own output.
*   **Replay Isolation:** Tapping the speaker icon on chat transcript cards executes one-shot playback; it remains completely isolated from the duplex VoIP state machine.
*   **Acoustic Isolation Requirement:** Hardware AEC must achieve $\ge 15\text{ dB}$ attenuation on physical devices (`TC-SPK-004`). Emulators lack physical acoustic coupling and report `AcousticEchoCanceler.isAvailable() == false`, verified via WebRTC AEC3 fallback and headless byte-stream testing.
*   **Deferred Numeric Gate:** `TEST_AEC_ECHO_ISOLATION` attach path is verified on SM-S938U; measured `deltaDb>=15` remains open and is carried to Sprint 18.

---

## VOICE-02 Acoustic Echo Cancellation (AEC) & DSP Isolation
###### req-voice-02
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-02) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: hardware AEC shipped (`VOICE-01.1`); WebRTC AEC3 not in code.
*   **Hardware DSP Attachment:** Attaches system `AcousticEchoCanceler` and `NoiseSuppressor` to the shared session ID.
*   **Software AEC Fallback:** Embedded WebRTC AEC3 software fallback for emulators or chipsets lacking hardware DSP AEC.
*   **Acoustic Isolation:** Hardware AEC attenuation target ($\ge 15\text{ dB}$).

---

## VOICE-03 Barge-In Gating, VAD & Turn State Machine
###### req-voice-03
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: BargeInCoordinator interim. / Transient suppression (150-250ms) + 200-300ms continuous speech gate to halt TTS.
*   **Client-Side `BargeInCoordinator`:** Post-AEC Silero VAD evaluation.
*   **Transient Suppression Gate:** Drops audio events during the first 150–250ms of TTS playback to prevent onset false-triggers.
*   **Sustained Energy Gate:** Requires 200–300ms of continuous speech energy before asserting barge-in.
*   **Interrupt Execution:** Instant `AudioTrack` buffer flush, active generation cancellation via `bindxClient.cancelInference()`, state transition to `LISTENING`.

**Summary:** Post-AEC Silero VAD Barge-In Interrupt Loop

### VOICE-03.1 Client-Side `BargeInCoordinator`
###### req-voice-03-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-03-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Interim voice interruption active until full hardware AEC loop deploys.
**Summary:** Tap-to-Stop Voice Interruption (Interim Strategy)
*   **Client-Side `BargeInCoordinator`:** Encapsulated in `:audio-duplex`:
    *   **Post-AEC Silero VAD ([`VOICE-03`](#req-voice-03)):** Consumes post-AEC PCM through client-side Silero VAD (v5, ~2 MB).
    *   **Transient Suppression Gate:** Drops audio events during the first 150–250ms of TTS playback to prevent acoustic onset false-triggers.
    *   **Sustained Energy Gate:** Requires 200–300ms of continuous post-AEC speech energy via Silero VAD before asserting barge-in.
    *   **Interrupt Execution:** On confirmed barge-in: instantly flushes `AudioTrack` buffer, cancels active generation via `bindxClient.cancelInference()`, resets STT recognition state, and transitions immediately to `LISTENING`.
    *   **Atomic State Machine:** Governed by an `AtomicInteger` turn counter: `IDLE -> LISTENING -> THINKING -> SPEAKING`. Stale turn callbacks are dropped.
*   **Interim Tap-to-Stop Strategy ([`VOICE-03.1`](#req-voice-03-1)):** Tap-to-stop voice interruption is active until the full hardware AEC VoIP loop is deployed.

---

## VOICE-04 Speech Chunk Queue Synchronization & Multi-Lingual Pacing
###### req-voice-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prevents sentence channel drop races and routes multi-language chunks cleanly through platform TTS fallback. Segments mixed-language sentences by script so foreign words route to platform TTS without skipping words (`TC-SPK-004`).
*   **Inter-Sentence Pacing:** Natural 250–350ms silence pause between consecutive spoken sentence chunks.
*   **Mixed-Script Fallback:** Segmenting mixed-language sentences at script boundaries for hybrid on-device / platform speech without dropping chunks.

*   **Multi-Lingual Speech Chunk Queue Synchronization & Locale Fallback ([`VOICE-04`](#req-voice-04)):** Synchronizes sentence chunk synthesis across language boundaries. Prevents race conditions during engine fallback where unsupported phoneme chunks cause the sentence channel to drop subsequent chunks, routing unsupported languages cleanly through platform `TextToSpeech` without skipping sentences.
    *   *Intra-Sentence Mixed Script Segmentation ([`VOICE-04`](#req-voice-04)):* Segments mixed-language sentences at script boundaries (e.g., Russian Cyrillic words within Latin English sentences) into script-homogeneous fragments via `SpeechTextSanitizer.segmentByScript` and `splitSentencesAndScripts`. Latin spans stream through Piper neural TTS while Cyrillic/non-Latin spans route directly to platform `TextToSpeech` with auto-detected locale (`Locale("ru")`, etc.) without skipping words, preserving natural 300ms inter-sentence pacing.
    *   *Speech Sanitization, Normalization & Pacing ([`VOICE-01`](#req-voice-01)):* `EnglishG2P` resolves English compound terms (e.g. `spacetime` -> `space-time`, `wormhole`, `timescale`) via recursive subword decomposition without hardcoded UI dictionaries. `SpeechTextSanitizer` expands decimals (e.g. `5.3` -> "five point three"), large numbers with commas or trailing zeros (e.g. `100,000,000,000,000` -> "one hundred trillion"), scientific notation with positive/negative exponents and ASCII/LaTeX multiplication (e.g. `5.3 x10^22` -> "five point three times ten to the twenty-two", `$10^{-35}$` / `10⁻³⁵` -> "ten to the negative thirty-five"), and Unicode superscripts (`⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻`). `TtsPlayback` inserts a natural 300ms pause (`INTER_SENTENCE_PAUSE_MS = 300L`) between consecutive sentence chunks and treats linebreaks as pause boundaries.

### VOICE-04.1 Spoke Regenerate Active TTS Immediate Cancellation
###### req-voice-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-04-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Halts active TTS playback and purges pending audio chunks when turn regeneration or new message occurs. Verified in VoicePlaybackCoordinatorTest.
*   **Spoke Regenerate Active TTS Immediate Cancellation ([`VOICE-04.1`](#req-voice-04-1)):** Immediately halts active TTS playback and purges in-flight synthesized sentence chunks via `audioAssistant.stopPlayback()` whenever turn regeneration is initiated or a new turn is submitted in Spoke Chat.

---

## VOICE-05 Live Voice UI, Waveform & Exclusivity Rules
###### req-voice-05
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-05) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Waveform and tap-to-stop shipped; mic exclusivity not confirmed, so In Progress.
*   **Sinusoidal RMS Waveform:** Dynamic multi-layer waveform canvas reacting in real-time to microphone RMS amplitude.
*   **Mic Exclusivity Rule:** Strict hardware mic exclusivity preventing competing capture threads.
*   **Interim Tap-to-Stop:** Immediate tap-to-stop fallback interruption.

### VOICE-05.1 Continuous Voice Waveform Canvas
###### req-voice-05-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-05-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-002`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Multi-layer sinusoidal Canvas waveform responding dynamically to mic RMS.
**Summary:** Continuous Sinusoidal Voice Waveform Canvas HUD
*   **Continuous Voice Waveform Canvas ([`VOICE-05.1`](#req-voice-05-1)):** Full-screen dynamic sinusoidal multi-layer waveform rendered in Compose `Canvas` reacting in real-time to microphone RMS amplitude.

### VOICE-05.2 Mic Exclusivity Rule & Platform Logging
###### req-voice-05-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-05-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-003`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prevents competing AudioRecord capture while Android SpeechRecognizer is active.
**Summary:** Mic Exclusivity Rule & Platform Logging (`recordSpokeAudit`)
Audited transcripts support deep text selection, attribution, and audio playback:

*   **Transcript Container Selection ([`INSP-05`](SPEC_INSPECTOR.md#req-insp-05)):** Raw prompts, token breakdowns, and debug JSON are selectable in Compose `SelectionContainer`. Expanded thinking and voice details participate in selection, while collapsed chips are excluded via `DisableSelection`. Multi-turn selection applies conversational speaker attribution headers upon clipboard copy (`User:` / `<Model Name>:`).
*   **Cross-Session Selection Attribution & Single Copy Button ([`INSP-05.1`](SPEC_INSPECTOR.md#req-insp-05-1)):** Single-session copy retains conversational speaker attribution (`User:\n...\n\n<Model Name>:\n...`). Copying across session boundaries injects headers with the full session title: `Session: <name> (ID: <id>, <timestamp>)`. Duplicate card-level copy buttons are removed in favor of a single copy button per session.
*   **Typed Audio Replay Binding ([`INSP-05.2`](SPEC_INSPECTOR.md#req-insp-05-2)):** In the target architecture, audio playback and replay controls bind directly to the typed `audioUri` / `audioBytes` columns on `InferenceAuditLog` (TTS output or retained STT input), eliminating fragile Hub Inspector regex parsing over audit transcripts. A missing file shows "Audio expired"; there is no fallback search of `tts_audio/` / `stt_audio/`.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-eng-02) Remaining burn-down (typed columns replacing regex parsing over `[WAV Audio: N bytes, file: ...]` strings, pending phone re-check) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-eng-02).
*   **Mic Exclusivity Rule & Platform Logging ([`VOICE-05.2`](#req-voice-05-2)):** Client applications must never open an `AudioRecord` instance while Android's `SpeechRecognizer` is active (competing capture steals hardware mic). Platform turns log transcripts via `HubClient.recordSpokeAudit()`.

---

## VOICE-06 Edge Silence Suppression & Diarization
###### req-voice-06
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-06) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: `VOICE-06.1` In Progress, `VOICE-06.2` Future. / Client-side audio silence suppression and multi-speaker profile clustering.
*   **Edge Silence Suppression:** Client SDK Silero VAD filtering mic silence before Binder dispatch.
*   **Speaker Diarization:** Audio embedding clustering for multi-speaker recognition in conversational applications.

Audio is preprocessed on the client before it reaches the daemon: edge silence suppression and speaker diarization.
**Summary:** Edge VAD & Speaker Diarization

### VOICE-06.1 Edge Silence Suppression
###### req-voice-06-1
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-06-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Drops silence buffers client-side to minimize IPC overhead.
**Summary:** Client-Side Silero VAD Silence Suppression

### VOICE-06.2 Speaker Diarization
###### req-voice-06-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-voice-06-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Clusters audio embeddings to distinguish speakers in multi-party audio.
**Summary:** Client-Side Audio Embedding Speaker Diarization
*   **Edge Silence Suppression ([`VOICE-06.1`](#req-voice-06-1)):** Client SDK Silero VAD in `:hub-client-sdk` filters mic silence before Binder dispatch, dropping inactive buffers.
*   **Speaker Diarization ([`VOICE-06.2`](#req-voice-06-2)):** Clusters audio embeddings to label speakers ("Speaker 1", "Speaker 2"). Evaluates native lightweight C++ runtimes including [`parakeet.cpp`](https://github.com/mudler/parakeet.cpp) for offline speaker embedding extraction, diarization clustering, and persistent speaker name recall/registry in conversational and meeting apps (`:apps:smart-notes`).

---

## VOICE-07 End-to-End Neural Full-Duplex Audio Model Evaluation (Tyger)
###### req-voice-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-voice-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Evaluates native runtime feasibility of direct speech-to-speech duplex models (nineninesix/tyger) on mobile devices.
**Summary:** End-to-End Full-Duplex Speech-to-Speech Architecture Evaluation
Evaluates the architectural feasibility and on-device runtime integration of direct end-to-end full-duplex neural audio models (specifically [Tyger](https://huggingface.co/nineninesix/tyger)):
*   **Direct Speech-to-Speech Invariant:** Unlike the modular cascaded pipeline (AEC $\rightarrow$ Silero VAD $\rightarrow$ Sherpa STT $\rightarrow$ LLM $\rightarrow$ Piper TTS), Tyger ingests streaming audio tokens and produces streaming audio output directly within a single autoregressive neural model.
*   **Mobile Runtime Feasibility & Quantization:** Evaluates model architecture requirements, weight format conversion (GGUF, ONNX, or custom native executor), and quantization options (e.g. 4-bit / 8-bit / ternary) to fit within mobile RAM budgets ($\le 2.5\text{ GB}$).
*   **Latency & Real-Time Factor (RTF):** Measures end-to-end duplex latency and real-time generation factor on target chipsets (Snapdragon 8 Elite / Dimensity 9400) to determine if interactive full-duplex conversational cadence is achievable without cloud offloading.

<a id="43-multimodal-voice-hud--image-actions-spoke-071spoke-0711" name="43-multimodal-voice-hud--image-actions-spoke-071spoke-0711"></a>

