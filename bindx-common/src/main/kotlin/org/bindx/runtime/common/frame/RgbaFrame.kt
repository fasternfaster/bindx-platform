package org.bindx.runtime.common.frame

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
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

    /** Gemma 4 soft-token visual budget geometry (`VIS-05.1`): 16x16 patches with 3x3 pooling = 48x48 px/token. */
    const val GEMMA_SOFT_TOKEN_PX = 48
    const val GEMMA_DEFAULT_SOFT_TOKENS = 280
    const val GEMMA_MAX_SOFT_TOKENS = 1120
    val GEMMA_SOFT_TOKEN_BUDGETS = listOf(70, 140, 280, 560, 1120)
    const val GEMMA_MAX_PIXELS = GEMMA_MAX_SOFT_TOKENS * GEMMA_SOFT_TOKEN_PX * GEMMA_SOFT_TOKEN_PX

    fun isGemmaVisionModel(modelId: String?, modelName: String? = null): Boolean =
        listOfNotNull(modelId, modelName).any {
            it.contains("gemma-4", ignoreCase = true) ||
                it.contains("gemma 4", ignoreCase = true) ||
                it.contains("gemma4", ignoreCase = true)
        }

    data class VisionTokenBudget(
        val tokenBudget: Int,
        val patchPx: Int = GEMMA_SOFT_TOKEN_PX,
        val minTokens: Int = 1,
        val maxTokens: Int = Int.MAX_VALUE,
    )

    /**
     * Fits [srcWidth]x[srcHeight] into [tokenBudget] visual tokens (each [patchPx]x[patchPx] px),
     * preserving aspect ratio with output width and height divisible by [patchPx] and bounded by
     * [FrameMemoryHelper.MAX_EDGE] and [FrameMemoryHelper.MAX_PIXELS].
     */
    fun fittedSizeForTokens(
        srcWidth: Int,
        srcHeight: Int,
        tokenBudget: Int,
        patchPx: Int,
        minTokens: Int = 1,
        maxTokens: Int = Int.MAX_VALUE,
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || tokenBudget <= 0 || patchPx <= 0) {
            throw IllegalArgumentException("Frame size, token budget, and patchPx must be positive")
        }
        val minT = minTokens.coerceAtLeast(1)
        val maxT = maxTokens.coerceAtLeast(minT)
        val budget = tokenBudget.coerceIn(minT, maxT)
        val maxPx = min(
            budget.toDouble() * patchPx.toDouble() * patchPx.toDouble(),
            FrameMemoryHelper.MAX_PIXELS.toDouble(),
        )
        val edgeScale = FrameMemoryHelper.MAX_EDGE.toDouble() / max(srcWidth, srcHeight).toDouble()
        val areaScale = sqrt(maxPx / (srcWidth.toDouble() * srcHeight.toDouble()))
        val scale = min(1.0, min(areaScale, edgeScale))
        val maxColsPerAxis = max(1, FrameMemoryHelper.MAX_EDGE / patchPx)
        var cols = max(1, floor((srcWidth * scale) / patchPx).toInt()).coerceAtMost(maxColsPerAxis)
        var rows = max(1, floor((srcHeight * scale) / patchPx).toInt()).coerceAtMost(maxColsPerAxis)
        val maxTokensByPixels = max(1L, FrameMemoryHelper.MAX_PIXELS / (patchPx.toLong() * patchPx.toLong()))
        val effectiveBudget = min(budget.toLong(), maxTokensByPixels)
        while (cols.toLong() * rows.toLong() > effectiveBudget && (cols > 1 || rows > 1)) {
            if (cols >= rows && cols > 1) cols-- else if (rows > 1) rows-- else cols--
        }
        return (cols * patchPx) to (rows * patchPx)
    }

    /**
     * Fits [srcWidth]x[srcHeight] into [softTokenBudget] soft tokens (each 48x48 px), preserving aspect ratio
     * with output width and height divisible by 48 (`VIS-05.1`).
     */
    fun fittedSizeForSoftTokens(
        srcWidth: Int,
        srcHeight: Int,
        softTokenBudget: Int = GEMMA_DEFAULT_SOFT_TOKENS,
    ): Pair<Int, Int> = fittedSizeForTokens(
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        tokenBudget = softTokenBudget,
        patchPx = GEMMA_SOFT_TOKEN_PX,
        minTokens = 1,
        maxTokens = GEMMA_MAX_SOFT_TOKENS,
    )

    fun estimateSoftTokens(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val cols = max(1, (width + GEMMA_SOFT_TOKEN_PX - 1) / GEMMA_SOFT_TOKEN_PX)
        val rows = max(1, (height + GEMMA_SOFT_TOKEN_PX - 1) / GEMMA_SOFT_TOKEN_PX)
        return (cols * rows).coerceAtMost(GEMMA_MAX_SOFT_TOKENS)
    }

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
