package org.bindx.chat.data

/**
 * The Context Capacity number for one turn, from the first beat to the final count.
 *
 * Until the reply starts, it holds the size the conversation already had, so a cold reload that is still
 * re-reading the history does not draw a smaller number while the engine counts up from zero.
 *
 * From the first beat after the first reply token, it draws the engine's own count: the prompt the engine
 * actually read plus the reply so far. That count can be lower than the previous reply's total, because the
 * re-sent history drops that reply's thinking (phone log 2026-10-27 14:47 ET: the previous turn ended at 1344,
 * this turn's engine prompt was 795). The gauge moves to it when the reply starts, then only grows, and the
 * engine's final total lands on the live count instead of jumping down at the end.
 *
 * [startValue] is the stored context of the last finished reply on the branch this turn continues, or 0.
 */
class LiveContextGauge(startValue: Int) {
    private var shown: Int = startValue.coerceAtLeast(0)
    private var baseline: Int = -1
    private var followsEngine: Boolean = false

    /** Last count the engine reported, or -1. */
    var lastBeat: Int = -1
        private set

    /** What the gauge draws now. */
    val value: Int get() = shown

    /**
     * An engine beat. [generating] is true once the first reply token has arrived; the first beat after that is
     * the count the reply grows from, so the generated-token count is the difference, and from that beat on the
     * gauge draws the engine's count. Before it, the gauge never draws below [startValue].
     * Returns the value to draw.
     */
    fun onBeat(contextTokens: Int, generating: Boolean): Int {
        lastBeat = contextTokens
        if (generating && baseline < 0) baseline = contextTokens
        if (generating && !followsEngine) {
            followsEngine = true
            shown = contextTokens.coerceAtLeast(0)
        } else if (contextTokens > shown) {
            shown = contextTokens
        }
        return shown
    }

    /** Tokens the reply has added since [onBeat] first saw it generating; 0 before that. */
    fun generatedSince(contextTokens: Int): Int = if (baseline < 0) 0 else (contextTokens - baseline).coerceAtLeast(0)

    /**
     * The turn finished with the engine's own total. That total is the truth for the stored node, so it replaces
     * the drawn value, even when it is lower than a live beat. Returns it, or the drawn value when the engine
     * gave none.
     */
    fun onFinal(contextTokens: Int): Int {
        if (contextTokens > 0) shown = contextTokens
        return shown
    }
}
