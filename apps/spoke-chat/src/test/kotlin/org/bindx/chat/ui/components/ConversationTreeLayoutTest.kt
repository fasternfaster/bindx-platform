package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeLayoutTest {
    @Test
    fun shallowBranchDepthFitsWithinViewportWithoutOverflow() {
        val viewport = 360f
        val root = computeTreeRowLayout(branchDepth = 0, viewportWidthDp = viewport)
        assertEquals(0f, root.indentDp, 0.01f)
        assertEquals(viewport, root.cardWidthDp, 0.01f)

        val depth2 = computeTreeRowLayout(branchDepth = 2, viewportWidthDp = viewport)
        assertEquals(2 * TREE_INDENT_STEP_DP, depth2.indentDp, 0.01f)
        assertEquals(viewport - depth2.indentDp, depth2.cardWidthDp, 0.01f)
        assertEquals(viewport, computeTreeContentWidth(2, viewport), 0.01f)
    }

    @Test
    fun deepBranchDepthHoldsMinimumCardWidthAndExpandsContentWidthForPanning() {
        val viewport = 360f
        val expectedMinWidth = (viewport * TREE_MIN_CARD_WIDTH_FRACTION)
            .coerceAtLeast(TREE_MIN_CARD_WIDTH_FLOOR_DP)

        val deep = computeTreeRowLayout(branchDepth = 12, viewportWidthDp = viewport)
        assertEquals(12 * TREE_INDENT_STEP_DP, deep.indentDp, 0.01f)
        assertEquals(expectedMinWidth, deep.cardWidthDp, 0.01f)
        assertTrue(deep.rightEdgeDp > viewport)
        assertEquals(deep.rightEdgeDp, computeTreeContentWidth(12, viewport), 0.01f)
    }

    @Test
    fun pinchOutThresholdOpensTreeViewOnlyWhenZoomingOutPastThreshold() {
        assertTrue(shouldOpenTreeOnPinch(TREE_PINCH_OUT_THRESHOLD))
        assertTrue(shouldOpenTreeOnPinch(0.65f))
        assertFalse(shouldOpenTreeOnPinch(0.90f))
        assertFalse(shouldOpenTreeOnPinch(1.0f))
        assertFalse(shouldOpenTreeOnPinch(1.25f))
    }

    @Test
    fun nodeTopScrollOffsetClampsToValidScrollRange() {
        assertEquals(0, computeNodeTopScrollOffset(nodeTopPx = 420, maxScrollPx = 0))
        assertEquals(0, computeNodeTopScrollOffset(nodeTopPx = 420, maxScrollPx = -50))
        assertEquals(0, computeNodeTopScrollOffset(nodeTopPx = -12, maxScrollPx = 1200))
        assertEquals(350, computeNodeTopScrollOffset(nodeTopPx = 350, maxScrollPx = 1200))
        assertEquals(1200, computeNodeTopScrollOffset(nodeTopPx = 1800, maxScrollPx = 1200))
    }
}
