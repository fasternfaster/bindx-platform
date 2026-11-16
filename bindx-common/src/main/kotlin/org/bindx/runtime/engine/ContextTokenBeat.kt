package org.bindx.runtime.engine

/**
 * Vocabulary counts for one engine turn (ENG-01.4).
 * [promptTokens] were read this turn. [completionTokens] were decoded this turn.
 * [contextTokens] occupy the session. [prefillMs] is the time spent reading the prompt.
 * [finishReason] is [FINISH_STOP] when the model ended the reply (or the user stopped it),
 * [FINISH_LENGTH] when generation ran into the token cap, and [FINISH_TOOL_CALL] when a parsed
 * tool call ended the generation. [toolCallsJson] is the JSON array of those calls, empty otherwise.
 * [media] is what the engine could time apart inside the read, empty when the turn carried no image
 * or the engine reports one read time.
 */
data class EngineTurnCounts(
    val promptTokens: Int,
    val completionTokens: Int,
    val contextTokens: Int,
    val prefillMs: Long,
    val finishReason: String = FINISH_STOP,
    val media: MediaReadCounts = MediaReadCounts.NONE,
    val toolCallsJson: String = "",
) {
    companion object {
        const val FINISH_STOP = "STOP"
        const val FINISH_LENGTH = "LENGTH"
        const val FINISH_TOOL_CALL = "TOOL_CALL"

        /** Maps the native finish code (0 stop, 1 token cap) to a reason. Any other code is a bug and throws. */
        fun finishReasonOf(code: Int): String = when (code) {
            0 -> FINISH_STOP
            1 -> FINISH_LENGTH
            else -> throw IllegalArgumentException("Unknown finish code $code")
        }
    }
}

/**
 * Publishes a context count when it changes. Rapid changes are coalesced so the
 * longest gap while the count is moving is [intervalMs]. A slow change still publishes
 * on that change. The first count of a turn publishes immediately.
 * [forceNext] makes the next count publish whatever the interval says (the first count after the prompt
 * is read), and [finish] publishes the last count of a turn if it was coalesced away.
 */
class ContextTokenBeat(
    private val intervalMs: Long = 150L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var lastEmitMs = 0L
    private var lastEmitted: Int? = null
    private var forced = false

    fun reset() {
        lastEmitMs = 0L
        lastEmitted = null
        forced = false
    }

    /** The next [observe] publishes immediately unless the count is unchanged. */
    fun forceNext() {
        forced = true
    }

    /** The final count of a turn: published unless it is the count that went out last. */
    fun finish(contextTokens: Int): Int? {
        forced = false
        if (contextTokens <= 0 || contextTokens == lastEmitted) return null
        lastEmitMs = nowMs()
        lastEmitted = contextTokens
        return contextTokens
    }

    /** The count to publish, or null when this change is inside the interval or unchanged. */
    fun observe(contextTokens: Int): Int? {
        if (contextTokens == lastEmitted) return null
        val now = nowMs()
        if (!forced && lastEmitMs != 0L && now - lastEmitMs < intervalMs) return null
        forced = false
        lastEmitMs = now
        lastEmitted = contextTokens
        return contextTokens
    }
}

/**
 * Image and audio work inside one prompt read. [preprocessMs] is resize and patchify, [encodeMs] is the vision
 * encoder, [audioEncodeMs] the audio encoder. All are parts of [EngineTurnCounts.prefillMs], never added to it.
 */
data class MediaReadCounts(
    val imageCount: Int = 0,
    val imageTokens: Int = 0,
    val preprocessMs: Long = 0L,
    val encodeMs: Long = 0L,
    val audioTokens: Int = 0,
    val audioEncodeMs: Long = 0L,
) {
    companion object {
        val NONE = MediaReadCounts()
    }
}
