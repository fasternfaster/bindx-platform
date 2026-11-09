package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollPositionTest {
    @Test
    fun theMarkIsHiddenWhenTheContentFits() {
        assertFalse(ScrollPosition.thumbForScroll(value = 0, maxValue = 0, viewportPx = 400).visible)
        assertFalse(ScrollPosition.thumbForScroll(value = 0, maxValue = 40, viewportPx = 0).visible)
        assertFalse(ScrollPosition.thumbForScroll(value = 0, maxValue = -1, viewportPx = 400).visible)
    }

    @Test
    fun theThumbHeightIsTheVisibleFraction() {
        val thumb = ScrollPosition.thumbForScroll(value = 0, maxValue = 100, viewportPx = 100)
        assertTrue(thumb.visible)
        assertEquals(0.5f, thumb.heightFraction, 0.001f)
        assertEquals(0f, thumb.topFraction, 0.001f)
    }

    @Test
    fun theThumbTracksTheScrollOffset() {
        val halfway = ScrollPosition.thumbForScroll(value = 50, maxValue = 100, viewportPx = 100)
        assertEquals(0.25f, halfway.topFraction, 0.001f)
        val end = ScrollPosition.thumbForScroll(value = 100, maxValue = 100, viewportPx = 100)
        assertEquals(0.5f, end.topFraction, 0.001f)
        val pastEnd = ScrollPosition.thumbForScroll(value = 1000, maxValue = 100, viewportPx = 100)
        assertEquals(0.5f, pastEnd.topFraction, 0.001f)

        val quarter = ScrollPosition.thumbForScroll(value = 150, maxValue = 300, viewportPx = 100)
        assertEquals(0.25f, quarter.heightFraction, 0.001f)
        assertEquals(0.375f, quarter.topFraction, 0.001f)
    }

    @Test
    fun aLazyListWithNothingToScrollStaysHidden() {
        assertFalse(lazy(backward = false, forward = false).visible)
        assertFalse(lazy(backward = true, forward = true, totalItems = 0).visible)
        assertFalse(lazy(backward = true, forward = true, viewportPx = 0).visible)
    }

    @Test
    fun aLazyListSnapsToTheTopAndBottom() {
        val top = lazy(backward = false, forward = true, firstIndex = 4, firstOffsetPx = 80)
        assertEquals(0f, top.topFraction, 0.001f)
        assertEquals(0.2f, top.heightFraction, 0.001f)

        val bottom = lazy(backward = true, forward = false, firstIndex = 0, firstOffsetPx = 0)
        assertEquals(0.8f, bottom.topFraction, 0.001f)
        assertEquals(0.2f, bottom.heightFraction, 0.001f)
    }

    @Test
    fun aLazyListInTheMiddleUsesItemSize() {
        val middle = lazy(backward = true, forward = true, firstIndex = 3, firstOffsetPx = 50)
        assertEquals(0.2f, middle.heightFraction, 0.001f)
        assertEquals(0.35f, middle.topFraction, 0.001f)
    }

    @Test
    fun aTallLastItemDoesNotShrinkTheThumb() {
        val sizes = intArrayOf(100, 100, 100, 2000)
        val thumb = ScrollPosition.thumbForLazy(
            canScrollBackward = true,
            canScrollForward = true,
            firstIndex = 3,
            firstOffsetPx = 0,
            itemSizesPx = sizes,
            totalItems = sizes.size,
            viewportPx = 200,
        )
        assertEquals(200f / 2300f, thumb.heightFraction, 0.001f)
        assertEquals(300f / 2300f, thumb.topFraction, 0.001f)
    }

    @Test
    fun theMarkSitsOnTheTrailingEdge() {
        val thumb = ScrollThumb(visible = true, topFraction = 0f, heightFraction = 0.25f)
        val mark = ScrollPosition.placeThumb(thumb, widthPx = 100f, heightPx = 200f)
        assertEquals(96f, mark!!.left, 0.01f)
        assertEquals(2f, mark.width, 0.01f)
        assertEquals(4f, mark.top, 0.01f)
        assertEquals(48f, mark.height, 0.01f)
    }

    @Test
    fun aLongListKeepsAVisibleMarkInsideTheTrack() {
        val thumb = ScrollThumb(visible = true, topFraction = 0.95f, heightFraction = 0.05f)
        val mark = ScrollPosition.placeThumb(thumb, widthPx = 80f, heightPx = 200f)!!
        assertEquals(12f, mark.height, 0.01f)
        assertEquals(184f, mark.top, 0.01f)
        assertEquals(196f, mark.top + mark.height, 0.01f)
        assertNull(ScrollPosition.placeThumb(ScrollThumb.Hidden, widthPx = 80f, heightPx = 200f))
    }

    private fun lazy(
        backward: Boolean,
        forward: Boolean,
        firstIndex: Int = 0,
        firstOffsetPx: Int = 0,
        totalItems: Int = 10,
        viewportPx: Int = 200,
    ) = ScrollPosition.thumbForLazy(
        canScrollBackward = backward,
        canScrollForward = forward,
        firstIndex = firstIndex,
        firstOffsetPx = firstOffsetPx,
        itemSizesPx = IntArray(totalItems) { 100 },
        totalItems = totalItems,
        viewportPx = viewportPx,
    )
}
