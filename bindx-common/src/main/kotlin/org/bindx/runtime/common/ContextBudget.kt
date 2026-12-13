package org.bindx.runtime.common

import kotlin.math.abs
import kotlin.math.roundToInt
import org.bindx.core.Modality
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.PeakEstimate
import org.bindx.runtime.engine.PeakResourceInput
import org.bindx.runtime.engine.PeakResourcePredictor

/** Text and vision context slider (ENG-16.3.2). Not powers of two. */
const val TEXT_CONTEXT_SLIDER_MIN = 512
const val TEXT_CONTEXT_SLIDER_MAX = 32_768
const val TEXT_CONTEXT_SLIDER_STEP = 512

/** Typed context entry (ENG-16.3.3). Not rounded to [TEXT_CONTEXT_SLIDER_STEP]. */
const val TEXT_CONTEXT_TYPED_MIN = 512
const val TEXT_CONTEXT_TYPED_MAX = 262_144
const val CLOUD_CONTEXT_MAX = 2_097_152

/** Compose slider stops between the default endpoints. */
const val TEXT_CONTEXT_SLIDER_STOPS =
    (TEXT_CONTEXT_SLIDER_MAX - TEXT_CONTEXT_SLIDER_MIN) / TEXT_CONTEXT_SLIDER_STEP - 1

fun textVisionContextSteps(): List<Int> = (TEXT_CONTEXT_SLIDER_MIN..TEXT_CONTEXT_SLIDER_MAX step TEXT_CONTEXT_SLIDER_STEP).toList()

/** Audio and image keep their preset lists. Everything else uses the linear text slider. */
fun usesLinearContextSlider(modality: String): Boolean {
    val mod = modality.trim().uppercase()
    return mod != Modality.TTS && mod != Modality.STT && mod != Modality.TEXT_TO_IMAGE
}

/** Clamp to the typed bounds. Does not round to the slider step. */
fun clampTypedContext(value: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int =
    value.coerceIn(TEXT_CONTEXT_TYPED_MIN, maxBound.coerceAtLeast(TEXT_CONTEXT_TYPED_MIN))

/** Null when [raw] is not an integer. A value outside 512..[maxBound] clamps to the nearer bound. */
fun parseTypedContext(raw: String, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int? {
    val value = raw.trim().toIntOrNull() ?: return null
    return clampTypedContext(value, maxBound)
}

/** Keeps a typed preset value inside the preset list's ends. Does not snap to a step. */
fun parsePresetTypedContext(raw: String, steps: List<Int>): Int? {
    if (steps.isEmpty()) return null
    val value = raw.trim().toIntOrNull() ?: return null
    return value.coerceIn(steps.min(), steps.max())
}

/** Nearest slider step inside 512..[sliderMax]. Used only when the user moves the slider. */
fun snapContextSlider(
    value: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int {
    val max = sliderCeiling(sliderMax, maxBound)
    val clamped = value.coerceIn(TEXT_CONTEXT_SLIDER_MIN, max)
    val steps = ((clamped - TEXT_CONTEXT_SLIDER_MIN).toDouble() / TEXT_CONTEXT_SLIDER_STEP).roundToInt()
    return (TEXT_CONTEXT_SLIDER_MIN + steps * TEXT_CONTEXT_SLIDER_STEP)
        .coerceIn(TEXT_CONTEXT_SLIDER_MIN, max)
}

fun contextSliderDown(
    current: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int {
    val max = sliderCeiling(sliderMax, maxBound)
    if (current > max) return max
    val snapped = snapContextSlider(current, max, maxBound)
    val lower = if (snapped < current) snapped else snapped - TEXT_CONTEXT_SLIDER_STEP
    return lower.coerceAtLeast(TEXT_CONTEXT_SLIDER_MIN)
}

fun contextSliderUp(
    current: Int,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int {
    val max = sliderCeiling(sliderMax, maxBound)
    if (current >= max) return max
    val snapped = snapContextSlider(current, max, maxBound)
    val higher = if (snapped > current) snapped else snapped + TEXT_CONTEXT_SLIDER_STEP
    return higher.coerceAtMost(max)
}

private fun sliderCeiling(sliderMax: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int =
    sliderMax.coerceIn(TEXT_CONTEXT_SLIDER_MIN, maxBound.coerceAtLeast(TEXT_CONTEXT_SLIDER_MIN))

/** Stops between the endpoints for a slider whose top is [sliderMax]. */
fun contextSliderStops(sliderMax: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): Int {
    val max = sliderCeiling(sliderMax, maxBound)
    val stepCount = (max - TEXT_CONTEXT_SLIDER_MIN) / TEXT_CONTEXT_SLIDER_STEP
    if (stepCount > 512) return 0
    return (stepCount - 1).coerceAtLeast(0)
}

/** Five labels from 512 to [sliderMax], on the 512 step. */
fun contextSliderTickLabels(sliderMax: Int, maxBound: Int = TEXT_CONTEXT_TYPED_MAX): List<Int> {
    val max = sliderCeiling(sliderMax, maxBound)
    if (max == TEXT_CONTEXT_SLIDER_MIN) return listOf(max)
    return (0..4).map { i ->
        val raw = TEXT_CONTEXT_SLIDER_MIN + ((max - TEXT_CONTEXT_SLIDER_MIN).toLong() * i / 4).toInt()
        snapContextSlider(raw, max, maxBound)
    }.distinct()
}

fun formatContextLabel(tokens: Int): String = when {
    tokens >= 1_048_576 && tokens % 1_048_576 == 0 -> "${tokens / 1_048_576}M"
    tokens >= 1_000_000 && tokens % 1_000_000 == 0 -> "${tokens / 1_000_000}M"
    tokens >= 1024 && tokens % 1024 == 0 -> "${tokens / 1024}K"
    tokens >= 1000 -> "${tokens / 1000}K"
    else -> tokens.toString()
}

/**
 * Saved text/vision context stays as stored (clamped, not stepped).
 * Audio and image snap to the nearest preset, which is the existing sheet.
 */
fun initialContextSelection(
    linear: Boolean,
    savedOrRecommended: Int,
    steps: List<Int>,
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
): Int {
    if (linear) return clampTypedContext(savedOrRecommended, maxBound)
    if (steps.isEmpty()) return savedOrRecommended
    return steps.minByOrNull { abs(it - savedOrRecommended) } ?: steps.first()
}

/**
 * Accelerator a text or vision load would use. Matches `TextInferencePath.loadAccelerator`:
 * LiteRT follows the tuning preference, a `.bin` is NPU, GGUF is GPU on an explicit GPU choice and Hexagon on an explicit NPU choice, and everything else is CPU.
 */
fun contextLoadAccelerator(
    fileUri: String,
    preference: AccelerationPreference,
): LoadAccelerator {
    val uri = fileUri.lowercase()
    return when {
        uri.endsWith(".litertlm") || uri.endsWith(".tflite") -> when (preference) {
            AccelerationPreference.CPU_ONLY -> LoadAccelerator.CPU
            AccelerationPreference.PREFER_NPU -> LoadAccelerator.NPU
            else -> LoadAccelerator.GPU
        }

        uri.endsWith(".bin") -> LoadAccelerator.NPU

        (uri.endsWith("/config.json") || uri.endsWith("%2fconfig.json") || uri == "config.json") &&
            uri.contains("qwen4") -> LoadAccelerator.GPU

        // GGUF: OpenCL on an explicit GPU choice, Hexagon HTP on an explicit NPU choice.
        uri.endsWith(".gguf") && preference == AccelerationPreference.PREFER_NPU -> LoadAccelerator.NPU
        preference == AccelerationPreference.PREFER_GPU -> LoadAccelerator.GPU

        else -> LoadAccelerator.CPU
    }
}

fun contextHasProjector(fileUri: String, projectorUri: String?): Boolean {
    if (projectorUri.isNullOrBlank()) return false
    val uri = fileUri.lowercase()
    val litert = uri.endsWith(".litertlm") || uri.endsWith(".tflite")
    return !litert && !uri.endsWith(".bin")
}

data class ContextBudgetAssessment(
    /** The context the user selected. The warning never replaces it. */
    val contextTokens: Int,
    val peak: PeakEstimate,
    val permissibleBytes: Long?,
    val overBudget: Boolean,
    val warning: String?,
    val tightForCoResidency: Boolean = false,
    val coResidencyNote: String? = null,
) {
    val peakBytes: Long get() = peak.totalBytes
}

object ContextBudget {
    const val WARNING =
        "This context is above the memory budget. The load may take several attempts, " +
            "and each failed attempt restarts the inference worker."

    const val CO_RESIDENCY_NOTE =
        "High context leaves limited RAM for concurrent modalities. Other modality contexts may be dropped when loading this context, and voice/STT models will not be preloaded automatically."

    /**
     * While `lowMemory` is false this is total RAM minus headroom, not free RAM and not
     * free RAM after residents. No ActivityManager reading means no warning.
     * Null when the budget was not measured.
     */
    fun permissibleBytes(budget: MemoryBudget): Long? {
        if (!budget.measured) return null
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        return if (budget.lowMemory) {
            budget.availMemBytes - headroom
        } else {
            budget.commitCeiling(headroom)
        }
    }

    fun assess(
        nCtx: Int,
        weightBytes: Long,
        accelerator: LoadAccelerator,
        budget: MemoryBudget,
        hasProjector: Boolean = false,
        cachedBinaryBytes: Long = 0L,
        moeCacheBytes: Long = 0L,
    ): ContextBudgetAssessment {
        val peak = PeakResourcePredictor.estimate(
            PeakResourceInput(
                weightBytes = weightBytes,
                accelerator = accelerator,
                nCtx = nCtx,
                hasKvCache = true,
                hasProjector = hasProjector,
                cachedBinaryBytes = cachedBinaryBytes,
                moeCacheBytes = moeCacheBytes,
            ),
        )
        val permissible = permissibleBytes(budget)
        val over = permissible != null && peak.totalBytes > permissible
        val tightCoRes = permissible != null &&
            (over || peak.totalBytes > permissible - PeakResourcePredictor.CONCURRENT_AUXILIARY_RESERVE_BYTES)
        return ContextBudgetAssessment(
            contextTokens = nCtx,
            peak = peak,
            permissibleBytes = permissible,
            overBudget = over,
            warning = if (over) WARNING else null,
            tightForCoResidency = tightCoRes,
            coResidencyNote = if (tightCoRes) CO_RESIDENCY_NOTE else null,
        )
    }

    fun lmkdMessage(rejected: Int, loaded: Int): String = "$rejected was too high and caused lmkd. The context that loaded is $loaded."
}

/** RAM left unused after weights, KV, and scratch (11 GB ceiling on 12 GB RAM, 7 GB on 8 GB RAM). */
const val CONTEXT_RAM_BUFFER_BYTES: Long = 1L * 1024L * 1024L * 1024L

private const val CONTEXT_MIB = 1024L * 1024L
private const val SCRATCH_AT_4K_BYTES = 250L * CONTEXT_MIB
private const val SCRATCH_AT_256K_BYTES = 900L * CONTEXT_MIB
private const val SCRATCH_CTX_HI = 262_144

/**
 * Scratch grows from about 250 MB at 4K to about 900 MB at 256K.
 * Below 4K it stays at the 4K figure.
 */
fun contextScratchBytes(nCtx: Int): Long {
    if (nCtx <= 4096) return SCRATCH_AT_4K_BYTES
    val span = SCRATCH_CTX_HI - 4096
    val clamped = (nCtx - 4096).coerceAtMost(span)
    val grown = ((SCRATCH_AT_256K_BYTES - SCRATCH_AT_4K_BYTES).toDouble() * clamped / span).toLong()
    return SCRATCH_AT_4K_BYTES + grown
}

/**
 * Highest context the slider may offer.
 * A declared context above 32768 raises the top, up to 262144, on a 512 step.
 * A missing or smaller declaration keeps the 32768 top.
 */
fun contextSliderCeiling(declaredContext: Int): Int {
    if (declaredContext < TEXT_CONTEXT_SLIDER_MIN) return TEXT_CONTEXT_SLIDER_MAX
    val offset = declaredContext - TEXT_CONTEXT_SLIDER_MIN
    val snapped = declaredContext - offset % TEXT_CONTEXT_SLIDER_STEP
    return maxOf(TEXT_CONTEXT_SLIDER_MAX, snapped).coerceAtMost(TEXT_CONTEXT_TYPED_MAX)
}
