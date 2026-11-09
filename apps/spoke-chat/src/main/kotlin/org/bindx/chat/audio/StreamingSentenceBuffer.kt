package org.bindx.chat.audio

/**
 * Accumulates streaming LLM tokens and emits completed sentences.
 * Operates on display text (markdown OK). Callers sanitize only on the synth path.
 */
class StreamingSentenceBuffer {
    private val buf = StringBuilder()
    private val pendingChars = java.util.concurrent.atomic.AtomicInteger(0)

    /** Characters held and not yet emitted. Safe to read from the pace reporter. */
    fun pendingCharCount(): Int = pendingChars.get()

    private fun publishPending() {
        pendingChars.set(buf.length)
    }

    /** `.!?` followed by whitespace — does not split `3.14` or `Dr.X`. */
    private val boundary = Regex("(?<=[.!?])\\s+")

    /** True after this utterance has already emitted a piece. Later run-ons wait for [HOLD_WORDS]. */
    private var voiced = false

    fun reset() {
        buf.setLength(0)
        voiced = false
        publishPending()
    }

    fun pending(): String = buf.toString()

    /**
     * Append a visible-text delta and return any newly completed sentences
     * (punctuation included, surrounding whitespace trimmed).
     */
    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buf.append(delta)
        val emitted = drainCompleted()
        publishPending()
        return emitted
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
        val rest = if (last > 0) text.substring(last).trimStart() else text
        val threshold = if (voiced || out.isNotEmpty()) HOLD_WORDS else FIRST_WORDS
        val cut = cutAfterWords(rest, threshold)
        if (out.isNotEmpty()) voiced = true
        if (cut != null) {
            out.add(cut.first)
            voiced = true
            buf.setLength(0)
            buf.append(cut.second)
            return out
        }
        if (last > 0) {
            buf.setLength(0)
            buf.append(rest)
        }
        return out
    }

    /**
     * Cut after [words] complete words when another word has already started.
     * Whitespace only, so `3.14` and `Dr.X` stay one word.
     */
    private fun cutAfterWords(text: String, words: Int): Pair<String, String>? {
        var seen = 0
        var i = 0
        val n = text.length
        var cut = -1
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) break
            while (i < n && !text[i].isWhitespace()) i++
            seen++
            if (seen == words) {
                cut = i
                break
            }
        }
        if (cut < 0) return null
        var j = cut
        while (j < n && text[j].isWhitespace()) j++
        if (j >= n) return null
        val head = text.substring(0, cut).trim()
        if (head.isEmpty()) return null
        return head to text.substring(j)
    }

    /** Remaining tail (last sentence with no trailing boundary). */
    fun flush(): String {
        val tail = buf.toString().trim()
        buf.setLength(0)
        voiced = false
        publishPending()
        return tail
    }

    private companion object {
        // "Pi is 3.14 today." is 4 words and must stay buffered. The first piece leaves once
        // an 8th word has a follower, so a long answer starts speaking before its first period.
        const val FIRST_WORDS = 8

        // After that, keep sentence boundaries. A run-on with no `.!?` still chunks.
        const val HOLD_WORDS = 40
    }
}
