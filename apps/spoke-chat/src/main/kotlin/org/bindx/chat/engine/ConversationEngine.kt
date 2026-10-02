package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality

/**
 * Text engine plus linked modalities. A decoupled vision model describes pictures
 * before the text engine answers.
 */
object ConversationEngine {
    const val MAX_ATTACHMENTS: Int = 10

    const val DESCRIBE_IMAGE_IN_THINKING: String =
        "A picture is attached. In the thinking section, describe the whole picture in a few sentences: " +
            "the subject, the setting, and what is visible. Do not answer the user there. " +
            "After thinking, answer only the user's question."

    const val DESCRIBE_ONE_PICTURE: String =
        "Describe this picture. The description is the whole reply."

    enum class PhotoPath { NONE, LINKED_SINGLE, DESCRIBE_THEN_ANSWER }

    fun isAllInOne(model: ModelOption): Boolean = hasText(model) && hasVision(model)

    fun isTextOnly(model: ModelOption): Boolean = hasText(model) && !hasVision(model)

    fun seesImages(model: ModelOption): Boolean = isAllInOne(model)

    fun isVisionCapable(model: ModelOption): Boolean = hasVision(model)

    /** Speech-in can link when this engine is the kind of model whose projector reports audio. */
    fun canLinkSpeechIn(model: ModelOption): Boolean = isAllInOne(model)

    fun canAddAttachment(currentCount: Int): Boolean = currentCount < MAX_ATTACHMENTS

    /** Top bar is the text engine name. Modality stays on the parking icons. */
    fun dropdownLabel(model: ModelOption): String = model.name

    fun visionBubbleHeading(modelName: String): String = "$modelName · Vision"

    /**
     * Native vision or speech-in row. The file is already the text engine, so it has no separate size.
     */
    fun includedModalityDetail(contextWindow: Int): String {
        if (contextWindow <= 0) return "Included modality"
        val formatted = if (contextWindow >= 1024 && contextWindow % 1024 == 0) {
            "${contextWindow / 1024}K"
        } else {
            "$contextWindow"
        }
        return "Included modality • $formatted ctx"
    }

    fun photoPath(imageCount: Int, visionLinked: Boolean, centerSeesImages: Boolean): PhotoPath = when {
        imageCount <= 0 -> PhotoPath.NONE
        visionLinked && centerSeesImages && imageCount == 1 -> PhotoPath.LINKED_SINGLE
        else -> PhotoPath.DESCRIBE_THEN_ANSWER
    }

    /**
     * Shown once when an unlinked text engine and a different vision model become the pair.
     * Says the vision file is larger when the sizes say so.
     */
    fun splitPairNotice(text: ModelOption, vision: ModelOption): String? {
        if (text.id == vision.id) return null
        val base = "${text.name} answers. ${vision.name} describes pictures."
        return if (vision.sizeBytes > text.sizeBytes && vision.sizeBytes > 0L) {
            "$base ${vision.name} is larger, so a photo reloads it before the answer."
        } else {
            base
        }
    }

    /** System text for a turn. The describe line is only for a turn that sends pictures to the engine. */
    fun systemText(base: String, describeImage: Boolean): String {
        if (!describeImage) return base
        val trimmed = base.trim()
        return if (trimmed.isEmpty()) DESCRIBE_IMAGE_IN_THINKING else "$trimmed\n\n$DESCRIBE_IMAGE_IN_THINKING"
    }

    fun withPictureDescriptions(prompt: String, descriptions: String): String =
        "Picture descriptions:\n$descriptions\n\n$prompt"

    fun plainDescription(raw: String): String {
        val stripped = raw
            .replace(Regex("(?is)<think>.*?</think>"), " ")
            .replace(Regex("(?is)</?think>"), " ")
            .trim()
        return stripped.ifBlank { raw.trim() }
    }

    /**
     * Assistant turn as later models see it. Thinking is part of the thread.
     * [answer] is already sanitized.
     */
    fun assistantTranscript(answer: String, thinkingText: String?): String {
        val thinking = thinkingText?.trim().orEmpty()
        val spoken = answer.trim()
        return if (thinking.isEmpty()) {
            "Assistant: $spoken\n\n"
        } else {
            "Assistant thinking: $thinking\nAssistant: $spoken\n\n"
        }
    }

    private fun tags(model: ModelOption): Set<String> =
        model.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    private fun hasText(model: ModelOption): Boolean {
        val tags = tags(model)
        return model.modality == Modality.TEXT_LLM ||
            tags.contains(Modality.TEXT_LLM) ||
            tags.contains("MULTIMODAL")
    }

    private fun hasVision(model: ModelOption): Boolean {
        val tags = tags(model)
        return model.modality == Modality.VISION ||
            tags.contains(Modality.VISION) ||
            tags.contains("MULTIMODAL")
    }
}
