package org.bindx.audio.duplex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class BargeInCoordinatorTest {

    @Test
    fun testConstants() {
        assertEquals(16_000, BargeInCoordinator.BARGE_IN_SAMPLE_RATE)
        assertEquals(400, BargeInCoordinator.HUB_STT_LEADING_PAD_MS)
        assertEquals(350L, BargeInCoordinator.BARGE_IN_GRACE_MS)
        assertEquals(3000, BargeInCoordinator.BARGE_IN_PREROLL_MS)
        assertEquals(700L, BargeInCoordinator.BARGE_CONFIRM_EXTRA_MS)
        assertEquals(700L, BargeInCoordinator.BARGE_MIN_NOMINATION_MS)
        assertEquals(2, BargeInCoordinator.BARGE_MIN_CONFIRM_WORDS)
    }

    @Test
    fun testRingBufferSizeCalculation() {
        val expectedCapacity = 16_000 * 3000 / 1000 // 48,000 samples
        val ring = PcmRingBuffer(expectedCapacity)
        assertEquals(expectedCapacity, ring.capacitySamples)
    }
}
