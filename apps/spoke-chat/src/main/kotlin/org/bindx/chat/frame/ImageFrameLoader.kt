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
    const val MAX_PATCH_EDGE = 1024
    const val JPEG_QUALITY = 85

    fun load(
        context: Context,
        uri: Uri,
        maxEdge: Int = MAX_PATCH_EDGE,
    ): RgbaImage {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openStream(resolver, uri) ?: throw IllegalArgumentException("Could not open image")
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Not an image")
        }
        val targetEdge = if (maxEdge > 0) maxEdge else FrameMemoryHelper.MAX_WIDTH
        val sample =
            RgbaFrame.inSampleSize(
                bounds.outWidth,
                bounds.outHeight,
                targetEdge,
                targetEdge,
            )
        val decoded =
            openStream(resolver, uri)?.use {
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
                targetEdge,
                targetEdge,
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
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val bytes = out.toByteArray()
            val pixels = java.nio.ByteBuffer.allocateDirect(bytes.size)
            pixels.put(bytes)
            pixels.flip()
            return RgbaImage(pixels, width, height, FrameMemoryHelper.FORMAT_JPEG)
        } finally {
            scaled.recycle()
        }
    }

    private fun openStream(resolver: ContentResolver, uri: Uri): java.io.InputStream? =
        if (uri.scheme == "file") {
            uri.path?.let { java.io.File(it) }?.takeIf { it.exists() && it.canRead() }?.let { java.io.FileInputStream(it) }
        } else {
            resolver.openInputStream(uri)
        }

    private fun readOrientation(
        resolver: ContentResolver,
        uri: Uri,
    ): Int = try {
        openStream(resolver, uri)?.use { stream ->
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
