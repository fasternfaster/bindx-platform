# Model residency

Keep last-used **LLM** and **Piper/ONNX** warm when RAM allows; **idle-timeout unload** after no inference (default 60 s, clamp 30–120 s).

Details, mid-generation streaming interaction, and the memory budget live in [STREAMING_TTS.md](STREAMING_TTS.md).

Quick rules:

1. Piper stays warm across sentence chunks of the same voice (no per-chunk `unload`).
2. LLM stays mapped across turns until idle timeout.
3. Evict ONNX before a *new* large GGUF `loadModel` if the LLM is not already resident.
4. Fail loud and invalidate OrtSession on OOM / corrupt synth — never reuse reclaim-damaged graphs.
5. Do not unload the LLM mid-generation to free Piper.
