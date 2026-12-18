package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasStreamExtractorTest {
    @Test
    fun extractsPartialStreamingHtmlFromCanvasWrite() {
        val partial = """{"label":"Demo","content":"<!doctype html>\n<html>\n<body>\n  <h1>Hi\"There"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_write", partial)
        assertEquals("<!doctype html>\n<html>\n<body>\n  <h1>Hi\"There", preview)
    }

    @Test
    fun handlesTrailingBackslashWithoutThrowing() {
        val partial = """{"content":"line1\"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_write", partial)
        assertEquals("line1", preview)
    }

    @Test
    fun formatsCanvasEditAsUnifiedPreview() {
        val args = """{"old_text":"color: red;","new_text":"color: cyan;\nfont-weight: bold;"}"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_edit", args)
        assertTrue(preview.contains("- color: red;"))
        assertTrue(preview.contains("+ color: cyan;"))
        assertTrue(preview.contains("+ font-weight: bold;"))
    }

    @Test
    fun extractsHtmlFromNumberedCanvasReadResult() {
        val raw = "[index.html — lines 1-3 of 5]\n1|<!doctype html>\n2|<html>\n3|<body>Hi</body>\n\nMore lines follow. Call canvas_read with offset=4."
        val (header, code) = CanvasStreamExtractor.extractReadPreview(raw)
        assertEquals("[index.html — lines 1-3 of 5]", header)
        assertEquals("<!doctype html>\n<html>\n<body>Hi</body>", code)
    }

    @Test
    fun decodesHeadTruncatedCanvasWriteTailAsMultiLineHtml() {
        val tail = """class=\"card\">\n  <h1>Hello \"World\"</h1>\n  <p>Line 2</p>\n</div>"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_write", tail)
        assertEquals("  <h1>Hello \"World\"</h1>\n  <p>Line 2</p>\n</div>", preview)
    }

    @Test
    fun handlesSplitLeadingQuoteAndTrailingJsonFieldInTruncatedTail() {
        val tail = """"card\">\n  <p>Body</p>\n</body>\n</html>","label":"Final"}"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_write", tail)
        assertEquals("  <p>Body</p>\n</body>\n</html>", preview)
    }

    @Test
    fun decodesTruncatedTailStartingWithCssBrace() {
        val tail = """{\n  display: flex;\n  gap: 8px;\n}"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_write", tail)
        assertEquals("  display: flex;\n  gap: 8px;\n}", preview)
    }

    @Test
    fun decodesHeadTruncatedCanvasEditTailAsMultiLineCode() {
        val tail = """n  const a = 1;\n  const b = 2;\n}"""
        val preview = CanvasStreamExtractor.extractCodePreview("canvas_edit", tail)
        assertEquals("  const b = 2;\n}", preview)
    }

    @Test
    fun mergePreviewReconstructsFullStreamAcrossRollingTailWindows() {
        val html = buildString {
            append("<!doctype html>\n<html>\n<body>\n")
            repeat(250) { i ->
                append("  <div class=\"row\">Item $i</div>\n")
            }
            append("</body>\n</html>")
        }
        val escaped = html.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val fullJson = """{"content":"$escaped"}"""
        assertTrue(fullJson.length > 3_500)

        var accumulated = ""
        var offset = 0
        while (offset < fullJson.length) {
            offset = (offset + 180).coerceAtMost(fullJson.length)
            val prefix = fullJson.substring(0, offset)
            val window = if (prefix.length > 3_500) prefix.takeLast(3_500) else prefix
            accumulated = CanvasStreamExtractor.mergePreview(accumulated, window)
        }

        assertEquals(fullJson, accumulated)
        assertEquals(html, CanvasStreamExtractor.extractCodePreview("canvas_write", accumulated))
    }

    @Test
    fun mergePreviewHandlesRepeatedLinesDuplicateTicksAndFreshCalls() {
        val repeated = """{"content":"<h1>Start</h1>\n${"<div>same</div>\\n".repeat(150)}<p>End ${"x".repeat(1200)}</p>"}"""
        val first = repeated.substring(0, 3_500)
        val second = repeated.substring(0, 3_620).takeLast(3_500)
        val merged = CanvasStreamExtractor.mergePreview(first, second)
        assertEquals(repeated.substring(0, 3_620), merged)

        // Duplicate tick is idempotent
        assertEquals(merged, CanvasStreamExtractor.mergePreview(merged, second))

        // Fresh unrelated tool call resets buffer
        val fresh = """{"content":"<h1>Brand New</h1>"}"""
        assertEquals(fresh, CanvasStreamExtractor.mergePreview(merged, fresh))
    }
}
