package org.bindx.runtime.common.stats

/** Token numbers shared by Spoke and the Playgrounds. Counts come from the runtime, not from text length. */
object TokenCounts {
    /**
     * Numerator for the running tok/s line.
     * Pieces keep the rate on screen. A larger vocabulary delta (`ContextTokens - baseline`) replaces them.
     * A context event that is still at the prefill baseline does not clear the pieces.
     */
    fun liveRateTokens(pieces: Int, contextGenerated: Int): Int =
        maxOf(pieces.coerceAtLeast(0), contextGenerated.coerceAtLeast(0))
}
