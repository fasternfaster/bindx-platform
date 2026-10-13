package org.bindx.chat.data

/**
 * Throttles live context-token gauge publishes during streaming (SPOKE-11.2).
 *
 * Call [consider] on each stream/display refresh with an estimate (typically
 * [ConversationTree.calculateActiveTokens]); call [snap] at turn end (or session
 * switch) to force the authoritative value through immediately.
 */
class LiveContextTokenThrottle(
    private val minIntervalMs: Long = 150L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var lastEmitMs: Long? = null

    var published: Int = 0
        private set

    /**
     * Offer a streaming estimate. Returns true when [published] changed and the
     * UI should recompose. Intermediate offers inside [minIntervalMs] are dropped;
     * the next offer after the window publishes the latest estimate.
     */
    fun consider(estimate: Int): Boolean {
        val now = clockMs()
        val last = lastEmitMs
        if (last != null && now - last < minIntervalMs) {
            return false
        }
        if (estimate == published && last != null) {
            return false
        }
        lastEmitMs = now
        published = estimate
        return true
    }

    /** Force-publish an authoritative count (turn complete, session load, stop). */
    fun snap(authoritative: Int): Boolean {
        lastEmitMs = clockMs()
        if (published == authoritative) {
            return false
        }
        published = authoritative
        return true
    }

    fun reset(initial: Int = 0) {
        published = initial
        lastEmitMs = null
    }
}
