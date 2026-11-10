package org.bindx.manager.ui.readme

import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.bindx.runtime.common.ui.markdown.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadmeHtmlTest {
    private val repo = "unsloth/Llama-3.2-1B-Instruct"

    @Test
    fun spanStaysInsideTheSentence() {
        val markdown = ReadmeHtml.toMarkdown("""Hello <span style="color:red">world</span> today.""", repo)
        assertEquals("Hello world today.", markdown)
    }

    @Test
    fun plainMarkdownStaysPut() {
        val markdown = "# Title\n\nHello **world**\n\n- item"
        assertEquals(markdown, ReadmeHtml.toMarkdown(markdown, repo))
    }

    @Test
    fun divAndImageBecomeAnImageBlock() {
        val source = """
            <div align="center">
            <img src="./banner.png" alt="Banner" width="300">
            </div>

            The weights follow.
        """.trimIndent()
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        assertFalse(markdown.contains("<div"))
        assertFalse(markdown.contains("<img"))
        val blocks = MarkdownParser.parseMarkdownBlocks(markdown)
        val image = blocks.filterIsInstance<MarkdownBlock.ImageBlock>().single()
        assertEquals("Banner", image.alt)
        assertEquals("https://huggingface.co/$repo/resolve/main/banner.png", image.url)
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("The weights follow") })
    }

    @Test
    fun markdownWrappedHtmlImageKeepsThePicture() {
        val source = """[<img src="https://raw.githubusercontent.com/unslothai/unsloth/main/images/Discord%20button.png" width="200"/>](https://discord.gg/unsloth)"""
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val image = MarkdownParser.parseMarkdownBlocks(markdown).filterIsInstance<MarkdownBlock.ImageBlock>().single()
        assertEquals("Discord button", image.alt)
        assertEquals(
            "https://raw.githubusercontent.com/unslothai/unsloth/main/images/Discord%20button.png",
            image.url,
        )
    }

    @Test
    fun anchorImageAndTextLink() {
        val source = """
            <p align="center">
            <a href="https://example.com/docs"><img alt="Docs badge" src="https://img.shields.io/badge/docs-blue"></a>
            </p>
            See the <a href="https://example.com/guide">guide</a> and <b>notes</b>.
        """.trimIndent()
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val blocks = MarkdownParser.parseMarkdownBlocks(markdown)
        val image = blocks.filterIsInstance<MarkdownBlock.ImageBlock>().single()
        assertEquals("Docs badge", image.alt)
        assertEquals("https://img.shields.io/badge/docs-blue", image.url)
        val prose = blocks.filterIsInstance<MarkdownBlock.Paragraph>().joinToString("\n") { it.text }
        assertTrue(prose.contains("[guide](https://example.com/guide)"))
        assertTrue(prose.contains("**notes**"))
        assertFalse(markdown.contains("<a"))
        assertFalse(markdown.contains("<p"))
    }

    @Test
    fun pictureKeepsTheImgFallback() {
        val source = """
            <picture>
              <source media="(prefers-color-scheme: dark)" srcset="./dark.png">
              <img alt="logo" src="./light.png">
            </picture>
        """.trimIndent()
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val image = MarkdownParser.parseMarkdownBlocks(markdown).filterIsInstance<MarkdownBlock.ImageBlock>().single()
        assertEquals("logo", image.alt)
        assertTrue(image.url.endsWith("/resolve/main/light.png"))
        assertFalse(markdown.contains("dark.png"))
    }

    @Test
    fun htmlTableHeadingsListsAndDetails() {
        val source = """
            <h2>Scores</h2>
            <table>
              <tr><th>Model</th><th>Score</th></tr>
              <tr><td>A</td><td><b>9</b></td></tr>
            </table>
            <ul><li>first</li><li>second</li></ul>
            <details><summary>More</summary><p>Hidden line</p></details>
        """.trimIndent()
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val blocks = MarkdownParser.parseMarkdownBlocks(markdown)
        assertTrue(blocks.any { it is MarkdownBlock.Header && it.level == 2 && it.text.contains("Scores") })
        val table = blocks.filterIsInstance<MarkdownBlock.Table>().single()
        assertEquals(listOf("Model", "Score"), table.header)
        assertEquals(listOf("A", "**9**"), table.rows.single())
        assertTrue(blocks.any { it is MarkdownBlock.BulletItem && it.text == "first" })
        assertTrue(blocks.any { it is MarkdownBlock.BulletItem && it.text == "second" })
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("**More**") })
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("Hidden line") })
    }

    @Test
    fun breakInsideAMarkdownTableDoesNotSplitTheRow() {
        val source = "| A | B |\n| --- | --- |\n| a<br>b | c |"
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val table = MarkdownParser.parseMarkdownBlocks(markdown).filterIsInstance<MarkdownBlock.Table>().single()
        assertEquals(listOf("a b", "c"), table.rows.single())
    }

    @Test
    fun breakOutsideATableSplitsParagraphs() {
        val blocks = MarkdownParser.parseMarkdownBlocks(ReadmeHtml.toMarkdown("alpha<br/>beta", repo))
        assertEquals(listOf("alpha", "beta"), blocks.filterIsInstance<MarkdownBlock.Paragraph>().map { it.text })
    }

    @Test
    fun fencedAndInlineCodeKeepTheirTags() {
        val source = "Use `<div>` here.\n```html\n<div align=\"center\">\n<img src=\"x.png\">\n```\nAfter <em>text</em>."
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        assertTrue(markdown.contains("`<div>`"))
        assertTrue(markdown.contains("<img src=\"x.png\">"))
        assertTrue(markdown.contains("*text*"))
        assertFalse(markdown.contains("<em>"))
    }

    @Test
    fun specialTokensAndCommentsStayLiteral() {
        val source = "Template <|im_start|>user and <s> token.\n<!-- hidden banner -->\nA &amp; B"
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        assertTrue(markdown.contains("<|im_start|>"))
        assertTrue(markdown.contains("<s>"))
        assertFalse(markdown.contains("hidden banner"))
        assertTrue(markdown.contains("A & B"))
        assertFalse(markdown.contains("&amp;"))
    }

    @Test
    fun preBlockBecomesAFence() {
        val source = """<pre><code class="language-python">print(&quot;hi&quot;)</code></pre>"""
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        assertTrue(markdown.contains("```python"))
        assertTrue(markdown.contains("print(\"hi\")"))
        assertFalse(markdown.contains("<pre"))
    }

    @Test
    fun relativeMarkdownImageAndLinkResolve() {
        val source = "![plot](./images/plot.png)\n\n[license](./LICENSE)"
        val markdown = ReadmeHtml.toMarkdown(source, repo)
        val image = MarkdownParser.parseMarkdownBlocks(markdown).filterIsInstance<MarkdownBlock.ImageBlock>().single()
        assertEquals("https://huggingface.co/$repo/resolve/main/images/plot.png", image.url)
        assertTrue(markdown.contains("[license](https://huggingface.co/$repo/blob/main/LICENSE)"))
    }

    @Test
    fun shieldsBadgeFetchesPng() {
        assertEquals(
            "https://img.shields.io/badge/docs-blue.png",
            ReadmeHtml.imageFetchUrl("https://img.shields.io/badge/docs-blue"),
        )
        assertEquals(
            "https://img.shields.io/badge/docs-blue.png?style=flat",
            ReadmeHtml.imageFetchUrl("https://img.shields.io/badge/docs-blue.svg?style=flat"),
        )
        assertEquals(
            "https://huggingface.co/org/model/resolve/main/a.png",
            ReadmeHtml.imageFetchUrl("https://huggingface.co/org/model/blob/main/a.png"),
        )
    }
}
