package org.bindx.chat.routing

import org.bindx.client.BindXClient
import org.bindx.core.Modality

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
        "picture of",
    )

    /** True when THIS composer turn is text-to-image (/image, /draw, or NL image intent). */
    fun isImageGenIntent(prompt: String): Boolean {
        val lower = prompt.trim().lowercase()
        return ImageGenTurn.isSlashCommand(prompt) ||
            IMAGE_GEN_KEYWORDS.any {
                it != "/image" && it != "/draw" && (lower == it || lower.startsWith("$it "))
            }
    }

    fun analyze(
        prompt: String,
        hasImageAttachment: Boolean,
        hubClient: BindXClient?,
        hasVisionCapability: Boolean = hubClient?.hasCapability(Modality.VISION) == true,
        hasImageGenCapability: Boolean = hubClient?.hasCapability(Modality.TEXT_TO_IMAGE) == true,
    ): RoutingDecision {
        if (hasImageAttachment) {
            if (!hasVisionCapability) {
                return RoutingDecision.MissingCapability(
                    requiredModality = Modality.VISION,
                    reason = "On-device image understanding requires a Multimodal or Vision model (e.g. Gemma 4 E2B or paired mmproj). No vision model is currently installed or active.",
                )
            }
            return RoutingDecision.DirectText
        }

        // 2. Text-to-Image intent check — this turn only (not history, not leftover /image tags)
        val isImageGen = isImageGenIntent(prompt)
        if (isImageGen) {
            return if (hasImageGenCapability) {
                RoutingDecision.Delegate(Modality.TEXT_TO_IMAGE, prompt)
            } else {
                RoutingDecision.MissingCapability(
                    requiredModality = Modality.TEXT_TO_IMAGE,
                    reason = "On-device image generation requires a Text-to-Image model (e.g. Stable Diffusion NANO). No image generator is currently installed.",
                )
            }
        }

        // 3. Default to text generation
        return RoutingDecision.DirectText
    }
}
