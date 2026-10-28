package org.bindx.runtime.engine

/**
 * Session occupancy while a LiteRT turn is decoding.
 * [resident] tokens were already in this conversation. This turn adds its
 * prefill and one step per streamed decode chunk. [ContextTokenBeat] throttles
 * what [onPrefill] and [onDecodeStep] return. This class does not call the engine.
 */
class LiveContextCount(
    resident: Int,
    private val beat: ContextTokenBeat = ContextTokenBeat(),
) {
    private val base = resident.coerceAtLeast(0)
    private var prefill = 0
    private var decoded = 0

    fun occupancy(): Int = base + prefill + decoded

    /** Prompt tokens evaluated this turn. A larger later count replaces a smaller one. */
    fun onPrefill(tokens: Int): Int? = synchronized(this) {
        val count = tokens.coerceAtLeast(0)
        if (count > prefill) prefill = count
        publish()
    }

    /** One streamed decode chunk. Thought text and answer text each count. */
    fun onDecodeStep(): Int? = synchronized(this) {
        decoded++
        publish()
    }

    private fun publish(): Int? {
        val count = occupancy()
        if (count <= 0) return null
        return beat.observe(count)
    }
}
