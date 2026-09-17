# Mid-generation streaming TTS + memory budget

True sentence-boundary TTS while the LLM is still generating, gated by an explicit
memory budget so Gemma-class GGUFs (~3 GB) and Piper ONNX (~63 MB) do not get
LMKD-reclaimed into a damaged `OrtSession`.

**Fail loud > gibberish. Never reuse a reclaim-damaged OrtSession.**

## Architecture

```
LLM tokens (hub TEXT_LLM)
        │
        ▼
InferenceCoordinator          ◄── UI keeps raw markdown in the node
        │ visible deltas
        ▼
StreamingSentenceBuffer       ◄── sentence segmentation lives on the spoke
        │ completed sentences
        ▼
StreamingTtsBudget.decide()   ◄── OVERLAP | SERIAL | DEGRADED
        │
        ├─ SERIAL / DEGRADED ──► wait for onComplete ──► AudioAssistant.speak(full)
        └─ OVERLAP ──► enqueue each sentence while TEXT_LLM still runs
                              │
                              ▼
                    AudioAssistant (single-flight + play queue)
                              │ sanitizeForSpeech (synth path only)
                              ▼
                    Hub Modality.TTS  (Piper)  ──► WAV ──► MediaPlayer
```

| Piece | Owns |
|---|---|
| **Spoke** | Token accumulation, sentence segmentation, markdown sanitize for speech only, play queue, pause/resume/restart, budget *decision* (ActivityManager + model-size heuristic + override file) |
| **Hub** | Piper synth, OrtSession lifecycle (warm vs unload), single-flight TTS jobs, allow TTS while a TEXT_LLM job is active, fail-loud PCM validation |
| **Not mid-token** | Do **not** unload the LLM to free Piper. Either coexist briefly (OVERLAP) or wait until the reply finishes (SERIAL). |

Tokens flow: `callback.onToken` → spoke `textBuffer` (display) → `StreamingSentenceBuffer.append(delta)` → completed sentences → `AudioAssistant.enqueueSpeakChunk` (sanitized) → `HubClient.prompt(..., Modality.TTS)`.


## Model residency (keep warm, idle-unload)

Policy: **keep the last-used LLM and Piper/ONNX loaded if resources allow**; **unload on idle timeout** after no inference. Do not unload Piper per sentence.

| Rule | Behavior |
|---|---|
| Warm Piper | Same `OrtSession` stays resident across sentence chunks of the same voice (fixes ~1 s inter-sentence pause). |
| Warm LLM | After a reply, `llama.cpp` weights stay mapped until idle timeout so the next turn skips `loadModel`. |
| Coexist | LLM + Piper (~63–80 MB) may stay resident together after a voice turn. Mid-generate overlap is still budget-gated (Gemma ~3 GB ⇒ SERIAL). |
| Idle unload | `LifecycleManager` refcounts jobs. When **all** TEXT_LLM + TTS jobs finish, a timer (default **60 s**, pref `model_idle_timeout_ms`, clamp 30–120 s) unloads LLM **and** ONNX. |
| Pressure | Before a **new** LLM `loadModel` (model not already resident), `unloadAll()` ONNX for GGUF headroom. If the LLM is already warm, Piper stays. |
| Fail loud | Any Piper OOM / short PCM / `session.run` failure **invalidates** that OrtSession (unload, never reuse). Next synth loads fresh. |
| Never | Do not unload the LLM mid-token to free Piper. Do not keep an OrtSession that survived an LMKD reclaim window after a failed run. |

Configurable idle (hub `ai_hub_prefs`):

```
model_idle_timeout_ms = 60000   # default 60s; allowed 30000–120000
```

ADB experiment: `adb shell run-as` cannot write hub prefs on release; use the spoke override file for overlap mode (below). Idle timeout is a hub constant + pref for future Settings UI.

## Memory budget policy

Inputs (spoke):

- `ActivityManager.MemoryInfo.availMem` / `lowMemory` (device-wide, includes daemon)
- Loaded / selected LLM `sizeBytes` (Gemma ~3 GB ⇒ never overlap)
- Piper footprint heuristic **80 MB** (ONNX ~63 MB + ORT workspace)
- Override: `auto` (default) | `overlap` | `serial` | `degraded`

Thresholds (tune here; conservative defaults):

| Constant | Default | Meaning |
|---|---|---|
| `OVERLAP_MIN_AVAIL_BYTES` | 1.2 GB | `availMem` must be above this **and** LLM ≤ max to overlap |
| `OVERLAP_MAX_LLM_BYTES` | 800 MB | Gemma-class GGUFs always miss this → SERIAL |
| `SERIAL_MIN_AVAIL_BYTES` | 400 MB | Below this, DEGRADED (still post-complete TTS; skip overlap entirely) |
| `PIPER_FOOTPRINT_BYTES` | 80 MB | Documented coexistence cost |

Decision:

1. Override file / pref wins (`overlap` / `serial` / `degraded`).
2. `lowMemory == true` → **SERIAL** (log `lowMemory`).
3. `availMem < SERIAL_MIN` → **DEGRADED**.
4. `availMem ≥ OVERLAP_MIN` **and** `0 < llmSize ≤ OVERLAP_MAX` → **OVERLAP**.
5. Else → **SERIAL** (this is the shipping default for ~3 GB Gemma).

Log line (spoke): `StreamingTtsBudget: mode=SERIAL reason=... avail=... llm=... override=...`

### How streaming interacts with “unload ONNX before LLM”

`InferencePipeline.executeTextInference` already calls `onnxEngine.unloadAll()` **before** `loadModel` / generate. That is the correct eviction point:

- SERIAL: Piper is not loaded during generate; after `onComplete` the speak session loads Piper and **keeps it warm** across sentence chunks.
- OVERLAP: Piper is loaded *during* generate. The LLM stays resident. Piper is a brief ~80 MB roommate. We still **keep the same OrtSession warm** for every chunk of that speak session. We do **not** unload Piper after each sentence (that was the ~1 s pause).
- Next TEXT_LLM turn (or LifecycleManager idle after the last job) unloads Piper.

## Modes

| Mode | When | Behavior |
|---|---|---|
| **OVERLAP** | Budget green or `override=overlap` | Speak completed sentences while TEXT_LLM is still generating. Prefetch synth of N+1 while N plays. OrtSession stays warm for the same voice. |
| **SERIAL** | Default / large GGUF / lowMemory | Current safe path: wait for full reply, then sentence-sequential TTS with warm session + prefetch. |
| **DEGRADED** | Extreme memory pressure | Same timing as SERIAL (never unload LLM mid-token). Still uses Piper if present; if Piper OOM, fail loud and fall back to platform TTS for the remainder. No overlap. |

Hub does **not** serialize modalities at `activeJobs` — TEXT_LLM and TTS can run concurrently. The budget gate is what prevents unsafe coexistence. `LifecycleManager` now refcounts inference so an overlapping TTS completion cannot start the 45 s idle unload while the LLM is still generating.

## Warm OrtSession (pause fix)

Confirmed logcat: `TTS chunk 1/5` → load ONNX → synth → **Unloaded ONNX session** → play → repeat. That unload/reload was ~1 s+ of dead air between sentences.

Rules:

1. **Keep Piper OrtSession warm** across multi-chunk speak of the **same voice**.
2. **Unload Piper only**:
   - before LLM `loadModel` (`executeTextInference` / `unloadAll`)
   - on speak-session end via idle (all inference jobs finished + 45 s) or barge-in/new TEXT_LLM
   - on cancel of the TTS request
   - on memory-pressure / OOM / failed PCM validation (invalidate; never reuse)
   - when the preferred voice `modelId` changes
3. Prefetch: synth chunk N+1 (serial `session.run`) while chunk N plays.

## Cancel / pause / resume / restart

All still go through `AudioAssistant` single-flight (`ttsGeneration` + hub `ttsJobs`):

| Action | Semantics |
|---|---|
| **New turn / barge-in** | `bargeInToListen()` / `stopSpeaking()` bumps generation, cancels in-flight collect/play, hub `cancelOtherTtsJobs`, abandons TTS audio focus, releases MediaPlayer, then arms STT **immediately (~0 ms)**. Voice barge-in ducks TTS and runs AudioRecord energy VAD with a **~1 s PCM ring buffer** during SPEAKING; VAD trips early (2 hot frames). Hub STT prepends that preroll onto the utterance WAV. Platform `SpeechRecognizer` fallback still cannot ingest pre-roll, so we keep the ~0 ms handoff + pre-warm the recognizer. Tap uses the same handoff. Streaming queue is dropped. |
| **Pause** | Pauses `MediaPlayer` (or stops platform TTS). Does **not** unload Piper. |
| **Resume** | `MediaPlayer.start()` if paused mid-WAV; otherwise re-`speak` last sanitized utterance. |
| **Restart** | Replay last WAV if it still matches; else re-`speak` last utterance (warm session ⇒ no cold reload). |
| **Streaming cancel** | Close the chunk channel + same generation bump. |


## Voice mode: no dead air while thinking

- On STT capture → brief platform-TTS ack ("Okay.") + compact working chip (CoT collapsed).
- Explicit `<think>` markers: answer deltas only feed TTS; thinking stays in `thinkingText`.
- Unmarked preamble: conservative [VoiceAnswerGate] heuristic skips clear thinking-like leads.
- Voice speaks the **first answer sentence ASAP** (even under SERIAL budget); text-mode SERIAL unchanged.
- `VOICE_MODE_SYSTEM_HINT` asks for answer-first concise spoken prose (models vary; prefer good voice models).

## Failure

- Missing sidecar / empty `phoneme_id_map` / URI mismatch → `MissingConfigException`, no audio.
- Empty or suspiciously short PCM → refuse play (possible OOM / corrupt session).
- `OutOfMemoryError` / `session.run` exception → unload that `modelId`, **do not** reuse the OrtSession, error to spoke. Spoke may degrade to platform TTS for the remainder of *this* utterance only.
- Never fall back to the A4 tone generator.

## ADB / debug override

Default on device is **SERIAL** for Gemma-sized models. To force OVERLAP for experiments:

```bash
adb shell "mkdir -p /sdcard/Android/data/io.aihub.sample.chat/files"
adb shell "echo overlap > /sdcard/Android/data/io.aihub.sample.chat/files/tts_stream_mode"
# values: auto | overlap | serial | degraded
```

Or SharedPreferences key `tts_stream_mode` in `spoke_chat_prefs`.

Watch:

```
adb logcat -s SpokeAudioAssistant:I StreamingTtsBudget:I InferencePipeline:I OnnxEngine:I PiperTtsEngine:I
```

Expect: one `Successfully loaded ONNX session` per speak session, **not** per sentence. Chunk N+1 synth logs while chunk N `MediaPlayer` is playing.

## Tuning

Edit `StreamingTtsBudget` constants or drop an override file. If overlap still trips LMKD on a device, raise `OVERLAP_MIN_AVAIL_BYTES` or lower `OVERLAP_MAX_LLM_BYTES` so the gate stays SERIAL. Do not “fix” pressure by unloading the LLM mid-generate.

## G2P pauses (intra-WAV)

`EnglishG2P` maps punctuation to space/pad tokens (comma ~150–300 ms, period ~400–600 ms). Inter-sentence dead air must **not** come from OrtSession reload. Trailing period silence stays inside each sentence WAV; prefetch + warm session keep the player gap small.
