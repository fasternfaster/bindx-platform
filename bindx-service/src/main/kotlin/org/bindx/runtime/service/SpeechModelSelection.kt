package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Picks the model for speech-out (TTS) and speech-in (STT) requests.
 *
 * A requested ID must match an installed model exactly. An unknown ID is refused by name,
 * never swapped for another voice or Whisper model. With no ID, the defaults below apply.
 */
object SpeechModelSelection {
    /**
     * [llmAsr]: the STT request named a text model whose modality tags include STT (an audio encoder in its
     * LiteRT bundle or GGUF mmproj: Gemma 4 audio, LFM3 Audio/Omni). It runs as a speech-in transcription on
     * that model ([org.bindx.core.SpeechInTranscription]), never on Whisper.
     */
    data class Result(val model: LocalModelEntity?, val error: String?, val llmAsr: Boolean = false)

    /** No ID: Ryan, then Amy, then a medium voice engine, then any voice engine, then any tagged model. */
    fun tts(models: List<LocalModelEntity>, preferredModelId: String?): Result {
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val match = models.find { it.modelId == requested }
                ?: return Result(null, "Voice '$requested' is not installed.")
            return Result(match, null)
        }
        val model = models.find { it.modelId.contains("ryan", ignoreCase = true) }
            ?: models.find { it.modelId.contains("amy", ignoreCase = true) }
            ?: models.find { it.modelId.contains("medium", ignoreCase = true) && SpeechOutGate.isVoiceEngine(it) }
            ?: SpeechOutGate.autoPick(models)
        return Result(model, null)
    }

    /**
     * No ID: the favorite primary STT model if installed (preferring batch), then a batch speech-in model,
     * then any primary speech-in model; a text model is never picked by default.
     * A named text model that hears audio (STT in its modality tags) is accepted as an LLM ASR model.
     */
    fun stt(
        models: List<LocalModelEntity>,
        preferredModelId: String?,
        isBatchStt: (LocalModelEntity) -> Boolean,
        favoriteModelId: String? = null,
    ): Result {
        fun isPrimaryStt(m: LocalModelEntity) = m.modality.equals(Modality.STT, ignoreCase = true)
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val match = models.find { it.modelId == requested }
                ?: return Result(null, "Speech-in model '$requested' is not installed.")
            if (!isPrimaryStt(match)) {
                val hears = match.modality.equals(Modality.TEXT_LLM, ignoreCase = true) && SpeechInGate.hears(match.modalitiesCsv)
                if (hears) return Result(match, null, llmAsr = true)
                return Result(null, "'${match.displayName}' is not a speech-in (STT) model.")
            }
            return Result(match, null)
        }
        val favorite = favoriteModelId?.takeIf { it.isNotBlank() }?.let { id ->
            models.find { isPrimaryStt(it) && it.modelId == id && isBatchStt(it) }
                ?: models.find { isPrimaryStt(it) && it.modelId == id }
        }
        val model = favorite
            ?: models.find { isPrimaryStt(it) && isBatchStt(it) }
            ?: models.find { isPrimaryStt(it) }
        return Result(model, null)
    }
}
