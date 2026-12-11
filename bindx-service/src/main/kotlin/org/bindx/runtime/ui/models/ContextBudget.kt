package org.bindx.runtime.ui.models

import org.bindx.runtime.common.contextSliderDown as commonSliderDown
import org.bindx.runtime.common.contextSliderUp as commonSliderUp
import org.bindx.runtime.common.snapContextSlider as commonSnapSlider
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.PeakResourceInput
import org.bindx.runtime.engine.PeakResourcePredictor
import org.bindx.runtime.storage.AttentionLayout

/** Text and vision context slider (ENG-16.3.2). Not powers of two. */
const val TEXT_CONTEXT_SLIDER_MIN = org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_MIN
const val TEXT_CONTEXT_SLIDER_MAX = org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_MAX
const val TEXT_CONTEXT_SLIDER_STEP = org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_STEP

/** Typed context entry (ENG-16.3.3). Not rounded to [TEXT_CONTEXT_SLIDER_STEP]. */
const val TEXT_CONTEXT_TYPED_MIN = org.bindx.runtime.common.TEXT_CONTEXT_TYPED_MIN
const val TEXT_CONTEXT_TYPED_MAX = org.bindx.runtime.common.TEXT_CONTEXT_TYPED_MAX
const val CLOUD_CONTEXT_MAX = org.bindx.runtime.common.CLOUD_CONTEXT_MAX

/** Compose [androidx.compose.material3.Slider] stops between the endpoints. */
const val TEXT_CONTEXT_SLIDER_STOPS = org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_STOPS

fun textVisionContextSteps(): List<Int> = org.bindx.runtime.common.textVisionContextSteps()

/** Audio and image keep their preset lists. Everything else uses the linear text slider. */
internal fun usesLinearContextSlider(modality: String): Boolean = org.bindx.runtime.common.usesLinearContextSlider(modality)

/** Clamp to the typed bounds. Does not round to the slider step. */
fun clampTypedContext(value: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int =
    org.bindx.runtime.common.clampTypedContext(value, maxBound)

/** Null when [raw] is not an integer. A value outside 512..[maxBound] clamps to the nearer bound. */
fun parseTypedContext(raw: String, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int? =
    org.bindx.runtime.common.parseTypedContext(raw, maxBound)

/** Nearest slider step inside 512..[sliderMax]. Used only when the user moves the slider. */
fun snapContextSlider(
    value: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int = commonSnapSlider(value, sliderMax, maxBound)

fun contextSliderDown(
    current: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int = commonSliderDown(current, sliderMax, maxBound)

fun contextSliderUp(
    current: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int = commonSliderUp(current, sliderMax, maxBound)

/** Stops between the endpoints for a slider whose top is [sliderMax]. */
fun contextSliderStops(sliderMax: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int =
    org.bindx.runtime.common.contextSliderStops(sliderMax, maxBound)

/** Five labels from 512 to [sliderMax], on the 512 step. */
fun contextSliderTickLabels(sliderMax: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): List<Int> =
    org.bindx.runtime.common.contextSliderTickLabels(sliderMax, maxBound)

internal fun formatContextLabel(tokens: Int): String = org.bindx.runtime.common.formatContextLabel(tokens)

/**
 * Saved text/vision context stays as stored (clamped, not stepped).
 * Audio and image snap to the nearest preset, which is the existing sheet.
 */
internal fun initialContextSelection(
    linear: Boolean,
    savedOrRecommended: Int,
    steps: List<Int>,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int = org.bindx.runtime.common.initialContextSelection(linear, savedOrRecommended, steps, maxBound)

internal fun contextLoadAccelerator(
    fileUri: String,
    preference: AccelerationPreference,
): LoadAccelerator = org.bindx.runtime.common.contextLoadAccelerator(fileUri, preference)

internal fun contextHasProjector(fileUri: String, projectorUri: String?): Boolean = org.bindx.runtime.common.contextHasProjector(fileUri, projectorUri)

typealias ContextBudgetAssessment = org.bindx.runtime.common.ContextBudgetAssessment
typealias ContextBudget = org.bindx.runtime.common.ContextBudget

/** RAM left unused after weights, KV, and scratch. */
const val CONTEXT_RAM_BUFFER_BYTES: Long = org.bindx.runtime.common.CONTEXT_RAM_BUFFER_BYTES

/**
 * Scratch grows from about 250 MB at 4K to about 900 MB at 256K.
 * Below 4K it stays at the 4K figure.
 */
internal fun contextScratchBytes(nCtx: Int): Long = org.bindx.runtime.common.contextScratchBytes(nCtx)

/**
 * KV bytes at [nCtx]. [layout] is the GGUF or manifest geometry, FP16.
 * Without that geometry the dense per-token estimate is used.
 */
internal fun contextKvBytes(nCtx: Int, weightBytes: Long, layout: AttentionLayout?): Long {
    if (layout != null && layout.headDim > 0 && layout.kvHeadsPerLayer.isNotEmpty()) {
        return layout.kvBytes(nCtx)
    }
    val weights = weightBytes.takeIf { it > 0L } ?: PeakResourcePredictor.DEFAULT_TEXT_WEIGHT_BYTES
    return nCtx.toLong() * PeakResourcePredictor.kvBytesPerToken(weights)
}

internal fun contextFootprintBytes(
    nCtx: Int,
    weightBytes: Long,
    layout: AttentionLayout?,
    moeCacheBytes: Long = 0L,
): Long {
    val rawWeights = weightBytes.takeIf { it > 0L } ?: PeakResourcePredictor.DEFAULT_TEXT_WEIGHT_BYTES
    val weights = if (moeCacheBytes > 0L) minOf(rawWeights, 2000L * 1024L * 1024L) + moeCacheBytes else rawWeights
    val kv = contextKvBytes(nCtx, weights, layout)
    val effectiveKv = if (moeCacheBytes > 0L && layout == null) kv / 2L else kv
    return weights + effectiveKv + contextScratchBytes(nCtx)
}

internal fun contextSliderCeiling(declaredContext: Int): Int = org.bindx.runtime.common.contextSliderCeiling(declaredContext)

/**
 * Highest 512-step the slider may offer.
 * Weights + KV + scratch (plus projector / caches / accelerator workspace) stay within
 * [totalRamBytes] minus a 1 GB buffer (11 GB on a 12 GB phone, 7 GB on an 8 GB phone).
 * Unread RAM keeps the 32768 ceiling.
 */
internal fun maxContextSliderTokens(
    weightBytes: Long,
    totalRamBytes: Long,
    layout: AttentionLayout? = null,
    declaredContext: Int = layout?.declaredContext ?: 0,
    accelerator: LoadAccelerator = LoadAccelerator.CPU,
    hasProjector: Boolean = false,
    cachedBinaryBytes: Long = 0L,
    moeCacheBytes: Long = 0L,
): Int {
    val ceiling = contextSliderCeiling(declaredContext)
    if (totalRamBytes <= 0L) return minOf(TEXT_CONTEXT_SLIDER_MAX, ceiling)
    val budget = totalRamBytes - CONTEXT_RAM_BUFFER_BYTES
    val extraBytes = (if (hasProjector) PeakResourcePredictor.PROJECTOR_BYTES else 0L) +
        cachedBinaryBytes.coerceAtLeast(0L)
    fun fits(n: Int): Boolean {
        val layoutFootprint = contextFootprintBytes(n, weightBytes, layout, moeCacheBytes) + extraBytes
        if (layoutFootprint > budget) return false
        if (layout == null) {
            val peak = PeakResourcePredictor.estimate(
                PeakResourceInput(
                    weightBytes = weightBytes,
                    accelerator = accelerator,
                    nCtx = n,
                    hasKvCache = true,
                    hasProjector = hasProjector,
                    cachedBinaryBytes = cachedBinaryBytes,
                    moeCacheBytes = moeCacheBytes,
                ),
            )
            if (peak.totalBytes > budget) return false
        }
        return true
    }
    if (!fits(TEXT_CONTEXT_SLIDER_MIN)) return TEXT_CONTEXT_SLIDER_MIN
    if (fits(ceiling)) return ceiling
    var best = TEXT_CONTEXT_SLIDER_MIN
    var low = 0
    var high = (ceiling - TEXT_CONTEXT_SLIDER_MIN) / TEXT_CONTEXT_SLIDER_STEP
    while (low <= high) {
        val mid = (low + high) ushr 1
        val n = TEXT_CONTEXT_SLIDER_MIN + mid * TEXT_CONTEXT_SLIDER_STEP
        if (fits(n)) {
            best = n
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return best
}
