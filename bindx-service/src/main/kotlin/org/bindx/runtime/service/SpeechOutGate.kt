package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Daemon rules for speech-out (TTS) requests. A voice engine (primary modality TTS: Piper, Phonon) speaks
 * through the ONNX TTS path. A GGUF text model with the TTS tag (LFM3-Audio / LFM3-Omni, whose mmproj has a
 * speech-out decoder) speaks through the text path, loading that model when another one is resident (Sprint 23 Task 7).
 * Anything else fails by name; a request is never swapped to another voice.
 */
internal object SpeechOutGate {
    fun isVoiceEngine(model: LocalModelEntity): Boolean = model.modality.equals(Modality.TTS, ignoreCase = true)

    fun hasSpeechOut(model: LocalModelEntity): Boolean = model.modalitiesCsv.orEmpty().split(',', ';', '|').any {
        val tag = it.trim().removeSuffix("?").uppercase(java.util.Locale.US)
        tag == Modality.TTS || tag == "AUDIO"
    }

    /** True for a GGUF text model whose mmproj has a speech-out decoder (TTS in its modalities). */
    fun speaksThroughLlama(model: LocalModelEntity): Boolean = !isVoiceEngine(model) &&
        hasSpeechOut(model) &&
        model.pairedProjectorUriString != null &&
        model.fileUriString.substringBefore('?').lowercase().endsWith(".gguf")

    /** True for a Web API model that supports speech-out. */
    fun speaksThroughWebApi(model: LocalModelEntity): Boolean = !isVoiceEngine(model) &&
        hasSpeechOut(model) &&
        (model.isCloud || model.fileUriString.startsWith("webapi://"))

    /** The model to use when the app named none: voice engines first, so a tagged text model is never picked over a voice. */
    fun autoPick(candidates: List<LocalModelEntity>): LocalModelEntity? = candidates.firstOrNull { isVoiceEngine(it) } ?: candidates.firstOrNull()

    /** Problem with speaking through [model], or null when it can speak (or none was found). */
    fun modelProblem(model: LocalModelEntity?): String? {
        if (model == null || isVoiceEngine(model) || speaksThroughLlama(model) || speaksThroughWebApi(model)) return null
        return "${model.displayName} has no speech-out: pick a voice model (Piper, Phonon) or LFM3-Audio / LFM3-Omni with its mmproj."
    }

    /**
     * Lev 2026-10-28: a request for a model that is not resident switches models; it is never refused.
     * Returns the resident model this LFM3 speech-out request will replace in the llama slot (for the log),
     * or null when no switch is needed. The text path's load plan does the eviction and fails fast on OOM.
     */
    fun switchFrom(model: LocalModelEntity, residentModelId: String?, residentLoaded: Boolean): String? {
        if (!speaksThroughLlama(model) || !residentLoaded || residentModelId.isNullOrBlank() || residentModelId == model.modelId) return null
        return residentModelId
    }
}
