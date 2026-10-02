package org.bindx.runtime.common

/**
 * Turns a LiteRT thought-channel delta into the `<think>` stream Spoke and Inspector already read.
 * Answer text is copied through. An empty thought channel adds no tags.
 */
class ThoughtChannelEncoder {
    private var open = false

    fun onChunk(thought: String?, answer: String?): String {
        val out = StringBuilder()
        if (!thought.isNullOrEmpty()) {
            if (!open) {
                out.append("<think>\n")
                open = true
            }
            out.append(thought)
        }
        if (!answer.isNullOrEmpty()) {
            if (open) {
                out.append("\n</think>\n")
                open = false
            }
            out.append(answer)
        }
        return out.toString()
    }

    /** Closes a thought that ended without an answer chunk. */
    fun finish(): String {
        if (!open) return ""
        open = false
        return "\n</think>\n"
    }
}
