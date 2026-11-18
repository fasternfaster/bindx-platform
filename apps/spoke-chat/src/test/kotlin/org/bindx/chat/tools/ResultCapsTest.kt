package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultCapsTest {
    @Test
    fun theShippedCapsAreTheCeiling() {
        assertEquals(WorkspaceTools.READ_CAP, WebTools.RESULT_CAP)
        assertEquals(WorkspaceTools.READ_CAP, CodeLimits.OUTPUT_CAP)
        listOf(0, SpokeTools.SMALL_CONTEXT, 32_768, 131_072, 2_000_000).forEach { window ->
            val caps = ResultCaps.forWindow(window)
            assertEquals(WorkspaceTools.READ_CAP, caps.textChars)
            assertEquals(WebTools.PAGE_CAP, caps.pageChars)
            assertEquals(WorkspaceTools.SEARCH_HITS, caps.searchHits)
            assertEquals(WebTools.MAX_RESULTS, caps.webSnippets)
        }
    }

    @Test
    fun aSmallerWindowShortensEachCapAndStaysInsideTheWindow() {
        val half = ResultCaps.forWindow(8_192)
        assertEquals(6_000, half.textChars)
        assertEquals(2_000, half.pageChars)
        assertEquals(4, half.searchHits)
        assertEquals(2, half.webSnippets)
        assertTrue(half.textChars < 8_192 * ResultCaps.CHARS_PER_TOKEN)
        assertTrue(half.pageChars * 3 <= half.textChars)

        val quarter = ResultCaps.forWindow(4_096)
        assertEquals(3_000, quarter.textChars)
        assertEquals(1_000, quarter.pageChars)
        assertEquals(2, quarter.searchHits)
        assertEquals(1, quarter.webSnippets)

        val tiny = ResultCaps.forWindow(512)
        assertEquals(375, tiny.textChars)
        assertEquals(125, tiny.pageChars)
        assertEquals(1, tiny.searchHits)
        assertEquals(1, tiny.webSnippets)
        assertTrue(tiny.textChars < 512 * ResultCaps.CHARS_PER_TOKEN)
    }

    @Test
    fun aCodeJobKeepsAShortCapAndCannotExceedTheShippedCap() {
        assertEquals(10, ResultCaps.clampText(10))
        assertEquals(CodeLimits.OUTPUT_CAP, ResultCaps.clampText(0))
        assertEquals(CodeLimits.OUTPUT_CAP, ResultCaps.clampText(CodeLimits.OUTPUT_CAP + 1))
    }
}
