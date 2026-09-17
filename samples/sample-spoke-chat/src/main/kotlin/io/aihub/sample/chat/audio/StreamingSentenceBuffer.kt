package io.aihub.sample.chat.audio

/**
 * Accumulates streaming LLM tokens and emits completed sentences.
 * Operates on display text (markdown OK). Callers sanitize only on the synth path.
 */
class StreamingSentenceBuffer {
    private val buf = StringBuilder()

    /** `.!?` followed by whitespace — does not split `3.14` or `Dr.X`. */
    private val boundary = Regex("(?<=[.!?])\\s+")

    fun reset() {
        buf.setLength(0)
    }

    fun pending(): String = buf.toString()

    /**
     * Append a visible-text delta and return any newly completed sentences
     * (punctuation included, surrounding whitespace trimmed).
     */
    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buf.append(delta)
        return drainCompleted()
    }

    fun drainCompleted(): List<String> {
        val text = buf.toString()
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var last = 0
        for (m in boundary.findAll(text)) {
            val sentence = text.substring(last, m.range.first).trim()
            if (sentence.isNotBlank()) out.add(sentence)
            last = m.range.last + 1
        }
        if (last > 0) {
            val rest = text.substring(last).trimStart()
            buf.setLength(0)
            buf.append(rest)
        }
        return out
    }

    /** Remaining tail (last sentence with no trailing boundary). */
    fun flush(): String {
        val tail = buf.toString().trim()
        buf.setLength(0)
        return tail
    }
}
