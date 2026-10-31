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

    /** Anchor captured when dictation starts to allow live streaming partial updates and final replacement. */
    data class Anchor(
        val prefix: String,
        val suffix: String,
        val leadSpace: String,
        val trailSpace: String,
    ) {
        fun apply(transcript: String): Inserted? {
            val words = transcript.trim()
            if (words.isEmpty()) return null
            val piece = leadSpace + words + trailSpace
            return Inserted(prefix + piece + suffix, prefix.length + piece.length)
        }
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
