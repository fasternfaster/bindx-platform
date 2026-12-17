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
}
