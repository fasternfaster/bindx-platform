# Specification: On-Device Speech Recognition & Audio Tokenization (STT) (`STT`)

## 1. Architectural Mission & Streaming Audio Topology

The BindX Speech-to-Text (STT) pipeline transforms raw streaming microphone and audio frames into real-time text tokens while operating completely on-device without internet permissions[cite: [2](#cite-2), [3](#cite-3)].

Operating as a pure DSP neural transform ($\text{PCM in} \rightarrow \text{Text out}$), the engine is decoupled from Android hardware audio capture APIs and executes inside the private `:inference_worker` process (`ENG-15.7`).

```mermaid
flowchart TD
    subgraph ClientCapture["Client Audio Capture (:audio-duplex / Spoke)"]
        direction TB
        Mic["Microphone (16 kHz 16-bit Mono PCM)"]
        VoipMgr["VoipSessionManager<br/>• MODE_IN_COMMUNICATION<br/>• Hardware AEC & NoiseSuppressor"]
        VAD["Client Edge Silero VAD (v5 ONNX)<br/>• Drops silence before IPC dispatch"]
    end

    subgraph Transport["IPC Transport (Lane 4)"]
        RingBuffer["SharedMemory Circular Ring Buffer (~64 KB)<br/>• Read/Write: Client Spoke<br/>• Read-Only: :inference_worker<br/>• <1 KB AIDL index pings: advanceAudioWritePointer()"]
    end

    subgraph WorkerDaemon["Inference Worker (:inference_worker)"]
        direction TB
        SherpaEng["SherpaSttEngine (libbindx_stt.so)"]
        Zipformer["Streaming Zipformer / RNN-T Transducer<br/>• Conformal time reduction<br/>• <50ms chunk processing latency"]
        Joiner["Acoustic & Linguistic Joiner"]
        Decoders["Greedy / Beam Search Decoder<br/>• Blank token suppression<br/>• BPE subword recombination"]
    end

    subgraph Outbound["Spoke Conversational Delivery"]
        HUD["Voice Action HUD / Composer Draft<br/>• Partial tokens within <250ms<br/>• Hold-for-review staging"]
    end

    Mic --> VoipMgr
    VoipMgr --> VAD
    VAD -->|"Direct PCM Frame Write"| RingBuffer
    RingBuffer -->|"Direct Read-Only Ashmem"| SherpaEng
    SherpaEng --> Zipformer
    Zipformer --> Joiner
    Joiner --> Decoders
    Decoders -->|"Streaming Partial Tokens (<250ms)"| HUD
```

---

## 2. Streaming Speech-to-Text Core Runtime ([`ENG-03`](#req-eng-03)) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03)
###### req-eng-03

The core interactive speech recognition pipeline in BindX operates as a real-time, low-latency streaming transducer engine:

###### req-eng-03-1
*   **Streaming STT Architecture ([`ENG-03.1`](#req-eng-03-1)):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-03-1) Production interactive voice routes to streaming on-device STT powered by Sherpa-ONNX (Zipformer / RNN-T) compiled as native runtime `libbindx_stt.so` with `SherpaSttEngine` JNI layer. Operating as a pure DSP transform engine ($\text{PCM in} \rightarrow \text{Text out}$), it ingests 16 kHz 16-bit linear PCM from the Lane 4 SharedMemory ring buffer (`IPC-04.1`), computing acoustic features frame-by-frame with <50ms processing latency per chunk. The engine runs in `:inference_worker` (`ENG-15.7`) and contains zero Android hardware audio APIs (`AudioRecord`, `AudioTrack`, `AudioManager`, `AcousticEchoCanceler`). Automated regression tests (`TC-ENG-003`) execute in headless JVM / CI environments by streaming raw byte fixtures with zero physical audio hardware mocks required. That process split was phone-checked on Samsung Galaxy S25 Ultra (SM-S938U) on 2026-10-02 (`Sherpa NeMo` streaming returned live partial transcripts).
###### req-eng-03-2
*   **Latency Budget & Streaming Endpointing ([`ENG-03.2`](#req-eng-03-2)):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03-2) Partial transcription tokens emit to the spoke voice HUD within 250ms of speech onset. Integrates streaming endpoint detection to finalize utterances promptly upon speech termination. Tapping mic-stop or barge-in interruption immediately cancels and resets the recognition stream without background hangs or residual token bleed.
###### req-eng-03-3
*   **Batch Whisper Deprecation & Fast Finalize ([`ENG-03.3`](#req-eng-03-3)):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-03-3) Whisper batch execution via `whisper_full` is unusable for interactive live voice. The 30-second fixed encoder window lacks streaming word partials, causes audio processing timers to climb 30s+, and ignores mic-stop events until late batch completion. Interactive live voice stays strictly on a selected streaming Sherpa pack. Batch STT is a separate picker row. Its recorder is a player scrubber that shows elapsed length and seconds remaining, and it stops at 30 seconds. A Sherpa load or runtime failure invokes `onError` and does not fall back to Whisper.
###### req-eng-03-4
*   **Sherpa Bundle Directory Load Contract ([`ENG-03.4`](#req-eng-03-4)):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03-4) Catalog entities produced by `AST-01.5` expose a **directory URI** (pack root) so `SherpaSttEngine.loadFromDir` / `loadExplicit` resolve encoder, decoder, joiner, and tokens together. Never pass a lone component `.onnx` URI as the model identity for streaming STT.

---

## 3. Asset Packaging & Directory Manifest Contracts ([`AST-01.5`](#req-ast-01-5), [`AST-02.2.3`](#req-ast-02-2-3))
###### req-ast-01-5
###### req-ast-02-2-3
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-02-2-3)

Multi-file model packs (such as Sherpa-ONNX Zipformer / NeMo transducer bundles) are indexed as **one catalog model per folder** via self-describing directory manifest envelopes, never fragmented rows per `.onnx` shard or fragile regex heuristics.

### 3.1 Canonical Directory Layout
```
models/sherpa-zipformer-en-2023-06-26/
├── manifest.json                  (Canonical self-describing directory manifest)
├── encoder.onnx                   (Explicit relative entry point)
├── decoder.onnx                   (Explicit relative entry point)
├── joiner.onnx                    (Explicit relative entry point)
└── tokens.txt                     (Vocabulary tokens)
```

### 3.2 Canonical Manifest Envelope Schema (`manifest.json`)
Placed at the root of the STT bundle directory to declare self-describing identity and relative entry points:
```json
{
  "manifest_version": 1,
  "id": "sherpa-zipformer-en-2023",
  "display_name": "Sherpa-ONNX Zipformer English",
  "modality": "SPEECH_TO_TEXT",
  "modalities": ["SPEECH_TO_TEXT"],
  "tier": "NANO",
  "engine": "SHERPA_ONNX",
  "entry_points": {
    "encoder": "encoder.onnx",
    "decoder": "decoder.onnx",
    "joiner": "joiner.onnx",
    "tokens": "tokens.txt"
  },
  "ram_required_mb": 180,
  "hardware_target": "CPU_NEON"
}
```

### 3.3 Catalog Ingestion & Usability Contracts
*   **Self-Describing Directory Manifest Envelope (`AST-01.5.1` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-1)):** The catalog scanner checks for a canonical `manifest.json` at the root of the directory. When present, the runtime directly loads all explicit relative paths mapped in `entry_points`, eliminating heuristic regex and filename stem-matching entirely.
*   **Component Row Suppression & Atomic Ingestion (`AST-01.5.2` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-2)):** The directory envelope represents a single atomic `LocalModelEntity` catalog row. Component shards declared in `entry_points` (`encoder`, `decoder`, `joiner`, `tokens`) are never emitted as individual catalog rows. Total disk size represents the aggregate byte sum of all declared entry points and envelope assets.
*   **Ready vs. Needs Setup Contract (`AST-01.5.3` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-3)):**
    *   **Ready (`Modality.isUsable = true`):** All relative paths specified in `entry_points` exist and resolve for `SherpaSttEngine.loadExplicit`.
    *   **Needs Setup:** Incomplete packs render a single disabled **Needs Setup** STT row enumerating missing components, preventing catalog clutter from broken shards.
*   **Dual Manifest Provisioning (Model Manager & Manual Slotting):**
    *   **Model Manager Auto-Generation:** The download and acquisition pipeline generates and writes `manifest.json` automatically upon downloading or extracting packs.
    *   **Standalone Manual Slotting:** For headless or bare runtime deployments (`bindx-service` without Model Manager), users manually place a `manifest.json` directly into the bundle folder, or execute the ADB slotting helper (`install-and-run.bat [16]`) to generate the manifest without needing the manager UI.
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-02) Active implementation divergence (legacy regex & stem-matching sweeps vs. canonical directory manifest envelope) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ast-02).

---

## 4. IPC Audio Stream Transport & SharedMemory Ring Buffer ([`IPC-04`](#req-ipc-04))
###### req-ipc-04
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04)

Low-latency streaming speech recognition relies on dedicated high-throughput audio IPC decoupled from standard Android Binder payload limitations:

### 4.1 Sliding PCM Streaming Protocol ([`IPC-04.1`](#req-ipc-04-1))
###### req-ipc-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-04-1)
*   **Audio Format:** 16 kHz, 16-bit linear mono PCM.
*   **SharedMemory (Ashmem) Circular Audio Ring Buffer:**
    *   To eliminate double-hop Binder IPC context switches and scheduling jitter, audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, capacity for ~2 seconds of 16 kHz 16-bit linear PCM).
    *   The ring buffer is created by the daemon and shared with the calling Spoke app (read/write) and `:inference_worker` (read-only).
    *   **Low-Jitter Index Pings:** The client writes PCM frames directly into the shared ring buffer and dispatches lightweight atomic head/tail index updates (<1 KB synchronous AIDL `advanceAudioWritePointer()`) to the daemon.
    *   **Strict Custody & Audit Oversight:** The daemon maintains full custody of the stream, evaluating VAD, persisting voice retention WAV files (`stt_audio/session_*.wav` when enabled), and signaling `:inference_worker` to ingest frames.
    *   **Worker Execution (`ENG-15.7` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-15-7), `ENG-03` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-03)):** The resident `SherpaSttEngine` in `:inference_worker` consumes PCM frames directly from the mapped buffer, emitting partial transcripts back through the daemon.
*   **Control Handshake:**
    *   `startAudioSession(String sessionId)` initializes the shared ring buffer.
    *   `endAudioSession(String sessionId)` triggers trailing acoustic endpointing.
    *   `oneway cancel()` aborts active recognition immediately.

### 4.2 Edge VAD Silence Gating ([`IPC-04.2`](#req-ipc-04-2))
###### req-ipc-04-2
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04-2)
*   **Silero VAD Integration:** Client SDK executes a lightweight (<2 MB) Silero VAD classifier on post-AEC audio prior to IPC dispatch.
*   **Bandwidth Optimization:** Mic audio below the speech probability threshold is dropped client-side, reducing Binder IPC traffic and daemon CPU wakeups by $>60\%$ during user pauses.
*   **VoIP Acoustic Coupling (`SPOKE-04` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-spoke-04)):** The stream receives reference-canceled PCM from `VoipSessionManager` under `MODE_IN_COMMUNICATION` to prevent speaker loopback during duplex interaction, achieving low partial latency (<250ms) for interactive voice dialogue.

---

## 5. Batch Transcription vs. Live Voice & Audio Scrubber ([`SPOKE-07.14`](#req-spoke-07-14), [`SPOKE-07.14.1`](#req-spoke-07-14-1))
###### req-spoke-07-14
###### req-spoke-07-14-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-14) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-14-1)

BindX enforces strict architectural separation between real-time streaming speech recognition and asynchronous batch audio transcription:

*   **Modality & Tool Separation (`SPOKE-07.14` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-14)):** A multimodal text model is not an STT modality. The Speech-In picker cleanly separates Streaming STT (Sherpa packs) from Batch STT (Whisper).
*   **Visual Player Scrubber:** Batch STT records with a dedicated visual player scrubber displaying elapsed length and seconds remaining, strictly capped at a 30-second recording window.
*   **Text Card Audio Toggle:** When the active center text model supports direct audio tensor ingestion, a persistent toggle enables including up to 30 seconds of dictation audio directly with the prompt payload.
*   **Sequential Long Audio Chunking (`SPOKE-07.14.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-14-1)):** Audio longer than 30 seconds is split into sequential 30-second mono 16 kHz float32 chunks in $[-1, 1]$ (750 tokens per chunk at 25 tokens/s). Chunks are sent in order with instructions to keep listening before replying, maintaining KV state across chunks without inter-chunk cache clearance.

---

## 6. Spoke Dictation Hold-for-Review & Composer Staging (`SPOKE-07.14`, [`SPOKE-07.15`](#req-spoke-07-15))
###### req-spoke-07-15
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-14) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-15)

Dictation workflows inside client applications require deliberate user staging prior to dispatch:

*   **Hold = stage-for-review (Gboard mic, Default ON):** Like the Gboard microphone, dictation stages transcript into the composer draft and saves the clip without auto-submitting or barging in. Tapping the composer Send button dispatches the turn.
*   **Incremental Dictation Staging:** Successive microphone activations append newly recognized text to the active composer draft without clearing or overwriting existing buffer content.
*   **Engine selection:** When a BindX STT model is selected, dictation runs BindX STT (`usesHubStt=true`). When none is selected, fall back to platform `SpeechRecognizer`.
*   **Platform Speech Cards & Privacy Warnings (`SPOKE-07.15` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-15)):** The Speech-In picker always offers the platform speech recognizer (`android.speech.SpeechRecognizer`) and a platform voice row alongside on-device BindX models, even when BindX packs are installed. Platform cards display explicit notices warning that platform speech engines are not governed by BindX zero-internet isolation and cannot guarantee privacy. Selecting the platform row explicitly delegates to system `SpeechRecognizer`.
*   **Permission revoke / re-ask (`SEC-07` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07)):** When BindX STT (or other modalities) lose a prior OS or Hub grant, revoke detection and the re-ask popup live in the BindX SDK—not in Spoke. Switching from platform `SpeechRecognizer` to a BindX STT pack uses the SDK ask-again path. Apps react to the regular degraded-capability SDK callback (e.g. stay on or return to platform STT) and must never leave chrome stuck on Transcribing. See [`SPEC_SEC.md`](SPEC_SEC.md#7-sdk-owned-permission-revoke--re-ask-across-modalities-sec-07).

---

## 7. Acoustic Tokenization Standards & Linguistic Normalization ([`STT-01`](#req-stt-01)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-stt-01)
###### req-stt-01

On-device neural transducers operate over acoustic tokens that differ fundamentally from Text LLM byte-pair encodings or TTS phoneme inventories:

### 7.1 Neural Transducer Token Architecture
Sherpa-ONNX streaming Zipformer / RNN-T models combine three distinct neural components:
1.  **Acoustic Encoder (Zipformer):** Conformal downsampling layers transform 80-channel filterbank (Fbank) features into subsampled acoustic embeddings.
2.  **Predictor / Decoder:** Stateless or recurrent decoder predicting linguistic representations from previous non-blank tokens.
3.  **Joint Network (Joiner):** Combines acoustic and linguistic representations into a joint probability distribution over the vocabulary.

### 7.2 Vocabulary Mapping (`tokens.txt`)
*   **Token File Contract:** The vocabulary is defined in `tokens.txt` mapping integer token IDs ($0 \dots V-1$) to BPE subwords, character symbols, or word-piece fragments.
*   **Blank Symbol Handling:** Token index `0` is strictly reserved as the Transducer blank symbol ($\epsilon$). Greedy search decodes by advancing the acoustic frame when blank is emitted and outputting tokens when a non-blank index is predicted.

### 7.3 Inverse Text Normalization (ITN) & Orthography
*   **Spoken-to-Written Conversion:** While raw acoustic models emit phonetic or lower-case word fragments, the STT normalization layer formats spoken idioms into standard orthography:
    *   Cardinal & Ordinal Numbers: *"twenty five"* $\rightarrow$ `25`; *"first of may"* $\rightarrow$ `May 1st`.
    *   Currencies & Metrics: *"ten dollars"* $\rightarrow$ `$10`; *"fifty milligrams"* $\rightarrow$ `50mg`.
    *   Dates & Times: *"three thirty p m"* $\rightarrow$ `3:30 PM`.
*   **Punctuation & Truecasing:** When an auxiliary punctuation/truecasing model is present, capitalized sentence boundaries and punctuation are inserted into the final transcript without stalling interim partial tokens.

### 7.4 Out-of-Vocabulary (OOV) Subword Decomposition
*   **Subword BPE Recombination:** Unrecognized words, technical jargon, proper names, and domain terminology not present as whole-word tokens are transcribed as sequences of subword BPE units.
*   **Phonetic Preservation:** Because the acoustic encoder matches spectral representations to subword tokens, proper nouns and neologisms maintain close phonetic fidelity rather than being dropped or triggering out-of-vocabulary crashes.

### 7.5 Multilingual Acoustic Dictionaries
*   **Script-Specific Token Sets:** Multi-language transducer models utilize unified BPE vocabularies containing Latin, Cyrillic, CJK, and Arabic scripts.
*   **Language-Tagged Routing:** Streaming requests specify target language hints where applicable to bias acoustic decoding toward the intended script vocabulary without cross-script phonetic bleeding.

---

## 8. Audio Retention & Privacy Audit (`SPOKE-08.2`)
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-08-2)

The daemon enforces strict user privacy controls over raw microphone audio:

*   **Keep User Voice (Opt-In, Default OFF):** By default, microphone PCM is held strictly in volatile memory during recognition and discarded immediately following transcription. Zero user voice audio is persisted to disk. User prompts exist solely as transcribed text nodes.
*   **Debug & Replay Retention:** When "Keep User Voice" is explicitly enabled in Settings (`ModalitySwitchesCard`), the daemon records incoming PCM chunks to disk under `stt_audio/session_<id>.wav`. These WAV artifacts enable offline tuning, barge-in threshold calibration, and Inspector audio replay.
*   **Automated Pruning Lifecycle:** Retention files under `stt_audio/` are governed by `audit_retention_days` (default 14 days, 0 = keep forever) and are automatically purged by the daemon cleanup worker alongside expired Room audit rows.

---

## 9. Workload Priority Scheduling & Hardware Affinity (`ENG-04`)
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04)

Speech recognition is subject to hard real-time latency constraints:

*   **Priority Tier (`ENG-04.1` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-1)):** STT chunk processing is classified as `STREAMING_REALTIME`—the highest execution tier—taking strict precedence over `INTERACTIVE_UI` (conversational text generation) and `BATCH_BACKGROUND` (diffusion, indexing).
*   **Cooperative Preemption (`ENG-04.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-2)):** Active LLM text generation executes in short token chunks (~4 tokens), yielding ~20ms execution slices to allow streaming STT to drain the Lane 4 SharedMemory ring buffer without dropping audio frames.
*   **Hardware & CPU Affinity (`ENG-04.3` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-04-3)):** Because mobile GPU/NPU drivers frequently lack preemption support, streaming STT is pinned to high-efficiency CPU cores (ARM NEON) while heavy matrix operations occupy the NPU/GPU, preventing resource starvation during simultaneous voice dialogue.

---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../../TODO.md`](../../TODO.md) | Engineering Task Queue & Implementation Priorities |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07`](SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases-distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases-distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
