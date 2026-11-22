package org.bindx.runtime.common.frame

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import org.bindx.core.FrameMemoryHelper

/** Decodes a content or file URI into the compressed JPEG / RGBA bytes Lane 3 expects. */
object ImageFrameLoader {
    const val MAX_PATCH_EDGE = 1024
    const val JPEG_QUALITY = 85

    fun load(
        context: Context,
        uri: Uri,
        maxEdge: Int = MAX_PATCH_EDGE,
        softTokenBudget: Int? = null,
    ): RgbaImage {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openStream(resolver, uri) ?: throw IllegalArgumentException("Could not open image")
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Not an image")
        }
        val targetEdge = if (maxEdge > 0) maxEdge else FrameMemoryHelper.MAX_WIDTH
        val sampleEdge = if (softTokenBudget != null) {
            val (tw, th) = RgbaFrame.fittedSizeForSoftTokens(bounds.outWidth, bounds.outHeight, softTokenBudget)
            maxOf(tw, th)
        } else {
            targetEdge
        }
        val sample =
            RgbaFrame.inSampleSize(
                bounds.outWidth,
                bounds.outHeight,
                sampleEdge,
                sampleEdge,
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
        return encodeBitmap(oriented, targetEdge, recycleSource = true, softTokenBudget = softTokenBudget)
    }

    /** Encodes an in-memory [Bitmap] into an [RgbaImage] fitted to [softTokenBudget] or [maxEdge]. */
    fun encodeBitmap(
        source: Bitmap,
        maxEdge: Int = MAX_PATCH_EDGE,
        recycleSource: Boolean = false,
        softTokenBudget: Int? = null,
    ): RgbaImage {
        val targetEdge = if (maxEdge > 0) maxEdge else FrameMemoryHelper.MAX_WIDTH
        val (width, height) = if (softTokenBudget != null) {
            RgbaFrame.fittedSizeForSoftTokens(source.width, source.height, softTokenBudget)
        } else {
            RgbaFrame.fittedSize(
                source.width,
                source.height,
                targetEdge,
                targetEdge,
            )
        }
        val scaled =
            if (source.width == width && source.height == height) {
                source
            } else {
                Bitmap.createScaledBitmap(source, width, height, true).also {
                    if (recycleSource && it != source) source.recycle()
                }
            }
        try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val bytes = out.toByteArray()
            val pixels = ByteBuffer.allocateDirect(bytes.size)
            pixels.put(bytes)
            pixels.flip()
            return RgbaImage(pixels, width, height, FrameMemoryHelper.FORMAT_JPEG)
        } finally {
            if (recycleSource || scaled != source) {
                scaled.recycle()
            }
        }
    }

    private fun openStream(resolver: ContentResolver, uri: Uri): InputStream? = if (uri.scheme == "file" || uri.scheme.isNullOrBlank()) {
        val path = uri.path ?: uri.toString().removePrefix("file://")
        File(path).takeIf { it.exists() && it.canRead() }?.let { FileInputStream(it) }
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
