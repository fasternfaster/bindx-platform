package org.bindx.runtime.common

/**
 * The answer-only view of the engine's `<think>` stream (see [ThoughtChannelEncoder] and the llama.cpp
 * ThoughtStandardizer) for a turn with thinking off (thought budget 0). Sprint 22 Task 15.
 *
 * Thought blocks (`<think>...</think>`, `<thinking>...</thinking>`), with their text, are dropped. A closing
 * tag with no opener is a thought marker that leaked (the tail of a thought the prompt opened); the tag and
 * the newline after it are dropped. Text that might still become a tag is held back until the next piece, so
 * the client never sees half a tag.
 *
 * [finish] flushes the held text. A turn whose only output was thought fails there with
 * [IllegalStateException]: thinking was off, so there is no answer to pass on.
 */
class NonThinkingStream(private val forward: (String) -> Boolean) {
    private val pending = StringBuilder()
    private var inThought = false
    private var dropNewline = false

    /** Characters of thought text dropped. */
    var thoughtChars = 0
        private set

    /** Characters of answer text forwarded. */
    var answerChars = 0
        private set

    /** Non-blank answer characters forwarded. */
    private var answerVisible = 0

    /** Feeds one engine piece. Returns what the forward callback returned (false cancels the turn). */
    fun push(piece: String): Boolean {
        if (piece.isEmpty()) return true
        pending.append(piece)
        return drain(final = false)
    }

    /** Flushes held text. Throws when the turn produced thought and no answer. */
    fun finish(): Boolean {
        val ok = drain(final = true)
        if (inThought) {
            thoughtChars += pending.length
            pending.setLength(0)
        }
        check(!(thoughtChars > 0 && answerVisible == 0)) {
            "The model only produced thought ($thoughtChars chars) although thinking was off, so there is no answer."
        }
        return ok
    }

    private fun drain(final: Boolean): Boolean {
        val out = StringBuilder()
        while (pending.isNotEmpty()) {
            if (dropNewline) {
                if (pending[0] == '\n') pending.deleteCharAt(0)
                dropNewline = false
                continue
            }
            if (inThought) {
                val close = findTag(CLOSES)
                if (close != null) {
                    thoughtChars += close.first
                    pending.delete(0, close.first + close.second.length)
                    inThought = false
                    dropNewline = true
                    continue
                }
                val keep = if (final) 0 else partialTagTail(CLOSES)
                thoughtChars += pending.length - keep
                pending.delete(0, pending.length - keep)
                break
            }
            val open = findTag(OPENS)
            val close = findTag(CLOSES)
            val next = listOfNotNull(open, close).minByOrNull { it.first }
            if (next != null) {
                out.append(pending, 0, next.first)
                pending.delete(0, next.first + next.second.length)
                if (next === open) {
                    inThought = true
                } else {
                    dropNewline = true
                }
                continue
            }
            val keep = if (final) 0 else partialTagTail(OPENS + CLOSES)
            out.append(pending, 0, pending.length - keep)
            pending.delete(0, pending.length - keep)
            break
        }
        if (out.isEmpty()) return true
        val text = out.toString()
        answerChars += text.length
        answerVisible += text.count { !it.isWhitespace() }
        return forward(text)
    }

    /** The earliest whole tag in [pending] from [tags], as (index, tag). */
    private fun findTag(tags: List<String>): Pair<Int, String>? {
        var best: Pair<Int, String>? = null
        for (tag in tags) {
            val at = pending.indexOf(tag)
            if (at >= 0 && (best == null || at < best.first || (at == best.first && tag.length > best.second.length))) {
                best = at to tag
            }
        }
        return best
    }

    /** Length of the longest suffix of [pending] that is a proper prefix of one of [tags]. */
    private fun partialTagTail(tags: List<String>): Int {
        val longest = tags.maxOf { it.length } - 1
        for (len in minOf(longest, pending.length) downTo 1) {
            val tail = pending.substring(pending.length - len)
            if (tags.any { it.length > len && it.startsWith(tail) }) return len
        }
        return 0
    }

    companion object {
        private val OPENS = listOf("<think>", "<thinking>")
        private val CLOSES = listOf("</think>", "</thinking>")

        /** The answer in a whole [raw] reply, as [NonThinkingStream] would forward it. Throws like [finish]. */
        fun answerOf(raw: String): String {
            val out = StringBuilder()
            val stream = NonThinkingStream {
                out.append(it)
                true
            }
            stream.push(raw)
            stream.finish()
            return out.toString()
        }
    }
}
