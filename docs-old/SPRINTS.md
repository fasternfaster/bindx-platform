# BindX Android — Focused Sprints

Status lives in [`IN_PROGRESS.md`](../IN_PROGRESS.md) and [`TODO.md`](../TODO.md). Product law: [`SPECIFICATION.md`](SPECIFICATION.md) + [`TRACE.md`](TRACE.md). Do not restate SPEC here.

*Estimates are solo engineering calendar days (you + assistant), local Minisforum/box builds, phone = background ADB install only. ±50% is normal.*

**How to use:** One sprint at a time. Do not start the next until Lev approves. When a sprint completes, delete it from TODO; set TRACE Current → now.

---

## Effort legend

| Label | Meaning |
|-------|---------|
| **S** | 0.5–1 day |
| **M** | 2–3 days |
| **L** | 4–6 days |
| **XL** | 1–2 weeks |

---

## Sprint 0 — Land Inspector / voice branch *(Done — merged locally 2026-09-15)*

| | |
|--|--|
| **Goal** | Get `feat/inspector-compact-voice` onto `master` without burning Actions minutes. |
| **Effort** | **S** (~0.5 day) |
| **Status** | **Done.** Fast-forwarded onto local `master` and pushed `origin/master` (`4120bd0`). GitHub PR API was unavailable (private repo); Lev approved a local merge. |
| **Tip** | Inspector/voice, consent UX, Hub UI polish, Edge Gallery–class tuning, Whisper.cpp `prompt(STT)`, and agent handoff docs are on `master`. |

**Concrete steps**
1. [x] Branch pushed; Minisforum clone synced; release Hub (+ Chat when needed) sideloaded via ADB.
2. [x] On-device review pass for Inspector, consent, Apps/Models polish, tuning (ongoing polish landed on same branch).
3. [x] Landed on `master` via local fast-forward (no GitHub PR).
4. [ ] Optional local Alpha cut later (prefer local builds over Actions).

**Exit criteria**
- [x] Feature work on branch is shippable and synced (GitHub + `C:\Users\levst\source\repos\bindx-platform` + phone).
- [x] `master` contains Inspector chat-first + retention + privacy routing (+ follow-on Hub/Chat polish from this branch).

---

## Sprint 1 — Hub STT spike *(Closed 2026-09-15 — live voice failed)*

| | |
|--|--|
| **Goal** | Prove Hub can transcribe a short WAV end-to-end from Spoke Chat **without** platform `SpeechRecognizer`. |
| **Effort** | **M** |
| **Status** | **Closed.** Fixture E2E (`TEST_HUB_STT` → TEXT_LLM → TTS) worked on emulator. **Live voice on phone failed:** whisper.cpp `whisper_full` is a 30s-window batch encoder, no word partials, 30s+ hangs, mic-stop ignored. Lev: experiment is a failure. Chat live STT reverted to platform (`usesHubStt=false`). Hub `prompt(STT)` remains a fixture/TestControl path only. |
| **Branch** | `feat/hub-stt-chat` |

---

## Sprint 2 — Streaming on-device STT *(P1 — do not start until Lev says so)*

| | |
|--|--|
| **Goal** | Replace platform SpeechRecognizer in Chat voice with **true streaming** on-device STT (~100–250ms partials), then flip `usesHubStt=true`. |
| **Effort** | **L** (engine choice + JNI + Chat loop) |
| **Depends on** | Sprint 1 closed (Whisper live path rejected) |

**Do not use whisper.cpp `whisper_full`.** Candidates Lev recorded:

| Engine | Architecture | Target latency | Why |
|--------|--------------|----------------|-----|
| **sherpa-onnx Zipformer** (preferred default to evaluate) | RNN-T / Zipformer | ~100–200 ms | Frame-by-frame streaming, ONNX Runtime, mobile-fit |
| Moonshine | Streaming encoder-decoder | ~150–250 ms | Whisper-class English, lower compute |
| Vosk | Kaldi TDNN | ~200 ms | Partials out of the box, no extra deps |
| Picovoice Cheetah | Proprietary | < 600 ms | Commercial; license required |

**Concrete steps**
1. Pick one streaming engine (start with sherpa-onnx Zipformer unless Lev names another).
2. Hub: load model, stream PCM frames, emit partial then final transcripts on `prompt(STT)` or a dedicated stream API.
3. Chat: replace SpeechRecognizer listen loop; show partials live; privacy only on real platform fallback.
4. Phone: consecutive short turns with visible captions in <1s; mic-stop always responds.

**Exit criteria**
- [ ] Live voice shows word/phrase partials while speaking (not a post-hoc timer).
- [ ] Mic-stop ends the utterance and never restarts a silent counter.
- [ ] `usesHubStt` / privacy badges match routing.
- [ ] SPEC §5 / §20 say Chat live STT is the streaming engine when available.

---

## Sprint 3 — Voice stability pass *(P1 polish)*

| | |
|--|--|
| **Goal** | Make Hub STT + Piper voice feel reliable for daily use. |
| **Effort** | **M** (~2 days) |
| **Depends on** | Sprint 2 |

**Concrete steps**
1. Warm STT+TTS policy (idle timeout already exists — tune).
2. Fix empty transcript / timeout / busy Hub edge cases with clear UI.
3. Battery/thermal smoke: 10-turn voice loop on phone.
4. Doc: update SPEC modality map “Chat uses streaming Hub STT”.

**Exit criteria**
- [ ] 10 consecutive voice turns without hard fail (manual).
- [ ] SPEC says Hub STT is Chat default when available.

---

## Sprint 4 — Audio chunk / Binder lane for STT *(P1 enablement)*

| | |
|--|--|
| **Goal** | Stream mic PCM to Hub without base64/`TransactionTooLarge` (ROADMAP 1.3). |
| **Effort** | **L** (~4–5 days) |
| **Depends on** | Sprint 2 (can parallel late Sprint 1 if chunked STT hits Binder limits) |

**Concrete steps**
1. AIDL `IAudioStreamCallback` or PFD pipe for 16 kHz mono chunks.
2. SDK helper + Hub consumer into STT engine.
3. Chat switches from one-shot WAV to chunked stream.
4. Stress: 30s utterance.

**Exit criteria**
- [ ] 30s utterance succeeds without Binder TLE.
- [ ] SPEC §3 transport notes updated.

---

## Sprint 5 — Silero VAD in SDK *(P2)*

| | |
|--|--|
| **Goal** | Client-side VAD gates speech frames (ROADMAP 4.1); replaces crude energy threshold. |
| **Effort** | **M–L** (~3–4 days) |
| **Depends on** | Sprint 2+ |

**Concrete steps**
1. Embed Silero ONNX (~2 MB) in `:hub-client-sdk`.
2. Gate Hub STT upload on speech; end-of-utterance silence ~400–700 ms.
3. Optional: feed barge-in experiments later (not full duplex).

**Exit criteria**
- [ ] Silence does not spam Hub STT.
- [ ] Utterance endpoint feels natural on device.

---

## Sprint 6 — Vision mmproj thin slice *(P2)*

| | |
|--|--|
| **Goal** | One image → Hub vision/LLM path from Chat (camera or gallery). |
| **Effort** | **L** (~5–6 days) |
| **Depends on** | Sprint 4 recommended (SharedMemory/pipe for bitmaps) |

**Concrete steps**
1. Pick one mmproj-capable model Lev already has.
2. SharedMemory or pipe image ingest (1.1/1.2).
3. Chat: attach image once; get text answer.
4. Voice overlay camera button can wait for Sprint 6b.

**Exit criteria**
- [ ] One photo Q&A works on-device via Hub.
- [ ] SPEC §17/§21 vision “thin slice shipped”.

---

## Sprint 7 — Recipe bootstrap *(P3)*

| | |
|--|--|
| **Goal** | `HubClient.ensureReady(recipe)` + install sheet when Hub/MM missing (3.3–3.5 / Phase 10.3). |
| **Effort** | **L** (~4–5 days) |
| **Depends on** | None hard (can run after Sprint 0) |

**Concrete steps**
1. SDK status enum: Connected / NotInstalled / Busy.
2. Bottom sheet → Play/F-Droid/Hub package intent.
3. Minimal `AiRecipe` for TEXT_LLM (+ optional TTS/STT).
4. Sample Chat uses it on first launch.

**Exit criteria**
- [ ] Fresh install path: Chat → one tap → Hub install intent (no GitHub instructions).
- [ ] SPEC §6 / §25 bootstrap updated.

---

## Sprint 8 — Duplex foundation: PCM + AEC tone test *(P4)*

| | |
|--|--|
| **Goal** | Full-duplex PCM loop with HW AEC; residual tone plot (SPEC §23 step 1). **No LLM yet.** |
| **Effort** | **L** (~5–6 days) |
| **Depends on** | Sprint 5 strongly recommended |

**Concrete steps**
1. `MODE_IN_COMMUNICATION` + shared-session AudioRecord/AudioTrack.
2. Play tone; record; measure residual after AEC.
3. Document speakerphone vs headset results on S25.
4. Do **not** wire SpeechRecognizer/TTS APIs.

**Exit criteria**
- [ ] Written residual measurement (pass/fail) in PR notes.
- [ ] If fail on speakerphone: headset path documented as interim.

---

## Sprint 9 — Duplex barge-in + streaming STT *(P4)*

| | |
|--|--|
| **Goal** | Silero barge-in stops PCM TTS; STT on post-AEC does not transcribe TTS (§23 steps 2–3). |
| **Effort** | **XL** (~8–10 days) |
| **Depends on** | Sprint 8 + Sprint 2 |

**Exit criteria**
- [ ] User can interrupt spoken Piper/PCM mid-sentence by talking.
- [ ] No self-echo transcripts in Inspector.

---

## Sprint 10 — Scheduler tiers *(P4)*

| | |
|--|--|
| **Goal** | `STREAMING_REALTIME` / `INTERACTIVE_UI` / `BATCH_BACKGROUND` with STT not FIFO-blocked (§25). |
| **Effort** | **L–XL** (~6–10 days) |
| **Depends on** | Sprint 2; better after Sprint 4 |

**Exit criteria**
- [ ] Starting STT while LLM runs either preempts/chunks or CPU-isolates STT — measured, not theoretical.
- [ ] SPEC §25 marked “partially implemented” with behavior notes.

---

## Later sprints (outline only)

| Sprint | Focus | Effort |
|--------|--------|--------|
| 11 | BindX Manager CI re-enable | **S–M** |
| 12 | Multi-model benchmark UI (§24) | **XL** |
| 13a | Qualcomm QNN Hexagon NPU backend & FastRPC discovery | **Done** |
| 13b | MediaTek NeuroPilot backend plugin | **XL+** |
| 14 | Duplex + LLM sentence stream (full §23) | **XL** |
| 15 | Agentic harness scaffolding | **XL** |
| 16 | Inspector analytics wishes (§22) | **L–XL** |

---

## Suggested calendar (solo, evenings / weekends)

| Week | Sprint |
|------|--------|
| 0 | Sprint 0 (PR) |
| 1–2 | Sprint 1–2 (Hub STT) |
| 3 | Sprint 3 (stability) |
| 4–5 | Sprint 4 (audio Binder) **or** Sprint 5 (VAD) |
| 6–7 | Sprint 6 (vision thin) **or** Sprint 7 (bootstrap) |
| Later | Sprint 8+ duplex only after STT+VAD feel solid |

**Rough total to “Hub STT default + stable voice” (Sprints 1–3):** ~6–8 days.  
**Rough total to “vision thin + bootstrap” (add 4–7):** ~+15–20 days.  
**Duplex foundation (8):** ~+1 week after that.
