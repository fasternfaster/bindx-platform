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
}
