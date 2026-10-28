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
        val attached = FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(rgba, width, height)))

        assertEquals("describe this", attached.prompt)
        assertEquals(1, attached.frameMemories.size)

        FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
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
        val attached = FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(rgba, width, height)))
        FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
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
                FrameMemoryHelper.attachFrames(
                    req,
                    listOf(FrameMemoryHelper.FrameInput(rgba, FrameMemoryHelper.MAX_WIDTH + 1, 1)),
                )
            }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun testThreeFramesKeepOrderAndEachMapsToItsOwnBytes() {
        val inputs = listOf(
            FrameMemoryHelper.FrameInput(rgba(4, 2), 4, 2),
            FrameMemoryHelper.FrameInput(rgba(8, 8), 8, 8),
            FrameMemoryHelper.FrameInput(rgba(2, 6), 2, 6),
        )
        val sums = inputs.map { checksum(it.bytes.duplicate()) }
        val req = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "same face?", modality = Modality.VISION)
        val attached = FrameMemoryHelper.attachFrames(req, inputs)
        assertEquals(3, attached.frameMemories.size)

        FrameMemoryHelper.mapAll(attached.frameMemories).use { mapped ->
            assertEquals(3, mapped.size)
            val dims = (0 until mapped.size).map { mapped[it].width to mapped[it].height }
            assertEquals(listOf(4 to 2, 8 to 8, 2 to 6), dims)
            for (i in 0 until mapped.size) {
                assertTrue(mapped[i].pixels.isDirect)
                assertEquals(sums[i], checksum(mapped[i].pixels))
            }
        }
    }

    @Test
    fun testMoreThanTenFramesAreRefused() {
        val one = FrameMemoryHelper.FrameInput(rgba(1, 1), 1, 1)
        val req = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "x", modality = Modality.VISION)
        val error = runCatching {
            FrameMemoryHelper.attachFrames(req, List(FrameMemoryHelper.MAX_FRAMES + 1) { one })
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        FrameMemoryHelper.attachFrames(req, List(FrameMemoryHelper.MAX_FRAMES) { one }).let {
            assertEquals(FrameMemoryHelper.MAX_FRAMES, it.frameMemories.size)
            FrameMemoryHelper.closeAll(it.frameMemories)
        }
    }

    @Test
    fun testTotalOverBudgetIsRefusedBeforeAnyRegionIsMade() {
        val big = FrameMemoryHelper.FrameInput(rgba(2048, 1280), 2048, 1280) // 10 MiB each
        val req = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "x", modality = Modality.VISION)
        val inputs = List(5) { big } // 50 MiB > 42 MiB
        val error = runCatching { FrameMemoryHelper.attachFrames(req, inputs) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        val check = runCatching { FrameMemoryHelper.requireInputsWithinBudget(inputs) }.exceptionOrNull()
        assertTrue(check is IllegalArgumentException)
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
