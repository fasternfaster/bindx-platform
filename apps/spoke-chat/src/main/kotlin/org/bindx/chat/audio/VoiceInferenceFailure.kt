package org.bindx.chat.audio

/**
 * Voice-overlay reaction when BindX TEXT_LLM ends in onError.
 * Keeps copy/policy out of Android framework types for host unit tests.
 */
object VoiceInferenceFailure {
    fun overlayMessage(errorMessage: String): String {
        val trimmed = errorMessage.trim()
        return if (trimmed.isEmpty()) {
            "BindX failed"
        } else {
            "BindX failed: $trimmed"
        }
    }

    /** Continuous voice should re-arm listen after a failed turn (do not freeze in THINKING). */
    fun shouldRearmListen(
        showVoiceOverlay: Boolean,
        continuousMode: Boolean,
    ): Boolean = showVoiceOverlay && continuousMode
}
