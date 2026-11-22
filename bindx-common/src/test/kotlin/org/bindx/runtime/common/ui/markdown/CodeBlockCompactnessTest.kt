package org.bindx.runtime.common.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockCompactnessTest {
    @Test
    fun countCodeLinesHandlesEmptySingleAndMultiLineStrings() {
        assertEquals(0, countCodeLines(""))
        assertEquals(1, countCodeLines("val x = 1"))
        assertEquals(3, countCodeLines("a\nb\nc"))
    }

    @Test
    fun isLongCodeBlockRespectsDefaultThreshold() {
        val atThreshold = (1..COMPACT_CODE_LINE_THRESHOLD).joinToString("\n") { "line $it" }
        val overThreshold = (1..(COMPACT_CODE_LINE_THRESHOLD + 1)).joinToString("\n") { "line $it" }

        assertFalse(isLongCodeBlock(atThreshold))
        assertTrue(isLongCodeBlock(overThreshold))
    }

    @Test
    fun resolvePinchExpandedTogglesPastThresholdsAndIgnoresSmallJitter() {
        assertFalse(resolvePinchExpanded(currentExpanded = false, cumulativeZoom = 1.05f))
        assertTrue(resolvePinchExpanded(currentExpanded = false, cumulativeZoom = PINCH_EXPAND_THRESHOLD))
        assertTrue(resolvePinchExpanded(currentExpanded = true, cumulativeZoom = 0.95f))
        assertFalse(resolvePinchExpanded(currentExpanded = true, cumulativeZoom = PINCH_COLLAPSE_THRESHOLD))
    }

    @Test
    fun splitAnnotatedCodeChunksSplitsLongTextAndPreservesSpans() {
        val short = buildAnnotatedString { append((1..CODE_CHUNK_LINES).joinToString("\n") { "line $it" }) }
        val shortChunks = splitAnnotatedCodeChunks(short)
        assertEquals(1, shortChunks.size)
        assertEquals(short.text, shortChunks[0].text)

        val long = buildAnnotatedString {
            for (i in 1..95) {
                if (i > 1) append('\n')
                withStyle(SpanStyle(color = if (i % 2 == 0) Color.Cyan else Color.White)) {
                    append("line $i")
                }
            }
        }
        val chunks = splitAnnotatedCodeChunks(long)
        assertEquals(3, chunks.size)
        assertEquals(40, countCodeLines(chunks[0].text))
        assertEquals(40, countCodeLines(chunks[1].text))
        assertEquals(15, countCodeLines(chunks[2].text))
        assertEquals(long.text, chunks.joinToString("\n") { it.text })
        assertTrue(chunks.all { it.spanStyles.isNotEmpty() })
    }
}
