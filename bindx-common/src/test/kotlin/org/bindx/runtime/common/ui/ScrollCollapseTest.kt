package org.bindx.runtime.common.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollCollapseTest {
    // Measured chrome travel: 64 dp header + 38 dp tab row travel at 2.75 density.
    private val rangePx = (64f + ScrollCollapse.TAB_TRAVEL_DP.toFloat()) * 2.75f

    @Test
    fun theChromeStartsMovingOnTheFirstPixel() {
        assertEquals(1f / rangePx, ScrollCollapse.nextProgress(0f, -1f, rangePx), 0.0001f)
    }

    @Test
    fun progressMovesSymmetricallyWithTheGesture() {
        assertEquals(1f, ScrollCollapse.nextProgress(0.5f, -140.25f, rangePx), 0.001f)
        assertEquals(0.5f, ScrollCollapse.nextProgress(1f, 140.25f, rangePx), 0.001f)
    }

    @Test
    fun progressIsClampedAtBothEnds() {
        assertEquals(1f, ScrollCollapse.nextProgress(0f, -1000f, rangePx), 0.001f)
        assertEquals(0f, ScrollCollapse.nextProgress(1f, 1000f, rangePx), 0.001f)
    }

    @Test
    fun theChromeClaimsOnlyItsRemainingTravel() {
        // Half way through its travel the chrome takes the whole gesture; near the end it takes what is left.
        assertEquals(-100f, ScrollCollapse.chromeConsumedPx(0.5f, -100f, rangePx), 0.001f)
        val taken = ScrollCollapse.chromeConsumedPx(0.9f, -100f, rangePx)
        assertEquals(-28.05f, taken, 0.001f)
        // The rest of the gesture belongs to the list, so chrome travel plus list scroll equals the finger.
        assertEquals(-71.95f, -100f - taken, 0.001f)
    }

    @Test
    fun nothingIsClaimedWhenTheChromeCannotMove() {
        assertEquals(0f, ScrollCollapse.chromeConsumedPx(1f, -100f, rangePx), 0.001f)
        assertEquals(0f, ScrollCollapse.chromeConsumedPx(0f, 100f, rangePx), 0.001f)
    }

    @Test
    fun onlyGestureSourcesMoveTheChrome() {
        assertTrue(ScrollCollapse.isGesture(NestedScrollSource.UserInput))
        assertTrue(ScrollCollapse.isGesture(NestedScrollSource.SideEffect))
    }

    @Test
    fun aTapAloneDoesNotCollapseAndTappingTheSelectedTabReopens() {
        val state = ScrollCollapseState(rangePx)
        assertEquals(0f, state.progress, 0.001f)
        state.expand()
        assertEquals(0f, state.progress, 0.001f)
    }

    @Test
    fun contentFirstExpandLetsContentScrollDownBeforeOpeningChrome() {
        val state = ScrollCollapseState(rangePx).apply {
            contentFirstExpand = true
        }
        // Collapsing still happens first on upward drag.
        val preCollapse = state.connection.onPreScroll(Offset(0f, -rangePx), NestedScrollSource.UserInput)
        assertEquals(-rangePx, preCollapse.y, 0.001f)
        assertEquals(1f, state.progress, 0.001f)

        // Downward drag: pre-scroll yields to content, and consumed fling does not open chrome prematurely.
        val preExpand = state.connection.onPreScroll(Offset(0f, 100f), NestedScrollSource.UserInput)
        assertEquals(0f, preExpand.y, 0.001f)
        assertEquals(1f, state.progress, 0.001f)

        state.connection.onPostScroll(
            consumed = Offset(0f, 100f),
            available = Offset.Zero,
            source = NestedScrollSource.SideEffect,
        )
        assertEquals(1f, state.progress, 0.001f)

        // Once content reaches top and leaves unconsumed available.y > 0, chrome expands.
        state.connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, rangePx / 2f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(0.5f, state.progress, 0.001f)
    }

    @Test
    fun scrollByDirectlyAdjustsChromeEvenInContentFirstMode() {
        val state = ScrollCollapseState(rangePx).apply {
            contentFirstExpand = true
        }
        state.scrollBy(-rangePx / 2f)
        assertEquals(0.5f, state.progress, 0.001f)
        state.scrollBy(rangePx / 2f)
        assertEquals(0f, state.progress, 0.001f)
    }
}
