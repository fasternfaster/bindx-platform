package org.bindx.runtime.engine

/**
 * Vocabulary counts for one engine turn (ENG-01.4).
 * [promptTokens] were read this turn. [completionTokens] were decoded this turn.
 * [contextTokens] occupy the session. [prefillMs] is the time spent reading the prompt.
 */
data class EngineTurnCounts(
    val promptTokens: Int,
    val completionTokens: Int,
    val contextTokens: Int,
    val prefillMs: Long,
)

/**
 * Publishes a context count when it changes. Rapid changes are coalesced so the
 * longest gap while the count is moving is [intervalMs]. A slow change still publishes
 * on that change. The first count of a turn publishes immediately.
 */
class ContextTokenBeat(
    private val intervalMs: Long = 150L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var lastEmitMs = 0L
    private var lastEmitted: Int? = null

    fun reset() {
        lastEmitMs = 0L
        lastEmitted = null
    }

    /** The count to publish, or null when this change is inside the interval or unchanged. */
    fun observe(contextTokens: Int): Int? {
        if (contextTokens == lastEmitted) return null
        val now = nowMs()
        if (lastEmitMs != 0L && now - lastEmitMs < intervalMs) return null
        lastEmitMs = now
        lastEmitted = contextTokens
        return contextTokens
    }
}
