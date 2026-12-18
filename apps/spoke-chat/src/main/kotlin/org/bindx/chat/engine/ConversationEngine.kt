package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality

/**
 * Text engine plus linked modalities. A decoupled vision model describes pictures
 * before the text engine answers.
 */
object ConversationEngine {
    const val MAX_ATTACHMENTS: Int = 10

    /** Reply cap for a turn with no pictures. */
    const val TEXT_MAX_TOKENS: Int = 1024

    /**
     * Reply cap for a turn that sends pictures. The model describes each picture in its thinking section before
     * it answers, so three or four pictures spent the whole 1024 cap and cut the answer off. 4096 leaves room for
     * the description and the answer, and fits the 16384-token window beside a ten-picture prompt.
     */
    const val PICTURE_TURN_MAX_TOKENS: Int = 4096

    fun maxTokensFor(sendsPictures: Boolean): Int = if (sendsPictures) PICTURE_TURN_MAX_TOKENS else TEXT_MAX_TOKENS

    /** The engine ended a reply because it reached the max-token cap. */
    const val FINISH_LENGTH: String = "LENGTH"

    const val DESCRIBE_IMAGE_IN_THINKING: String =
        "A picture is attached. In the thinking section, describe the whole picture in a few sentences: " +
            "the subject, the setting, and what is visible. Do not answer the user there. " +
            "After thinking, answer only the user's question."

    const val DESCRIBE_ONE_PICTURE: String =
        "Describe this picture. The description is the whole reply."

    const val DESCRIBE_IMAGES_IN_THINKING: String =
        "Several pictures are attached, in order. In the thinking section, describe each picture in a " +
            "sentence or two (picture 1, picture 2, and so on) and note what the pictures share or how they differ. " +
            "Do not answer the user there. After thinking, answer only the user's question."

    /**
     * How a turn's pictures reach the model.
     * - NONE: no pictures.
     * - NATIVE: the chat model sees images; every picture goes in one request and one pass.
     * - DESCRIBE_THEN_ANSWER: the chat model is text-only (or the user unlinked it from vision), so the
     *   separate vision model describes each picture and the chat model answers from the text.
     */
    enum class PhotoPath { NONE, NATIVE, DESCRIBE_THEN_ANSWER }

    fun isAllInOne(model: ModelOption): Boolean = hasText(model) && hasVision(model)

    fun isTextOnly(model: ModelOption): Boolean = hasText(model) && !hasVision(model)

    fun seesImages(model: ModelOption): Boolean = isAllInOne(model)

    fun isVisionCapable(model: ModelOption): Boolean = hasVision(model)

    /**
     * Speech-in can link when the chat model hears: a text model whose catalog row carries the STT tag
     * (a Gemma 4 GGUF whose mmproj has an audio encoder, or a LiteRT bundle built with one).
     */
    fun canLinkSpeechIn(model: ModelOption): Boolean = hasText(model) && tags(model).contains(Modality.STT)

    /** A dedicated speech-in model, or a text model whose catalog row carries STT. */
    fun canHear(model: ModelOption): Boolean = model.modality == Modality.STT || tags(model).contains(Modality.STT)

    /** A dedicated voice, or a text model whose catalog row carries TTS (LFM3-Audio / LFM3-Omni). */
    fun canSpeak(model: ModelOption): Boolean = model.modality == Modality.TTS || tags(model).contains(Modality.TTS)

    /**
     * Speech-out can link when the chat model itself speaks. Picking that row uses the loaded weights.
     * Another speaker stays a separate voice.
     */
    fun canLinkSpeechOut(model: ModelOption): Boolean = hasText(model) && tags(model).contains(Modality.TTS)

    /**
     * True when the model has both text generation and speech-out capabilities derived from its weights
     * (e.g. GGUF with speech-out projector `clip.has_gen_audio_encoder`), allowing native mixed-audio mode.
     */
    fun supportsMixedAudio(model: ModelOption): Boolean = canLinkSpeechOut(model)

    /**
     * Speech-out sits on the text model when that model speaks and the link is already on,
     * or the saved voice is already that same model. A round trip through a text model that
     * cannot speak leaves the old id in the voice slot; coming back must couple those rows.
     * A different voice, such as Piper, stays separate.
     */
    fun linksSpeechOut(center: ModelOption, voiceId: String?, alreadyLinked: Boolean): Boolean {
        if (!canLinkSpeechOut(center)) return false
        if (alreadyLinked) return true
        if (voiceId.isNullOrBlank()) return false
        return voiceId.equals(center.id, ignoreCase = true) || voiceId.equals(center.name, ignoreCase = true)
    }

    /**
     * Speech-out picker rows. The text model leads when it speaks, so it can be linked.
     * Every other installed speaker follows, including a different LFM3 used on its own.
     */
    fun speechOutChoices(models: List<ModelOption>, center: ModelOption?): List<ModelOption> {
        val included = center?.takeIf { canLinkSpeechOut(it) }
        val rest = models.filter { model ->
            model.id != included?.id && canSpeak(model) && !SpeechInCatalog.isPlatformRow(model)
        }
        return listOfNotNull(included) + rest
    }

    /**
     * Speech-in picker rows. The text model leads when it hears, so it can be linked.
     * Every other installed speech-in model follows, including a different multimodal LLM used on its own.
     */
    fun speechInChoices(models: List<ModelOption>, center: ModelOption?): List<ModelOption> {
        val included = center?.takeIf { canLinkSpeechIn(it) }
        val rest = models.filter { model ->
            model.id != included?.id && canHear(model) && !SpeechInCatalog.isPlatformRow(model)
        }
        return listOfNotNull(included) + rest
    }

    /** Bubble heading of a turn that carried [clipCount] speech-in clips to [modelName]. */
    fun speechInHeading(modelName: String, clipCount: Int): String = "$modelName \u00b7 Speech-in (audio\u00d7$clipCount)"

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
        visionLinked && centerSeesImages -> PhotoPath.NATIVE
        else -> PhotoPath.DESCRIBE_THEN_ANSWER
    }

    /**
     * Same as [photoPath], for a turn whose own message may carry no picture. When the model sees pictures
     * natively, every picture earlier on the branch goes with the turn, so a follow-up question can use them.
     * A describe-then-answer pair keeps earlier pictures as the text its earlier replies already carry.
     */
    fun photoPath(turnImages: Int, branchImages: Int, visionLinked: Boolean, centerSeesImages: Boolean): PhotoPath = when {
        turnImages > 0 -> photoPath(turnImages, visionLinked, centerSeesImages)
        branchImages > 0 && visionLinked && centerSeesImages -> PhotoPath.NATIVE
        else -> PhotoPath.NONE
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
    fun systemText(base: String, describeImage: Boolean, imageCount: Int = 1, earlierImages: Int = 0): String {
        if (!describeImage) return base
        val trimmed = base.trim()
        val describe = if (imageCount > 1) DESCRIBE_IMAGES_IN_THINKING else DESCRIBE_IMAGE_IN_THINKING
        val instruction = if (earlierImages > 0) {
            "The first $earlierImages pictures were attached earlier in this conversation. " +
                "Describe only the last $imageCount, the ones attached to this message. $describe"
        } else {
            describe
        }
        return if (trimmed.isEmpty()) instruction else "$trimmed\n\n$instruction"
    }

    fun withPictureDescriptions(prompt: String, descriptions: String): String = "Picture descriptions:\n$descriptions\n\n$prompt"

    fun plainDescription(raw: String): String {
        val stripped = raw
            .replace(Regex("(?is)<think>.*?</think>"), " ")
            .replace(Regex("(?is)</?think>"), " ")
            .trim()
        return stripped.ifBlank { raw.trim() }
    }

    /**
     * Policy for carrying prior turns' thinking into follow-up turns (`ENG-01.3.6`).
     * `AUTO` preserves prior thinking on Web API models (via `reasoning_content` / `thought`)
     * and omits it on local models to conserve small context windows.
     */
    enum class PreservePriorThinkingMode(val prefValue: String, val label: String) {
        AUTO("auto", "Auto"),
        ON("on", "On"),
        OFF("off", "Off"),
        ;

        fun isEnabledFor(isCloudModel: Boolean): Boolean = when (this) {
            AUTO -> isCloudModel
            ON -> true
            OFF -> false
        }

        companion object {
            fun fromPref(raw: String?): PreservePriorThinkingMode =
                entries.firstOrNull { it.prefValue.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
        }
    }

    /** Strips raw model thinking delimiters so switching models mid-chat never leaks foreign tags. */
    fun stripThinkingMarkers(raw: String): String = raw
        .replace(Regex("""(?is)</?think>"""), "")
        .replace(Regex("""(?is)<\|channel>thought\s*"""), "")
        .replace(Regex("""(?is)<channel\|>"""), "")
        .trim()

    /** Wraps prior thinking in the target model's native thinking markers when serializing text transcripts. */
    fun wrapThinkingForModel(thinking: String, targetModelId: String? = null): String {
        val clean = stripThinkingMarkers(thinking)
        if (clean.isEmpty()) return ""
        val isGemma4 = targetModelId != null && (
            targetModelId.contains("gemma-4", ignoreCase = true) ||
                targetModelId.contains("gemma4", ignoreCase = true)
            )
        return if (isGemma4) {
            "<|channel>thought\n$clean\n<channel|>"
        } else {
            "<think>\n$clean\n</think>"
        }
    }

    /**
     * Assistant turn as later models see it (`ENG-01.3.6`). Prior turn thinking is omitted
     * unless [preservePriorThinking] is enabled, in which case it is normalized and wrapped
     * in tags recognized by [targetModelId]. [answer] is already sanitized.
     */
    fun assistantTranscript(
        answer: String,
        thinkingText: String? = null,
        preservePriorThinking: Boolean = false,
        targetModelId: String? = null,
    ): String {
        val spoken = plainDescription(answer).trim()
        if (!preservePriorThinking || thinkingText.isNullOrBlank()) {
            return "Assistant: $spoken\n\n"
        }
        val wrapped = wrapThinkingForModel(thinkingText, targetModelId)
        if (wrapped.isEmpty()) return "Assistant: $spoken\n\n"
        return if (spoken.isEmpty()) {
            "Assistant: $wrapped\n\n"
        } else {
            "Assistant: $wrapped\n$spoken\n\n"
        }
    }

    private fun tags(model: ModelOption): Set<String> = model.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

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
