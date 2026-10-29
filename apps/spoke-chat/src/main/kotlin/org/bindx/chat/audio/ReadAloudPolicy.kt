package org.bindx.chat.audio

/**
 * Fail-fast read-aloud (Lev, 2026-10-28: no silent fallbacks). When the app picked a BindX voice and the Hub
 * cannot speak with it, the utterance stops and the user sees why. Spoke never swaps in Android's built-in
 * voice for a failed BindX voice. The platform voice is used only when it is the voice the user picked, or
 * when no voice was picked and the Hub has no speech-out.
 */
object ReadAloudPolicy {
    enum class Route { PLATFORM, HUB, FAIL }

    fun route(preferredVoice: String?, isPlatformVoice: Boolean, hasOnDeviceTts: Boolean): Route = when {
        isPlatformVoice -> Route.PLATFORM
        hasOnDeviceTts -> Route.HUB
        preferredVoice.isNullOrBlank() -> Route.PLATFORM
        else -> Route.FAIL
    }

    fun message(preferredVoice: String?, cause: String?): String {
        val voice = preferredVoice?.takeIf { it.isNotBlank() } ?: "the BindX voice"
        val why = cause?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown error"
        return "Read aloud with $voice failed: $why"
    }

    const val NO_HUB = "BindX speech-out is not available (Hub not connected or no voice model)."
    const val NO_AUDIO = "the Hub returned no audio."
}

/** A BindX read-aloud failure; carries the Hub's own message. */
class ReadAloudException(message: String) : Exception(message)
