package org.bindx.runtime.common.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaSoftTokenBudgetTest {
    @Test
    fun allBudgetsProduceDivisibleBy48AndStayWithinBudget() {
        for (budget in RgbaFrame.GEMMA_SOFT_TOKEN_BUDGETS) {
            val (w, h) = RgbaFrame.fittedSizeForSoftTokens(6000, 4000, budget)
            assertEquals("width divisible by 48 for $budget", 0, w % 48)
            assertEquals("height divisible by 48 for $budget", 0, h % 48)
            val tokens = (w / 48) * (h / 48)
            assertTrue("tokens=$tokens <= budget=$budget", tokens <= budget)
            assertTrue("pixels <= max", w * h <= RgbaFrame.GEMMA_MAX_PIXELS)
        }
    }

    @Test
    fun preservesAspectRatioForLandscapePortraitSquareAndSmallImages() {
        val (lw, lh) = RgbaFrame.fittedSizeForSoftTokens(1920, 1080, 280)
        assertTrue(lw > lh)

        val (pw, ph) = RgbaFrame.fittedSizeForSoftTokens(1080, 1920, 280)
        assertTrue(ph > pw)

        val (sw, sh) = RgbaFrame.fittedSizeForSoftTokens(1024, 1024, 280)
        assertEquals(sw, sh)

        val (tw, th) = RgbaFrame.fittedSizeForSoftTokens(30, 30, 280)
        assertEquals(48, tw)
        assertEquals(48, th)
    }

    @Test
    fun estimateSoftTokensAndModelDetection() {
        assertEquals(256, RgbaFrame.estimateSoftTokens(768, 768))
        assertEquals(1, RgbaFrame.estimateSoftTokens(30, 30))
        assertEquals(0, RgbaFrame.estimateSoftTokens(0, 100))
        assertTrue(RgbaFrame.isGemmaVisionModel("gemma-4-E2B-it", null))
        assertTrue(RgbaFrame.isGemmaVisionModel("litert-custom", "Gemma 4 E4B"))
        assertFalse(RgbaFrame.isGemmaVisionModel("lfm3-omni", "LFM3 Omni"))
    }
}
