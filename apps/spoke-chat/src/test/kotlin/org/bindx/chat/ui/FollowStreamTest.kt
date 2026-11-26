package org.bindx.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowStreamTest {
    @Test
    fun shortTranscriptIsTheBottom() {
        assertTrue(FollowStream.isAtBottom(offsetPx = 0, maxOffsetPx = 0))
        assertTrue(FollowStream.isAtBottom(offsetPx = 0, maxOffsetPx = -1))
    }

    @Test
    fun slackStillCountsAsTheBottom() {
        assertTrue(FollowStream.isAtBottom(offsetPx = 1000, maxOffsetPx = 1000))
        assertTrue(FollowStream.isAtBottom(offsetPx = 952, maxOffsetPx = 1000))
        assertFalse(FollowStream.isAtBottom(offsetPx = 951, maxOffsetPx = 1000))
    }

    @Test
    fun growthPinsOnlyWhileAlreadyFollowing() {
        assertTrue(FollowStream.shouldPin(following = true, grew = true))
        assertFalse(FollowStream.shouldPin(following = false, grew = true))
        assertFalse(FollowStream.shouldPin(following = true, grew = false))
    }

    @Test
    fun upwardScrollInsideSlackKeepsFollow() {
        val stillFollowing = FollowStream.afterGesture(
            following = true,
            deltaY = 10f,
            offsetPx = 990,
            maxOffsetPx = 1000,
        )
        assertTrue(stillFollowing)
        assertFalse(
            FollowStream.gestureLeavesBottom(
                offsetPx = 1000,
                maxOffsetPx = 1000,
                deltaY = 10f,
            ),
        )
    }

    @Test
    fun upwardScrollPastSlackHoldsPosition() {
        assertTrue(
            FollowStream.gestureLeavesBottom(
                offsetPx = 1000,
                maxOffsetPx = 1000,
                deltaY = 80f,
            ),
        )
        val held = FollowStream.afterGesture(
            following = true,
            deltaY = 80f,
            offsetPx = 920,
            maxOffsetPx = 1000,
        )
        assertFalse(held)
        assertFalse(
            FollowStream.shouldPin(
                following = held,
                grew = true,
            ),
        )
    }

    @Test
    fun movingTowardNewerTextDoesNotResumeUntilTheBottom() {
        val stillHeld = FollowStream.afterGesture(
            following = false,
            deltaY = -40f,
            offsetPx = 400,
            maxOffsetPx = 1000,
        )
        assertFalse(stillHeld)
        val back = FollowStream.afterGesture(
            following = false,
            deltaY = -20f,
            offsetPx = 1000,
            maxOffsetPx = 1000,
        )
        assertTrue(back)
    }

    @Test
    fun downwardNudgeAwayFromTheBottomDoesNotReleaseFollow() {
        val stillFollowing = FollowStream.afterGesture(
            following = true,
            deltaY = -30f,
            offsetPx = 700,
            maxOffsetPx = 1000,
        )
        assertTrue(stillFollowing)
        assertFalse(
            FollowStream.gestureLeavesBottom(
                offsetPx = 1000,
                maxOffsetPx = 1000,
                deltaY = -30f,
            ),
        )
    }

    @Test
    fun newTurnReturnsToTheBottomAndTheSameCountHolds() {
        assertTrue(FollowStream.onMessageCount(following = false, previousCount = 4, count = 6))
        assertFalse(FollowStream.onMessageCount(following = false, previousCount = 6, count = 6))
        assertFalse(FollowStream.onMessageCount(following = false, previousCount = 2, count = 0))
        assertTrue(FollowStream.onMessageCount(following = true, previousCount = -1, count = 3))
    }

    @Test
    fun growthWhileFollowingMovesByThatHeightOnly() {
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = -1, maxPx = 400))
        assertEquals(40, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = 400, maxPx = 440))
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = 440, maxPx = 440))
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = 440, maxPx = 400))
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = false, previousMaxPx = 400, maxPx = 480))
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = 400, maxPx = Int.MAX_VALUE))
    }

    @Test
    fun viewportShrinkageDoesNotCountAsContentGrowth() {
        val initialContent = FollowStream.contentHeightPx(maxOffsetPx = 400, viewportPx = 800)
        // Top bar expands by 120 px: viewport shrinks to 680 and maxOffset rises to 520, but content is unchanged.
        val shrunkViewportContent = FollowStream.contentHeightPx(maxOffsetPx = 520, viewportPx = 680)
        assertEquals(1200, initialContent)
        assertEquals(1200, shrunkViewportContent)
        assertEquals(0, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = initialContent, maxPx = shrunkViewportContent))

        // Actual content growth of 60 px is still tracked accurately.
        val grownContent = FollowStream.contentHeightPx(maxOffsetPx = 580, viewportPx = 680)
        assertEquals(60, FollowStream.followGrowthDeltaPx(following = true, previousMaxPx = shrunkViewportContent, maxPx = grownContent))
    }
}
