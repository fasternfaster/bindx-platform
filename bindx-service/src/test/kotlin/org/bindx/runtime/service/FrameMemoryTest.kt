package org.bindx.runtime.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TC-IPC-003. JVM runs use a direct buffer because android.jar has no ashmem.
 * The mapped view must stay off the Java heap.
 */
class FrameMemoryTest {
    @Test
    fun testSmallFrameRoundtripIsDirect() {
        val width = 4
        val height = 2
        val rgba = rgba(width, height)
        val sum = checksum(rgba.duplicate())
        val req =
            InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "describe this",
                modality = Modality.TEXT_LLM,
            )
        val attached = FrameMemoryHelper.attach(req, rgba, width, height)

        assertEquals("describe this", attached.prompt)
        assertTrue(attached.frameMemory != null)

        FrameMemoryHelper.map(attached.frameMemory!!).use { frame ->
            assertEquals(width, frame.width)
            assertEquals(height, frame.height)
            assertTrue(frame.pixels.isDirect)
            assertTrue(frame.pixels.isReadOnly)
            assertFalse(frame.pixels.hasArray())
            assertEquals(width * height * 4, frame.pixels.remaining())
            assertEquals(sum, checksum(frame.pixels))
        }
    }

    @Test
    fun testFourKFrameStaysOffHeap() {
        val width = FrameMemoryHelper.MAX_WIDTH
        val height = FrameMemoryHelper.MAX_HEIGHT
        val rgba = rgba(width, height)
        val sum = checksum(rgba.duplicate())
        val req =
            InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "frame",
                modality = Modality.TEXT_LLM,
            )
        val attached = FrameMemoryHelper.attach(req, rgba, width, height)
        FrameMemoryHelper.map(attached.frameMemory!!).use { frame ->
            assertEquals(3840, frame.width)
            assertEquals(2160, frame.height)
            assertTrue(frame.pixels.isDirect)
            assertFalse(frame.pixels.hasArray())
            assertEquals(width * height * 4, frame.pixels.remaining())
            assertEquals(sum, checksum(frame.pixels))
        }
    }

    @Test
    fun testRejectsAbove4k() {
        val rgba = ByteBuffer.allocate(4)
        val req =
            InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "x",
                modality = Modality.TEXT_LLM,
            )
        val error =
            runCatching {
                FrameMemoryHelper.attach(req, rgba, FrameMemoryHelper.MAX_WIDTH + 1, 1)
            }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    private fun rgba(
        width: Int,
        height: Int,
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.BIG_ENDIAN)
        var i = 0
        val pixels = width * height
        while (i < pixels) {
            buf.putInt(i * -1640531527)
            i++
        }
        buf.flip()
        return buf
    }

    private fun checksum(buf: ByteBuffer): Int {
        val view = buf.duplicate()
        view.order(ByteOrder.BIG_ENDIAN)
        var sum = 1
        while (view.remaining() >= 4) {
            sum = 31 * sum + view.int
        }
        return sum
    }
}
