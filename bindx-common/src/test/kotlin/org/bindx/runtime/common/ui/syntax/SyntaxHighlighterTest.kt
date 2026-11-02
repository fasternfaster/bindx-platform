package org.bindx.runtime.common.ui.syntax

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxHighlighterTest {
    @Test
    fun highlightKotlinKeepsSourceText() {
        val code = "fun main() { println(\"hi\") }"
        val result = SyntaxHighlighter.highlight(code, "kotlin")
        assertEquals(code, result.text)
    }

    @Test
    fun highlightUnknownLanguageStillReturnsText() {
        val code = "x = 1"
        val result = SyntaxHighlighter.highlight(code, "unknown-lang")
        assertEquals(code, result.text)
    }

    @Test
    fun kwPatMatchesWholeWordsOnly() {
        val re = SyntaxHighlightCore.kwPat(listOf("fun", "val"))
        assertTrue(re.containsMatchIn("fun main"))
        assertEquals(false, re.containsMatchIn("funny"))
    }
}
