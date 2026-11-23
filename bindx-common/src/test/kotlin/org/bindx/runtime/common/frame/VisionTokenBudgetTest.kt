package org.bindx.runtime.common.frame

import org.bindx.core.FrameMemoryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionTokenBudgetTest {
    @Test
    fun fits4k16by9Into32pxAlignedTokenBudgets() {
        val budgets = listOf(1024, 2048, 4096, 16384)
        for (budget in budgets) {
            val (w, h) = RgbaFrame.fittedSizeForTokens(
                srcWidth = 3840,
                srcHeight = 2160,
                tokenBudget = budget,
                patchPx = 32,
                minTokens = 64,
                maxTokens = 16384,
            )
            assertEquals(0, w % 32)
            assertEquals(0, h % 32)
            assertTrue((w / 32) * (h / 32) <= budget)
            assertTrue(w <= 3840 && h <= 2160)
        }
    }

    @Test
    fun supports28pxAnd48pxPatchGeometry() {
        val (qw, qh) = RgbaFrame.fittedSizeForTokens(2000, 1000, tokenBudget = 1280, patchPx = 28, minTokens = 8, maxTokens = 4096)
        assertEquals(0, qw % 28)
        assertEquals(0, qh % 28)
        assertTrue((qw / 28) * (qh / 28) <= 1280)

        val (gw, gh) = RgbaFrame.fittedSizeForTokens(2000, 1000, tokenBudget = 280, patchPx = 48, minTokens = 70, maxTokens = 1120)
        assertEquals(0, gw % 48)
        assertEquals(0, gh % 48)
        assertTrue((gw / 48) * (gh / 48) <= 280)
    }

    @Test
    fun portrait4kPreservesOrientationAndDoesNotUpscaleSmallImage() {
        val (pw, ph) = RgbaFrame.fittedSizeForTokens(2160, 3840, tokenBudget = 2048, patchPx = 32, minTokens = 64, maxTokens = 16384)
        assertTrue(ph > pw)
        assertEquals(0, pw % 32)
        assertEquals(0, ph % 32)

        val (sw, sh) = RgbaFrame.fittedSizeForTokens(640, 480, tokenBudget = 4096, patchPx = 32, minTokens = 64, maxTokens = 16384)
        assertEquals(640, sw)
        assertEquals(480, sh)
    }

    @Test
    fun extremeAspectRatioClampedToIpcMaxEdge() {
        val (w, h) = RgbaFrame.fittedSizeForTokens(20000, 200, tokenBudget = 16384, patchPx = 32, minTokens = 64, maxTokens = 16384)
        assertTrue(w <= FrameMemoryHelper.MAX_EDGE)
        assertTrue(h <= FrameMemoryHelper.MAX_EDGE)
        assertTrue(w.toLong() * h.toLong() <= FrameMemoryHelper.MAX_PIXELS)
    }
}
