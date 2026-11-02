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
    data class Result(val model: LocalModelEntity?, val error: String?)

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

    /** No ID: a Whisper-like speech-in model, then any speech-in model. A text model is never used. */
    fun stt(models: List<LocalModelEntity>, preferredModelId: String?, isWhisperLike: (LocalModelEntity) -> Boolean): Result {
        fun isPrimaryStt(m: LocalModelEntity) = m.modality.equals(Modality.STT, ignoreCase = true)
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val match = models.find { it.modelId == requested }
                ?: return Result(null, "Speech-in model '$requested' is not installed.")
            if (!isPrimaryStt(match)) return Result(null, "'${match.displayName}' is not a speech-in (STT) model.")
            return Result(match, null)
        }
        val model = models.find { isPrimaryStt(it) && isWhisperLike(it) } ?: models.find { isPrimaryStt(it) }
        return Result(model, null)
    }
}
