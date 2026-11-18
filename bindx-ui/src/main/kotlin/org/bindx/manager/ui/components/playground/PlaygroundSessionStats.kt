package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhases

/** One label and value in the Metrics panel. [labelArgb] colors the title, the same palette as the old metrics row. */
data class PlaygroundMetricChip(val label: String, val value: String, val labelArgb: Long = ChipColors.NEUTRAL)

/** Title colors per kind of metric, ARGB so the chip list stays plain data. */
object ChipColors {
    const val NEUTRAL = 0xFF90A4AE
    const val LOAD = 0xFFEC4899
    const val READ = 0xFF26C6DA
    const val TTFT = 0xFF00B0FF
    const val GEN = 0xFF00E676
    const val TOKENS = 0xFFF59E0B
    const val IMAGES = 0xFFA78BFA
    const val BACKEND = 0xFF10B981
    const val FINISH = 0xFFFF7043
    const val MEMORY = 0xFF8B5CF6
}

/**
 * Averages over the finished turns of one Playground session. Load is averaged over the turns that loaded
 * the model, read and TTFT over the turns that reported them. Rates are total tokens over total time, so a
 * long turn counts for more than a two-token one.
 */
data class PlaygroundSessionStats(
    val turnCount: Int,
    val loadCount: Int,
    val avgLoadMs: Long,
    val avgReadMs: Long,
    val readTokensPerSec: Float,
    val avgTtftMs: Long,
    val genTokensPerSec: Float,
    val totalPromptTokens: Int,
    val totalGenTokens: Int,
) {
    /** Panel chips for the session. Values with nothing to average are left out. */
    fun chips(): List<PlaygroundMetricChip> {
        val out = ArrayList<PlaygroundMetricChip>(7)
        out += PlaygroundMetricChip("Turns", turnCount.toString())
        if (loadCount > 0) out += PlaygroundMetricChip("Avg load", "${TurnPhases.seconds(avgLoadMs)} ($loadCount\u00D7)", ChipColors.LOAD)
        if (avgReadMs > 0L) out += PlaygroundMetricChip("Avg read", TurnPhases.seconds(avgReadMs), ChipColors.READ)
        if (readTokensPerSec > 0f) out += PlaygroundMetricChip("Read rate", formatRate(readTokensPerSec), ChipColors.READ)
        if (avgTtftMs > 0L) out += PlaygroundMetricChip("Avg TTFT", TurnPhases.seconds(avgTtftMs), ChipColors.TTFT)
        if (genTokensPerSec > 0f) out += PlaygroundMetricChip("Gen rate", formatRate(genTokensPerSec), ChipColors.GEN)
        out += PlaygroundMetricChip("Tokens", "$totalPromptTokens in \u2022 $totalGenTokens out", ChipColors.TOKENS)
        return out
    }

    companion object {
        /** Null for a session with no finished turn yet. */
        fun of(turns: List<TurnMetrics>): PlaygroundSessionStats? {
            if (turns.isEmpty()) return null
            val loaded = turns.filter { it.loadMs > 0L }
            val read = turns.filter { it.readMs > 0L }
            val ttft = turns.filter { it.ttftMs > 0L }
            val timedGen = turns.filter { it.genMs > 0L && it.genTokens > 0 }
            val timedRead = read.filter { it.promptTokens > 0 }
            return PlaygroundSessionStats(
                turnCount = turns.size,
                loadCount = loaded.size,
                avgLoadMs = mean(loaded.map { it.loadMs }),
                avgReadMs = mean(read.map { it.readMs }),
                readTokensPerSec = rate(timedRead.sumOf { it.promptTokens }, timedRead.sumOf { it.readMs }),
                avgTtftMs = mean(ttft.map { it.ttftMs }),
                genTokensPerSec = rate(timedGen.sumOf { it.genRateTokens() }, timedGen.sumOf { it.genMs }),
                totalPromptTokens = turns.sumOf { it.promptTokens },
                totalGenTokens = turns.sumOf { it.genTokens },
            )
        }

        /**
         * The line under the reply bubble once the turn is done, the same `Load • Gen • t/s` Spoke Chat shows.
         * Null when the runtime reported no timing.
         */
        fun bubbleLine(m: TurnMetrics): String? {
            val clock = if (m.apiTimings) {
                TurnPhases.apiClock(m.ttftMs, m.genMs, m.genTokens)
            } else {
                TurnPhases.runtimeClock(m.loadMs, m.totalMs, m.ttftMs, m.genTokens)
            } ?: return null
            return TurnPhases.finishedLabel(
                clock.loadDurationMs,
                clock.latencyMs,
                clock.tokensPerSec,
                m.finishReason,
                lead = if (m.apiTimings) "TTFT" else "Load",
            )
        }

        /**
         * Panel chips for one turn: only what the bubbles do not show. The reply bubble has load, gen time and
         * gen rate; the user's bubble has the read (prompt tokens, time, rate); the gauge has the context.
         */
        fun turnChips(m: TurnMetrics): List<PlaygroundMetricChip> {
            val out = ArrayList<PlaygroundMetricChip>(7)
            if (!m.apiTimings && m.ttftMs > 0L) out += PlaygroundMetricChip("TTFT", TurnPhases.seconds(m.ttftMs), ChipColors.TTFT)
            if (m.genTokens > 0) out += PlaygroundMetricChip("Out", "${m.genTokens} tok", ChipColors.TOKENS)
            if (m.enginePrefillMs > 0L && m.enginePrefillMs != m.readMs) {
                out += PlaygroundMetricChip("Prefill", TurnPhases.seconds(m.enginePrefillMs), ChipColors.READ)
            }
            if (m.imageCount > 0) out += PlaygroundMetricChip("Images", imageValue(m), ChipColors.IMAGES)
            if (m.backend.isNotEmpty()) out += PlaygroundMetricChip("Backend", backendKind(m.backend), ChipColors.BACKEND)
            if (m.finishReason.isNotEmpty()) out += PlaygroundMetricChip("Finish", m.finishReason.lowercase(), ChipColors.FINISH)
            if (m.peakRssMb > 0L) out += PlaygroundMetricChip("Peak RSS", "${m.peakRssMb} MB", ChipColors.MEMORY)
            return out
        }

        /**
         * The processor kind in a runtime backend string, for the chip: "Qualcomm Adreno GPU (OpenCL)" is GPU,
         * "Qualcomm Hexagon NPU" and "QNN HTP NPU" are NPU, "CPU" is CPU. A string naming none of them is shown
         * as sent. The copied JSON keeps the full string.
         */
        fun backendKind(backend: String): String {
            val b = backend.uppercase(java.util.Locale.US)
            return when {
                listOf("NPU", "HEXAGON", "HTP", "QNN", "DSP").any { it in b } -> "NPU"
                listOf("GPU", "ADRENO", "OPENCL", "VULKAN", "MALI").any { it in b } -> "GPU"
                "CPU" in b -> "CPU"
                else -> backend
            }
        }

        private fun imageValue(m: TurnMetrics): String {
            val parts = ArrayList<String>(3)
            parts += m.imageCount.toString()
            if (m.imageTokens > 0) parts += "${m.imageTokens} tok"
            parts += if (m.imageEncodeMs > 0L) "enc ${TurnPhases.seconds(m.imageEncodeMs)}" else "enc in read"
            return parts.joinToString(" \u2022 ")
        }

        private fun mean(values: List<Long>): Long = if (values.isEmpty()) 0L else values.sum() / values.size

        private fun rate(tokens: Int, ms: Long): Float = if (tokens <= 0 || ms <= 0L) 0f else tokens * 1000f / ms

        private fun formatRate(tps: Float): String = String.format(java.util.Locale.US, "%.1f t/s", tps)
    }
}
