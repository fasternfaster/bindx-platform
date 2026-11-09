package org.bindx.chat.audio

/**
 * Speak-along for one reply that is still generating.
 * Completed sentences are ready to synthesize. The open sentence stays buffered
 * until a boundary arrives or the turn ends, so a partial word is not spoken twice.
 */
class LiveReplySpeak {
    private val buffer = StreamingSentenceBuffer()

    var nodeId: String? = null
        private set

    fun isArmed(id: String): Boolean = nodeId == id

    /** Characters of this reply not yet returned as a sentence. */
    fun pendingCharCount(): Int = buffer.pendingCharCount()

    /** Start following [nodeId] from [textSoFar]. Returns sentences ready to speak now. */
    @Synchronized
    fun arm(nodeId: String, textSoFar: String): List<String> {
        this.nodeId = nodeId
        buffer.reset()
        return buffer.append(textSoFar)
    }

    /**
     * New answer text for the armed reply.
     * Null when [nodeId] is not the reply being followed. An empty list means the delta
     * extended the open sentence and nothing is ready to speak yet.
     */
    @Synchronized
    fun onDelta(nodeId: String, delta: String): List<String>? {
        if (this.nodeId != nodeId) return null
        return buffer.append(delta)
    }

    /**
     * Stop following [nodeId]. [tail] is the unfinished sentence, spoken once at the end.
     * Null when [nodeId] was not the armed reply.
     */
    @Synchronized
    fun finish(nodeId: String): Close? {
        if (this.nodeId != nodeId) return null
        this.nodeId = null
        return Close(buffer.flush())
    }

    data class Close(val tail: String)
}
