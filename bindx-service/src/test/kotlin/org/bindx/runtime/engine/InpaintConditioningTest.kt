package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class InpaintConditioningTest {
    private val n = 512 * 512

    @Test
    fun imageMapsToMinusOneOne() {
        val px = IntArray(n) { 0xFF00FF80.toInt() } // r=0, g=255, b=128
        val t = InpaintConditioning.imageToNchw(px)
        assertEquals(-1f, t[0], 1e-6f)
        assertEquals(1f, t[n], 1e-6f)
        assertEquals(128 / 127.5f - 1f, t[2 * n], 1e-6f)
    }

    @Test
    fun maskThresholdsAndZeroesRepaintRegion() {
        val maskPx = IntArray(n) { if (it < n / 2) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        val mask = InpaintConditioning.maskFromPixels(maskPx)
        assertEquals(1f, mask[0], 0f)
        assertEquals(0f, mask[n - 1], 0f)
        val img = FloatArray(3 * n) { 0.5f }
        val masked = InpaintConditioning.maskedImage(img, mask)
        assertEquals(0f, masked[0], 0f)
        assertEquals(0.5f, masked[n - 1], 0f)
        assertEquals(0f, masked[2 * n], 0f)
    }

    @Test
    fun latentMaskIsNearestTopLeft() {
        val mask = FloatArray(n)
        mask[8 * 512 + 16] = 1f // latent row 1, col 2
        mask[8 * 512 + 17] = 1f // not a sample point
        val m = InpaintConditioning.maskToLatent(mask)
        assertEquals(1f, m[1 * 64 + 2], 0f)
        assertEquals(1f, m.sum(), 0f)
    }

    @Test
    fun unetSampleChannelOrder() {
        val lp = 64 * 64
        val s = InpaintConditioning.unetSample(FloatArray(4 * lp) { 1f }, FloatArray(lp) { 2f }, FloatArray(4 * lp) { 3f })
        assertEquals(9 * lp, s.size)
        assertEquals(1f, s[4 * lp - 1], 0f)
        assertEquals(2f, s[4 * lp], 0f)
        assertEquals(2f, s[5 * lp - 1], 0f)
        assertEquals(3f, s[5 * lp], 0f)
    }
}
