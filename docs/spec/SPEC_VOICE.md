# Specification: Full-Duplex VoIP Audio Architecture & Barge-In (`VOICE`)

> [!NOTE]
> **Specification Status: Draft / Skeleton**  
> This specification is an active draft skeleton. Its canonical requirements will be populated by extracting and consolidating voice loop and duplex specifications from:
> *   [`SPEC_SPOKE.md#3-full-duplex-voip-audio-architecture--barge-in-spoke-04`](SPEC_SPOKE.md#req-spoke-04) (Hardware HAL pairing, software AEC fallback, Silero VAD barge-in gating, speech chunk queue pacing, sanitization: legacy [`SPOKE-04.1`](SPEC_SPOKE.md#req-spoke-04-1)..[`SPOKE-04.9`](SPEC_SPOKE.md#req-spoke-04-9)).
> *   [`SPEC_SPOKE.md#13-ui-components--theme-styling-spoke-021spoke-0210`](SPEC_SPOKE.md#req-spoke-02-1) (Sinusoidal dynamic RMS waveform canvas: legacy [`SPOKE-02.8`](SPEC_SPOKE.md#req-spoke-02-8)).
> *   [`SPEC_INSPECTOR.md#7-transcript-selection-speaker-attribution--audio-replay-spoke-034-spoke-0341-spoke-035-spoke-036`](SPEC_INSPECTOR.md#req-insp-01-4) (Hardware mic exclusivity rule: legacy [`INSP-01.6`](SPEC_INSPECTOR.md#req-insp-01-6)).
> *   [`SPEC_SPOKE.md#42-client-preprocessing--diarization-spoke-061-spoke-062`](SPEC_SPOKE.md#req-spoke-06) (Edge silence suppression, speaker diarization: legacy [`SPOKE-06.1`](SPEC_SPOKE.md#req-spoke-06-1), [`SPOKE-06.2`](SPEC_SPOKE.md#req-spoke-06-2)).
> *   [`SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711`](SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711) (Multimodal voice HUD overlay hooks: legacy [`VIS-07.1`](SPEC_VISION.md#req-vis-07-1)).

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
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-01) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: VoipSessionManager in code (`SPOKE-04.1`).
*   **Encapsulation in `:audio-duplex`:** All Android hardware HAL and telephony routing logic is isolated in `:audio-duplex` under `VoipSessionManager`.
*   **Audio Mode & Focus:** Sets `AudioManager.mode = MODE_IN_COMMUNICATION`, acquires `USAGE_VOICE_COMMUNICATION` audio focus.
*   **Session Pairing:** Pairs `AudioRecord` (16 kHz 16-bit mono) and `AudioTrack` with identical `audioSessionId`.
*   *(Detailed requirements and parameters to be populated).*

---

## VOICE-02 Acoustic Echo Cancellation (AEC) & DSP Isolation
###### req-voice-02
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-02) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: hardware AEC shipped (`SPOKE-04.2`); WebRTC AEC3 not in code.
*   **Hardware DSP Attachment:** Attaches system `AcousticEchoCanceler` and `NoiseSuppressor` to the shared session ID.
*   **Software AEC Fallback:** Embedded WebRTC AEC3 software fallback for emulators or chipsets lacking hardware DSP AEC.
*   **Acoustic Isolation:** Hardware AEC attenuation target ($\ge 15\text{ dB}$).
*   *(Detailed requirements and parameters to be populated).*

---

## VOICE-03 Barge-In Gating, VAD & Turn State Machine
###### req-voice-03
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: BargeInCoordinator interim (`SPOKE-04.3`).
*   **Client-Side `BargeInCoordinator`:** Post-AEC Silero VAD evaluation.
*   **Transient Suppression Gate:** Drops audio events during the first 150–250ms of TTS playback to prevent onset false-triggers.
*   **Sustained Energy Gate:** Requires 200–300ms of continuous speech energy before asserting barge-in.
*   **Interrupt Execution:** Instant `AudioTrack` buffer flush, active generation cancellation via `bindxClient.cancelInference()`, state transition to `LISTENING`.
*   *(Detailed requirements and parameters to be populated).*

---

## VOICE-04 Speech Chunk Queue Synchronization & Multi-Lingual Pacing
###### req-voice-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-voice-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: `SPOKE-04.5`.
*   **Inter-Sentence Pacing:** Natural 250–350ms silence pause between consecutive spoken sentence chunks.
*   **Mixed-Script Fallback:** Segmenting mixed-language sentences at script boundaries for hybrid on-device / platform speech without dropping chunks.
*   *(Detailed requirements and parameters to be populated).*

---

## VOICE-05 Live Voice UI, Waveform & Exclusivity Rules
###### req-voice-05
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-05) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-004`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Waveform and tap-to-stop shipped; mic exclusivity not confirmed, so In Progress.
*   **Sinusoidal RMS Waveform:** Dynamic multi-layer waveform canvas reacting in real-time to microphone RMS amplitude.
*   **Mic Exclusivity Rule:** Strict hardware mic exclusivity preventing competing capture threads.
*   **Interim Tap-to-Stop:** Immediate tap-to-stop fallback interruption.
*   *(Detailed requirements and parameters to be populated).*

---

## VOICE-06 Edge Silence Suppression & Diarization
###### req-voice-06
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-voice-06) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-006`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: `SPOKE-06.1` In Progress, `SPOKE-06.2` Future.
*   **Edge Silence Suppression:** Client SDK Silero VAD filtering mic silence before Binder dispatch.
*   **Speaker Diarization:** Audio embedding clustering for multi-speaker recognition in conversational applications.
*   *(Detailed requirements and parameters to be populated).*
