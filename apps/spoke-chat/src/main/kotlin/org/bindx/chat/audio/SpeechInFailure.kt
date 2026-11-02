package org.bindx.chat.audio

/** Speech-in errors while the live voice overlay is up: real failures are shown, silence is not. */
object SpeechInFailure {
    private val silence = setOf("No speech recognized.", "No speech audio captured.")

    /** True when [message] is a real failure (e.g. the speech-in model is not installed), not just silence. */
    fun shouldShowInVoiceLoop(message: String): Boolean = message.trim() !in silence
}
