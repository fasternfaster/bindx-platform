package org.bindx.runtime.common.stats

import org.bindx.core.InferenceStats
import org.bindx.runtime.engine.EngineTurnCounts

/**
 * Every timing and count the runtime reports for one finished turn, with the phases kept apart:
 * load, read (with the image work it contains), first token, decode. Built once from
 * [InferenceStats] so the Playground shows, copies and exports the same numbers.
 *
 * [imageEncodeMs] and [imagePreprocessMs] are parts of [readMs], never added to it. An engine that
 * cannot time the encode apart (LiteRT) leaves them 0 and [imageCount] > 0, which reads "read includes encode".
 * The audio fields work the same way: [audioEncodeMs] is part of [readMs], 0 when the engine cannot time it.
 */
data class TurnMetrics(
    val backend: String = "",
    /** Weight load of this turn, 0 on a resident model. */
    val loadMs: Long = 0L,
    val promptTokens: Int = 0,
    /** The read as the live clock showed it. [from] starts it as the engine's own prefill time. */
    val readMs: Long = 0L,
    /** Only the engine's prompt evaluation, without the wait to reach it. */
    val enginePrefillMs: Long = 0L,
    val imageCount: Int = 0,
    val imageTokens: Int = 0,
    val imagePreprocessMs: Long = 0L,
    val imageEncodeMs: Long = 0L,
    /** Audio clips the turn carried and their total length. */
    val audioCount: Int = 0,
    val audioMs: Long = 0L,
    val audioTokens: Int = 0,
    val audioEncodeMs: Long = 0L,
    /** From the start of the read to the first token. */
    val ttftMs: Long = 0L,
    val genTokens: Int = 0,
    val genMs: Long = 0L,
    /** Read plus decode, as the engine measured it. */
    val totalMs: Long = 0L,
    val contextTokens: Int = 0,
    val contextCapacity: Int = 0,
    val finishReason: String = "",
    val peakRssMb: Long = 0L,
    /** True when [readMs] and [genMs] are the server's own timings. Gen rate then leaves out the first token. */
    val apiTimings: Boolean = false,
) {
    val readTokensPerSec: Float get() = rate(promptTokens, readMs)
    val genTokensPerSec: Float get() = rate(genRateTokens(), genMs)

    /** Tokens the generation rate divides by. llama.cpp leaves out the first generated token. */
    fun genRateTokens(): Int = if (apiTimings) (genTokens - 1).coerceAtLeast(0) else genTokens

    /** Display lines, one per phase, in the order the turn ran. Fields the engine did not report are left out. */
    fun lines(): List<String> {
        val out = ArrayList<String>(10)
        if (apiTimings) {
            if (ttftMs > 0L) out += "TTFT: ${TurnPhases.seconds(ttftMs)}"
        } else if (loadMs > 0L) {
            out += "Load: ${TurnPhases.seconds(loadMs)}"
        }
        TurnPhases.readFinishedLabel(promptTokens, readMs)?.let { out += it }
        if (enginePrefillMs > 0L && enginePrefillMs != readMs) out += "Engine prefill: ${TurnPhases.seconds(enginePrefillMs)}"
        imageLine()?.let { out += it }
        audioLine()?.let { out += it }
        if (!apiTimings && ttftMs > 0L) out += "First token: ${TurnPhases.seconds(ttftMs)}"
        genLine()?.let { out += it }
        if (contextTokens > 0 || contextCapacity > 0) {
            out += if (contextCapacity > 0) "Context: $contextTokens / $contextCapacity tok" else "Context: $contextTokens tok"
        }
        if (finishReason.isNotEmpty()) out += "Finish: ${finishReason.lowercase()}"
        if (backend.isNotEmpty()) out += "Backend: $backend"
        if (peakRssMb > 0L) out += "Peak RSS: $peakRssMb MB"
        return out
    }

    private fun imageLine(): String? {
        if (imageCount <= 0) return null
        val parts = ArrayList<String>(4)
        parts += if (imageCount == 1) "1 image" else "$imageCount images"
        if (imageTokens > 0) parts += "$imageTokens tok"
        if (imageEncodeMs > 0L) {
            if (imagePreprocessMs > 0L) parts += "prep ${TurnPhases.seconds(imagePreprocessMs)}"
            parts += "encode ${TurnPhases.seconds(imageEncodeMs)}"
        } else {
            parts += "read includes encode"
        }
        return "Images: " + parts.joinToString(" \u2022 ")
    }

    private fun audioLine(): String? {
        if (audioCount <= 0) return null
        val parts = ArrayList<String>(4)
        parts += if (audioCount == 1) "1 clip" else "$audioCount clips"
        if (audioMs > 0L) parts += TurnPhases.seconds(audioMs)
        if (audioTokens > 0) parts += "$audioTokens tok"
        parts += if (audioEncodeMs > 0L) "encode ${TurnPhases.seconds(audioEncodeMs)}" else "read includes encode"
        return "Audio: " + parts.joinToString(" \u2022 ")
    }

    private fun genLine(): String? {
        if (genTokens <= 0 && genMs <= 0L) return null
        val parts = ArrayList<String>(3)
        if (genTokens > 0) parts += "$genTokens tok"
        if (genMs > 0L) parts += TurnPhases.seconds(genMs)
        val rate = if (apiTimings) {
            TurnPhases.apiClock(0L, genMs, genTokens)?.tokensPerSec ?: 0f
        } else {
            0f
        }
        if (apiTimings) {
            if (rate > 0f) parts += TurnPhases.storedRateLabel(rate)
        } else if (genTokens > 0 && genMs > 0L) {
            parts += TurnPhases.formatTps(genTokens, genMs)
        }
        return "Gen: " + parts.joinToString(" \u2022 ")
    }

    /**
     * Puts the Load and Read the live clocks showed in place of the engine's figures, so the finished
     * numbers are the ones that were on screen. A clock that never ran leaves the engine's figure.
     */
    fun withMeasuredPhases(marks: TurnPhaseMarks): TurnMetrics {
        if (apiTimings) return this
        val measuredRead = TurnPhases.measuredReadMs(marks)
        val measuredLoad = TurnPhases.measuredLoadMs(marks)
        return copy(
            readMs = if (TurnPhases.readStopped(marks)) measuredRead else readMs,
            loadMs = if (marks.hadLoad) measuredLoad else loadMs,
        )
    }

    /** One JSON object with every field, for the Playground's copy and export. */
    fun toJson(): String = buildString {
        append('{')
        append("\"backend\":").append(quote(backend))
        append(",\"loadMs\":").append(loadMs)
        append(",\"promptTokens\":").append(promptTokens)
        append(",\"readMs\":").append(readMs)
        append(",\"readTokensPerSec\":").append(readTokensPerSec)
        append(",\"enginePrefillMs\":").append(enginePrefillMs)
        append(",\"imageCount\":").append(imageCount)
        append(",\"imageTokens\":").append(imageTokens)
        append(",\"imagePreprocessMs\":").append(imagePreprocessMs)
        append(",\"imageEncodeMs\":").append(imageEncodeMs)
        append(",\"audioCount\":").append(audioCount)
        append(",\"audioMs\":").append(audioMs)
        append(",\"audioTokens\":").append(audioTokens)
        append(",\"audioEncodeMs\":").append(audioEncodeMs)
        append(",\"ttftMs\":").append(ttftMs)
        append(",\"genTokens\":").append(genTokens)
        append(",\"genMs\":").append(genMs)
        append(",\"genTokensPerSec\":").append(genTokensPerSec)
        append(",\"totalMs\":").append(totalMs)
        append(",\"contextTokens\":").append(contextTokens)
        append(",\"contextCapacity\":").append(contextCapacity)
        append(",\"finishReason\":").append(quote(finishReason))
        append(",\"peakRssMb\":").append(peakRssMb)
        append(",\"apiTimings\":").append(apiTimings)
        append('}')
    }

    companion object {
        /** The whole session as one JSON array, oldest turn first. */
        fun listToJson(turns: List<TurnMetrics>): String = turns.joinToString(",", "[", "]") { it.toJson() }

        /**
         * [imagesSent] is how many images the request carried, for an engine that does not count them.
         * [contextCapacity] is the window the model ran with, 0 when not known.
         * [audioSent] and [audioMsSent] are the clips the request carried, for a runtime that does not report them.
         */
        fun from(
            stats: InferenceStats,
            imagesSent: Int,
            contextCapacity: Int,
            peakRssMb: Long,
            audioSent: Int = 0,
            audioMsSent: Long = 0L,
        ): TurnMetrics = TurnMetrics(
            backend = stats.backend,
            loadMs = if (stats.apiTimings) 0L else stats.loadMs.coerceAtLeast(0L),
            promptTokens = stats.promptTokens.coerceAtLeast(0),
            readMs = stats.prefillMs.coerceAtLeast(0L),
            enginePrefillMs = stats.prefillMs.coerceAtLeast(0L),
            imageCount = maxOf(stats.imageCount, imagesSent, 0),
            imageTokens = stats.imageTokens.coerceAtLeast(0),
            imagePreprocessMs = stats.imagePreprocessMs.coerceAtLeast(0L),
            imageEncodeMs = stats.imageEncodeMs.coerceAtLeast(0L),
            audioCount = maxOf(stats.audioCount, audioSent, 0),
            audioMs = maxOf(stats.audioMs, audioMsSent, 0L),
            audioTokens = stats.audioTokens.coerceAtLeast(0),
            audioEncodeMs = stats.audioEncodeMs.coerceAtLeast(0L),
            ttftMs = stats.ttftMs.coerceAtLeast(0L),
            genTokens = stats.completionTokens.coerceAtLeast(0),
            genMs = if (stats.apiTimings) stats.generationMs.coerceAtLeast(0L) else TurnPhases.decodeMs(stats.durationMs, stats.ttftMs),
            totalMs = stats.durationMs.coerceAtLeast(0L),
            apiTimings = stats.apiTimings,
            contextTokens = stats.contextTokens.coerceAtLeast(0),
            contextCapacity = contextCapacity.coerceAtLeast(0),
            finishReason = stats.finishReason.ifEmpty { EngineTurnCounts.FINISH_STOP },
            peakRssMb = peakRssMb.coerceAtLeast(0L),
        )

        private fun rate(tokens: Int, ms: Long): Float = if (tokens <= 0 || ms <= 0L) 0f else tokens * 1000f / ms

        private fun quote(value: String): String = buildString {
            append('"')
            for (c in value) {
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
            append('"')
        }
    }
}
