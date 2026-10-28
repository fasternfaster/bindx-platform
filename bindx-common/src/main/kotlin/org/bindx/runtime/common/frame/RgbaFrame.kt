package org.bindx.runtime.common.frame

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import org.bindx.core.FrameMemoryHelper

/**
 * Shared Lane 3 pixel packing and sizing utilities (`SPOKE-07`, `ENG-13.2`).
 * Android [android.graphics.Bitmap.getPixels] returns `0xAARRGGBB`.
 * The shared-memory frame carries downsampled compressed JPEG bytes.
 */
object RgbaFrame {
    const val MAX_PATCH_EDGE = 1024
    const val MAX_FRAME_PIXELS = MAX_PATCH_EDGE * MAX_PATCH_EDGE
    const val MAX_FRAME_RGBA_BYTES = MAX_FRAME_PIXELS * 4

    data class Orientation(
        val degrees: Int,
        val flipHorizontal: Boolean,
    )

    /**
     * EXIF orientation values match [android.media.ExifInterface].
     * Flip-vertical and transverse are a rotation plus a horizontal flip.
     */
    fun orientationOf(exif: Int): Orientation = when (exif) {
        2 -> Orientation(0, true)
        3 -> Orientation(180, false)
        4 -> Orientation(180, true)
        5 -> Orientation(90, true)
        6 -> Orientation(90, false)
        7 -> Orientation(270, true)
        8 -> Orientation(270, false)
        else -> Orientation(0, false)
    }

    fun fittedSize(
        srcWidth: Int,
        srcHeight: Int,
        maxWidth: Int,
        maxHeight: Int,
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) {
            throw IllegalArgumentException("Frame size must be positive")
        }
        if (srcWidth <= maxWidth && srcHeight <= maxHeight) {
            return srcWidth to srcHeight
        }
        val scale = min(maxWidth.toDouble() / srcWidth, maxHeight.toDouble() / srcHeight)
        val width = max(1, (srcWidth * scale).toInt())
        val height = max(1, (srcHeight * scale).toInt())
        return width to height
    }

    /** Power-of-two subsample so a decode stays near the Lane 3 cap. */
    fun inSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxWidth: Int,
        maxHeight: Int,
    ): Int {
        var sample = 1
        while (sample < 32 &&
            srcWidth / (sample * 2) >= maxWidth &&
            srcHeight / (sample * 2) >= maxHeight
        ) {
            sample *= 2
        }
        return sample
    }

    fun packArgbToRgba(
        argb: IntArray,
        dest: ByteBuffer,
    ) {
        dest.clear()
        dest.order(ByteOrder.BIG_ENDIAN)
        for (pixel in argb) {
            val rgba = ((pixel and 0x00FFFFFF) shl 8) or (pixel ushr 24)
            dest.putInt(rgba)
        }
        dest.flip()
    }
}

class RgbaImage(
    val pixels: ByteBuffer,
    val width: Int,
    val height: Int,
    val format: Int = FrameMemoryHelper.FORMAT_JPEG,
) {
    /** The shape `FrameMemoryHelper.attachFrames` takes. The buffer is shared, not copied. */
    fun toFrameInput(): FrameMemoryHelper.FrameInput = FrameMemoryHelper.FrameInput(pixels, width, height, format)
}
