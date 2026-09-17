package io.aihub.sample.chat.routing

import org.bindx.core.Modality
import org.bindx.client.BindXClient

sealed class RoutingDecision {
    object DirectText : RoutingDecision()
    data class Delegate(val targetModality: String, val transformedPrompt: String) : RoutingDecision()
    data class MissingCapability(val requiredModality: String, val reason: String) : RoutingDecision()
}

object ModalityIntentRouter {

    private val IMAGE_GEN_KEYWORDS = listOf(
        "/image",
        "/draw",
        "generate an image",
        "generate image",
        "draw a",
        "draw an",
        "create an image",
        "create a picture",
        "paint a",
        "illustrate",
        "sketch a",
        "picture of"
    )

    fun analyze(
        prompt: String,
        hasImageAttachment: Boolean,
        hubClient: BindXClient?
    ): RoutingDecision {
        val lower = prompt.trim().lowercase()

        // 1. Vision modality check if image is attached
        if (hasImageAttachment) {
            val hasVision = hubClient?.hasCapability(Modality.VISION) == true
            return if (hasVision) {
                RoutingDecision.Delegate(Modality.VISION, prompt)
            } else {
                RoutingDecision.MissingCapability(
                    requiredModality = Modality.VISION,
                    reason = "Analyzing images requires a multimodal Vision model (e.g. SmolVLM or Moondream). Your active model is text-only."
                )
            }
        }

        // 2. Text-to-Image intent check
        val isImageGen = IMAGE_GEN_KEYWORDS.any { lower.contains(it) }
        if (isImageGen) {
            val hasImageGen = hubClient?.hasCapability(Modality.TEXT_TO_IMAGE) == true
            return if (hasImageGen) {
                RoutingDecision.Delegate(Modality.TEXT_TO_IMAGE, prompt)
            } else {
                RoutingDecision.MissingCapability(
                    requiredModality = Modality.TEXT_TO_IMAGE,
                    reason = "On-device image generation requires a Text-to-Image model (e.g. Stable Diffusion NANO). No image generator is currently installed."
                )
            }
        }

        // 3. Default to text generation
        return RoutingDecision.DirectText
    }
}
