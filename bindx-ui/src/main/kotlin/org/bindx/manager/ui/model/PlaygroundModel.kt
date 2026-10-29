package org.bindx.manager.ui.model

import org.bindx.core.Modality

data class PlaygroundModel(
    val id: String,
    val displayName: String,
    val modality: String,
    val tier: String = "STANDARD",
    val sizeBytes: Long = 0L,
    val contextWindow: Int = 2048,
    val format: String = "GGUF",
    val voices: List<String> = emptyList(),
    val modalitiesCsv: String = "",
    val maxImageEdge: Int = 1024,
) {
    val sizeMb: Long get() = sizeBytes / (1024 * 1024)
}

object ModalityClassifier {
    fun detectModality(modelId: String, declaredModality: String? = null): String {
        if (!declaredModality.isNullOrBlank() && Modality.isUsable(declaredModality)) {
            return declaredModality
        }
        val lower = modelId.lowercase()
        return when {
            lower.contains("whisper") || lower.contains("stt") || lower.contains("zipformer") || lower.contains("ggml-") -> Modality.STT
            lower.contains("piper") || lower.contains("phonon") || lower.contains("tts") || lower.contains("vits") -> Modality.TTS
            lower.contains("bk-sdm") || lower.contains("stable-diffusion") || lower.contains("diffusion") || lower.contains("sd-") || lower.contains("flux") -> Modality.TEXT_TO_IMAGE
            lower.contains("vision") || lower.contains("minicpm") || lower.contains("llava") || lower.contains("vl-") || lower.contains("mmproj") -> Modality.VISION
            else -> Modality.TEXT_LLM
        }
    }

    /** Sprint 23: a text model that also speaks (LFM3-Audio / Omni tag TTS in modalitiesCsv) gets its own TTS entry. */
    fun speaksAsSecondaryModality(detected: String, modalitiesCsv: String?): Boolean =
        detected != Modality.TTS &&
            modalitiesCsv.orEmpty().split(',').any { it.trim().equals(Modality.TTS, ignoreCase = true) }

    fun supportsVision(
        modelId: String,
        declaredModality: String? = null,
        modalitiesCsv: String? = null,
    ): Boolean {
        if (detectModality(modelId, declaredModality) == Modality.VISION) return true
        val csv = modalitiesCsv.orEmpty().uppercase()
        if (csv.contains(Modality.VISION) || csv.contains("MULTIMODAL")) return true
        val lower = modelId.lowercase()
        return lower.contains("vision") ||
            lower.contains("minicpm") ||
            lower.contains("llava") ||
            lower.contains("vl-") ||
            lower.contains("gemma-4") ||
            lower.contains("gemma4")
    }
}
