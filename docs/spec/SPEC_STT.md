# Specification: On-Device Speech Recognition & Audio Tokenization (STT) (`STT`)

> [!NOTE]
> **Specification Status: Draft / Skeleton**  
> This specification is an active draft skeleton. Its canonical requirements will be populated by extracting and consolidating STT specifications from:
> *   [`SPEC_ENG.md#2-audio-pipeline-runtime-on-device-streaming-stt-eng-03`](SPEC_ENG.md#2-audio-pipeline-runtime-on-device-streaming-stt-eng-03) (Sherpa-ONNX Zipformer, latency budgets, batch Whisper deprecation, pack contracts: legacy `ENG-03.1`..`ENG-03.4`).
> *   [`SPEC_IPC.md#5-lane-4-audio-chunk-lane-ipc-04`](SPEC_IPC.md#5-lane-4-audio-chunk-lane-ipc-04) (Lane 4 SharedMemory audio frame consumption).
> *   [`SPEC_SPOKE.md#44-modality-pipeline-routing--decoupled-tool-delegation-spoke-0712spoke-0715`](SPEC_SPOKE.md#44-modality-pipeline-routing--decoupled-tool-delegation-spoke-0712spoke-0715) (Speech-In picker, batch scrubber, hold-for-review dictation: legacy `SPOKE-07.14`, `SPOKE-07.14.1`).

## 1. Architectural Mission & Streaming Audio Topology

The BindX Speech-to-Text (STT) pipeline transforms raw streaming microphone and audio frames into real-time text tokens while operating completely on-device without internet permissions.

Operating as a pure DSP neural transform ($\text{PCM in} \rightarrow \text{Text out}$), the engine is decoupled from Android hardware audio capture APIs and executes inside the private `:inference_worker` process.

```mermaid
flowchart LR
    subgraph ClientCapture["Client Audio Capture"]
        Mic["Microphone (16 kHz 16-bit Mono PCM)"]
        VAD["Client Edge Silero VAD"]
    end

    subgraph Transport["IPC Transport"]
        Lane4["Lane 4 SharedMemory Ring Buffer (~64 KB)"]
    end

    subgraph WorkerDaemon["Inference Worker (:inference_worker)"]
        SherpaEng["SherpaSttEngine (libbindx_stt.so)"]
        Zipformer["Streaming Zipformer / RNN-T"]
        Joiner["Acoustic & Linguistic Joiner"]
    end

    Mic --> VAD
    VAD --> Lane4
    Lane4 --> SherpaEng
    SherpaEng --> Zipformer
    Zipformer --> Joiner
    Joiner -->|"Streaming Partial Tokens (<250ms)"| TokenPipe["Outbound Token Callback"]
```

---

## 2. Specification Structure & Canonical Requirements

### 2.1 Streaming Neural Runtime (`STT-01`)
*   **Pure DSP Architecture:** Sherpa-ONNX streaming runtime (Zipformer / RNN-T) compiled as native runtime `libbindx_stt.so` with `SherpaSttEngine` JNI layer.
*   **Process Isolation:** Runs exclusively inside `:inference_worker`, consuming raw PCM from Lane 4 `SharedMemory` ring buffer with zero Android hardware audio APIs (`AudioRecord`, `AudioTrack`, `AudioManager`).
*   *(Detailed requirements and parameters to be populated).*

---

### 2.2 Asset Packaging & Directory Contracts (`STT-02`)
*   **Directory Load Contract:** Catalog entities expose a directory URI (pack root) so `SherpaSttEngine.loadFromDir` / `loadExplicit` resolve `encoder.onnx`, `decoder.onnx`, `joiner.onnx`, and `tokens.txt` together.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.3 Latency Budget, Endpointing & Cancellation (`STT-03`)
*   **Latency Ceiling:** Partial transcription tokens emit within 250ms of speech onset.
*   **Streaming Endpointing:** Real-time speech endpoint detection to finalize utterances promptly upon speech termination.
*   **Instant Reset:** Tapping mic-stop or barge-in interruption immediately halts and resets recognition without background hangs.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.4 Batch Whisper Scrubber vs. Live Voice (`STT-04`)
*   **Batch Isolation:** Dedicated separation between interactive streaming STT and batch transcription (Whisper).
*   **Visual Player Scrubber:** Batch STT recorder provides a visual elapsed/remaining player scrubber capped at 30 seconds.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.5 Tokenization Specifications & Linguistic Normalization (`STT-05`)
*   **Tokenization Standards:** Acoustic model token constraints, BPE tokenization, vocabulary mapping, and multilingual token dictionaries.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.6 Dictation Hold-for-Review & Composer Staging (`STT-06`)
*   **Draft Staging:** Dictation fills the composer draft and holds audio without auto-submitting or barging in.
*   **Incremental Dictation:** Successive microphone activations append text to the draft without replacing existing buffer content.
*   *(Detailed requirements and parameters to be populated).*
