package org.bindx.chat.audio

/**
 * Sprint 23: LFM3-Audio / LFM3-Omni speak with two voices (Female, Male) in 19 locales, English by default.
 * Picker labels are "Female (US)", "Male (DE)", ... (US = en, UK = en-gb), the shape VoiceNames keeps.
 * The Hub fails any other value, so a Phonon / Piper prompt saved for the model (e.g. "Default (US)") is
 * not sent to it: the request then uses the default voice.
 */
object Lfm3Voices {
    private val LOCALES = listOf(
        "en", "en-gb", "ar", "da", "de", "el", "es", "fi", "fr", "he",
        "it", "ja", "ko", "nl", "pl", "pt", "sv", "tr", "zh",
    )

    private fun tag(locale: String) = when (locale) {
        "en" -> "US"
        "en-gb" -> "UK"
        else -> locale.uppercase()
    }

    val CHOICES: List<String> = LOCALES.flatMap { listOf("Female (${tag(it)})", "Male (${tag(it)})") }

    fun isLfm3(modelId: String?): Boolean = modelId?.contains("lfm3", ignoreCase = true) == true

    /** True for "female", "male@de" or a label in [CHOICES]. */
    fun isValid(prompt: String): Boolean {
        val p = prompt.trim().lowercase()
        if (CHOICES.any { it.lowercase() == p }) return true
        val gender = p.substringBefore('@')
        val locale = if ('@' in p) p.substringAfter('@') else "en"
        return (gender == "female" || gender == "male") && locale in LOCALES
    }

    fun promptFor(modelId: String?, prompt: String?): String? {
        if (!isLfm3(modelId)) return prompt
        val p = prompt?.trim() ?: return null
        return if (isValid(p)) p else null
    }
}
