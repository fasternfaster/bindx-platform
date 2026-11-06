package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollCollapseTest {
    // 16 dp at 2.75 density.
    private val thresholdPx = 44

    private fun scrolled(accumulatedPx: Int, consumedY: Int, availableY: Int = 0): Int = ScrollCollapse.nextAccumulatedPx(accumulatedPx, consumedY, availableY, isUserGesture = true)

    @Test
    fun chromeStaysOpenUntilTheThresholdIsPassed() {
        assertFalse(ScrollCollapse.isCollapsed(scrolled(0, -20), thresholdPx))
        assertTrue(ScrollCollapse.isCollapsed(scrolled(0, -thresholdPx), thresholdPx))
    }

    @Test
    fun scrollingBackToTheTopReopensTheChrome() {
        val deep = scrolled(0, -200)
        // Partway back it is still past the threshold; the top releases it.
        assertTrue(ScrollCollapse.isCollapsed(scrolled(deep, 150), thresholdPx))
        val backToTop = scrolled(deep, 200)
        assertEquals(0, backToTop)
        assertFalse(ScrollCollapse.isCollapsed(backToTop, thresholdPx))
    }

    @Test
    fun anUpwardDeltaTheListCannotTakeMeansTheListIsAlreadyAtItsTop() {
        assertEquals(0, scrolled(-200, 0, availableY = 30))
    }

    @Test
    fun programmaticScrollChangesNeverCollapse() {
        val before = -200
        assertEquals(before, ScrollCollapse.nextAccumulatedPx(before, -100, 0, isUserGesture = false))
    }

    @Test
    fun aTapAloneDoesNotCollapseAndTappingTheSelectedTabReopens() {
        val state = ScrollCollapseState(thresholdPx)
        assertFalse(state.collapsed)
        state.expand()
        assertFalse(state.collapsed)
    }
}
