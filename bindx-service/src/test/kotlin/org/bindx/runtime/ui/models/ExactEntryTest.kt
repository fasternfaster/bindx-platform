package org.bindx.runtime.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExactEntryTest {
    @Test
    fun badgeTapOpensThenReturnsADirtyDraft() {
        val entry = ExactEntry()
        assertNull(entry.takeBadgeTap("10"))
        assertTrue(entry.open)
        assertEquals("10", entry.draft)
        entry.edit("42")
        assertEquals("42", entry.takeBadgeTap("10"))
        assertFalse(entry.open)
    }

    @Test
    fun cleanCloseReturnsNull() {
        val entry = ExactEntry()
        entry.openWith("10")
        assertNull(entry.takeBadgeTap("10"))
        assertFalse(entry.open)
    }

    @Test
    fun focusLossCloseDoesNotReopenOnTheSameTap() {
        val entry = ExactEntry()
        entry.openWith("10")
        entry.edit("7")
        entry.closedFromField = true
        assertEquals("7", entry.finish())
        assertNull(entry.takeBadgeTap("10"))
        assertFalse(entry.open)
    }

    @Test
    fun sliderRefreshKeepsATypedDraft() {
        val entry = ExactEntry()
        entry.openWith("10")
        entry.noteExternal("12")
        assertEquals("12", entry.draft)
        entry.edit("9")
        entry.noteExternal("15")
        assertEquals("9", entry.draft)
    }

    @Test
    fun parsersClampAndKeepExactValues() {
        assertEquals(32_768, parseExactInt("100000", 256, 32_768))
        assertEquals(1_638, parseExactInt("1638", 0, 10_000))
        assertNull(parseExactInt("", 0, 10))
        assertEquals(0.333f, parseExactFloat("0.333", 0f, 2f)!!, 0.0001f)
        assertEquals(1f, parseExactFloat("0.", 1f, 15f)!!, 0.0001f)
        assertNull(parseExactFloat("nope", 0f, 1f))
        assertEquals(100, parsePresetTypedContext("100", listOf(77, 256, 512, 1024)))
        assertEquals(77, parsePresetTypedContext("1", listOf(77, 256, 512)))
        assertEquals("0.80", formatKnobDecimal(0.8f, 2))
        assertEquals("7.5", formatKnobDecimal(7.5f, 1))
        assertEquals("7.25", formatKnobDecimal(7.25f, 1))
        assertEquals("16384", sanitizeDigits("16,384 tokens"))
        assertEquals("-1", sanitizeSignedDigits("-1"))
        assertEquals("-", sanitizeSignedDigits("-"))
        assertEquals("0.33", sanitizeDecimal("0.33abc"))
    }
}
