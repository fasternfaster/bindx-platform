package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineMarkdownLinkTest {
    @Test
    fun markdownLinkBecomesTappableUrlWithItsTextOnly() {
        val s = MathSymbolFormatter.parseInlineMarkdownWithMath("See [the docs](https://example.org/a_b) now", Color.White)
        assertEquals("See the docs now", s.text)
        val links = s.getLinkAnnotations(0, s.length)
        assertEquals(1, links.size)
        assertEquals("https://example.org/a_b", (links[0].item as LinkAnnotation.Url).url)
        assertEquals("the docs", s.text.substring(links[0].start, links[0].end))
    }

    @Test
    fun bracketsWithoutUrlStayPlainText() {
        val s = MathSymbolFormatter.parseInlineMarkdownWithMath("Pick [x] then (y)", Color.White)
        assertEquals("Pick [x] then (y)", s.text)
        assertEquals(0, s.getLinkAnnotations(0, s.length).size)
    }

    @Test
    fun underlineMacroAndTagsPreserveFormattingAndSubSupShifts() {
        val underlined = MathSymbolFormatter.parseInlineMarkdownWithMath(
            "Check \\underline{x_{12}} and \$\\underline{\\alpha + 1}\$ and <u>note</u>",
            Color.White,
        )
        assertEquals("Check x₁₂ and α + 1 and note", underlined.text)
        val spans = underlined.spanStyles
            .filter { it.item.textDecoration == TextDecoration.Underline }
            .map { underlined.text.substring(it.start, it.end) }
        assertTrue(spans.contains("x₁₂"))
        assertTrue(spans.contains("α + 1"))
        assertTrue(spans.contains("note"))

        val subSup = MathSymbolFormatter.parseInlineMarkdownWithMath("min<sub>int</sub> + x<sup>2</sup>", Color.White)
        assertEquals("minint + x2", subSup.text)
        assertTrue(subSup.spanStyles.any { it.item.baselineShift == BaselineShift.Subscript })
        assertTrue(subSup.spanStyles.any { it.item.baselineShift == BaselineShift.Superscript })
    }
}
