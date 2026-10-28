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
        val input = FrameMemoryHelper.FrameInput(rgba, 1, 1)
        FrameMemoryHelper.closeAll(FrameMemoryHelper.attachFrames(req, listOf(input)).frameMemories)
        val attached = FrameMemoryHelper.attachFrames(req, listOf(input))
        assertEquals("what is this", attached.prompt)
        FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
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

    @Test
    fun fitsInside1024PatchCeilingPreservingAspect() {
        assertEquals(1024, RgbaFrame.MAX_PATCH_EDGE)
        val (w, h) = RgbaFrame.fittedSize(4000, 3000, RgbaFrame.MAX_PATCH_EDGE, RgbaFrame.MAX_PATCH_EDGE)
        assertEquals(1024, w)
        assertEquals(768, h)
        val (tallW, tallH) = RgbaFrame.fittedSize(2000, 4000, RgbaFrame.MAX_PATCH_EDGE, RgbaFrame.MAX_PATCH_EDGE)
        assertEquals(512, tallW)
        assertEquals(1024, tallH)
    }

    @Test
    fun inSampleSizeRespectsTargetEdge() {
        assertEquals(2, RgbaFrame.inSampleSize(4000, 3000, 1024, 1024))
        assertEquals(1, RgbaFrame.inSampleSize(1000, 750, 1024, 1024))
    }

    @Test
    fun compressedJpegAttachesAndMapsFormat() {
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x12, 0x34)
        val req = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "look at this compressed photo",
            modality = Modality.VISION,
        )
        val attached = FrameMemoryHelper.attachFrames(
            req,
            listOf(RgbaImage(java.nio.ByteBuffer.wrap(jpegHeader), 1024, 768, FrameMemoryHelper.FORMAT_JPEG).toFrameInput()),
        )
        try {
            FrameMemoryHelper.map(attached.frameMemories.single()).use { mapped ->
                assertEquals(1024, mapped.width)
                assertEquals(768, mapped.height)
                assertEquals(FrameMemoryHelper.FORMAT_JPEG, mapped.format)
                val readBack = ByteArray(jpegHeader.size)
                mapped.pixels.get(readBack)
                assertEquals(0xFF.toByte(), readBack[0])
                assertEquals(0xD8.toByte(), readBack[1])
                assertEquals(0xFF.toByte(), readBack[2])
                assertEquals(0xE0.toByte(), readBack[3])
            }
        } finally {
            FrameMemoryHelper.closeAll(attached.frameMemories)
        }
    }

    @Test
    fun threeLoadedImagesTravelInOneRequestInOrder() {
        val images = (1..3).map { n ->
            val buf = ByteBuffer.allocateDirect(4)
            RgbaFrame.packArgbToRgba(intArrayOf(0xFF000000.toInt() or (n * 0x10)), buf)
            RgbaImage(buf, 1, 1, FrameMemoryHelper.FORMAT_RGBA_8888)
        }
        val req = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "same face?", modality = Modality.VISION)
        val attached = FrameMemoryHelper.attachFrames(req, images.map { it.toFrameInput() })
        try {
            assertEquals(3, attached.frameMemories.size)
            FrameMemoryHelper.mapAll(attached.frameMemories).use { mapped ->
                for (i in 0 until 3) {
                    val bytes = ByteArray(4)
                    mapped[i].pixels.get(bytes)
                    assertEquals((i + 1) * 0x10, bytes[2].toInt() and 0xFF)
                }
            }
        } finally {
            FrameMemoryHelper.closeAll(attached.frameMemories)
        }
    }
}
