package org.bindx.chat.tools

import org.bindx.chat.ui.components.ModelOption

/** Prompt length/token tier for an image-generation model. */
enum class ImagePromptTier {
    CLIP_77,
    LONG_CONTEXT,
}

/** Resolved prompt budget and guidance profile for the active image-generation model. */
data class ImagePromptProfile(
    val modelId: String,
    val modelName: String,
    val tier: ImagePromptTier,
    val maxPromptTokens: Int,
    val targetWordRange: String,
    val isCloud: Boolean,
) {
    companion object {
        private val LONG_CONTEXT_TOKENS = listOf(
            "flux",
            "sd3",
            "sd-3",
            "imagen",
            "dall-e",
            "dalle",
            "gpt-image",
            "lumina",
            "aura",
            "t5",
        )

        fun forModel(model: ModelOption): ImagePromptProfile {
            val haystack = "${model.id} ${model.name}".lowercase()
            val isLong = model.isCloud || LONG_CONTEXT_TOKENS.any { haystack.contains(it) }
            return if (isLong) {
                ImagePromptProfile(
                    modelId = model.id,
                    modelName = model.name,
                    tier = ImagePromptTier.LONG_CONTEXT,
                    maxPromptTokens = 256,
                    targetWordRange = "20-120 words",
                    isCloud = model.isCloud,
                )
            } else {
                ImagePromptProfile(
                    modelId = model.id,
                    modelName = model.name,
                    tier = ImagePromptTier.CLIP_77,
                    maxPromptTokens = 77,
                    targetWordRange = "15-55 words",
                    isCloud = false,
                )
            }
        }
    }
}

/**
 * Dynamic `generate_image` tool instructions and built-in `image_prompt_guide` skill
 * adapting prompt expansion/summarization rules to the currently selected image model.
 */
internal object ImagePromptSkill {
    fun toolModelDescription(profile: ImagePromptProfile): String = when (profile.tier) {
        ImagePromptTier.CLIP_77 ->
            "Draws a picture with ${profile.modelName} (77-token CLIP limit, ~55 words max; longer prompts truncate). " +
                "Front-load the subject, use concise comma-separated visual details, expand vague requests, " +
                "summarize long ones, omit request verbs like 'draw', and put exclusions in negative_prompt."

        ImagePromptTier.LONG_CONTEXT ->
            "Draws a picture with ${profile.modelName}. Write a clear visual description (expand brief requests " +
                "with subject, setting, lighting, composition, and style; summarize rambling ones), omit request " +
                "verbs like 'draw', and put exclusions in negative_prompt."
    }

    fun toolParametersJson(profile: ImagePromptProfile): String {
        val promptDesc = when (profile.tier) {
            ImagePromptTier.CLIP_77 ->
                "Concise visual description for ${profile.modelName} (${profile.targetWordRange}, max ${profile.maxPromptTokens} CLIP tokens; extra tokens truncate). Front-load the subject, expand brief ideas with setting/lighting/style, and omit request words like 'draw'."

            ImagePromptTier.LONG_CONTEXT ->
                "Visual description for ${profile.modelName} (${profile.targetWordRange}). Expand brief ideas with subject, setting, lighting, composition, and style; summarize overly long text; omit request words like 'draw'."
        }
        val escapedPromptDesc = promptDesc.replace("\"", "\\\"")
        return """{"type":"object","properties":{"prompt":{"type":"string","description":"$escapedPromptDesc"},"negative_prompt":{"type":"string","description":"Visual elements to avoid or exclude from the picture, e.g. 'people, text, watermark, blurry'."}},"required":["prompt"]}"""
    }

    fun run(model: ModelOption?, contextTokens: Int): ToolRun {
        if (model == null) return ToolRun(PictureTools.NO_IMAGE_MODEL, error = true)
        val profile = ImagePromptProfile.forModel(model)
        val location = if (profile.isCloud) "cloud" else "on-device"
        val budgetLine = when (profile.tier) {
            ImagePromptTier.CLIP_77 ->
                "77 CLIP tokens (~50-55 words hard cap; extra tokens are silently truncated)"

            ImagePromptTier.LONG_CONTEXT ->
                "long natural-language prompt (~${profile.targetWordRange}, up to ~${profile.maxPromptTokens} tokens)"
        }
        val summarizeRule = when (profile.tier) {
            ImagePromptTier.CLIP_77 ->
                "Distill prose into high-signal visual descriptors, front-load the main subject, and stay under 55 words."

            ImagePromptTier.LONG_CONTEXT ->
                "Distill rambling or repetitive prose into clear, structured visual descriptors without filler."
        }
        val guide = buildString {
            appendLine("# Image Prompt Guide (${profile.modelName})")
            appendLine()
            appendLine("- **Active image model:** ${profile.modelName} (`${profile.modelId}`, $location)")
            appendLine("- **Prompt budget:** $budgetLine")
            appendLine()
            appendLine("## Prompt Rules")
            appendLine("1. **Expand short or vague prompts:** Fill in missing subject details, setting/background, lighting, composition/framing, and artistic or photographic style.")
            appendLine("2. **Summarize long or verbose prompts:** $summarizeRule")
            appendLine("3. **Calling `generate_image`:** Pass only the visual description in `prompt` (never 'draw' or 'create an image'), and move exclusions (e.g. 'no people', 'without text') into `negative_prompt`.")
        }.trim()
        val clipped = ResultCaps.forWindow(contextTokens).clip(guide)
        return ToolRun(text = clipped, error = false)
    }
}
