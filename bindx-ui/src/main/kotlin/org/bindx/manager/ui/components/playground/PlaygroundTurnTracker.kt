package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.stats.TurnPhaseMarks
import org.bindx.runtime.common.stats.TurnPhases

/**
 * Follows one Playground turn through the same load, read, generate phases Spoke Chat shows. Feed it the
 * runtime's status, prefill and token events; it keeps the [marks] the live timers read and the prompt
 * read the user's bubble shows as soon as the read ends.
 */
class PlaygroundTurnTracker(startMs: Long) {
    var marks: TurnPhaseMarks = TurnPhases.begin(startMs)
        private set

    private var promptTokens = 0
    private var readMs = 0L

    val phase: TurnPhase get() = TurnPhases.phase(marks)

    /** True when the marks changed, so the caller has something new to show. */
    fun onStatus(statusCode: Int, nowMs: Long): Boolean = update(TurnPhases.onStatus(marks, statusCode, nowMs))

    fun onFirstToken(nowMs: Long): Boolean = update(TurnPhases.onFirstToken(marks, nowMs))

    /** The runtime's routing answer. Until it arrives the turn shows neither Load nor Read. */
    fun onRouted(nowMs: Long): Boolean = update(TurnPhases.onRouted(marks, nowMs))

    /**
     * The engine finished reading. The prompt token count is the engine's; the time is the Read the live
     * clock showed up to now, so the finished figure is the one that was on screen.
     */
    fun onPrefill(promptTokens: Int, nowMs: Long): Boolean {
        val changed = update(TurnPhases.onPrefill(marks, nowMs))
        this.promptTokens = promptTokens.coerceAtLeast(0)
        this.readMs = TurnPhases.measuredReadMs(marks)
        return changed
    }

    /** The read published so far, null until the engine reports one. */
    fun readSoFar(): TurnMetrics? = if (promptTokens > 0 || readMs > 0L) TurnMetrics(promptTokens = promptTokens, readMs = readMs) else null

    private fun update(next: TurnPhaseMarks): Boolean {
        if (next == marks) return false
        marks = next
        return true
    }
}

/** Copies the tracker's marks and read onto the reply at [index], once per change rather than once per token. */
fun MutableList<PlaygroundChatMessage>.applyTurnClock(index: Int, tracker: PlaygroundTurnTracker) {
    if (index !in indices) return
    val current = this[index]
    val read = tracker.readSoFar()
    if (current.phaseMarks == tracker.marks && (read == null || current.metrics == read)) return
    this[index] = current.copy(phaseMarks = tracker.marks, metrics = read ?: current.metrics)
}
