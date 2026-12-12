# Specification: On-Device Speech Recognition & Audio Tokenization (STT) (`STT`)

## Architectural Mission & Streaming Audio Topology

The BindX Speech-to-Text (STT) pipeline transforms raw streaming microphone and audio frames into real-time text tokens while operating completely on-device without internet permissions[cite: [2](#cite-2), [3](#cite-3)].

Operating as a pure DSP neural transform ($\text{PCM in} \rightarrow \text{Text out}$), the engine is decoupled from Android hardware audio capture APIs and executes inside the private `:inference_worker` process ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)).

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

## STT-01 Acoustic Tokenization Standards & Linguistic Normalization
###### req-stt-01
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-stt-01) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Transducer vocabulary mapping, blank token decoding, Inverse Text Normalization (ITN), OOV subword decomposition.
On-device neural transducers operate over acoustic tokens that differ fundamentally from Text LLM byte-pair encodings or TTS phoneme inventories:

### Neural Transducer Token Architecture

Sherpa-ONNX streaming Zipformer / RNN-T models combine three distinct neural components:
1.  **Acoustic Encoder (Zipformer):** Conformal downsampling layers transform 80-channel filterbank (Fbank) features into subsampled acoustic embeddings.
2.  **Predictor / Decoder:** Stateless or recurrent decoder predicting linguistic representations from previous non-blank tokens.
3.  **Joint Network (Joiner):** Combines acoustic and linguistic representations into a joint probability distribution over the vocabulary.

### Vocabulary Mapping (`tokens.txt`)

*   **Token File Contract:** The vocabulary is defined in `tokens.txt` mapping integer token IDs ($0 \dots V-1$) to BPE subwords, character symbols, or word-piece fragments.
*   **Blank Symbol Handling:** Token index `0` is strictly reserved as the Transducer blank symbol ($\epsilon$). Greedy search decodes by advancing the acoustic frame when blank is emitted and outputting tokens when a non-blank index is predicted.

### Inverse Text Normalization (ITN) & Orthography

*   **Spoken-to-Written Conversion:** While raw acoustic models emit phonetic or lower-case word fragments, the STT normalization layer formats spoken idioms into standard orthography:
    *   Cardinal & Ordinal Numbers: *"twenty five"* $\rightarrow$ `25`; *"first of may"* $\rightarrow$ `May 1st`.
    *   Currencies & Metrics: *"ten dollars"* $\rightarrow$ `$10`; *"fifty milligrams"* $\rightarrow$ `50mg`.
    *   Dates & Times: *"three thirty p m"* $\rightarrow$ `3:30 PM`.
*   **Punctuation & Truecasing:** When an auxiliary punctuation/truecasing model is present, capitalized sentence boundaries and punctuation are inserted into the final transcript without stalling interim partial tokens.

### Out-of-Vocabulary (OOV) Subword Decomposition

*   **Subword BPE Recombination:** Unrecognized words, technical jargon, proper names, and domain terminology not present as whole-word tokens are transcribed as sequences of subword BPE units.
*   **Phonetic Preservation:** Because the acoustic encoder matches spectral representations to subword tokens, proper nouns and neologisms maintain close phonetic fidelity rather than being dropped or triggering out-of-vocabulary crashes.

### Multilingual Acoustic Dictionaries

*   **Script-Specific Token Sets:** Multi-language transducer models utilize unified BPE vocabularies containing Latin, Cyrillic, CJK, and Arabic scripts.
*   **Language-Tagged Routing:** Streaming requests specify target language hints where applicable to bias acoustic decoding toward the intended script vocabulary without cross-script phonetic bleeding.

---

## STT-02 Streaming Speech-to-Text Core Runtime
###### req-stt-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Sprint 2 focus; replaces batch Whisper[cite: [1](../TRACE.md#cite-1)]
**Cites:** [cite: [1](../TRACE.md#cite-1), [10](../TRACE.md#cite-10)]
**Summary:** On-Device Streaming STT (Sherpa/Zipformer)
The core interactive speech recognition pipeline in BindX operates as a real-time, low-latency streaming transducer engine:

### STT-02.1 Streaming STT Architecture
###### req-stt-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Real-time speech recognition engine
**Summary:** On-Device Streaming STT (Sherpa-ONNX Zipformer / RNN-T)
*   **Streaming STT Architecture ([`STT-02.1`](#req-stt-02-1)):** Production interactive voice routes to streaming on-device STT. The engine behind the lane is chosen from what the pack declares ([`STT-05.2`](#req-stt-05-2)); Sherpa-ONNX (Zipformer / RNN-T) is the first engine, compiled as native runtime `libbindx_stt.so` with `SherpaSttEngine` JNI layer, and a model with a live speech-in mode is the second ([`STT-05.1`](#req-stt-05-1)). Operating as a pure DSP transform engine ($\text{PCM in} \rightarrow \text{Text out}$), it ingests 16 kHz 16-bit linear PCM from the Lane 4 SharedMemory ring buffer ([`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1)), computing acoustic features frame-by-frame with <50ms processing latency per chunk. The engine runs in `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)) and contains zero Android hardware audio APIs (`AudioRecord`, `AudioTrack`, `AudioManager`, `AcousticEchoCanceler`). Automated regression tests (`TC-ENG-003`) execute in headless JVM / CI environments by streaming raw byte fixtures with zero physical audio hardware mocks required. That process split was phone-checked on Samsung Galaxy S25 Ultra (SM-S938U) on 2026-10-02 (`Sherpa NeMo` streaming returned live partial transcripts).

### STT-02.2 Latency Budget & Streaming Endpointing
###### req-stt-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Real-time partials emitted to voice HUD
**Summary:** Sub-250ms Partial Word Transcription Streaming
*   **Latency Budget & Streaming Endpointing ([`STT-02.2`](#req-stt-02-2)):** Partial transcription tokens emit to the spoke voice HUD within 250ms of speech onset. Integrates streaming endpoint detection to finalize utterances promptly upon speech termination. Tapping mic-stop or barge-in interruption immediately cancels and resets the recognition stream without background hangs or residual token bleed.

### STT-02.3 Batch Whisper Deprecation & Fast Finalize
###### req-stt-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Eliminates 30s background hangs
**Summary:** Batch Whisper Deprecation & Mic-Stop Fast Finalize
*   **Batch Whisper Deprecation & Fast Finalize ([`STT-02.3`](#req-stt-02-3)):** Whisper batch execution via `whisper_full` is unusable for interactive live voice. The 30-second fixed encoder window lacks streaming word partials, causes audio processing timers to climb 30s+, and ignores mic-stop events until late batch completion. Interactive live voice stays strictly on a selected **streaming** pack — Sherpa today ([`STT-02.1`](#req-stt-02-1)) or any source with a live speech-in mode ([`STT-05.1`](#req-stt-05-1)) — and never on a whole-clip recognizer. Batch STT is a separate picker row. Its recorder is a player scrubber that shows elapsed length and seconds remaining, and it stops at 30 seconds. A Sherpa load or runtime failure invokes `onError` and does not fall back to Whisper.

### STT-02.4 Sherpa Bundle Directory Load Contract
###### req-stt-02-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-02-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Catalog URI = pack root for loadFromDir
*   **Sherpa Bundle Directory Load Contract ([`STT-02.4`](#req-stt-02-4)):** Catalog entities produced by [`AST-01.5`](SPEC_AST.md#req-ast-01-5) expose a **directory URI** (pack root) so `SherpaSttEngine.loadFromDir` / `loadExplicit` resolve encoder, decoder, joiner, and tokens together. Never pass a lone component `.onnx` URI as the model identity for streaming STT.

---

## STT-03 Speech Input UX
###### req-stt-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Parent for the speech-input UX children moved from `SPOKE-07` (Sprint 10). Manual test 2026-11-11. [`STT-03.14.1`](#req-stt-03-14-1) stays Unverified.
Parent for the Spoke speech-input UX requirements shipped in Sprint 10: batch transcription vs. live voice with the audio scrubber ([`STT-03.14`](#req-stt-03-14), [`STT-03.14.1`](#req-stt-03-14-1)) and dictation hold-for-review with platform speech cards ([`STT-03.15`](#req-stt-03-15)).

### STT-03.14 Batch Transcription vs. Live Voice & Audio Scrubber
###### req-stt-03-14
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-03-14) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Sprint 10 (promoted from Sprint 18; Scope lock 2026-10-06 keeps platform rows, audio toggle, Gemma chunking): Separates Streaming STT from Batch STT scrubber; Gboard-style hold/stage-for-review (composer+clip, no auto-send); BindX STT when model selected, platform STT fallback if none.
**Summary:** Speech-In Transcription Tool Separation

#### STT-03.14.1 Sequential Long Audio Chunking
###### req-stt-03-14-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-03-14-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Sprint 10 (in-scope, not deferred): Splits long recordings into 30s float32 segments (750 tokens) without clearing KV between segments.
**Summary:** Long Gemma Audio Sequential 30s Segments
BindX enforces strict architectural separation between real-time streaming speech recognition and asynchronous batch audio transcription:

*   **Modality & Tool Separation ([`STT-03.14`](#req-stt-03-14)):** The Speech-In picker separates Streaming STT from Batch STT, and a source earns its row from what its files declare ([`STT-05.2`](#req-stt-05-2)). A model that hears may be a speech-in source: with a live speech-in mode it sits in the Streaming row and emits partials ([`STT-05.1`](#req-stt-05-1)), without one it stays a silent whole-clip turn. Batch STT (Whisper) is its own row.
*   **Visual Player Scrubber:** Batch STT records with a dedicated visual player scrubber displaying elapsed length and seconds remaining, strictly capped at a 30-second recording window.
*   **Text Card Audio Toggle:** When the active center text model supports direct audio tensor ingestion, a persistent toggle enables including up to 30 seconds of dictation audio directly with the prompt payload.
*   **Sequential Long Audio Chunking ([`STT-03.14.1`](#req-stt-03-14-1)):** Audio longer than 30 seconds is split into sequential 30-second mono 16 kHz float32 chunks in $[-1, 1]$ (750 tokens per chunk at 25 tokens/s). Chunks are sent in order with instructions to keep listening before replying, maintaining KV state across chunks without inter-chunk cache clearance.

### STT-03.15 Spoke Dictation Hold-for-Review & Composer Staging
###### req-stt-03-15
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-03-15) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Sprint 10 (in-scope, not deferred): Always offers platform STT/TTS rows beside BindX models with privacy notices; platform STT is the fallback when no BindX STT model is selected. Typing beside a live partial keeps that character and does not insert the spoken words a second time (`DictationComposerTest`).
**Summary:** Platform Speech Cards with Privacy Notices
Dictation workflows inside client applications require deliberate user staging prior to dispatch:

*   **Hold = stage-for-review (Gboard mic, Default ON):** Like the Gboard microphone, dictation stages transcript into the composer draft and saves the clip without auto-submitting or barging in. Tapping the composer Send button dispatches the turn.
*   **Incremental Dictation Staging:** Successive microphone activations append newly recognized text to the active composer draft without clearing or overwriting existing buffer content. A streaming partial is the words so far and replaces that span. Characters typed before or after the span stay there. Stopping the microphone does not insert those words a second time. An edit inside the span keeps the user's text when the final transcript is the same words.
*   **Engine selection:** When a BindX STT model is selected, dictation runs BindX STT (`usesHubStt=true`). When none is selected, fall back to platform `SpeechRecognizer`.
*   **Platform Speech Cards & Privacy Warnings ([`STT-03.15`](#req-stt-03-15)):** The Speech-In picker always offers the platform speech recognizer (`android.speech.SpeechRecognizer`) and a platform voice row alongside on-device BindX models, even when BindX packs are installed. Platform cards display explicit notices warning that platform speech engines are not governed by BindX zero-internet isolation and cannot guarantee privacy. Selecting the platform row explicitly delegates to system `SpeechRecognizer`.
*   **Permission revoke / re-ask ([`SEC-07`](SPEC_SEC.md#req-sec-07)):** When BindX STT (or other modalities) lose a prior OS or Hub grant, revoke detection and the re-ask popup live in the BindX SDK—not in Spoke. Switching from platform `SpeechRecognizer` to a BindX STT pack uses the SDK ask-again path. Apps react to the regular degraded-capability SDK callback (e.g. stay on or return to platform STT) and must never leave chrome stuck on Transcribing. See [`SPEC_SEC.md`](SPEC_SEC.md#req-sec-07).

---

## STT-04 LFM3 Streaming Speech-In Spike
###### req-stt-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-04) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** Manual
**Notes:** Investigation only (2026-11-11). A written finding. No engine change, no picker change, and no phone run is part of this requirement.
**Summary:** Written finding on partial transcripts from LFM3-Audio and LFM3-Omni
A written finding says whether LFM3-Audio and LFM3-Omni can emit partial transcripts from a growing PCM buffer, and what that would take. Shipped speech behavior stays as it is.

*   **LFM3 streaming speech-in spike ([`STT-04`](#req-stt-04)):** The finding covers LFM3-Audio and LFM3-Omni only. It records whether the vendored llama.cpp audio path can encode a growing buffer and emit a partial transcript before the utterance ends, the encoder chunk geometry, the time to a first partial against the [`STT-02.2`](#req-stt-02-2) budget, where PCM would enter, how mic-stop would cancel, and how a live recognizer would share the llama slot with chat and speech-out. The finding is written and answers yes for a pack that ships a live speech-in mode. Building it is [`STT-05`](#req-stt-05), and the Sherpa-only and picker rules this requirement used to hold now live there.

---

## STT-05 Live Speech-In From a Model That Also Chats
###### req-stt-05
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-05) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Sprint 32. Decision 2026-11-11: one model covering text, speech-in and speech-out is worth more than a separate streaming STT pack per install. Interactive voice loop is switched off in Spoke and stays off ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)). Pack-declared streaming routing + root scan with favorite preference phone verified (2026-11-21).
**Summary:** Live partial transcripts from a multimodal model, on the streaming lane
A speech-in source that can stream does it through the Lane 4 ring and emits partials, whichever engine runs behind the lane ([`STT-02.1`](#req-stt-02-1)). Sherpa-ONNX is the first engine on that slot; a model whose own files declare a live speech-in mode is the second. The reason is an install argument, not a latency argument: dictation should not require a second pack when the loaded model already hears, reads, and speaks. Any latency judgement is measured against [`STT-02.2`](#req-stt-02-2) separately and does not change this contract.

### STT-05.1 Live Recognition On the Lane 4 Engine Slot
###### req-stt-05-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-05-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Chunk geometry is the model's, not ours: LFM3-Audio answers every 12 audio rows, which is 96 mel frames, 0.96 s of 16 kHz audio, and no implementation lowers it. Live speech-in is English-only on that pack while whole-clip transcription is multilingual. Backlog depth is the risk to measure: audio arrives at 12.5 rows per second, so the queue grows whenever recognition falls behind realtime - and on host it does not, at about 3.8 text tokens and 200 ms of compute per 0.96 s window (RTF 0.18-0.23, Sprint 32). What overruns is not the queue but the 2 s Lane 4 ring, and a skipped sample is a hole in the stream with no resync, so the failure to watch is a wrong transcript, not a late one.
**Summary:** PCM in, partial transcripts out, engine behind a slot
`WorkerAudioHub` keeps the ring read, the read offset, the overrun policy and the status phases, and drives one streaming engine through a slot: load, reset, feed PCM, ask for the partial, finish, cancel. Adding an engine must not require editing the ring loop ([`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1), [`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)). The live engine keeps encoder state between calls, so audio is recognised as it arrives instead of re-encoded from the start of the clip, and the decoder sequence restarts on the model's own terms: at 15 s without text in a chunk and always at 30 s, each restart opening a new transcript line. Mic-stop finalizes the audio already spoken and does not wait for audio that was never recorded; a cancel releases the stream without a final pass. Partials leave on the same callback and status codes Sherpa uses ([`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1)), so no client can tell which engine produced them.

**One process, one weight set, one owner of the weights.** Lane 4 and the text engine share `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)); Sherpa sits beside the llama runtime only because it carries its own ONNX files. So the lane never holds a second weight set: it asks the loader, which answers already resident, loaded now, or failed ([`AST-01.5`](SPEC_AST.md#req-ast-01-5)). A pack that is not the resident one is **adopted** rather than refused - that is the same switch a text turn performs, and loading finishes what was resident before it. What stays forbidden is two weight sets resident at once, a lane guessing which pack was meant, and a refusal the user only discovers by tapping the microphone (adopted over the Sprint 32 ruling, 2026-11-11).

**The cost of switching is shown before the tap, not after it.** A pipeline whose speech-in pack and text engine are the same pack is integrated and costs nothing. A pipeline whose speech-in pack is a second large model shares one primary engine, so it is declared **serial** and badged that way - the rule and the badge speech-out already uses, saying each turn will unload and reload. Warning in advance is the mechanism; the engine does not get to say no at the moment of the microphone.

**The recognizer owns a context, not a sequence inside someone else's.** A dedicated sequence id on the chat context is not isolation: that context is created with one sequence, is cleared by a new prompt and by every media turn, and its position bookkeeping assumes it owns the only sequence, which on a hybrid model also holds the recurrent state. A live session restarts its own sequence every 15 s of audio, so on the chat context it would erase the conversation. The recognizer therefore runs on a second small context over the same resident weights and the same projector - not the speech-out context, which clears per sentence and would be cut off by a restart, and not a second projector copy, which would spend 100-300 MB to isolate what the mutex already serializes. Its size follows one restart of the stream, not the chat window. Only the finished text crosses into the conversation; no key-value state is ever spliced in.

**Recognition and generation hold their own state, and the ring is the signal.** Each stream owns a context ([`IPC-01.7`](SPEC_IPC.md#req-ipc-01-7)) with its own decode lock (`g_live_mutex` vs. `g_chat_mutex`) under shared `g_weights_mutex` (and a leaf per-step GPU gate when `use_gpu = true`). Measured on SM8750 (`LFM3-Audio-2B-Q4_K_M`, CPU KleidiAI, `4+4` threads, 2026-11-21): `live_asr` (`n_ctx=1024`: `22.6 MiB` KV + `544.1 MiB` compute) starts with `0.0 ms` lock wait beside active `chat` (`n_ctx=8192`: `176.6 MiB` KV + `286.0 MiB` compute; `VmHWM = 3.36 GiB`), compared to a `20.34 s` `onReady` timeout before the lock split. Solo `live_asr` decodes `30/30` chunks cleanly (`89.06 ms` avg, `389.09 ms` max, verbatim transcript); because unthrottled `4+4`-thread `chat` + `live_asr` saturates LPDDR5X bandwidth (`234–1,307 ms` per window, risking `LIVE_ASR_TAIL_LOST`), `chat` pauses cleanly between tokens/prefill chunks while `g_live_active` is true (`DUAL_STREAM_CHAT_PAUSED` / `DUAL_STREAM_CHAT_RESUMED`) and resumes automatically when the live ASR session finishes or cancels.

**A live pack is warmed before the microphone, not by it.** The first session of a lane pays for the encoder build, so the pack is asked for by a load instead ([`IPC-01.10`](SPEC_IPC.md#req-ipc-01-10)): the weights, then the audio encoder, then one live session opened and released again, all before the tap. A pack that hears without a streaming encoder passes that warm-up instead of failing it, because the whole-clip turn is still open to it ([`STT-05.2`](#req-stt-05-2)).

### STT-05.2 Speech-In Capability Comes From the Pack
###### req-stt-05-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-05-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Streaming ability is the audio encoder, so it comes from the projector header; the live prompt is the **rendered** chat turn. A pack's named `asr` template is only usable when it already spells that turn: LFM3-Audio stores Jinja *source* there, and a source handed to the model as a prompt makes it complete its own template - the transcript arrives as ` -}}{%- endif -%}` instead of speech. LFM3-Omni carries no `asr` template and still streams — verified on host 2026-11-11 on a 334 s fixture across 16 context restarts. A model that hears without a streaming encoder (Gemma 4 `gemma4a`) stays the whole-clip turn.
**Summary:** Declared live mode drives the picker, the catalog and the daemon
A pack is a streaming speech-in source when its projector declares a streaming audio encoder — read from the pack's own bytes, and the same read answers the catalog's `sttMode` ([`AST-01.5`](SPEC_AST.md#req-ast-01-5)), the Speech-In picker ([`STT-03.14`](#req-stt-03-14)) and the worker's engine choice, so they cannot disagree. A pack that hears without a streaming encoder is offered for the silent whole-clip turn and never as a live row. Where the headers cannot be read, the pack is not offered as live and the failure names the file, the way a model that will not load does.

**Capability is checked before the microphone opens, and a failure after it keeps its words.** Before the first partial the session fails the way a load fails: the composer rolls back to what it held, and the message names the pack and the reason - no streaming audio encoder, an unusable sample rate, another pack resident, a load that failed - and never falls through to another engine or to a silent whole-clip turn. Once a partial has reached the composer the text belongs to the user: the stream's own context restart opens a new line and leaves the previous one standing, and a genuine mid-utterance failure stops the microphone, hands back the text already delivered as the editable draft and reports the lost tail separately. The transcript and the reason for stopping travel on separate channels, because clearing the one on the other's account would delete the only copy of what the user already read.

### STT-05.3 Web API Live Speech-In Follows the Provider
###### req-stt-05-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-stt-05-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Decision 2026-11-17. Overrides [`STT-05.2`](#req-stt-05-2) only for a Web API row whose provider model list sets `architecture.audio_stream`. That bit is the projector llama.cpp can stream, read from the projector file. A server that omits the bit is not live. The same decision withdrew the LFM3 name test. Gemma 4 is live on a server whose stream includes that projector, and stays the whole-clip turn on device until the on-device engine does too. The interactive voice loop stays off ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)). Phone check still open.
**Summary:** A provider that reports streaming audio dictates live, and a silent clip is a transcript
A Web API catalog row publishes `sttMode` `streaming` and takes Lane 4 only when its provider's model list reports `architecture.audio_stream`. The gateway opens `/v1/realtime?intent=transcription&model=` with the provider model id, and each partial that reaches the composer is the words so far. Spoke sends 16 kHz PCM; a session that announces another rate fails before the microphone opens and does not fall through to the 30 s batch recorder. A silent whole-clip turn on an OpenAI-compatible endpoint posts the audio to `/v1/audio/transcriptions` and the composer receives only the transcript. A chat turn that includes audio stays a conversation. A protocol with no transcription endpoint fails the silent turn instead of answering it. LFM3-Audio keeps its rendered `asr` template. LFM3-Omni has no named `asr` template; the server fills the same ChatML line the on-device engine uses (`Perform live ASR.`) when the default template is LFM3, so the socket transcribes instead of answering.

---

## Cross-Domain References

### Asset Packaging & Directory Manifest Contracts ([`AST-01.5`](SPEC_AST.md#req-ast-01-5))

*Requirement: [`AST-02.2.3`](SPEC_AST.md#req-ast-02-2-3) ([`SPEC_AST.md`](SPEC_AST.md#req-ast-02-2-3) §2.2). This section stays as the manifest reference.*

Multi-file model packs (such as Sherpa-ONNX Zipformer / NeMo transducer bundles) are indexed as **one catalog model per folder** via self-describing directory manifest envelopes, never fragmented rows per `.onnx` shard or fragile regex heuristics.

#### Canonical Directory Layout

```
models/sherpa-zipformer-en-2023-06-26/
├── bindx.json                     (Canonical self-describing directory manifest)
├── encoder.onnx                   (Explicit relative entry point)
├── decoder.onnx                   (Explicit relative entry point)
├── joiner.onnx                    (Explicit relative entry point)
└── tokens.txt                     (Vocabulary tokens)
```

#### Canonical Manifest Envelope Schema (`bindx.json`)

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

#### Catalog Ingestion & Usability Contracts

*   **Self-Describing Directory Manifest Envelope ([`AST-01.5.1`](SPEC_AST.md#req-ast-01-5-1)):** The catalog scanner checks for a canonical `bindx.json` at the root of the directory. When present, the runtime directly loads all explicit relative paths mapped in `entry_points`, eliminating heuristic regex and filename stem-matching entirely.
*   **Component Row Suppression & Atomic Ingestion ([`AST-01.5.2`](SPEC_AST.md#req-ast-01-5-2)):** The directory envelope represents a single atomic `LocalModelEntity` catalog row. Component shards declared in `entry_points` (`encoder`, `decoder`, `joiner`, `tokens`) are never emitted as individual catalog rows. Total disk size represents the aggregate byte sum of all declared entry points and envelope assets.
*   **Ready vs. Needs Setup Contract ([`AST-01.5.3`](SPEC_AST.md#req-ast-01-5-3)):**
    *   **Ready (`Modality.isUsable = true`):** All relative paths specified in `entry_points` exist and resolve for `SherpaSttEngine.loadExplicit`.
    *   **Needs Setup:** Incomplete packs render a single disabled **Needs Setup** STT row enumerating missing components, preventing catalog clutter from broken shards.
*   **Dual Manifest Provisioning (Model Manager & Manual Slotting):**
    *   **Model Manager Auto-Generation:** The download and acquisition pipeline generates and writes `bindx.json` automatically upon downloading or extracting packs.
    *   **Standalone Manual Slotting:** For headless or bare runtime deployments (`bindx-service` without Model Manager), users manually place a `bindx.json` directly into the bundle folder, or execute the ADB slotting helper (`install-and-run.bat [16]`) to generate the manifest without needing the manager UI.

### Audio Retention & Privacy Audit ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2))

The daemon enforces strict user privacy controls over raw microphone audio:

*   **Keep User Voice (Opt-In, Default OFF):** By default, microphone PCM is held strictly in volatile memory during recognition and discarded immediately following transcription. Zero user voice audio is persisted to disk. User prompts exist solely as transcribed text nodes.
*   **Debug & Replay Retention:** When "Keep User Voice" is explicitly enabled in Settings (`ModalitySwitchesCard`), the daemon records incoming PCM chunks to disk under `stt_audio/session_<id>.wav`. These WAV artifacts enable offline tuning, barge-in threshold calibration, and Inspector audio replay.
*   **Automated Pruning Lifecycle:** Retention files under `stt_audio/` are governed by `audit_retention_days` (default 14 days, 0 = keep forever) and are automatically purged by the daemon cleanup worker alongside expired Room audit rows.

### Workload Priority Scheduling & Hardware Affinity ([`RT-01`](SPEC_RUNTIME.md#req-rt-01))

Speech recognition is subject to hard real-time latency constraints:

*   **Priority Tier ([`RT-01.1`](SPEC_RUNTIME.md#req-rt-01-1)):** STT chunk processing is classified as `STREAMING_REALTIME`—the highest execution tier—taking strict precedence over `INTERACTIVE_UI` (conversational text generation) and `BATCH_BACKGROUND` (diffusion, indexing).
*   **Cooperative Preemption ([`RT-01.2`](SPEC_RUNTIME.md#req-rt-01-2)):** Active LLM text generation executes in short token chunks (~4 tokens), yielding ~20ms execution slices to allow streaming STT to drain the Lane 4 SharedMemory ring buffer without dropping audio frames.
*   **Hardware & CPU Affinity ([`RT-01.3`](SPEC_RUNTIME.md#req-rt-01-3)):** Because mobile GPU/NPU drivers frequently lack preemption support, streaming STT is pinned to high-efficiency CPU cores (ARM NEON) while heavy matrix operations occupy the NPU/GPU, preventing resource starvation during simultaneous voice dialogue.

---

## IPC Audio Stream Transport & SharedMemory Ring Buffer

*Audio IPC transport ([`IPC-04`](SPEC_IPC.md#req-ipc-04), [`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1), [`IPC-04.2`](SPEC_IPC.md#req-ipc-04-2)) is specified in [`SPEC_IPC.md`](SPEC_IPC.md#req-ipc-04) §5.*

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../SPRINTS.md`](../SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#req-eng-07`](SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
