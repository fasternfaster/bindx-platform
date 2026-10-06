package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.HubSttMode
import org.bindx.core.Modality

/**
 * Speech-in picker helpers (SPOKE-07.14 / SPOKE-07.15): Streaming vs Batch grouping,
 * platform rows, and selection-driven Hub vs platform routing.
 */
object SpeechInCatalog {
    const val PLATFORM_STT_ID = "platform:speech-recognizer"
    const val PLATFORM_TTS_ID = "platform:voice"

    const val NOTE_STREAMING = "Streaming STT • On-device Sherpa"
    const val NOTE_BATCH = "Batch STT • On-device Whisper"
    /** Short card subtitle — full privacy guidance is on the (i) info dialog. */
    const val NOTE_PLATFORM_STT = "Not from BindX • System STT"
    const val NOTE_PLATFORM_TTS = "Not from BindX • System TTS"
    /** Full copy for the platform STT (i) info button. */
    const val INFO_PLATFORM_STT =
        "Platform speech recognition is provided by the phone, not BindX. " +
            "Check your phone settings to see whether it uses the internet. " +
            "BindX cannot guarantee privacy for this engine."
    const val INFO_PLATFORM_TTS =
        "Platform text-to-speech is provided by the phone, not BindX. " +
            "Check your phone settings to see whether it uses the internet. " +
            "BindX cannot guarantee privacy for this engine."

    fun platformSttOption(): ModelOption = ModelOption(
        id = PLATFORM_STT_ID,
        name = "Platform Speech Recognizer",
        modality = Modality.STT,
        tier = "",
        sizeText = "",
        note = NOTE_PLATFORM_STT,
        format = "Platform",
        sttMode = HubSttMode.NONE.json,
    )

    fun platformTtsOption(): ModelOption = ModelOption(
        id = PLATFORM_TTS_ID,
        name = "Platform Voice",
        modality = Modality.TTS,
        tier = "",
        sizeText = "",
        note = NOTE_PLATFORM_TTS,
        format = "Platform",
    )

    fun isPlatformStt(id: String?): Boolean =
        id.isNullOrBlank() || id == PLATFORM_STT_ID

    fun isPlatformTts(id: String?): Boolean =
        id.isNullOrBlank() || id == PLATFORM_TTS_ID

    fun isPlatformRow(model: ModelOption): Boolean =
        model.id == PLATFORM_STT_ID || model.id == PLATFORM_TTS_ID

    /** Normalize catalog / inferred mode for a BindX STT row. Gemma is never an STT row. */
    fun resolveSttMode(model: ModelOption): HubSttMode {
        if (model.id == PLATFORM_STT_ID) return HubSttMode.NONE
        if (model.modality != Modality.STT) return HubSttMode.NONE
        val explicit = model.sttMode.trim().lowercase()
        when (explicit) {
            HubSttMode.STREAMING.json -> return HubSttMode.STREAMING
            HubSttMode.BATCH.json -> return HubSttMode.BATCH
        }
        return inferSttMode(model.id, model.name, model.format)
    }

    fun inferSttMode(id: String, name: String, format: String = ""): HubSttMode {
        val key = "$id $name $format".lowercase()
        return when {
            "sherpa" in key || "zipformer" in key || "nemo-streaming" in key ||
                "transducer" in key || "streaming" in key -> HubSttMode.STREAMING
            "whisper" in key || "ggml" in key || "gguf" in key -> HubSttMode.BATCH
            else -> HubSttMode.BATCH
        }
    }

    fun noteForMode(mode: HubSttMode): String = when (mode) {
        HubSttMode.STREAMING -> NOTE_STREAMING
        HubSttMode.BATCH -> NOTE_BATCH
        HubSttMode.NONE -> NOTE_PLATFORM_STT
    }

    fun isStreaming(model: ModelOption): Boolean =
        resolveSttMode(model) == HubSttMode.STREAMING

    fun isBatch(model: ModelOption): Boolean =
        resolveSttMode(model) == HubSttMode.BATCH

    /**
     * BindX STT packs only (no Gemma / all-in-one, no platform sentinel).
     * Used to build Streaming / Batch sections.
     */
    fun bindxSttModels(models: List<ModelOption>): List<ModelOption> =
        models.filter { it.modality == Modality.STT && !isPlatformRow(it) }

    fun streamingModels(models: List<ModelOption>): List<ModelOption> =
        bindxSttModels(models).filter { isStreaming(it) }

    fun batchModels(models: List<ModelOption>): List<ModelOption> =
        bindxSttModels(models).filter { isBatch(it) }

    /** Hub mode for the currently selected speech-in row. */
    fun hubModeForSelection(selected: ModelOption?): HubSttMode {
        if (selected == null || isPlatformStt(selected.id)) return HubSttMode.NONE
        return resolveSttMode(selected)
    }
}
