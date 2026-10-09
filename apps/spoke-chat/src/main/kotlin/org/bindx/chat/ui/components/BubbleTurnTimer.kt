package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus

/** Load clock, then the generating clock in the same in-bubble slot (SPOKE-03.3.2). */
enum class BubbleTimerPhase {
    LOAD,
    GENERATE,
}

data class BubbleTimerMarks(
    val waitStartedAtMs: Long = 0L,
    val generateStartedAtMs: Long = 0L,
)

object BubbleTurnTimer {
    fun beginLoad(nowMs: Long): BubbleTimerMarks =
        BubbleTimerMarks(waitStartedAtMs = nowMs, generateStartedAtMs = 0L)

    /**
     * Weights, shaders, warmup, and a liveness beat stay on the load clock.
     * [InferenceStatus.GENERATING] switches this slot once.
     */
    fun onHubStatus(marks: BubbleTimerMarks, statusCode: Int, nowMs: Long): BubbleTimerMarks {
        val waiting = marks.ensureWaiting(nowMs)
        if (statusCode != InferenceStatus.GENERATING || waiting.generateStartedAtMs > 0L) return waiting
        return waiting.copy(generateStartedAtMs = nowMs)
    }

    /** Lane 2 can beat status code 4. The first token switches the same slot. */
    fun onFirstToken(marks: BubbleTimerMarks, nowMs: Long): BubbleTimerMarks {
        val waiting = marks.ensureWaiting(nowMs)
        if (waiting.generateStartedAtMs > 0L) return waiting
        return waiting.copy(generateStartedAtMs = nowMs)
    }

    fun phase(marks: BubbleTimerMarks): BubbleTimerPhase =
        if (marks.generateStartedAtMs > 0L) BubbleTimerPhase.GENERATE else BubbleTimerPhase.LOAD

    fun elapsedMs(marks: BubbleTimerMarks, nowMs: Long): Long {
        if (marks.waitStartedAtMs <= 0L) return 0L
        val start = if (marks.generateStartedAtMs > 0L) marks.generateStartedAtMs else marks.waitStartedAtMs
        return (nowMs - start).coerceAtLeast(0L)
    }

    fun label(marks: BubbleTimerMarks, nowMs: Long): String? {
        if (marks.waitStartedAtMs <= 0L) return null
        return format(phase(marks), elapsedMs(marks, nowMs))
    }

    fun format(phase: BubbleTimerPhase, elapsedMs: Long): String {
        val clamped = elapsedMs.coerceAtLeast(0L)
        val seconds = clamped / 1000
        val tenths = (clamped % 1000) / 100
        val name = if (phase == BubbleTimerPhase.LOAD) "Load" else "Gen"
        return "$name: $seconds.${tenths}s"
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
