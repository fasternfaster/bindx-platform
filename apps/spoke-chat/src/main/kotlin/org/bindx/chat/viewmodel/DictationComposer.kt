package org.bindx.chat.viewmodel

/**
 * Where a dictation transcript goes in the composer.
 *
 * For batch STT (Sprint 22 Task 15): nothing is written into the field while recording or transcribing;
 * when the final transcript arrives it is inserted at the caret, or replaces the selected text.
 *
 * For streaming STT (Sprint 24 Task 6): live partials are continuously streamed into the composer starting
 * from the anchor point captured at the beginning of dictation, replacing previous partials in place.
 * When the final transcript arrives, it cleanly finalizes at the anchor.
 */
object DictationComposer {
    /** The composer after an insert: its text and where the caret goes (just after the inserted words). */
    data class Inserted(val text: String, val cursor: Int)

    /**
     * Anchor captured when dictation starts. Live partials replace [dictated] between [prefix] and
     * [suffix]. Characters the user types outside that span stay in the prefix or the suffix.
     * [heldText] is the composer's own text when the user edits inside the spoken words, so a later
     * copy of those same words is not inserted again.
     */
    data class Anchor(
        val prefix: String,
        val suffix: String,
        val leadSpace: String,
        val trailSpace: String,
        val dictated: String = "",
        val heldText: String? = null,
        val heldCursor: Int = 0,
    ) {
        fun apply(transcript: String): Inserted? {
            val words = transcript.trim()
            if (words.isEmpty()) return null
            val kept = heldText
            if (kept != null) {
                val cursor = heldCursor.coerceIn(0, kept.length)
                if (dictated.isEmpty() || words == dictated || !words.startsWith(dictated)) {
                    return Inserted(kept, cursor)
                }
                val extra = words.substring(dictated.length).trim()
                if (extra.isEmpty()) return Inserted(kept, cursor)
                return insert(kept, cursor, cursor, extra)
            }
            val piece = leadSpace + words + trailSpace
            return Inserted(prefix + piece + suffix, prefix.length + piece.length)
        }

        /** Remember the transcript just written, so a later keystroke can find that span. */
        fun advanced(transcript: String, inserted: Inserted): Anchor {
            val words = transcript.trim()
            if (words.isEmpty()) return this
            if (heldText != null) {
                return if (dictated.isNotEmpty() && words.startsWith(dictated) && words != dictated) {
                    copy(dictated = words, heldText = inserted.text, heldCursor = inserted.cursor)
                } else {
                    this
                }
            }
            return copy(dictated = words)
        }

        /**
         * The user changed the composer while this anchor was live.
         * Typing before or after the spoken words keeps those words as the span that the next
         * partial replaces. Typing inside them keeps the user's text.
         */
        fun afterUserEdit(newText: String, selectionStart: Int, selectionEnd: Int): Anchor {
            val words = dictated.trim()
            if (words.isEmpty()) return createAnchor(newText, selectionStart, selectionEnd)
            val idx = indexOfSpan(newText, words, spanPrefer())
            if (idx < 0) {
                return copy(
                    dictated = words,
                    heldText = newText,
                    heldCursor = maxOf(selectionStart, selectionEnd).coerceIn(0, newText.length),
                )
            }
            var newPrefix = newText.substring(0, idx)
            var newSuffix = newText.substring(idx + words.length)
            if (leadSpace.isNotEmpty() && newPrefix.endsWith(leadSpace)) {
                newPrefix = newPrefix.dropLast(leadSpace.length)
            }
            if (trailSpace.isNotEmpty() && newSuffix.startsWith(trailSpace)) {
                newSuffix = newSuffix.drop(trailSpace.length)
            }
            val lead = if (newPrefix.isNotEmpty() && !newPrefix.last().isWhitespace()) " " else ""
            val trail = if (
                newSuffix.isNotEmpty() &&
                !newSuffix.first().isWhitespace() &&
                newSuffix.first() !in NO_SPACE_BEFORE
            ) {
                " "
            } else {
                ""
            }
            return copy(
                prefix = newPrefix,
                suffix = newSuffix,
                leadSpace = lead,
                trailSpace = trail,
                dictated = words,
                heldText = null,
                heldCursor = 0,
            )
        }

        private fun spanPrefer(): Int {
            if (heldText != null) return heldCursor
            return prefix.length + leadSpace.length
        }
    }

    private fun indexOfSpan(text: String, words: String, preferAt: Int): Int {
        var idx = text.indexOf(words)
        var best = -1
        var bestDist = Int.MAX_VALUE
        while (idx >= 0) {
            val dist = kotlin.math.abs(idx - preferAt)
            if (dist < bestDist) {
                best = idx
                bestDist = dist
            }
            idx = text.indexOf(words, idx + 1)
        }
        return best
    }

    /** No space is added between the transcript and a following character in this set. */
    private const val NO_SPACE_BEFORE = ".,;:!?)]}'\""

    /**
     * Create an [Anchor] from current composer text and selection before dictation begins.
     */
    fun createAnchor(text: String, selectionStart: Int, selectionEnd: Int): Anchor {
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val before = text.substring(0, start)
        val after = text.substring(end)
        val lead = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        val trail = if (after.isNotEmpty() && !after.first().isWhitespace() && after.first() !in NO_SPACE_BEFORE) {
            " "
        } else {
            ""
        }
        return Anchor(
            prefix = before,
            suffix = after,
            leadSpace = lead,
            trailSpace = trail,
        )
    }

    /**
     * [transcript] (trimmed) put into [text] over the selection [selectionStart]..[selectionEnd] (equal for a
     * caret; either order). Null when the transcript is blank: the composer is left alone.
     */
    fun insert(text: String, selectionStart: Int, selectionEnd: Int, transcript: String): Inserted? {
        val words = transcript.trim()
        if (words.isEmpty()) return null
        val anchor = createAnchor(text, selectionStart, selectionEnd)
        return anchor.apply(words)
    }
}
