package org.bindx.chat.tools

import java.util.UUID
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

/** Offer gates, argument text, and the image request for the picture tools. */
internal object PictureTools {
    const val MISSING_PROMPT = "Say what picture to generate."
    const val MISSING_QUESTION = "Ask a question about the picture."
    const val NO_PICTURE = "This chat has no picture to ask about."
    const val NO_IMAGE_MODEL = "No text-to-image model is installed."
    const val NO_VISION = "No vision model is selected to look at pictures."
    const val IMAGE_FAILED = "The image was not generated."
    const val DESCRIBE_FAILED = "Could not answer about the picture."
    const val ASK_SYSTEM = "Answer the question about this picture. The answer is the whole reply."

    fun availability(
        models: List<ModelOption>,
        textModel: ModelOption?,
        selectedVisionModelId: String?,
        selectedImageGenModelId: String? = null,
    ): PictureAvailability = PictureAvailability(
        imageModelInstalled = models.any { isImageModel(it) },
        centerSeesImages = textModel?.let { ConversationEngine.seesImages(it) } == true,
        visionModelSelected = visionModel(models, selectedVisionModelId) != null,
        imageModelProfile = imageModel(models, selectedImageGenModelId)?.let(ImagePromptProfile::forModel),
    )

    fun isImageModel(model: ModelOption): Boolean {
        if (model.modality == Modality.TEXT_TO_IMAGE) return true
        return model.modalitiesCsv.split(',', ';', '|').any {
            it.trim().equals(Modality.TEXT_TO_IMAGE, ignoreCase = true)
        }
    }

    /** The selected image model, or the first installed one. */
    fun imageModel(models: List<ModelOption>, selectedId: String?): ModelOption? {
        val selected = models.find { it.id == selectedId && isImageModel(it) }
        return selected ?: models.find { isImageModel(it) }
    }

    /** The selected vision model. Another installed vision model is not a substitute. */
    fun visionModel(models: List<ModelOption>, selectedId: String?): ModelOption? {
        if (selectedId.isNullOrBlank()) return null
        return models.find { it.id == selectedId && ConversationEngine.isVisionCapable(it) }
    }

    fun promptOf(arguments: String): String = fieldOrPlain(arguments, "prompt")

    fun negativePromptOf(arguments: String): String =
        SpokeToolRunner.stringField(arguments, "negative_prompt")?.trim()
            ?: SpokeToolRunner.stringField(arguments, "negativePrompt")?.trim().orEmpty()

    /** Picture text the image model receives. Leading request words stay out. */
    fun imageDescription(prompt: String): String = ImageGenTurn.imageDescription(prompt)

    fun questionOf(arguments: String): String = fieldOrPlain(arguments, "question")

    /** A JSON object uses the named field. Anything else is the text itself. */
    private fun fieldOrPlain(arguments: String, key: String): String {
        val field = SpokeToolRunner.stringField(arguments, key)
        if (field != null) return field.trim()
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return ""
        return trimmed
    }

    fun generatedResult(prompt: String): String = "Generated an image for: ${ToolRoundText.oneLine(prompt)}"

    fun imageRequest(
        prompt: String,
        model: ModelOption,
        sessionId: String,
        parentSessionId: String?,
        branchId: String?,
        negativePrompt: String = "",
    ): InferenceRequest = InferenceRequest(
        requestId = UUID.randomUUID().toString(),
        sessionId = sessionId,
        parentSessionId = parentSessionId,
        branchId = branchId,
        prompt = imageDescription(prompt),
        modality = Modality.TEXT_TO_IMAGE,
        preferredModelId = model.id,
        allowWebApi = model.isCloud,
        imageParams = negativePrompt.trim().takeIf { it.isNotEmpty() }?.let {
            ImageGenerationParams(negativePrompt = it)
        },
        historyInPrompt = true,
    )

    /** The vision request an ask uses. Frames are attached by the caller. */
    fun visionRequest(
        question: String,
        model: ModelOption,
        sessionId: String,
        parentSessionId: String?,
        branchId: String?,
    ): InferenceRequest = InferenceRequest(
        requestId = UUID.randomUUID().toString(),
        sessionId = sessionId,
        parentSessionId = parentSessionId,
        branchId = branchId,
        prompt = question,
        systemPrompt = ASK_SYSTEM,
        modality = Modality.VISION,
        preferredModelId = model.id,
        allowWebApi = false,
        textParams = TextGenerationParams(maxTokens = 512),
    )
}
