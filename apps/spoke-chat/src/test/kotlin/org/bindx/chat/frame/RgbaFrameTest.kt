package org.bindx.chat.frame

import java.nio.ByteBuffer
import java.util.UUID
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RgbaFrameTest {
    @Test
    fun packsArgbIntAsRgbaBytes() {
        val argb = intArrayOf(0xFF112233.toInt(), 0x8000FF00.toInt())
        val dest = ByteBuffer.allocateDirect(8)
        RgbaFrame.packArgbToRgba(argb, dest)
        val bytes = ByteArray(8)
        dest.duplicate().get(bytes)
        assertEquals(0x11, bytes[0].toInt() and 0xFF)
        assertEquals(0x22, bytes[1].toInt() and 0xFF)
        assertEquals(0x33, bytes[2].toInt() and 0xFF)
        assertEquals(0xFF, bytes[3].toInt() and 0xFF)
        assertEquals(0x00, bytes[4].toInt() and 0xFF)
        assertEquals(0xFF, bytes[5].toInt() and 0xFF)
        assertEquals(0x00, bytes[6].toInt() and 0xFF)
        assertEquals(0x80, bytes[7].toInt() and 0xFF)
    }

    @Test
    fun fitsInside4kWithoutUpscaling() {
        assertEquals(100 to 80, RgbaFrame.fittedSize(100, 80, 3840, 2160))
        assertEquals(2880 to 2160, RgbaFrame.fittedSize(8000, 6000, 3840, 2160))
        assertEquals(3840 to 960, RgbaFrame.fittedSize(4000, 1000, 3840, 2160))
    }

    @Test
    fun subsamplesOnlyWhenBothSidesStayAboveTheCap() {
        assertEquals(1, RgbaFrame.inSampleSize(100, 80, 3840, 2160))
        assertEquals(1, RgbaFrame.inSampleSize(4000, 3000, 3840, 2160))
        assertEquals(2, RgbaFrame.inSampleSize(8000, 6000, 3840, 2160))
    }

    @Test
    fun cameraRotate90IsNinetyDegrees() {
        val turned = RgbaFrame.orientationOf(6)
        assertEquals(90, turned.degrees)
        assertEquals(false, turned.flipHorizontal)
        val transverse = RgbaFrame.orientationOf(7)
        assertEquals(270, transverse.degrees)
        assertEquals(true, transverse.flipHorizontal)
    }

    @Test
    fun packedBytesRoundTripOnTheLaneAndCanAttachTwice() {
        val argb = intArrayOf(0xFF112233.toInt())
        val rgba = ByteBuffer.allocateDirect(4)
        RgbaFrame.packArgbToRgba(argb, rgba)
        val req =
            InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "what is this",
                modality = Modality.TEXT_LLM,
            )
        FrameMemoryHelper.attach(req, rgba, 1, 1).frameMemory!!.close()
        val attached = FrameMemoryHelper.attach(req, rgba, 1, 1)
        assertEquals("what is this", attached.prompt)
        FrameMemoryHelper.map(attached.frameMemory!!).use { frame ->
            assertEquals(1, frame.width)
            assertEquals(1, frame.height)
            assertTrue(frame.pixels.isDirect)
            val bytes = ByteArray(4)
            frame.pixels.get(bytes)
            assertEquals(0x11, bytes[0].toInt() and 0xFF)
            assertEquals(0x22, bytes[1].toInt() and 0xFF)
            assertEquals(0x33, bytes[2].toInt() and 0xFF)
            assertEquals(0xFF, bytes[3].toInt() and 0xFF)
        }
    }
}
