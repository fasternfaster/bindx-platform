package org.bindx.manager.ui.model

import org.bindx.client.DiscoveredModel
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.detectHardwareBackendTags
import org.bindx.runtime.common.ui.resolveDefaultCurrentAccel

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
    /** Comma-separated speech rules from the model manifest, for example `numbers`. */
    val ttsRules: String = "",
    /** Saved acceleration setting as the concrete backend GPU / NPU / CPU (daemon-resolved); empty when unknown. */
    val acceleration: String = "",
    /** STT only: "streaming" or "batch" from the daemon (A15); empty when not reported. */
    val sttMode: String = "",
) {
    val sizeMb: Long get() = sizeBytes / (1024 * 1024)

    /**
     * A text model whose tags include STT (audio encoder in its LiteRT bundle or GGUF mmproj: Gemma 4 audio,
     * LFM3 Audio/Omni). The daemon runs its STT as a speech-in transcription, at most
     * [org.bindx.core.AudioMemoryHelper.MAX_CLIP_SECONDS] s of audio per chunk.
     */
    val isSpeechInLlm: Boolean
        get() = modality.equals(org.bindx.core.Modality.TEXT_LLM, ignoreCase = true) &&
            ModalityTags.of(modality, modalitiesCsv).any { it.equals(org.bindx.core.Modality.STT, ignoreCase = true) }

    /** Modalities this session can test. Embeddings have no playground harness. */
    fun testModalities(): List<String> = ModalityTags.of(modality, modalitiesCsv).filter { it != "EMBEDDINGS" }

    fun toModelListKeys(): ModelListKeys = ModelListKeys(
        tags = ModalityTags.of(modality, modalitiesCsv),
        name = displayName,
        sizeBytes = sizeBytes,
        format = format,
        backendTags = detectHardwareBackendTags(id, modality, format, acceleration),
        tier = tier,
        currentAccel = resolveDefaultCurrentAccel(id, modality, format, acceleration),
    )
}

/**
 * Which playground surface a test modality opens.
 * Video input lives on the vision harness.
 */
fun playgroundSurface(modality: String?): String = when (modality?.trim()?.uppercase()) {
    Modality.TEXT_LLM -> "text"
    Modality.TTS -> "tts"
    Modality.STT -> "stt"
    Modality.TEXT_TO_IMAGE -> "image"
    Modality.IMAGE_EDIT -> "image-edit"
    Modality.VISION, "VIDEO" -> "vision"
    else -> "other"
}

/** One playground row per model. The test modality is chosen after the row, not by duplicating it. */
object PlaygroundCatalog {
    fun entries(
        daemonModels: List<DiscoveredModel>,
        installedFiles: List<InstalledFileInfo>,
        catalog: List<CatalogModel>,
    ): List<PlaygroundModel> {
        val result = mutableListOf<PlaygroundModel>()
        daemonModels.forEach { dm ->
            val detected = ModalityClassifier.detectModality(dm.id, dm.modality)
            val baseName = dm.displayName.ifBlank { dm.id }
            result.add(
                PlaygroundModel(
                    id = dm.id,
                    displayName = baseName,
                    modality = detected,
                    tier = dm.tier.ifBlank { "STANDARD" },
                    sizeBytes = dm.sizeBytes,
                    contextWindow = dm.contextWindow,
                    format = dm.format.ifBlank { "GGUF" },
                    voices = dm.voices,
                    modalitiesCsv = dm.modalitiesCsv,
                    maxImageEdge = dm.maxImageEdge.takeIf { it > 0 } ?: 1024,
                    ttsRules = dm.ttsRules,
                    acceleration = dm.acceleration,
                    sttMode = dm.sttMode,
                ),
            )
        }
        installedFiles.forEach { file ->
            val baseName = file.name.substringBeforeLast(".")
            if (result.none { it.id.equals(baseName, ignoreCase = true) || it.displayName.equals(file.name, ignoreCase = true) }) {
                val matchedCatalog = catalog.find { it.id.equals(baseName, ignoreCase = true) || it.name.equals(baseName, ignoreCase = true) }
                val detected = ModalityClassifier.detectModality(file.name, matchedCatalog?.modalityCode)
                result.add(
                    PlaygroundModel(
                        id = baseName,
                        displayName = matchedCatalog?.name ?: file.name,
                        modality = detected,
                        tier = matchedCatalog?.tier ?: "STANDARD",
                        sizeBytes = file.sizeBytes,
                        contextWindow = if (detected == Modality.TEXT_TO_IMAGE) 77 else 2048,
                    ),
                )
            }
        }
        result.add(
            PlaygroundModel(
                id = "platform-speech-recognizer",
                displayName = "Android Platform SpeechRecognizer",
                modality = Modality.STT,
                tier = "SYSTEM",
                format = "PLATFORM",
                sttMode = org.bindx.runtime.common.audio.PlatformFileSpeechRecognizer.STT_MODE,
            ),
        )
        result.add(
            PlaygroundModel(
                id = "platform-text-to-speech",
                displayName = "Android Platform TextToSpeech",
                modality = Modality.TTS,
                tier = "SYSTEM",
                format = "PLATFORM",
            ),
        )
        return result
    }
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
            lower.contains("inpaint") -> Modality.IMAGE_EDIT
            lower.contains("bk-sdm") || lower.contains("stable-diffusion") || lower.contains("diffusion") || lower.contains("sd-") || lower.contains("flux") -> Modality.TEXT_TO_IMAGE
            lower.contains("vision") || lower.contains("minicpm") || lower.contains("llava") || lower.contains("vl-") || lower.contains("mmproj") -> Modality.VISION
            else -> Modality.TEXT_LLM
        }
    }

    /** A non-TTS model that also carries TTS in its modality tags (LFM3-Audio / Omni). */
    fun speaksAsSecondaryModality(detected: String, modalitiesCsv: String?): Boolean = detected != Modality.TTS &&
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
