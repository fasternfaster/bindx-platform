package org.bindx.runtime.common.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHighlightTest {
    @Test
    fun highlightsAllCaseInsensitiveMatchesAndPreservesExistingSpans() {
        val input = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append("Alpha")
            }
            append(" beta alpha")
        }
        val bg = Color(0x4DFFB74D)
        val result = SearchHighlight.highlight(input, "ALPHA", bg)

        assertEquals(input.text, result.text)
        assertTrue(result.spanStyles.any { it.start == 0 && it.end == 5 && it.item.fontWeight == FontWeight.Bold })
        val bgSpans = result.spanStyles.filter { it.item.background == bg }
        assertEquals(2, bgSpans.size)
        assertEquals(0, bgSpans[0].start)
        assertEquals(5, bgSpans[0].end)
        assertEquals(11, bgSpans[1].start)
        assertEquals(16, bgSpans[1].end)
    }

    @Test
    fun blankOrMissingQueryLeavesAnnotatedStringUnchanged() {
        val input = AnnotatedString("Hello world")
        assertEquals(input, SearchHighlight.highlight(input, "   "))
        assertEquals(input, SearchHighlight.highlight(input, "missing"))
        assertEquals(-1, SearchHighlight.firstMatchIndex(input.text, "   "))
        assertEquals(6, SearchHighlight.firstMatchIndex(input.text, "WORLD"))
    }
}
