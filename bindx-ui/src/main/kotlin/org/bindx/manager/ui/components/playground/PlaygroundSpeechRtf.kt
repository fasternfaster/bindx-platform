package org.bindx.manager.ui.components.playground

import org.bindx.core.InferenceStats

/**
 * Real-time factor in the single-model Playground (TTS harness, STT harness, Voice Sampler):
 * generation time ÷ audio length. Generation time is the runtime's [InferenceStats.generationMs], so the
 * model load and the prompt read are not in it. Platform TTS runs in the Manager with no phases, so its RTF
 * is synthesizeToFile request to onDone ("synth-to-file"), which renders faster than playback. [totalMs] (request to stream end) is shown
 * beside it. The Benchmark matrix RTF is a different number (request start to stream end in the Manager).
 */
data class SpeechRtf(
    /** 0 when the runtime did not report one. */
    val generationMs: Long,
    val audioMs: Long,
    val totalMs: Long,
    val wallClock: Boolean,
) {
    /** Null when there is no generation time or no audio length: shown as n/a, never the total instead. */
    val rtf: Double? get() = if (generationMs > 0 && audioMs > 0) BenchmarkSpeech.realTimeFactor(generationMs, audioMs) else null

    val label: String get() = BenchmarkSpeech.rtfLabel(wallClock, stt = false)

    val rtfText: String get() = rtf?.let { BenchmarkSpeech.rtfText(it) } ?: "n/a"

    companion object {
        fun runtime(stats: InferenceStats?, audioMs: Long, totalMs: Long) =
            SpeechRtf(generationMs = stats?.generationMs ?: 0L, audioMs = audioMs, totalMs = totalMs, wallClock = false)

        fun wallClock(totalMs: Long, audioMs: Long) =
            SpeechRtf(generationMs = totalMs, audioMs = audioMs, totalMs = totalMs, wallClock = true)

        /** Several runtime turns over one recording (STT chunks): n/a when any turn did not report. */
        fun sum(parts: List<SpeechRtf>): SpeechRtf = SpeechRtf(
            generationMs = if (parts.isEmpty() || parts.any { it.generationMs <= 0 }) 0L else parts.sumOf { it.generationMs },
            audioMs = parts.sumOf { it.audioMs },
            totalMs = parts.sumOf { it.totalMs },
            wallClock = parts.any { it.wallClock },
        )
    }
}
