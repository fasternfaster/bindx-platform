package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.HubSttMode
import org.bindx.core.Modality

/**
 * Speech-in picker helpers (STT-03.14 / STT-03.15): Streaming vs Batch grouping,
 * platform rows, and selection-driven Hub vs platform routing.
 */
object SpeechInCatalog {
    const val PLATFORM_STT_ID = "platform:speech-recognizer"
    const val PLATFORM_TTS_ID = "platform:voice"

    const val NOTE_STREAMING = "Streaming STT"
    const val NOTE_BATCH = "Batch STT"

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

    fun isPlatformStt(id: String?): Boolean = id.isNullOrBlank() || id == PLATFORM_STT_ID

    fun isPlatformTts(id: String?): Boolean = id.isNullOrBlank() || id == PLATFORM_TTS_ID

    fun isPlatformRow(model: ModelOption): Boolean = model.id == PLATFORM_STT_ID || model.id == PLATFORM_TTS_ID

    /** Catalog `sttMode` when the service published streaming or batch. */
    fun catalogMode(sttMode: String): HubSttMode? {
        val explicit = sttMode.trim()
        return when {
            explicit.equals(HubSttMode.STREAMING.json, ignoreCase = true) -> HubSttMode.STREAMING
            explicit.equals(HubSttMode.BATCH.json, ignoreCase = true) -> HubSttMode.BATCH
            else -> null
        }
    }

    /**
     * True when this row's own files say it streams, whichever row it is. An all-in-one pack is a `TEXT_LLM`
     * row, and the service publishes `sttMode` for it from its headers (SPEC STT-05.2) - which is the only
     * thing that separates a pack that can run the lane from one that only hears, like Gemma, and stays on the
     * whole-clip audio-tensor turn.
     */
    fun streamsFromCatalog(model: ModelOption?): Boolean = catalogMode(model?.sttMode.orEmpty()) == HubSttMode.STREAMING

    /** Catalog mode for a BindX STT row. Gemma and the platform row are not Hub STT. */
    fun resolveSttMode(model: ModelOption): HubSttMode {
        if (model.id == PLATFORM_STT_ID) return HubSttMode.NONE
        // An all-in-one pack that streams is chosen through the linked slot, not this row list; a declared
        // mode still wins so a row never gets a second opinion about its own files.
        catalogMode(model.sttMode)?.let { return it }
        if (model.modality != Modality.STT) return HubSttMode.NONE
        throw IllegalArgumentException("STT model ${model.id} has no catalog sttMode.")
    }

    fun noteForMode(mode: HubSttMode): String = when (mode) {
        HubSttMode.STREAMING -> NOTE_STREAMING
        HubSttMode.BATCH -> NOTE_BATCH
        HubSttMode.NONE -> NOTE_PLATFORM_STT
    }

    fun isStreaming(model: ModelOption): Boolean = resolveSttMode(model) == HubSttMode.STREAMING

    fun isBatch(model: ModelOption): Boolean = resolveSttMode(model) == HubSttMode.BATCH

    /**
     * BindX STT packs only (no Gemma / all-in-one, no platform sentinel).
     * Used to build Streaming / Batch sections.
     */
    fun bindxSttModels(models: List<ModelOption>): List<ModelOption> = models.filter { it.modality == Modality.STT && !isPlatformRow(it) }

    fun streamingModels(models: List<ModelOption>): List<ModelOption> = bindxSttModels(models).filter { isStreaming(it) }

    fun batchModels(models: List<ModelOption>): List<ModelOption> = bindxSttModels(models).filter { isBatch(it) }

    /** Hub mode for the currently selected speech-in row. */
    fun hubModeForSelection(selected: ModelOption?): HubSttMode {
        if (selected == null || isPlatformStt(selected.id)) return HubSttMode.NONE
        return resolveSttMode(selected)
    }
}
