package org.bindx.chat.viewmodel

/**
 * Where a dictation transcript goes in the composer (Sprint 22 Task 15). Nothing is written into the field while
 * recording or transcribing; when the transcript arrives it is inserted at the caret, or replaces the selected
 * text, and the rest of what the user typed stays as it is. A space is added on either side only where the
 * transcript would otherwise touch a word.
 */
object DictationComposer {
    /** The composer after an insert: its text and where the caret goes (just after the inserted words). */
    data class Inserted(val text: String, val cursor: Int)

    /** No space is added between the transcript and a following character in this set. */
    private const val NO_SPACE_BEFORE = ".,;:!?)]}'\""

    /**
     * [transcript] (trimmed) put into [text] over the selection [selectionStart]..[selectionEnd] (equal for a
     * caret; either order). Null when the transcript is blank: the composer is left alone.
     */
    fun insert(text: String, selectionStart: Int, selectionEnd: Int, transcript: String): Inserted? {
        val words = transcript.trim()
        if (words.isEmpty()) return null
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
        val piece = lead + words + trail
        return Inserted(before + piece + after, before.length + piece.length)
    }
}
