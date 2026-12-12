package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.runtime.common.stats.TurnPhaseMarks
import org.bindx.runtime.common.stats.TurnPhases

fun MessageNode.bubbleTimerMarks(): TurnPhaseMarks = TurnPhaseMarks(
    waitStartedAtMs = bubbleWaitStartedAtMs,
    readStartedAtMs = bubbleReadStartedAtMs,
    generateStartedAtMs = bubbleGenerateStartedAtMs,
    hadLoad = bubbleHadLoad,
    readEndedAtMs = bubbleReadEndedAtMs,
    answered = bubbleAnswered,
)

fun MessageNode.shiftBubbleTimer(marks: TurnPhaseMarks): Boolean {
    if (
        bubbleWaitStartedAtMs == marks.waitStartedAtMs &&
        bubbleReadStartedAtMs == marks.readStartedAtMs &&
        bubbleGenerateStartedAtMs == marks.generateStartedAtMs &&
        bubbleHadLoad == marks.hadLoad &&
        bubbleReadEndedAtMs == marks.readEndedAtMs &&
        bubbleAnswered == marks.answered
    ) {
        return false
    }
    bubbleWaitStartedAtMs = marks.waitStartedAtMs
    bubbleReadStartedAtMs = marks.readStartedAtMs
    bubbleGenerateStartedAtMs = marks.generateStartedAtMs
    bubbleHadLoad = marks.hadLoad
    bubbleReadEndedAtMs = marks.readEndedAtMs
    bubbleAnswered = marks.answered
    return true
}

/**
 * Copies a Web API server's Load, Gen, and tok/s onto the stored pill.
 * False when the server published neither a load nor a generation time.
 */
fun MessageNode.applyApiClock(ttftMs: Long, generationMs: Long, completionTokens: Int): Boolean {
    val clock = TurnPhases.apiClock(ttftMs, generationMs, completionTokens) ?: return false
    loadDurationMs = clock.loadDurationMs
    latencyMs = clock.latencyMs
    tokensPerSec = clock.tokensPerSec
    apiTimings = true
    return true
}

/**
 * Copies the runtime Load, Gen, and tok/s onto the stored pill fields.
 * False when the runtime published neither window.
 */
fun MessageNode.applyRuntimeClock(loadMs: Long, durationMs: Long, ttftMs: Long, completionTokens: Int): Boolean {
    val clock = TurnPhases.runtimeClock(loadMs, durationMs, ttftMs, completionTokens) ?: return false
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
    val frozen = TurnPhases.finish(bubbleTimerMarks(), nowMs, tokensSent) ?: return false
    loadDurationMs = frozen.loadDurationMs
    latencyMs = frozen.latencyMs
    tokensPerSec = frozen.tokensPerSec
    return true
}

/** New wait. Drops the previous attempt's tokens and finished timings. */
fun MessageNode.beginBubbleLoad(nowMs: Long) {
    bubbleTokensSent = 0
    latencyMs = 0L
    loadDurationMs = 0L
    apiTimings = false
    tokensPerSec = 0f
    bubbleStatusLabel = null
    shiftBubbleTimer(TurnPhases.begin(nowMs))
}

/** Updates the concrete engine phase label on the empty generating bubble (`SPOKE-02.11`). */
fun MessageNode.updateBubbleStatus(statusCode: Int, promptRead: String? = null): Boolean {
    if (statusCode == org.bindx.core.InferenceStatus.WORKER_ALIVE) {
        return applyCloudPromptRead(promptRead)
    }
    val next = TurnPhases.phaseStatusLabel(statusCode, isCloudTurn, promptRead)
    if (bubbleStatusLabel == next) return false
    bubbleStatusLabel = next
    return true
}

/**
 * A prompt-read count arrives on the liveness beat. That beat must not change phase.
 * It only fills in `processed/total` while the bubble is still reading the prompt.
 */
private fun MessageNode.applyCloudPromptRead(promptRead: String?): Boolean {
    if (!isCloudTurn || promptRead.isNullOrBlank()) return false
    val label = bubbleStatusLabel ?: return false
    if (!label.startsWith(TurnPhases.READING_PROMPT)) return false
    val next = TurnPhases.readingPromptLabel(promptRead)
    if (next == TurnPhases.READING_PROMPT || label == next) return false
    bubbleStatusLabel = next
    return true
}

/**
 * Stops the live Gen clock between tool rounds.
 * The next prefill starts a new Read, and the next token starts a new Gen.
 * The original wait stays, so the Working timer keeps the send time.
 */
/** Freezes the thought clock the first time this pass leaves its think block. */
fun MessageNode.stampThinkingDuration(nowMs: Long = System.currentTimeMillis()) {
    if (thinkingMs > 0L) return
    val started = bubbleGenerateStartedAtMs
    if (started <= 0L) return
    thinkingMs = (nowMs - started).coerceAtLeast(1L)
}

fun MessageNode.pauseGenerationClock() {
    bubbleGenerateStartedAtMs = 0L
    bubbleReadStartedAtMs = 0L
    bubbleReadEndedAtMs = 0L
    bubbleTokensSent = 0
    latencyMs = 0L
    tokensPerSec = 0f
    loadDurationMs = 0L
    apiTimings = false
    prefillMs = 0L
    promptTokens = 0
    completionTokens = 0
    bubbleHadLoad = false
}
