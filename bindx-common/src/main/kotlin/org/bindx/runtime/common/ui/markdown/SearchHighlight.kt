package org.bindx.runtime.common.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle

val DefaultSearchMatchBackground = Color(0x4DFFB74D)
val DefaultSearchSectionHighlight = Color(0x1FFFB74D)

/**
 * Highlights all case-insensitive occurrences of a search query inside an [AnnotatedString]
 * while preserving existing spans and annotations.
 */
object SearchHighlight {
    fun highlight(
        annotated: AnnotatedString,
        query: String,
        background: Color = DefaultSearchMatchBackground,
    ): AnnotatedString {
        val needle = query.trim()
        if (needle.isEmpty() || annotated.isEmpty()) return annotated
        val raw = annotated.text
        var idx = raw.indexOf(needle, startIndex = 0, ignoreCase = true)
        if (idx < 0) return annotated
        val builder = AnnotatedString.Builder(annotated)
        while (idx >= 0) {
            val end = idx + needle.length
            builder.addStyle(SpanStyle(background = background), idx, end)
            idx = raw.indexOf(needle, startIndex = end, ignoreCase = true)
        }
        return builder.toAnnotatedString()
    }

    fun firstMatchIndex(text: String, query: String): Int {
        val needle = query.trim()
        if (needle.isEmpty() || text.isEmpty()) return -1
        return text.indexOf(needle, ignoreCase = true)
    }
}
