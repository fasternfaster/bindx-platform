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
)

/** Clock and token count held for one tenth of a second. */
data class TimerSample(
    val nowMs: Long,
    val tokensSent: Int,
)

object BubbleTurnTimer {
    private val spinnerFrames = charArrayOf('|', '/', '-', '\\')

    fun beginLoad(nowMs: Long): BubbleTimerMarks =
        BubbleTimerMarks(waitStartedAtMs = nowMs, generateStartedAtMs = 0L)

    /**
     * Weights, shaders, warmup, and a liveness beat stay on the load clock.
     * [InferenceStatus.GENERATING] freezes that clock once.
     */
    fun onHubStatus(marks: BubbleTimerMarks, statusCode: Int, nowMs: Long): BubbleTimerMarks {
        val waiting = marks.ensureWaiting(nowMs)
        if (statusCode != InferenceStatus.GENERATING || waiting.generateStartedAtMs > 0L) return waiting
        return waiting.copy(generateStartedAtMs = nowMs)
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

    fun label(marks: BubbleTimerMarks, nowMs: Long, tokensSent: Int = 0): String? {
        if (marks.waitStartedAtMs <= 0L) return null
        val spin = spinnerFrames[Math.floorMod(nowMs / 100L, 4L).toInt()]
        val loadEnd = if (marks.generateStartedAtMs > 0L) marks.generateStartedAtMs else nowMs
        val load = stage("Loading", loadEnd - marks.waitStartedAtMs)
        if (marks.generateStartedAtMs <= 0L) return "$spin $load"
        val genMs = (nowMs - marks.generateStartedAtMs).coerceAtLeast(0L)
        val gen = stage("Generating", genMs)
        val line = "$load $spin $gen"
        if (tokensSent <= 0 || genMs <= 0L) return line
        return "$line ${formatTps(tokensSent, genMs)}"
    }

    private fun stage(title: String, elapsedMs: Long): String {
        val clamped = elapsedMs.coerceAtLeast(0L)
        val seconds = clamped / 1000
        val tenths = (clamped % 1000) / 100
        return "$title: $seconds.${tenths}s"
    }

    /** One decimal, half up. [elapsedMs] must be positive. */
    private fun formatTps(tokens: Int, elapsedMs: Long): String {
        val tenths = (tokens.toLong() * 10_000L + elapsedMs / 2) / elapsedMs
        return "${tenths / 10}.${tenths % 10} t/s"
    }

    private fun BubbleTimerMarks.ensureWaiting(nowMs: Long): BubbleTimerMarks =
        if (waitStartedAtMs > 0L) this else copy(waitStartedAtMs = nowMs)
}

fun MessageNode.bubbleTimerMarks(): BubbleTimerMarks =
    BubbleTimerMarks(bubbleWaitStartedAtMs, bubbleGenerateStartedAtMs)

fun MessageNode.shiftBubbleTimer(marks: BubbleTimerMarks): Boolean {
    if (bubbleWaitStartedAtMs == marks.waitStartedAtMs && bubbleGenerateStartedAtMs == marks.generateStartedAtMs) {
        return false
    }
    bubbleWaitStartedAtMs = marks.waitStartedAtMs
    bubbleGenerateStartedAtMs = marks.generateStartedAtMs
    return true
}

/** New wait. Drops tokens counted on the previous attempt. */
fun MessageNode.beginBubbleLoad(nowMs: Long) {
    bubbleTokensSent = 0
    shiftBubbleTimer(BubbleTurnTimer.beginLoad(nowMs))
}
