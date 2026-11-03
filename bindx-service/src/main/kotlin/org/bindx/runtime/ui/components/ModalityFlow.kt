package org.bindx.runtime.ui.components

/**
 * What a model takes in and gives out, per modality (Sprint 23 / EPIC_MULTIMODAL_UX): drawn in the tuning sheet as
 * [inputs] -> [modalities] -> [outputs], e.g. [Audio/Speech, Image, Text] -> [STT, TTS, VISION] -> [Speech, Text].
 */
data class ModalityFlow(val inputs: List<String>, val modalities: List<String>, val outputs: List<String>)

object ModalityFlows {
    const val TEXT = "Text"
    const val IMAGE = "Image"
    const val VIDEO = "Video"
    const val SPEECH_IN = "Audio/Speech"
    const val SPEECH_OUT = "Speech"
    const val VECTORS = "Vectors"

    private val INPUT_ORDER = listOf(SPEECH_IN, IMAGE, VIDEO, TEXT)
    private val OUTPUT_ORDER = listOf(SPEECH_OUT, IMAGE, TEXT, VECTORS)

    /** Input and output of one modality tag, or null for a tag with no known flow. */
    fun ioOf(tag: String): Pair<String, String>? = when (tag.trim().uppercase()) {
        "TEXT_LLM", "TEXT_GENERATION" -> TEXT to TEXT
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT" -> IMAGE to TEXT
        "VIDEO" -> VIDEO to TEXT
        "STT", "AUTOMATIC_SPEECH_RECOGNITION" -> SPEECH_IN to TEXT
        "TTS", "TEXT_TO_SPEECH" -> TEXT to SPEECH_OUT
        "TEXT_TO_IMAGE" -> TEXT to IMAGE
        "IMAGE_EDIT", "INPAINT" -> IMAGE to IMAGE
        "EMBEDDINGS", "FEATURE_EXTRACTION" -> TEXT to VECTORS
        else -> null
    }

    fun of(tags: List<String>): ModalityFlow {
        val known = tags.mapNotNull { t -> ioOf(t)?.let { t to it } }
        val inputs = known.map { it.second.first }.distinct().sortedBy { INPUT_ORDER.indexOf(it) }
        val outputs = known.map { it.second.second }.distinct().sortedBy { OUTPUT_ORDER.indexOf(it) }
        return ModalityFlow(inputs, known.map { it.first }, outputs)
    }
}
