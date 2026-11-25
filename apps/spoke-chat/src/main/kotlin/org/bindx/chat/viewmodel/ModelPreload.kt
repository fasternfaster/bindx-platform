package org.bindx.chat.viewmodel

import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.TtsRuleOptions

/** One model Spoke asks the Hub to load before the user speaks or sends. */
internal data class PreloadStep(val modality: String, val modelId: String)

/**
 * What to load when Spoke Chat opens, in order.
 *
 * The selected text model is first, so the first reply does not pay the weight load.
 * A text model that itself hears (coupled speech-in) is next, so the audio encoder is built
 * before the microphone opens. A voice with auto-speak on is last, after both of those.
 */
internal object ModelPreload {
    fun plan(text: ModelOption?, autoSpeak: String, ttsModelId: String?): List<PreloadStep> {
        if (text == null || text.id.isBlank()) return emptyList()
        val steps = mutableListOf(PreloadStep(Modality.TEXT_LLM, text.id))
        if (ConversationEngine.canLinkSpeechIn(text)) {
            steps += PreloadStep(Modality.STT, text.id)
        }
        if (loadsVoice(autoSpeak, ttsModelId)) {
            steps += PreloadStep(Modality.TTS, ttsModelId!!)
        }
        return steps
    }

    fun loadsVoice(autoSpeak: String, ttsModelId: String?): Boolean = autoSpeak != TtsRuleOptions.AUTO_SPEAK_OFF &&
        !ttsModelId.isNullOrBlank() &&
        !SpeechInCatalog.isPlatformTts(ttsModelId)

    fun key(steps: List<PreloadStep>, autoSpeak: String): String = steps.joinToString("|") { "${it.modality}:${it.modelId}" } + "|$autoSpeak"
}

/** What to do with a preload while the modality pipeline may be open. */
internal enum class PreloadGate {
    /** Pipeline is closed. Start the plan. */
    Start,

    /** The open pipeline changed the plan. Cancel the running load and wait until it closes. */
    DeferCancel,

    /** The open pipeline still shows the model that is loaded or loading. Leave that load alone. */
    Keep,
}

internal fun gatePreload(
    pipelineOpen: Boolean,
    covered: Boolean,
    inForeground: Boolean = true,
): PreloadGate = when {
    !inForeground -> PreloadGate.DeferCancel
    !pipelineOpen -> PreloadGate.Start
    covered -> PreloadGate.Keep
    else -> PreloadGate.DeferCancel
}
