package org.bindx.chat.data

/**
 * Gauge and Inspector numbers taken from the runtime.
 * A missing runtime count is not replaced with text length or a Lane 2 piece count.
 */
object VocabCounts {
    fun enginePublished(sawContext: Boolean, contextTokens: Int, prefillMs: Long): Boolean =
        sawContext || contextTokens > 0 || prefillMs > 0L

    fun gauge(runtimeContextTokens: Int?): Int = runtimeContextTokens?.coerceAtLeast(0) ?: 0

    fun completionTokens(enginePublished: Boolean, vocabulary: Int, pieces: Int): Int =
        if (enginePublished) vocabulary.coerceAtLeast(0) else pieces.coerceAtLeast(0)

    fun promptTokens(enginePublished: Boolean, vocabulary: Int, textLength: Int): Int =
        if (enginePublished) {
            vocabulary.coerceAtLeast(0)
        } else {
            (textLength / 4).coerceAtLeast(1)
        }

    /**
     * Numerator for the running tok/s line.
     * Pieces keep the rate on screen. A larger vocabulary delta replaces them.
     * A context event that is still at the prefill baseline does not clear the pieces.
     */
    fun liveRateTokens(pieces: Int, contextGenerated: Int): Int =
        maxOf(pieces.coerceAtLeast(0), contextGenerated.coerceAtLeast(0))
}
