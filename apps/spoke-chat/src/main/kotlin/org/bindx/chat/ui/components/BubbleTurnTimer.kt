package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus

/** Load clock, then a frozen load time beside the generating clock (INSP-04.2). */
enum class BubbleTimerPhase {
    LOAD,
    GENERATE,
}

data class BubbleTimerMarks(
    val waitStartedAtMs: Long = 0L,
    val generateStartedAtMs: Long = 0L,
    /** True after this attempt saw weights, shaders, or warmup. */
    val hadLoad: Boolean = false,
)

/** Clock and token count held for one tenth of a second. */
data class TimerSample(
    val nowMs: Long,
    val tokensSent: Int,
)

/**
 * Live Load / Gen clocks copied onto the stored pill fields.
 * [latencyMs] is load plus gen, so Gen on the pill is [latencyMs] minus [loadDurationMs].
 */
data class FinishedTurnClock(
    val loadDurationMs: Long,
    val latencyMs: Long,
    val tokensPerSec: Float,
)

object BubbleTurnTimer {
    fun beginLoad(nowMs: Long): BubbleTimerMarks =
        BubbleTimerMarks(waitStartedAtMs = nowMs, generateStartedAtMs = 0L, hadLoad = false)

    /**
     * Weights, shaders, and warmup mark this turn as having a load time.
     * [InferenceStatus.GENERATING] freezes that clock once. A later load
     * status does not add Load to a turn that already started generating.
     */
    fun onHubStatus(marks: BubbleTimerMarks, statusCode: Int, nowMs: Long): BubbleTimerMarks {
        val waiting = marks.ensureWaiting(nowMs)
        val loaded = if (isLoadPhase(statusCode) && waiting.generateStartedAtMs <= 0L) {
            waiting.copy(hadLoad = true)
        } else {
            waiting
        }
        if (statusCode != InferenceStatus.GENERATING || loaded.generateStartedAtMs > 0L) return loaded
        return loaded.copy(generateStartedAtMs = nowMs)
    }

    /** Lane 2 can beat status code 4. The first token freezes the load clock. */
    fun onFirstToken(marks: BubbleTimerMarks, nowMs: Long): BubbleTimerMarks {
        val waiting = marks.ensureWaiting(nowMs)
        if (waiting.generateStartedAtMs > 0L) return waiting
        return waiting.copy(generateStartedAtMs = nowMs)
    }

    fun phase(marks: BubbleTimerMarks): BubbleTimerPhase =
        if (marks.generateStartedAtMs > 0L) BubbleTimerPhase.GENERATE else BubbleTimerPhase.LOAD

    /**
     * Keeps the previous sample while [nowMs] is still in the same tenth.
     * A new tenth takes the token count from that call.
     */
    fun nextSample(previous: TimerSample?, nowMs: Long, tokensSent: Int): TimerSample {
        val tokens = tokensSent.coerceAtLeast(0)
        if (previous != null && nowMs / 100L == previous.nowMs / 100L) return previous
        return TimerSample(nowMs, tokens)
    }

    /**
     * Same words and separators as the finished metrics line.
     * Load is omitted unless this turn saw a load phase.
     */
    fun label(marks: BubbleTimerMarks, nowMs: Long, tokensSent: Int = 0): String? {
        if (marks.waitStartedAtMs <= 0L && marks.generateStartedAtMs <= 0L) return null
        val generating = marks.generateStartedAtMs > 0L
        if (!marks.hadLoad && !generating) return null
        val parts = ArrayList<String>(2)
        if (marks.hadLoad && marks.waitStartedAtMs > 0L) {
            val loadEnd = if (generating) marks.generateStartedAtMs else nowMs
            parts += stage("Load", loadEnd - marks.waitStartedAtMs)
        }
        if (!generating) return parts.joinToString(" • ")
        val genMs = (nowMs - marks.generateStartedAtMs).coerceAtLeast(0L)
        parts += stage("Gen", genMs)
        val line = parts.joinToString(" • ")
        if (tokensSent <= 0 || genMs <= 0L) return line
        return "$line • ${formatTps(tokensSent, genMs)}"
    }

    /**
     * Inspector clocks for the finished pill. [loadMs] is the weight-load call.
     * [durationMs] is generation from `generate()` start, including prefill.
     * Tok/s is [completionTokens] over that generation window.
     * Null when the runtime published neither window.
     */
    fun runtimeClock(loadMs: Long, durationMs: Long, completionTokens: Int): FinishedTurnClock? {
        val load = loadMs.coerceAtLeast(0L)
        val gen = durationMs.coerceAtLeast(0L)
        if (load == 0L && gen == 0L) return null
        val latency = if (load > 0L) load + gen else gen
        return FinishedTurnClock(
            loadDurationMs = load,
            latencyMs = if (latency > 0L) latency else 1L,
            tokensPerSec = displayedTps(completionTokens, gen),
        )
    }

    /**
     * Freezes [label] at the end of the turn.
     * Null when the live line never showed Load or Gen, so the caller keeps the worker clocks.
     */
    fun finish(marks: BubbleTimerMarks, nowMs: Long, tokensSent: Int): FinishedTurnClock? {
        if (label(marks, nowMs, tokensSent) == null) return null
        val generating = marks.generateStartedAtMs > 0L
        val loadMs = if (marks.hadLoad && marks.waitStartedAtMs > 0L) {
            val loadEnd = if (generating) marks.generateStartedAtMs else nowMs
            (loadEnd - marks.waitStartedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val genMs = if (generating) (nowMs - marks.generateStartedAtMs).coerceAtLeast(0L) else 0L
        val latencyMs = (loadMs + genMs).let { if (it > 0L) it else 1L }
        return FinishedTurnClock(
            loadDurationMs = loadMs,
            latencyMs = latencyMs,
            tokensPerSec = displayedTps(tokensSent, genMs),
        )
    }

    /**
     * Finished pill from the stored clocks. Hundredths truncate and tok/s rounds
     * the same way as [label], so the line does not jump when the turn ends.
     * A turn with no load phase says `Gen:` rather than a single stopwatch time.
     */
    fun finishedLabel(loadMs: Long, latencyMs: Long, tokensPerSec: Float): String {
        val load = loadMs.coerceAtLeast(0L)
        val total = latencyMs.coerceAtLeast(0L)
        val gen = if (load > 0L) (total - load).coerceAtLeast(0L) else total
        val parts = ArrayList<String>(3)
        if (load > 0L) parts += stage("Load", load)
        parts += stage("Gen", gen)
        if (tokensPerSec > 0f) parts += formatStoredTps(tokensPerSec)
        return parts.joinToString(" • ")
    }

    private fun isLoadPhase(statusCode: Int): Boolean =
        statusCode == InferenceStatus.LOADING_WEIGHTS ||
            statusCode == InferenceStatus.COMPILING_SHADERS ||
            statusCode == InferenceStatus.WARMING_UP

    /** Hundredths, matching the finished `Load:` / `Gen:` line. */
    private fun stage(title: String, elapsedMs: Long): String {
        val clamped = elapsedMs.coerceAtLeast(0L)
        val centis = clamped / 10
        val frac = (centis % 100).toString().padStart(2, '0')
        return "$title: ${centis / 100}.${frac}s"
    }

    /** One decimal, half up, with the finished-line bolt. [elapsedMs] must be positive. */
    private fun formatTps(tokens: Int, elapsedMs: Long): String =
        formatTenths(tpsTenths(tokens, elapsedMs))

    /** Rate stored on the node so a later pill redraw matches [formatTps]. */
    private fun displayedTps(tokens: Int, elapsedMs: Long): Float {
        if (tokens <= 0 || elapsedMs <= 0L) return 0f
        val tenths = tpsTenths(tokens, elapsedMs)
        return (tenths / 10).toFloat() + (tenths % 10).toFloat() / 10f
    }

    private fun tpsTenths(tokens: Int, elapsedMs: Long): Long =
        (tokens.toLong() * 10_000L + elapsedMs / 2) / elapsedMs

    private fun formatTenths(tenths: Long): String =
        "⚡ ${tenths / 10}.${tenths % 10} t/s"

    private fun formatStoredTps(rate: Float): String {
        val tenths = kotlin.math.round(rate.toDouble() * 10.0).toLong().coerceAtLeast(0L)
        return formatTenths(tenths)
    }

    private fun BubbleTimerMarks.ensureWaiting(nowMs: Long): BubbleTimerMarks =
        if (waitStartedAtMs > 0L) this else copy(waitStartedAtMs = nowMs)
}

fun MessageNode.bubbleTimerMarks(): BubbleTimerMarks =
    BubbleTimerMarks(bubbleWaitStartedAtMs, bubbleGenerateStartedAtMs, bubbleHadLoad)

fun MessageNode.shiftBubbleTimer(marks: BubbleTimerMarks): Boolean {
    if (
        bubbleWaitStartedAtMs == marks.waitStartedAtMs &&
        bubbleGenerateStartedAtMs == marks.generateStartedAtMs &&
        bubbleHadLoad == marks.hadLoad
    ) {
        return false
    }
    bubbleWaitStartedAtMs = marks.waitStartedAtMs
    bubbleGenerateStartedAtMs = marks.generateStartedAtMs
    bubbleHadLoad = marks.hadLoad
    return true
}

/**
 * Copies the runtime Load, Gen, and tok/s onto the stored pill fields.
 * False when the runtime published neither window.
 */
fun MessageNode.applyRuntimeClock(loadMs: Long, durationMs: Long, completionTokens: Int): Boolean {
    val clock = BubbleTurnTimer.runtimeClock(loadMs, durationMs, completionTokens) ?: return false
    loadDurationMs = clock.loadDurationMs
    latencyMs = clock.latencyMs
    tokensPerSec = clock.tokensPerSec
    return true
}

/**
 * Copies the live Load / Gen clocks onto the stored pill fields.
 * False when the live line never showed Load or Gen.
 */
fun MessageNode.freezeBubbleClock(nowMs: Long, tokensSent: Int): Boolean {
    val frozen = BubbleTurnTimer.finish(bubbleTimerMarks(), nowMs, tokensSent) ?: return false
    loadDurationMs = frozen.loadDurationMs
    latencyMs = frozen.latencyMs
    tokensPerSec = frozen.tokensPerSec
    return true
}

/** New wait. Drops the previous attempt's tokens and finished timings. */
/**
 * Tokens read, the time spent reading them, and tok/s from those two.
 * Null when the engine published neither number.
 */
fun userPrefillLabel(promptTokens: Int, prefillMs: Long): String? {
    val tokens = promptTokens.coerceAtLeast(0)
    val elapsed = prefillMs.coerceAtLeast(0L)
    if (tokens == 0 && elapsed == 0L) return null
    val parts = ArrayList<String>(3)
    if (tokens > 0) parts += "$tokens tok"
    if (elapsed > 0L) {
        val centis = elapsed / 10
        val frac = (centis % 100).toString().padStart(2, '0')
        parts += "${centis / 100}.${frac}s"
    }
    if (tokens > 0 && elapsed > 0L) {
        val tenths = (tokens.toLong() * 10_000L + elapsed / 2) / elapsed
        parts += "⚡ ${tenths / 10}.${tenths % 10} t/s"
    }
    return parts.joinToString(" • ")
}

fun MessageNode.beginBubbleLoad(nowMs: Long) {
    bubbleTokensSent = 0
    latencyMs = 0L
    loadDurationMs = 0L
    tokensPerSec = 0f
    shiftBubbleTimer(BubbleTurnTimer.beginLoad(nowMs))
}
