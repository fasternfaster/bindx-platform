package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelListCountTest {
    @Test
    fun unfilteredHeadingIsTotalWithNoSpace() {
        assertEquals("Text engine(4)", formatModelListCount("Text engine", 4, 4))
        assertEquals("API Models(3)", formatModelListCount("API Models", 3, 3))
        assertEquals("Show: All", formatFilterButtonSummary(4, 4))
        assertFalse(formatModelListCount("Text engine", 4, 4).contains(" ("))
    }

    @Test
    fun nameQueryWritesShownOfTotal() {
        assertEquals("Text engine(2 of 4)", formatModelListCount("Text engine", 4, 2, nameQuery = "qwen"))
        assertEquals("2 of 4", formatFilterButtonSummary(4, 2, nameQuery = "qwen"))
        assertTrue(formatModelListCount("Text engine", 4, 2, nameQuery = "qwen").contains(" of "))
    }

    @Test
    fun chipWritesShownOfTotal() {
        assertEquals("Text engine(2 of 4)", formatModelListCount("Text engine", 4, 2, chipSelected = true))
        assertEquals("2 of 5", formatFilterButtonSummary(5, 2, chipSelected = true))
    }

    @Test
    fun blankNameIsNotANarrowAndTotalIgnoresShown() {
        assertEquals("Text engine(4)", formatModelListCount("Text engine", 4, 2, nameQuery = "   "))
        assertEquals("API Models(3)", formatModelListCount("API Models", 3, 1, nameQuery = ""))
        assertEquals("Show: All", formatFilterButtonSummary(5, 2, nameQuery = " \t "))
        assertFalse(modelListIsNarrowed("   ", chipSelected = false))
    }

    @Test
    fun originNarrowsOnlyWhenAsked() {
        assertEquals("API Models(3)", formatModelListCount("API Models", 3, 1, originNarrowed = false))
        assertEquals("API Models(1 of 3)", formatModelListCount("API Models", 3, 1, originNarrowed = true))
        assertEquals("1 of 3", formatFilterButtonSummary(3, 1, originNarrowed = true))
        assertEquals("Show: All", formatFilterButtonSummary(3, 1, originNarrowed = false))
    }

    @Test
    fun totalStaysTheCountBeforeNameChipsAndOrigin() {
        val heading = formatModelListCount("Text engine", total = 4, shown = 2, nameQuery = "en")
        assertEquals("Text engine(2 of 4)", heading)
        assertEquals("Text engine(4)", formatModelListCount("Text engine", total = 4, shown = 2))
    }

    @Test
    fun resetClearsChipsOnly() {
        val state = ModalityListState()
        state.nameQuery = "qwen"
        state.toggleChip(ModelFilterChip.fromModality(ModalityFilter.TEXT))
        assertTrue(state.hasNarrowingChip())
        assertEquals(
            "Text engine(2 of 4)",
            formatModelListCount("Text engine", 4, 2, state.nameQuery, state.hasNarrowingChip()),
        )
        state.resetFilters()
        assertEquals("qwen", state.nameQuery)
        assertFalse(state.hasNarrowingChip())
        assertEquals(
            "Text engine(2 of 4)",
            formatModelListCount("Text engine", 4, 2, state.nameQuery, state.hasNarrowingChip()),
        )
        assertEquals("2 of 4", formatFilterButtonSummary(4, 2, state.nameQuery, state.hasNarrowingChip()))
        state.nameQuery = ""
        assertEquals("Show: All", formatFilterButtonSummary(4, 4, state.nameQuery, state.hasNarrowingChip()))
        assertEquals("API Models(3)", formatModelListCount("API Models", 3, 3, state.nameQuery, state.hasNarrowingChip()))
    }
}
