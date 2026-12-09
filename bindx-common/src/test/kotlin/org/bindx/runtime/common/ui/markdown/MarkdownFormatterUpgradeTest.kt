package org.bindx.runtime.common.ui.markdown

import org.bindx.runtime.common.ui.html.HtmlPreviewSandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownFormatterUpgradeTest {
    @Test
    fun `parses blockquotes, horizontal rules, task lists, and nested lists`() {
        val md = """
            > First quote line
            > Second quote line

            ---

            * * *

            - [ ] Todo item
            - [x] Done item
              - [X] Nested done item

            - Top bullet
              - Nested bullet
                - Deep bullet
            1. First ordered
              2. Nested ordered
        """.trimIndent()

        val blocks = MarkdownParser.parseMarkdownBlocks(md)

        val quote = blocks.filterIsInstance<MarkdownBlock.Blockquote>().single()
        assertEquals(listOf("First quote line", "Second quote line"), quote.lines)
        assertEquals(1, quote.depth)

        assertEquals(2, blocks.filterIsInstance<MarkdownBlock.HorizontalRule>().size)

        val tasks = blocks.filterIsInstance<MarkdownBlock.TaskItem>()
        assertEquals(3, tasks.size)
        assertFalse(tasks[0].checked)
        assertEquals("Todo item", tasks[0].text)
        assertTrue(tasks[1].checked)
        assertTrue(tasks[2].checked)
        assertEquals(1, tasks[2].indentLevel)

        val bullets = blocks.filterIsInstance<MarkdownBlock.BulletItem>()
        assertEquals(5, bullets.size)
        assertEquals("•", bullets[0].bullet)
        assertEquals(0, bullets[0].indentLevel)
        assertEquals("◦", bullets[1].bullet)
        assertEquals(1, bullets[1].indentLevel)
        assertEquals("▪", bullets[2].bullet)
        assertEquals(2, bullets[2].indentLevel)
        assertEquals("1.", bullets[3].bullet)
        assertEquals("2.", bullets[4].bullet)
        assertEquals(1, bullets[4].indentLevel)
    }

    @Test
    fun `parses block math and fenced or inline svg blocks`() {
        val md = """
            $$ E = mc^2 $$

            \[
            a^2 + b^2 = c^2
            \]

            ```svg
            <svg viewBox="0 0 10 10"><circle cx="5" cy="5" r="4"/></svg>
            ```

            <svg viewBox="0 0 20 20">
              <rect width="20" height="20"/>
            </svg>
        """.trimIndent()

        val blocks = MarkdownParser.parseMarkdownBlocks(md)
        val mathBlocks = blocks.filterIsInstance<MarkdownBlock.MathBlock>()
        assertEquals(2, mathBlocks.size)
        assertEquals("E = mc^2", mathBlocks[0].formula)
        assertEquals("a^2 + b^2 = c^2", mathBlocks[1].formula)

        val codeBlocks = blocks.filterIsInstance<MarkdownBlock.CodeBlock>()
        assertEquals(2, codeBlocks.size)
        assertTrue(MarkdownParser.isSvgLanguage(codeBlocks[0].language))
        assertTrue(MarkdownParser.isHtmlLanguage(codeBlocks[0].language))
        assertTrue(codeBlocks[0].isClosed)
        assertTrue(MarkdownParser.isSvgLanguage(codeBlocks[1].language))
        assertTrue(codeBlocks[1].isClosed)
    }

    @Test
    fun `incremental streaming parser reuses stable prefix and matches full parse`() {
        val full = """
            # Title

            First paragraph.

            ```kotlin
            val a = 1
            val b = 2
            ```

            Trailing paragraph still streaming
        """.trimIndent()

        var state = IncrementalParseState()
        val holder = IncrementalMarkdownStateHolder()
        val stepSize = 15
        var pos = stepSize
        while (pos < full.length) {
            val chunk = full.substring(0, pos)
            state = IncrementalMarkdownParser.update(state, chunk)
            holder.update(chunk)
            pos += stepSize
        }
        state = IncrementalMarkdownParser.update(state, full)
        val holderBlocks = holder.update(full)

        assertTrue(state.stablePrefixLength > 0)
        assertTrue(state.stableBlocks.isNotEmpty())
        val expected = MarkdownParser.parseMarkdownBlocks(full)
        assertEquals(expected, state.blocks)
        assertEquals(expected, holderBlocks)
    }

    @Test
    fun `incremental parser does not split inside open code fence or math block`() {
        val streaming = """
            Intro paragraph.

            ```python
            def foo():

                return 1
        """.trimIndent()

        val split = IncrementalMarkdownParser.findLastSafeSplitIndex(streaming)
        // Safe split must be right after "Intro paragraph.\n\n", NOT inside the open code fence.
        val prefix = streaming.substring(0, split)
        assertTrue(prefix.contains("Intro paragraph."))
        assertFalse(prefix.contains("def foo"))
    }

    @Test
    fun `table sorting and clipboard formatting`() {
        val header = listOf("Item", "Price", "Share")
        val rows = listOf(
            listOf("Beta", "$1,200.50", "25%"),
            listOf("alpha", "$95.00", "5%"),
            listOf("Gamma", "$300", "70%"),
        )

        var sort = nextTableSortState(TableSortState(), 1)
        assertEquals(1, sort.columnIndex)
        assertEquals(TableSortDirection.ASC, sort.direction)
        val asc = sortTableRows(rows, sort)
        assertEquals(listOf("alpha", "Gamma", "Beta"), asc.map { it[0] })

        sort = nextTableSortState(sort, 1)
        assertEquals(TableSortDirection.DESC, sort.direction)
        val desc = sortTableRows(rows, sort)
        assertEquals(listOf("Beta", "Gamma", "alpha"), desc.map { it[0] })

        sort = nextTableSortState(sort, 1)
        assertNull(sort.columnIndex)
        assertEquals(TableSortDirection.NONE, sort.direction)
        assertEquals(rows, sortTableRows(rows, sort))

        val alphaAsc = sortTableRows(rows, TableSortState(0, TableSortDirection.ASC))
        assertEquals(listOf("alpha", "Beta", "Gamma"), alphaAsc.map { it[0] })

        val clip = formatTableForClipboard(header, alphaAsc)
        assertTrue(clip.startsWith("| Item | Price | Share |"))
        assertTrue(clip.contains("| --- | --- | --- |"))
        assertTrue(clip.contains("| alpha | $95.00 | 5% |"))
    }

    @Test
    fun `html preview sandbox includes responsive svg styling`() {
        val doc = HtmlPreviewSandbox.buildPreviewDocument("<svg viewBox=\"0 0 10 10\"></svg>")
        assertTrue(doc.contains("svg{max-width:100%;height:auto;display:block;}"))
    }
}
