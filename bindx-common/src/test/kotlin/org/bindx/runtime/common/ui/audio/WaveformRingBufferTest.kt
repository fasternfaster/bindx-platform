package org.bindx.runtime.common.ui.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveformRingBufferTest {

    @Test
    fun testEmptyBufferReturnsZeros() {
        val ring = WaveformRingBuffer(capacity = 5)
        assertEquals(0L, ring.frameTick)
        for (i in 0 until 5) {
            assertEquals(0f, ring.getChronologicalSample(i), 0.0001f)
        }
    }

    @Test
    fun testPartialFillPushesToRight() {
        val ring = WaveformRingBuffer(capacity = 5)
        ring.pushSample(0.3f)
        ring.pushSample(0.8f)

        assertEquals(2L, ring.frameTick)
        // With capacity 5 and 2 items, indices 0..2 are 0, index 3 is 0.3, index 4 is 0.8
        assertEquals(0f, ring.getChronologicalSample(0), 0.0001f)
        assertEquals(0f, ring.getChronologicalSample(1), 0.0001f)
        assertEquals(0f, ring.getChronologicalSample(2), 0.0001f)
        assertEquals(0.3f, ring.getChronologicalSample(3), 0.0001f)
        assertEquals(0.8f, ring.getChronologicalSample(4), 0.0001f)
    }

    @Test
    fun testFullCapacityAndOverwritingWrapsChronologically() {
        val ring = WaveformRingBuffer(capacity = 3)
        ring.pushSample(0.1f)
        ring.pushSample(0.2f)
        ring.pushSample(0.3f)

        assertEquals(0.1f, ring.getChronologicalSample(0), 0.0001f)
        assertEquals(0.2f, ring.getChronologicalSample(1), 0.0001f)
        assertEquals(0.3f, ring.getChronologicalSample(2), 0.0001f)

        // Push 4th item (overwriting oldest item 0.1f)
        ring.pushSample(0.4f)
        assertEquals(0.2f, ring.getChronologicalSample(0), 0.0001f)
        assertEquals(0.3f, ring.getChronologicalSample(1), 0.0001f)
        assertEquals(0.4f, ring.getChronologicalSample(2), 0.0001f)

        // Push 5th item (overwriting 0.2f)
        ring.pushSample(0.5f)
        assertEquals(0.3f, ring.getChronologicalSample(0), 0.0001f)
        assertEquals(0.4f, ring.getChronologicalSample(1), 0.0001f)
        assertEquals(0.5f, ring.getChronologicalSample(2), 0.0001f)
    }

    @Test
    fun testClearResetsBuffer() {
        val ring = WaveformRingBuffer(capacity = 4)
        ring.pushSample(0.5f)
        ring.pushSample(0.7f)
        ring.clear()

        for (i in 0 until 4) {
            assertEquals(0f, ring.getChronologicalSample(i), 0.0001f)
        }
    }

    @Test
    fun testSampleClamping() {
        val ring = WaveformRingBuffer(capacity = 3)
        ring.pushSample(-0.5f)
        ring.pushSample(1.5f)

        assertEquals(0f, ring.getChronologicalSample(1), 0.0001f) // clamped to 0.0
        assertEquals(1f, ring.getChronologicalSample(2), 0.0001f) // clamped to 1.0
    }
}
