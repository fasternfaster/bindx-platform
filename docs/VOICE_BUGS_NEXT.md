# Voice bugs - next turn (not polish)

**Status:** Handle on the next work turn after Step 2.6 park.  
**Saved:** 2026-09-22  
**Not polish:** Full-duplex speech and barge timing/tuning are last-sprint polish (see ROADMAP Task 9.4 / Sprint 6 and `docs/VOICE_CAPTURE_HARNESS.md`).

Session context: extended no-barge Hub streaming voice on phone (~17:20-17:23 ET). Session id `ffd1bc7a-8999-44af-8ec1-e97154c82669`. Capture dumps under Chat `files/voice_capture/`.

---

## Bugs (next turn)

1. **Voice error UX / freeze**  
   On BindX/service failure, voice turn freezes until Stop. Need a clear "BindX failed" notice (and optional retry) without requiring Stop.  
   Root cause note: after Sherpa final STT ("what can you tell me about the summerian civilization"), Runtime wrote STT audit but no TEXT_LLM row. `InferencePipeline` can `onError` on empty/failed generation and return without an audit insert. Not a process crash.

2. **Spoke Chat history gap**  
   User voice prompt shows in BindX logs/Inspector STT, but Chat app conversation history does not persist that user prompt (UI may still show it after ending voice). Align Chat persistence with BindX STT.

3. **Inspector STT coverage in continuous voice**  
   Same session: many TEXT_LLM/TTS audit rows, but only ~2 STT audit rows for ~11 spoken turns. Every Hub streaming final should land an STT audit (+ metadata) when audit policy says so.

4. **Inspector Listen scrub**  
   Green Listen(Ns) progress bar does not move; scrubbing has no effect on user-prompt WAV playback.

5. **Sticky mic / communication mode after voice ends**  
   After ending voice chat, phone stayed in "mic mode" (Samsung/Android communication audio path). Other apps (audiobook) played very quiet until Chat was force-closed. UI showed options like Standard / Voice priority / Full spectrum (likely Samsung sound/mic routing while `MODE_IN_COMMUNICATION` or VoIP session is held).  
   **Must:** tear down VoIP session, release `AudioRecord`, abandon audio focus, and restore default audio mode when voice mode ends (and on process death paths as far as possible). Investigate whether we can detect or avoid leaving the device in communication/mic-priority routing.

---

## Step 2.6 local status (for context)

Shipped locally (uncommitted until Lev asks for PR): Hub streaming STT live loop, barge/stop mitigations, Voice Capture harness. Further barge leading-word tuning stays offline via the harness and is last-sprint polish, not these bugs.