package org.bindx.runtime.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioClipTest {
    private fun direct(vararg samples: Float): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buf.putFloat(it) }
        buf.flip()
        return buf
    }

    @Test
    fun readsLittleEndianSamples() {
        val clip = AudioClip(direct(0.5f, -0.25f, 1f), 3)
        assertArrayEquals(floatArrayOf(0.5f, -0.25f, 1f), clip.toFloatArray(), 0f)
        assertEquals(0L, clip.durationMs)
        assertEquals(1000L, AudioClip(direct(*FloatArray(16_000)), 16_000).durationMs)
    }

    @Test
    fun refusesHeapEmptyOrMismatchedBuffers() {
        assertThrows(IllegalArgumentException::class.java) { AudioClip(ByteBuffer.allocate(8), 2) }
        assertThrows(IllegalArgumentException::class.java) { AudioClip(ByteBuffer.allocateDirect(0), 0) }
        assertThrows(IllegalArgumentException::class.java) { AudioClip(direct(0f, 0f, 0f), 2) }
    }

    @Test
    fun wavIsSixteenKhzMonoPcm16() {
        val wav = AudioClip(direct(0f, 1f, -1f, 2f), 4).toWav()
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + 8, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(16_000, b.getInt(24))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(8, b.getInt(40))
        assertEquals(0, b.getShort(44).toInt())
        assertEquals(32767, b.getShort(46).toInt())
        assertEquals(-32767, b.getShort(48).toInt())
        assertEquals(32767, b.getShort(50).toInt())
    }
}
