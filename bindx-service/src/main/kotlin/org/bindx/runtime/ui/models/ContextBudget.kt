package org.bindx.runtime.ui.models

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
const val TEXT_CONTEXT_TYPED_MAX = 131_072

/** Compose [androidx.compose.material3.Slider] stops between the endpoints. */
const val TEXT_CONTEXT_SLIDER_STOPS =
    (TEXT_CONTEXT_SLIDER_MAX - TEXT_CONTEXT_SLIDER_MIN) / TEXT_CONTEXT_SLIDER_STEP - 1

fun textVisionContextSteps(): List<Int> = (TEXT_CONTEXT_SLIDER_MIN..TEXT_CONTEXT_SLIDER_MAX step TEXT_CONTEXT_SLIDER_STEP).toList()

/** Audio and image keep their preset lists. Everything else uses the linear text slider. */
internal fun usesLinearContextSlider(modality: String): Boolean {
    val mod = modality.trim().uppercase()
    return mod != Modality.TTS && mod != Modality.STT && mod != Modality.TEXT_TO_IMAGE
}

/** Clamp to the typed bounds. Does not round to the slider step. */
fun clampTypedContext(value: Int): Int = value.coerceIn(TEXT_CONTEXT_TYPED_MIN, TEXT_CONTEXT_TYPED_MAX)

/** Null when [raw] is not an integer. A value outside 512..131072 clamps to the nearer bound. */
fun parseTypedContext(raw: String): Int? {
    val value = raw.trim().toIntOrNull() ?: return null
    return clampTypedContext(value)
}

/** Nearest slider step inside 512..32768. Used only when the user moves the slider. */
fun snapContextSlider(value: Int): Int {
    val clamped = value.coerceIn(TEXT_CONTEXT_SLIDER_MIN, TEXT_CONTEXT_SLIDER_MAX)
    val steps = ((clamped - TEXT_CONTEXT_SLIDER_MIN).toDouble() / TEXT_CONTEXT_SLIDER_STEP).roundToInt()
    return (TEXT_CONTEXT_SLIDER_MIN + steps * TEXT_CONTEXT_SLIDER_STEP)
        .coerceIn(TEXT_CONTEXT_SLIDER_MIN, TEXT_CONTEXT_SLIDER_MAX)
}

fun contextSliderDown(current: Int): Int {
    if (current > TEXT_CONTEXT_SLIDER_MAX) return TEXT_CONTEXT_SLIDER_MAX
    val snapped = snapContextSlider(current)
    val lower = if (snapped < current) snapped else snapped - TEXT_CONTEXT_SLIDER_STEP
    return lower.coerceAtLeast(TEXT_CONTEXT_SLIDER_MIN)
}

fun contextSliderUp(current: Int): Int {
    if (current >= TEXT_CONTEXT_SLIDER_MAX) return TEXT_CONTEXT_SLIDER_MAX
    val snapped = snapContextSlider(current)
    val higher = if (snapped > current) snapped else snapped + TEXT_CONTEXT_SLIDER_STEP
    return higher.coerceAtMost(TEXT_CONTEXT_SLIDER_MAX)
}

/**
 * Saved text/vision context stays as stored (clamped, not stepped).
 * Audio and image snap to the nearest preset, which is the existing sheet.
 */
internal fun initialContextSelection(
    linear: Boolean,
    savedOrRecommended: Int,
    steps: List<Int>,
): Int {
    if (linear) return clampTypedContext(savedOrRecommended)
    if (steps.isEmpty()) return savedOrRecommended
    return steps.minByOrNull { kotlin.math.abs(it - savedOrRecommended) } ?: steps.first()
}

/**
 * Accelerator a text or vision load would use. Matches `TextInferencePath.loadAccelerator`:
 * LiteRT follows the tuning preference, a `.bin` is NPU, GGUF is GPU only on an explicit GPU choice, and everything else is CPU.
 */
internal fun contextLoadAccelerator(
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

        // GGUF offloads to the Adreno GPU (llama.cpp OpenCL) only on an explicit GPU choice.
        preference == AccelerationPreference.PREFER_GPU -> LoadAccelerator.GPU

        else -> LoadAccelerator.CPU
    }
}

internal fun contextHasProjector(fileUri: String, projectorUri: String?): Boolean {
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
) {
    val peakBytes: Long get() = peak.totalBytes
}

object ContextBudget {
    const val WARNING =
        "This context is above the memory budget. The load may take several attempts, " +
            "and each failed attempt restarts the inference worker."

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
    ): ContextBudgetAssessment {
        val peak = PeakResourcePredictor.estimate(
            PeakResourceInput(
                weightBytes = weightBytes,
                accelerator = accelerator,
                nCtx = nCtx,
                hasKvCache = true,
                hasProjector = hasProjector,
                cachedBinaryBytes = cachedBinaryBytes,
            ),
        )
        val permissible = permissibleBytes(budget)
        val over = permissible != null && peak.totalBytes > permissible
        return ContextBudgetAssessment(
            contextTokens = nCtx,
            peak = peak,
            permissibleBytes = permissible,
            overBudget = over,
            warning = if (over) WARNING else null,
        )
    }

    fun lmkdMessage(rejected: Int, loaded: Int): String = "$rejected was too high and caused lmkd. The context that loaded is $loaded."
}
