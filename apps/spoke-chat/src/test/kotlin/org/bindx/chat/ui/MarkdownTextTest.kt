package org.bindx.chat.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.bindx.chat.ui.components.getHeaderStyle
import org.bindx.chat.ui.components.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextTest {
    @Test
    fun parseMarkdownBlocksParsesHeadingsCorrectly() {
        val markdown =
            """
            # Header 1
            ## Header 2
            ### Header 3
            Some paragraph text
            """.trimIndent()

        val blocks = parseMarkdownBlocks(markdown)
        assertEquals(4, blocks.size)

        val h1 = blocks[0] as MarkdownBlock.Header
        assertEquals(1, h1.level)
        assertEquals("Header 1", h1.text)

        val h2 = blocks[1] as MarkdownBlock.Header
        assertEquals(2, h2.level)
        assertEquals("Header 2", h2.text)

        val h3 = blocks[2] as MarkdownBlock.Header
        assertEquals(3, h3.level)
        assertEquals("Header 3", h3.text)

        val p = blocks[3] as MarkdownBlock.Paragraph
        assertEquals("Some paragraph text", p.text)
    }

    @Test
    fun getHeaderStyleReturnsOnSurfaceForH3AndH1() {
        val testOnSurface = Color(0xFFE6E1E5)

        val (h1Size, h1Color) = getHeaderStyle(1, testOnSurface)
        assertEquals(19.sp, h1Size)
        assertEquals(testOnSurface, h1Color)

        val (h2Size, h2Color) = getHeaderStyle(2, testOnSurface)
        assertEquals(16.sp, h2Size)
        assertEquals(Color(0xFF80D8FF), h2Color)

        val (h3Size, h3Color) = getHeaderStyle(3, testOnSurface)
        assertEquals(14.5.sp, h3Size)
        assertEquals(testOnSurface, h3Color)

        val (h4Size, h4Color) = getHeaderStyle(4, testOnSurface)
        assertEquals(14.5.sp, h4Size)
        assertEquals(testOnSurface, h4Color)
    }

    @Test
    fun getHeaderStyleFallsBackToLightContrastWhenOnSurfaceUnspecified() {
        val (h3Size, h3Color) = getHeaderStyle(3, Color.Unspecified)
        assertEquals(14.5.sp, h3Size)
        assertEquals(Color(0xFFECEFF1), h3Color)
    }

    @Test
    fun parseMarkdownBlocksParsesTable() {
        val blocks = parseMarkdownBlocks("| A | B |\n|:--- |:--- |\n| 1 | **x** |\n| 2 | y |\nafter")
        val t = blocks[0] as MarkdownBlock.Table
        assertEquals(listOf("A", "B"), t.header)
        assertEquals(listOf(listOf("1", "**x**"), listOf("2", "y")), t.rows)
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
    }

    @Test
    fun formatSymbolsUnwrapsBracesAndSubscripts() {
        assertEquals("eⁱπ", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("e^{i\\pi}", math = true))
        assertEquals("H₂O", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("H_2O", math = true))
        assertEquals("snake_case", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("snake_case"))
    }

    @Test
    fun inlineMathInsideBoldHasNoDollarSigns() {
        val s = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("**\$5.3\$** and **\$\\times 10\$:**", Color.White)
        assertEquals("5.3 and × 10:", s.text)
    }
}

