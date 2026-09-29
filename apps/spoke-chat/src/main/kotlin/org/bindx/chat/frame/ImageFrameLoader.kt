package org.bindx.chat.frame

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import org.bindx.core.FrameMemoryHelper

/** Decodes a content URI into the RGBA bytes Lane 3 expects. */
object ImageFrameLoader {
    fun load(
        context: Context,
        uri: Uri,
    ): RgbaImage {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = resolver.openInputStream(uri) ?: throw IllegalArgumentException("Could not open image")
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Not an image")
        }
        val sample =
            RgbaFrame.inSampleSize(
                bounds.outWidth,
                bounds.outHeight,
                FrameMemoryHelper.MAX_WIDTH,
                FrameMemoryHelper.MAX_HEIGHT,
            )
        val decoded =
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(
                    it,
                    null,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )
            } ?: throw IllegalArgumentException("Could not decode image")
        val oriented = applyOrientation(decoded, readOrientation(resolver, uri))
        val (width, height) =
            RgbaFrame.fittedSize(
                oriented.width,
                oriented.height,
                FrameMemoryHelper.MAX_WIDTH,
                FrameMemoryHelper.MAX_HEIGHT,
            )
        val scaled =
            if (oriented.width == width && oriented.height == height) {
                oriented
            } else {
                Bitmap.createScaledBitmap(oriented, width, height, true).also {
                    if (it != oriented) oriented.recycle()
                }
            }
        try {
            val argb = IntArray(width * height)
            scaled.getPixels(argb, 0, width, 0, 0, width, height)
            val pixels = java.nio.ByteBuffer.allocateDirect(width * height * 4)
            RgbaFrame.packArgbToRgba(argb, pixels)
            return RgbaImage(pixels, width, height)
        } finally {
            scaled.recycle()
        }
    }

    private fun readOrientation(
        resolver: ContentResolver,
        uri: Uri,
    ): Int = try {
        resolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun applyOrientation(
        source: Bitmap,
        exif: Int,
    ): Bitmap {
        val fix = RgbaFrame.orientationOf(exif)
        if (fix.degrees == 0 && !fix.flipHorizontal) return source
        val matrix = Matrix()
        if (fix.degrees != 0) matrix.postRotate(fix.degrees.toFloat())
        if (fix.flipHorizontal) matrix.postScale(-1f, 1f)
        val turned = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (turned != source) source.recycle()
        return turned
    }
}
