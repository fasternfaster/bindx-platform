package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus

/** Load clock, then a frozen load time beside the generating clock (SPOKE-03.3.2). */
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
    private fun formatTps(tokens: Int, elapsedMs: Long): String {
        val tenths = (tokens.toLong() * 10_000L + elapsedMs / 2) / elapsedMs
        return "⚡ ${tenths / 10}.${tenths % 10} t/s"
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

/** New wait. Drops the previous attempt's tokens and finished timings. */
fun MessageNode.beginBubbleLoad(nowMs: Long) {
    bubbleTokensSent = 0
    latencyMs = 0L
    loadDurationMs = 0L
    tokensPerSec = 0f
    shiftBubbleTimer(BubbleTurnTimer.beginLoad(nowMs))
}
