package org.bindx.runtime.service

import org.bindx.core.Modality

/**
 * Daemon rules for speech-in: clips on [org.bindx.core.InferenceRequest.audioMemories] that a text model
 * hears directly (Gemma audio input). Audio is only for a text or vision (text + images) turn, and only for a model whose modality
 * tags include [Modality.STT]: a LiteRT bundle with an audio encoder, or a GGUF whose mmproj has one.
 * Anything else is a bad request; the daemon never drops the clips and answers from the text alone.
 */
internal object SpeechInGate {
    fun hears(modalitiesCsv: String): Boolean = modalitiesCsv.split(',', ';', '|').any {
        val tag = it.trim().removeSuffix("?").uppercase(java.util.Locale.US)
        tag == Modality.STT || tag == "AUDIO"
    }

    /** Problem with a request that carries [clipCount] clips for [modality], or null. */
    fun modalityProblem(modality: String, clipCount: Int): String? {
        if (clipCount == 0) return null
        val text = modality.equals(Modality.TEXT_LLM, ignoreCase = true) ||
            modality.equals("TEXT", ignoreCase = true) ||
            modality.equals(Modality.VISION, ignoreCase = true)
        return if (text) null else "Audio clips are only accepted on a text or vision turn, not $modality."
    }

    /**
     * Thinking budget for a turn: a silent turn with clips is an STT transcription and always runs with
     * thinking off (0), whatever the app asked or the hub lock says. Any other turn keeps [resolved].
     */
    fun transcriptionThoughtTokens(silent: Boolean, clipCount: Int, resolved: Int): Int = if (silent && clipCount > 0) 0 else resolved

    /** Problem with sending [clipCount] clips to the selected model, or null. */
    fun modelProblem(clipCount: Int, modelName: String, modelModality: String, modalitiesCsv: String): String? {
        if (clipCount == 0) return null
        if (!modelModality.equals(Modality.TEXT_LLM, ignoreCase = true)) {
            return "$modelName is not a text model, so it cannot take audio clips."
        }
        if (!hears(modalitiesCsv)) {
            return "$modelName has no audio encoder, so it cannot hear the $clipCount audio clip(s). " +
                "Pick a model with speech-in (Gemma with audio) or send the transcript as text."
        }
        return null
    }
}
