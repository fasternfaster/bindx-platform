package org.bindx.runtime.engine.worker

/**
 * Sprint 23 Task 7: LFM3-Audio / LFM3-Omni speech-out voices. The model has two voices (female, male) and
 * speaks the locales of its "tts" chat template. A voice id is "female", "male", or "<voice>@<locale>"
 * (e.g. "male@de"); it travels in InferenceRequest.systemPrompt like a Phonon voice prompt. Blank = female@en.
 * Anything else fails the turn (no fallback voice).
 */
internal data class Lfm3Voice(val gender: String, val locale: String) {
    val id: String get() = "$gender@$locale"

    companion object {
        val GENDERS = listOf("female", "male")

        /** LFM3-Audio "tts" template locales (llama.cpp tools/tts/README.md). */
        val LOCALES = listOf(
            "en", "en-gb", "ar", "da", "de", "el", "es", "fi", "fr", "he",
            "it", "ja", "ko", "nl", "pl", "pt", "sv", "tr", "zh",
        )

        val DEFAULT = Lfm3Voice("female", "en")

        /** Picker-friendly voice labels accepted by [parse] for LFM3-Audio / LFM3-Omni models. */
        val PICKER_LABELS: List<String> = listOf(
            "Female (US)", "Male (US)",
            "Female (UK)", "Male (UK)",
            "Female (DE)", "Male (DE)",
            "Female (ES)", "Male (ES)",
            "Female (FR)", "Male (FR)",
            "Female (IT)", "Male (IT)",
            "Female (JA)", "Male (JA)",
            "Female (KO)", "Male (KO)",
            "Female (PT)", "Male (PT)",
            "Female (ZH)", "Male (ZH)",
        )

        /** Accepts "female", "male@de", and picker labels such as "Female (US)", "Male (DE)", "Female (UK)". */
        fun parse(raw: String?): Lfm3Voice {
            val text = raw?.trim().orEmpty().lowercase()
            if (text.isEmpty()) return DEFAULT
            val labelled = '(' in text && text.endsWith(")")
            val gender = (if (labelled) text.substringBefore('(') else text.substringBefore('@')).trim()
            val locale = when {
                labelled -> when (val tag = text.substringAfter('(').substringBefore(')').trim()) {
                    "us" -> "en"
                    "uk" -> "en-gb"
                    else -> tag
                }

                '@' in text -> text.substringAfter('@').trim()

                else -> DEFAULT.locale
            }
            require(gender in GENDERS) { "Unknown LFM3 voice '$raw': use female or male (optionally @locale)." }
            require(locale in LOCALES) { "Unknown LFM3 speech-out locale '$locale': use one of ${LOCALES.joinToString()}." }
            return Lfm3Voice(gender, locale)
        }

        /**
         * Per-piece runaway budget for [text] (80 ms frames). About 15 characters per second is ~0.85 frames
         * per character; three times that plus 3 s leaves room for slow speech, and one piece stays within
         * 3 minutes. Native speech-out applies this budget to each sentence, not to the sum, so a long prompt
         * is not failed when its pieces add past 2250 frames.
         */
        fun maxFrames(text: String): Int = (text.length * 3 + 40).coerceIn(80, 2250)
    }
}
