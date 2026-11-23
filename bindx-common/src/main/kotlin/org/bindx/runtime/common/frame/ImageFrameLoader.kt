package org.bindx.runtime.common.frame

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import org.bindx.core.FrameMemoryHelper

data class LoadedFrame(
    val image: RgbaImage,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

/** Decodes a content or file URI into the compressed JPEG / RGBA bytes Lane 3 expects. */
object ImageFrameLoader {
    const val MAX_PATCH_EDGE = 1024
    const val JPEG_QUALITY = 85
    const val CROP_JPEG_QUALITY = 92

    fun load(
        context: Context,
        uri: Uri,
        maxEdge: Int = MAX_PATCH_EDGE,
        softTokenBudget: Int? = null,
        visionTokenBudget: RgbaFrame.VisionTokenBudget? = null,
    ): RgbaImage = loadWithMeta(context, uri, maxEdge, softTokenBudget, visionTokenBudget).image

    fun loadWithMeta(
        context: Context,
        uri: Uri,
        maxEdge: Int = MAX_PATCH_EDGE,
        softTokenBudget: Int? = null,
        visionTokenBudget: RgbaFrame.VisionTokenBudget? = null,
    ): LoadedFrame {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openStream(resolver, uri) ?: throw IllegalArgumentException("Could not open image")
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Not an image")
        }
        val exif = readOrientation(resolver, uri)
        val fix = RgbaFrame.orientationOf(exif)
        val (sourceWidth, sourceHeight) = if (fix.degrees == 90 || fix.degrees == 270) {
            bounds.outHeight to bounds.outWidth
        } else {
            bounds.outWidth to bounds.outHeight
        }
        val targetEdge = if (maxEdge > 0) maxEdge else FrameMemoryHelper.MAX_EDGE
        val sampleEdge = when {
            visionTokenBudget != null -> {
                val (tw, th) = RgbaFrame.fittedSizeForTokens(
                    sourceWidth,
                    sourceHeight,
                    visionTokenBudget.tokenBudget,
                    visionTokenBudget.patchPx,
                    visionTokenBudget.minTokens,
                    visionTokenBudget.maxTokens,
                )
                maxOf(tw, th)
            }
            softTokenBudget != null -> {
                val (tw, th) = RgbaFrame.fittedSizeForSoftTokens(sourceWidth, sourceHeight, softTokenBudget)
                maxOf(tw, th)
            }
            else -> targetEdge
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
        val oriented = applyOrientation(decoded, exif)
        val encoded = encodeBitmap(
            oriented,
            targetEdge,
            recycleSource = true,
            softTokenBudget = softTokenBudget,
            visionTokenBudget = visionTokenBudget,
        )
        return LoadedFrame(encoded, sourceWidth, sourceHeight)
    }

    /**
     * Decodes only [leftPx, topPx, rightPx, bottomPx] in EXIF-oriented native pixel coordinates
     * using [BitmapRegionDecoder] and writes a JPEG to [outFile]. Returns `(width, height)`.
     */
    fun cropRegionToFile(
        context: Context,
        uri: Uri,
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
        outFile: File,
    ): Pair<Int, Int> {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = openStream(resolver, uri) ?: throw IllegalArgumentException("Could not open image")
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) throw IllegalArgumentException("Not an image")
        val exif = readOrientation(resolver, uri)
        val sensorRect = orientedRectToSensor(leftPx, topPx, rightPx, bottomPx, rawW, rawH, exif)
        val regionBitmap = openStream(resolver, uri)?.use { stream ->
            @Suppress("DEPRECATION")
            val decoder = BitmapRegionDecoder.newInstance(stream, false)
                ?: throw IllegalArgumentException("Could not create region decoder")
            try {
                decoder.decodeRegion(sensorRect, BitmapFactory.Options())
            } finally {
                decoder.recycle()
            }
        } ?: throw IllegalArgumentException("Could not decode image region")
        val oriented = applyOrientation(regionBitmap, exif)
        return try {
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { fos ->
                if (!oriented.compress(Bitmap.CompressFormat.JPEG, CROP_JPEG_QUALITY, fos)) {
                    throw IllegalStateException("Failed to encode cropped JPEG")
                }
            }
            oriented.width to oriented.height
        } finally {
            oriented.recycle()
        }
    }

    internal fun orientedRectToSensor(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        rawW: Int,
        rawH: Int,
        exif: Int,
    ): Rect {
        val fix = RgbaFrame.orientationOf(exif)
        fun toSensor(ox: Int, oy: Int): Pair<Int, Int> = when (fix.degrees) {
            0 -> (if (fix.flipHorizontal) rawW - ox else ox) to oy
            90 -> oy to (if (fix.flipHorizontal) ox else rawH - ox)
            180 -> (if (fix.flipHorizontal) ox else rawW - ox) to (rawH - oy)
            270 -> (rawW - oy) to (if (fix.flipHorizontal) rawH - ox else ox)
            else -> ox to oy
        }
        val (sx1, sy1) = toSensor(left, top)
        val (sx2, sy2) = toSensor(right, bottom)
        val l = minOf(sx1, sx2).coerceIn(0, rawW - 1)
        val t = minOf(sy1, sy2).coerceIn(0, rawH - 1)
        val r = maxOf(sx1, sx2).coerceIn(l + 1, rawW)
        val b = maxOf(sy1, sy2).coerceIn(t + 1, rawH)
        return Rect(l, t, r, b)
    }

    /** Encodes an in-memory [Bitmap] into an [RgbaImage] fitted to [visionTokenBudget], [softTokenBudget], or [maxEdge]. */
    fun encodeBitmap(
        source: Bitmap,
        maxEdge: Int = MAX_PATCH_EDGE,
        recycleSource: Boolean = false,
        softTokenBudget: Int? = null,
        visionTokenBudget: RgbaFrame.VisionTokenBudget? = null,
    ): RgbaImage {
        val targetEdge = if (maxEdge > 0) maxEdge else FrameMemoryHelper.MAX_EDGE
        val (width, height) = when {
            visionTokenBudget != null -> RgbaFrame.fittedSizeForTokens(
                source.width,
                source.height,
                visionTokenBudget.tokenBudget,
                visionTokenBudget.patchPx,
                visionTokenBudget.minTokens,
                visionTokenBudget.maxTokens,
            )
            softTokenBudget != null -> RgbaFrame.fittedSizeForSoftTokens(source.width, source.height, softTokenBudget)
            else -> RgbaFrame.fittedSize(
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
