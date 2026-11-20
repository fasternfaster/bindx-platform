package org.bindx.chat.ui

import java.io.File
import org.bindx.chat.ui.components.mermaid.MermaidSandbox
import org.bindx.chat.ui.components.mermaid.MermaidViewportState
import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.bindx.runtime.common.ui.markdown.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MermaidRenderingTest {
    @Test
    fun parserDistinguishesClosedAndUnclosedMermaidFencesFromOtherLanguages() {
        val closedMd =
            """
            ```mermaid
            graph TD
                A --> B
            ```
            """.trimIndent()
        val closedBlocks = MarkdownParser.parseMarkdownBlocks(closedMd)
        assertEquals(1, closedBlocks.size)
        val closedCode = closedBlocks[0] as MarkdownBlock.CodeBlock
        assertEquals("mermaid", closedCode.language)
        assertTrue(closedCode.isClosed)
        assertTrue(MarkdownParser.isMermaidLanguage(closedCode.language))

        val unclosedMd =
            """
            ```mermaid
            graph TD
                A --> B
            """.trimIndent()
        val unclosedBlocks = MarkdownParser.parseMarkdownBlocks(unclosedMd)
        assertEquals(1, unclosedBlocks.size)
        val unclosedCode = unclosedBlocks[0] as MarkdownBlock.CodeBlock
        assertFalse(unclosedCode.isClosed)
        assertTrue(MarkdownParser.isMermaidLanguage(unclosedCode.language))

        val attrBlocks = MarkdownParser.parseMarkdownBlocks("```MERMAID title=\"flow\"\ngraph LR\nA-->B\n```")
        val attrCode = attrBlocks[0] as MarkdownBlock.CodeBlock
        assertTrue(attrCode.isClosed)
        assertTrue(MarkdownParser.isMermaidLanguage(attrCode.language))

        val otherBlocks = MarkdownParser.parseMarkdownBlocks("```kotlin\nprintln(1)\n```\n```python\nprint(1)\n```")
        assertEquals(2, otherBlocks.size)
        assertFalse(MarkdownParser.isMermaidLanguage((otherBlocks[0] as MarkdownBlock.CodeBlock).language))
        assertFalse(MarkdownParser.isMermaidLanguage((otherBlocks[1] as MarkdownBlock.CodeBlock).language))
        assertFalse(MarkdownParser.isMermaidLanguage("mermaid-js"))
    }

    @Test
    fun hostHtmlUsesOpaqueSandboxedIframeWithoutSameOrigin() {
        val hostHtml = MermaidSandbox.buildHostHtml()
        assertTrue(hostHtml.contains("<iframe"))
        assertTrue(hostHtml.contains("sandbox=\"allow-scripts\""))
        assertFalse(hostHtml.contains("allow-same-origin"))
        assertTrue(hostHtml.contains(MermaidSandbox.FRAME_URL))
        assertTrue(hostHtml.contains(MermaidSandbox.JS_BRIDGE_NAME))
    }

    @Test
    fun frameHtmlEnforcesStrictCspAndLocalScriptOnly() {
        val frameHtml = MermaidSandbox.buildFrameHtml()
        assertTrue(frameHtml.contains("default-src 'none'"))
        assertTrue(frameHtml.contains("connect-src 'none'"))
        assertTrue(frameHtml.contains("securityLevel: 'strict'"))
        assertTrue(frameHtml.contains("https://${MermaidSandbox.MERMAID_HOST}/mermaid/mermaid.min.js"))

        val urlMatches = Regex("""https?://[A-Za-z0-9.\-]+""").findAll(frameHtml).map { it.value }.toList()
        assertTrue(urlMatches.isNotEmpty())
        assertTrue(urlMatches.all { it == "https://${MermaidSandbox.MERMAID_HOST}" })
    }

    @Test
    fun resolveLocalAssetPathIsFailClosed() {
        val host = MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/host.html")
        assertNotNull(host)
        assertEquals("text/html", host?.mimeType)
        assertNotNull(host?.inlineHtml)
        assertNull(host?.assetPath)

        val frame = MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/frame.html")
        assertNotNull(frame)
        assertEquals("text/html", frame?.mimeType)
        assertNotNull(frame?.inlineHtml)

        val js = MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/mermaid.min.js")
        assertNotNull(js)
        assertEquals("mermaid/mermaid.min.js", js?.assetPath)
        assertEquals("application/javascript", js?.mimeType)

        val css = MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/sub/theme.css")
        assertNotNull(css)
        assertEquals("mermaid/sub/theme.css", css?.assetPath)
        assertEquals("text/css", css?.mimeType)

        assertNull(MermaidSandbox.resolveLocalAssetPath("http", MermaidSandbox.MERMAID_HOST, "/host.html"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("file", MermaidSandbox.MERMAID_HOST, "/mermaid/mermaid.min.js"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("data", MermaidSandbox.MERMAID_HOST, "/host.html"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("javascript", MermaidSandbox.MERMAID_HOST, "/host.html"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", "example.com", "/host.html"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/../secret.js"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/a\\b.js"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/%2e%2e/secret.js"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/mermaid/"))
        assertNull(MermaidSandbox.resolveLocalAssetPath("https", MermaidSandbox.MERMAID_HOST, "/other.html"))
    }

    @Test
    fun bundledMermaidAssetsExistAndAreNonEmpty() {
        val scriptFile = listOf(
            File("src/main/assets/mermaid/mermaid.min.js"),
            File("apps/spoke-chat/src/main/assets/mermaid/mermaid.min.js"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected bundled mermaid.min.js asset", scriptFile)
        assertTrue(scriptFile!!.length() > 100_000L)

        val licenseFile = File(scriptFile.parentFile, "LICENSE.txt")
        assertTrue("Expected bundled LICENSE.txt beside mermaid.min.js", licenseFile.isFile && licenseFile.length() > 100L)
    }

    @Test
    fun viewportStateClampsZoomPansAndResets() {
        val initial = MermaidViewportState()
        assertEquals(1f, initial.scale, 0.001f)
        assertEquals(0f, initial.offsetX, 0.001f)
        assertEquals(0f, initial.offsetY, 0.001f)

        val zoomedMax = initial.zoomBy(20f)
        assertEquals(MermaidViewportState.MAX_SCALE, zoomedMax.scale, 0.001f)

        val zoomedMin = initial.zoomBy(0.05f)
        assertEquals(MermaidViewportState.MIN_SCALE, zoomedMin.scale, 0.001f)

        val panned = initial.applyGesture(zoomChange = 2f, panX = 24f, panY = -12f)
        assertEquals(2f, panned.scale, 0.001f)
        assertEquals(24f, panned.offsetX, 0.001f)
        assertEquals(-12f, panned.offsetY, 0.001f)

        val reset = panned.reset()
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(0f, reset.offsetX, 0.001f)
        assertEquals(0f, reset.offsetY, 0.001f)
    }
}
