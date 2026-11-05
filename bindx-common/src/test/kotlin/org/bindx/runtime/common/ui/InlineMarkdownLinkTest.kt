package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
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
}
