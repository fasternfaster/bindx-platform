package org.bindx.runtime.common.ui.html

import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.bindx.runtime.common.ui.markdown.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlPreviewSandboxTest {
    @Test
    fun parserDistinguishesClosedAndUnclosedHtmlFencesFromOtherLanguages() {
        val closedMd =
            """
            ```html
            <canvas id="stage"></canvas>
            <script>console.log('ok');</script>
            ```
            """.trimIndent()
        val closedBlocks = MarkdownParser.parseMarkdownBlocks(closedMd)
        assertEquals(1, closedBlocks.size)
        val closedCode = closedBlocks[0] as MarkdownBlock.CodeBlock
        assertEquals("html", closedCode.language)
        assertTrue(closedCode.isClosed)
        assertTrue(MarkdownParser.isHtmlLanguage(closedCode.language))

        val unclosedMd =
            """
            ```html
            <canvas id="stage"></canvas>
            """.trimIndent()
        val unclosedBlocks = MarkdownParser.parseMarkdownBlocks(unclosedMd)
        assertEquals(1, unclosedBlocks.size)
        val unclosedCode = unclosedBlocks[0] as MarkdownBlock.CodeBlock
        assertFalse(unclosedCode.isClosed)
        assertTrue(MarkdownParser.isHtmlLanguage(unclosedCode.language))

        val attrBlocks = MarkdownParser.parseMarkdownBlocks("```HTML title=\"demo\"\n<p>hi</p>\n```")
        val attrCode = attrBlocks[0] as MarkdownBlock.CodeBlock
        assertTrue(attrCode.isClosed)
        assertTrue(MarkdownParser.isHtmlLanguage(attrCode.language))

        assertTrue(MarkdownParser.isHtmlLanguage("htm"))
        assertTrue(MarkdownParser.isHtmlLanguage("html5"))
        assertFalse(MarkdownParser.isHtmlLanguage("kotlin"))
        assertFalse(MarkdownParser.isHtmlLanguage("mermaid"))
        assertFalse(MarkdownParser.isHtmlLanguage("xml"))
    }

    @Test
    fun hostHtmlUsesOpaqueSandboxedIframeWithoutSameOrigin() {
        val hostHtml = HtmlPreviewSandbox.buildHostHtml()
        assertTrue(hostHtml.contains("<iframe"))
        assertTrue(hostHtml.contains("sandbox=\"allow-scripts\""))
        assertFalse(hostHtml.contains("allow-same-origin"))
        assertFalse(hostHtml.contains("allow-top-navigation"))
        assertFalse(hostHtml.contains("allow-popups"))
        assertFalse(hostHtml.contains("allow-forms"))
        assertTrue(hostHtml.contains("default-src 'none'"))
        assertTrue(hostHtml.contains("connect-src 'none'"))
        assertTrue(hostHtml.contains("window.renderHtml"))
        assertTrue(hostHtml.contains("replaceChild"))
        assertTrue(hostHtml.contains("setAttribute('sandbox', 'allow-scripts')"))
    }

    @Test
    fun buildPreviewDocumentWrapsCanvasFragmentAndInjectsStrictCsp() {
        val fragment = """<canvas id="stage" width="200" height="100"></canvas><script>const c = document.getElementById('stage');</script>"""
        val doc = HtmlPreviewSandbox.buildPreviewDocument(fragment)
        assertTrue(doc.startsWith("<!doctype html>"))
        assertTrue(doc.contains(HtmlPreviewSandbox.PREVIEW_CSP))
        assertTrue(doc.contains("connect-src 'none'"))
        assertTrue(doc.contains(fragment))
        assertFalse(Regex("""https?://""").containsMatchIn(doc))

        val fullWithHead = "<!DOCTYPE html><html><head><title>Demo</title></head><body><canvas id=\"stage\"></canvas></body></html>"
        val injectedWithHead = HtmlPreviewSandbox.buildPreviewDocument(fullWithHead)
        assertEquals(1, Regex("""(?is)<html\b""").findAll(injectedWithHead).count())
        assertTrue(injectedWithHead.contains(HtmlPreviewSandbox.PREVIEW_CSP))
        assertTrue(injectedWithHead.contains("<title>Demo</title>"))

        val fullWithoutHead = "<html><body><p>Hello</p></body></html>"
        val injectedWithoutHead = HtmlPreviewSandbox.buildPreviewDocument(fullWithoutHead)
        assertEquals(1, Regex("""(?is)<html\b""").findAll(injectedWithoutHead).count())
        assertTrue(injectedWithoutHead.contains("<head>"))
        assertTrue(injectedWithoutHead.contains(HtmlPreviewSandbox.PREVIEW_CSP))
        assertTrue(injectedWithoutHead.contains("<p>Hello</p>"))
    }

    @Test
    fun resolveLocalResourceIsFailClosed() {
        val host = HtmlPreviewSandbox.resolveLocalResource("https", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html")
        assertNotNull(host)
        assertEquals("text/html", host?.mimeType)
        assertTrue(host?.inlineHtml?.contains("sandbox=\"allow-scripts\"") == true)

        assertNull(HtmlPreviewSandbox.resolveLocalResource("http", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("file", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("data", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("javascript", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("content", HtmlPreviewSandbox.PREVIEW_HOST, "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("https", "example.com", "/host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("https", HtmlPreviewSandbox.PREVIEW_HOST, "/other.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("https", HtmlPreviewSandbox.PREVIEW_HOST, "/../host.html"))
        assertNull(HtmlPreviewSandbox.resolveLocalResource("https", HtmlPreviewSandbox.PREVIEW_HOST, null))
    }

    @Test
    fun quoteJsStringEscapesSpecialAndSeparatorCharacters() {
        val raw = "a\"b\\c\nd\re\tf</script>\u2028\u2029\u0007"
        val quoted = HtmlPreviewSandbox.quoteJsString(raw)
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""))
        assertFalse(quoted.contains("\n"))
        assertFalse(quoted.contains("\r"))
        assertFalse(quoted.contains("</script>"))
        assertTrue(quoted.contains("\\\""))
        assertTrue(quoted.contains("\\\\"))
        assertTrue(quoted.contains("\\n"))
        assertTrue(quoted.contains("\\r"))
        assertTrue(quoted.contains("\\t"))
        assertTrue(quoted.contains("\\u003c/script\\u003e"))
        assertTrue(quoted.contains("\\u2028"))
        assertTrue(quoted.contains("\\u2029"))
        assertTrue(quoted.contains("\\u0007"))
    }

    @Test
    fun detectExternalWebHostsExtractsCdnsAndIgnoresSvgNamespaces() {
        val html = """
            <!doctype html>
            <html>
            <head>
              <script src="https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js"></script>
              <link rel="stylesheet" href="//fonts.googleapis.com/css2?family=Inter">
              <script type="module">
                import * as THREE from 'https://unpkg.com/three@0.160.0/build/three.module.js';
              </script>
            </head>
            <body>
              <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"></svg>
            </body>
            </html>
        """.trimIndent()

        assertEquals(
            listOf("cdn.jsdelivr.net", "fonts.googleapis.com", "unpkg.com"),
            HtmlPreviewSandbox.detectExternalWebHosts(html),
        )
        assertEquals(
            emptyList<String>(),
            HtmlPreviewSandbox.detectExternalWebHosts(
                """<svg xmlns="http://www.w3.org/2000/svg"><circle r="5"/></svg>""",
            ),
        )
    }

    @Test
    fun buildPreviewDocumentUsesWebCspOnlyWhenOptedIn() {
        val html = "<canvas id='c'></canvas>"
        val offline = HtmlPreviewSandbox.buildPreviewDocument(html, allowExternalWeb = false)
        val online = HtmlPreviewSandbox.buildPreviewDocument(html, allowExternalWeb = true)

        assertTrue(offline.contains(HtmlPreviewSandbox.PREVIEW_CSP))
        assertFalse(offline.contains(HtmlPreviewSandbox.PREVIEW_CSP_WEB))
        assertTrue(online.contains(HtmlPreviewSandbox.PREVIEW_CSP_WEB))
        assertTrue(offline.contains(HtmlPreviewSandbox.ERROR_PREFIX))
        assertTrue(online.contains(HtmlPreviewSandbox.ERROR_PREFIX))
    }

    @Test
    fun isAllowedExternalSubresourceRequiresHttpsSubresource() {
        assertTrue(HtmlPreviewSandbox.isAllowedExternalSubresource("https", "unpkg.com", isMainFrame = false))
        assertFalse(HtmlPreviewSandbox.isAllowedExternalSubresource("https", "unpkg.com", isMainFrame = true))
        assertFalse(HtmlPreviewSandbox.isAllowedExternalSubresource("http", "unpkg.com", isMainFrame = false))
        assertFalse(HtmlPreviewSandbox.isAllowedExternalSubresource("file", "unpkg.com", isMainFrame = false))
        assertFalse(
            HtmlPreviewSandbox.isAllowedExternalSubresource(
                "https",
                HtmlPreviewSandbox.PREVIEW_HOST,
                isMainFrame = false,
            ),
        )
        assertFalse(HtmlPreviewSandbox.isAllowedExternalSubresource("https", null, isMainFrame = false))
    }

    @Test
    fun formatHostSummaryTruncatesAfterThreeHosts() {
        assertEquals("", formatHostSummary(emptyList()))
        assertEquals("unpkg.com", formatHostSummary(listOf("unpkg.com")))
        assertEquals(
            "a.com, b.com, c.com +2 more",
            formatHostSummary(listOf("a.com", "b.com", "c.com", "d.com", "e.com")),
        )
    }
}
