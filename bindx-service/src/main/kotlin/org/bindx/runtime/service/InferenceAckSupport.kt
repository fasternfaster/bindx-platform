package org.bindx.runtime.service

import android.util.Log
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceAckReason
import org.bindx.core.InferenceRequest
import org.bindx.core.ModelTier
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.ui.inspector.splitThinkingTrace
import org.bindx.runtime.ui.models.ModelTuningPrefs

/**
 * Audit response shaping and IMG-01.2.3 params ack emission.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
/** Context window asked vs provided for one turn, with why it shrank (ENG-07.5.1). */
internal data class ContextResolution(val asked: Int, val provided: Int, val cause: String)

internal object InferenceAckSupport {
    private const val TAG = "InferencePipeline"

    /**
     * Ensure Inspector can show a spoken/visible answer even when models bury it
     * inside think tags. Reconstructs think+answer when salvage finds a visible part.
     */
    fun formatAuditResponseText(raw: String): String {
        if (raw.isBlank()) return raw
        val (thinking, answer) = splitThinkingTrace(raw)
        if (answer.isNotBlank()) {
            return if (!thinking.isNullOrBlank()) {
                "<think>\n$thinking\n</think>\n$answer"
            } else {
                answer
            }
        }
        return raw
    }

    /**
     * Emit [IInferenceCallback.onParamsAcknowledged] when asked!=provided for params or model/tier.
     * Safe no-op when nothing differs. IMG-01.2.3.
     */
    fun emitInferenceAckIfNeeded(
        callback: PipedCallback,
        request: InferenceRequest,
        selectedModelId: String?,
        selectedModelTier: String?,
        textResolutions: List<Pair<ModelTuningPrefs.ResolvedScalar<*>, String>>,
        imageResolutions: List<Pair<ModelTuningPrefs.ResolvedScalar<*>, String>>,
        providedText: TextGenerationParams?,
        providedImage: ImageGenerationParams?,
        context: ContextResolution? = null,
        systemPrompt: ResolvedSystemPrompt? = null,
        resourceNote: String? = null,
    ) {
        val reasons = linkedSetOf<String>()
        val details = mutableListOf<String>()

        val askedModel = request.preferredModelId?.takeIf { it.isNotBlank() }
        if (askedModel != null && selectedModelId != null && askedModel != selectedModelId) {
            reasons += InferenceAckReason.MODEL_SUBSTITUTION
            details += "model $askedModel -> $selectedModelId"
        }
        val askedTier = request.minTier.takeIf { it.isNotBlank() && it != ModelTier.NANO }
        // Soft note when hub could not honor a higher tier request (substitution path already covers model id)
        if (askedTier != null && selectedModelTier != null &&
            !ModelTier.satisfies(selectedModelTier, askedTier) &&
            InferenceAckReason.MODEL_SUBSTITUTION !in reasons
        ) {
            reasons += InferenceAckReason.MODEL_SUBSTITUTION
            details += "tier $askedTier -> $selectedModelTier"
        }

        fun consider(res: ModelTuningPrefs.ResolvedScalar<*>, label: String) {
            if (res.importantOverride) {
                reasons += InferenceAckReason.IMPORTANT_OVERRIDE
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "$label Important! Hub lock (asked=${res.asked} -> ${res.value})"
            } else if (res.clamped) {
                reasons += InferenceAckReason.CLAMPED
                details += "$label clamped (asked=${res.asked} -> ${res.value})"
            } else if (res.differsFromAsked) {
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "$label Hub value used (asked=${res.asked} -> ${res.value})"
            }
        }
        textResolutions.forEach { (r, n) -> consider(r, n) }
        imageResolutions.forEach { (r, n) -> consider(r, n) }

        if (context != null && context.provided < context.asked) {
            reasons += InferenceAckReason.RESOURCE_CONSTRAINT
            details += "context ${context.asked} -> ${context.provided} tokens (${context.cause})"
        }
        if (!resourceNote.isNullOrBlank()) {
            reasons += InferenceAckReason.RESOURCE_CONSTRAINT
            details += resourceNote
        }

        if (systemPrompt != null) {
            if (systemPrompt.importantOverride) {
                reasons += InferenceAckReason.IMPORTANT_OVERRIDE
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "systemPrompt Important! Hub lock (${systemPrompt.appliedMode?.name ?: "PREPEND"})"
            } else if (systemPrompt.hubFinalSay) {
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "systemPrompt Hub policy (${systemPrompt.appliedMode?.name ?: "PREPEND"})"
            }
        }

        if (reasons.isEmpty()) return

        val ack = InferenceAck(
            requestId = request.requestId,
            reasons = reasons.joinToString(","),
            message = details.joinToString("; ").ifBlank { "Hub adjusted inference parameters" },
            askedModelId = askedModel,
            providedModelId = selectedModelId,
            askedMinTier = request.minTier,
            providedModelTier = selectedModelTier,
            askedTextParams = request.textParams,
            providedTextParams = providedText,
            askedImageParams = request.imageParams,
            providedImageParams = providedImage,
            askedContextTokens = context?.asked,
            providedContextTokens = context?.provided,
            systemPromptOverrideMode = systemPrompt?.takeIf {
                it.importantOverride || it.hubFinalSay
            }?.appliedMode?.name,
        )
        try {
            callback.onParamsAcknowledged(ack)
            Log.i(TAG, "PARAMS_ACK requestId=${ack.requestId} reasons=${ack.reasons} msg=${ack.message}")
        } catch (e: Exception) {
            Log.w(TAG, "onParamsAcknowledged failed: ${e.message}")
        }
    }
}
