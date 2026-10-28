package org.bindx.runtime.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import java.nio.ByteBuffer
import org.bindx.core.FrameMemoryHelper

/**
 * Decodes request images to the stored pixel values. BitmapFactory converts PNGs with gAMA/cHRM
 * (or an ICC profile) to sRGB by default, which shifts the values; diffusers/PIL keep them. Here
 * the decode targets the file's own color space, so no conversion runs, and the pixels are read
 * with copyPixelsToBuffer (getPixels would convert to sRGB). Alpha is not premultiplied.
 */
object RawImageDecoder {

    /** Decoded image as ARGB ints with the stored RGB values. */
    class Pixels(val width: Int, val height: Int, val argb: IntArray)

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Pixels {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, offset, length, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "cannot decode image" }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
            inScaled = false
            val cs = bounds.outColorSpace
            inPreferredColorSpace = if (cs != null && cs.model == ColorSpace.Model.RGB) cs else ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, offset, length, opts)
            ?: throw IllegalArgumentException("cannot decode image")
        try {
            check(bmp.config == Bitmap.Config.ARGB_8888) { "decoded config ${bmp.config}" }
            val buf = ByteBuffer.allocate(bmp.width * bmp.height * 4)
            bmp.copyPixelsToBuffer(buf)
            return Pixels(bmp.width, bmp.height, rgbaToArgb(buf.array(), 0))
        } finally {
            bmp.recycle()
        }
    }

    fun decodeFile(path: String): Pixels = decode(java.io.File(path).readBytes())

    /** A mapped Lane 3 frame: RGBA_8888 as is, JPEG/PNG through [decode]. */
    fun decode(frame: FrameMemoryHelper.MappedFrame): Pixels {
        val src = frame.pixels.duplicate()
        val bytes = ByteArray(src.remaining()).also { src.get(it) }
        return if (frame.format == FrameMemoryHelper.FORMAT_RGBA_8888) {
            Pixels(frame.width, frame.height, rgbaToArgb(bytes, 0))
        } else {
            decode(bytes)
        }
    }

    private fun rgbaToArgb(rgba: ByteArray, offset: Int): IntArray = IntArray((rgba.size - offset) / 4) { i ->
        val o = offset + i * 4
        ((rgba[o + 3].toInt() and 0xFF) shl 24) or ((rgba[o].toInt() and 0xFF) shl 16) or
            ((rgba[o + 1].toInt() and 0xFF) shl 8) or (rgba[o + 2].toInt() and 0xFF)
    }

    /** Bilinear resize of ARGB pixels (half-pixel centers, as PIL BILINEAR when upscaling). */
    fun resize(p: Pixels, w: Int, h: Int): Pixels {
        if (p.width == w && p.height == h) return p
        val out = IntArray(w * h)
        val sx = p.width.toFloat() / w
        val sy = p.height.toFloat() / h
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (p.height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, p.height - 1)
            val wy = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (p.width - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, p.width - 1)
                val wx = fx - x0
                var v = 0
                for (shift in intArrayOf(24, 16, 8, 0)) {
                    fun c(px: Int) = (px ushr shift) and 0xFF
                    val top = c(p.argb[y0 * p.width + x0]) * (1 - wx) + c(p.argb[y0 * p.width + x1]) * wx
                    val bot = c(p.argb[y1 * p.width + x0]) * (1 - wx) + c(p.argb[y1 * p.width + x1]) * wx
                    v = v or (((top * (1 - wy) + bot * wy) + 0.5f).toInt().coerceIn(0, 255) shl shift)
                }
                out[y * w + x] = v
            }
        }
        return Pixels(w, h, out)
    }
}
