package org.bindx.runtime.common.audio

import java.util.Locale

/** Script segmentation and language detection for speech output (split from SpeechTextSanitizer, Sprint 26). */
internal object SpeechLanguageSegmentation {
    enum class ScriptGroup {
        LATIN,
        CYRILLIC,
        CJK,
        ARABIC,
        OTHER,
        COMMON,
    }

    internal fun charScriptGroup(cp: Int): ScriptGroup {
        if (!Character.isLetter(cp)) return ScriptGroup.COMMON
        return when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.LATIN -> ScriptGroup.LATIN

            Character.UnicodeScript.CYRILLIC -> ScriptGroup.CYRILLIC

            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL,
            -> ScriptGroup.CJK

            Character.UnicodeScript.ARABIC -> ScriptGroup.ARABIC

            else -> ScriptGroup.OTHER
        }
    }

    internal fun tokenScriptGroup(token: String): ScriptGroup {
        var latin = 0
        var cyrillic = 0
        var cjk = 0
        var arabic = 0
        var other = 0
        for (cp in token.codePoints()) {
            when (charScriptGroup(cp)) {
                ScriptGroup.LATIN -> latin++
                ScriptGroup.CYRILLIC -> cyrillic++
                ScriptGroup.CJK -> cjk++
                ScriptGroup.ARABIC -> arabic++
                ScriptGroup.OTHER -> other++
                ScriptGroup.COMMON -> Unit
            }
        }
        return when {
            cyrillic > 0 && cyrillic >= latin -> ScriptGroup.CYRILLIC
            cjk > 0 && cjk >= latin -> ScriptGroup.CJK
            arabic > 0 && arabic >= latin -> ScriptGroup.ARABIC
            other > 0 && latin == 0 -> ScriptGroup.OTHER
            latin > 0 -> ScriptGroup.LATIN
            else -> ScriptGroup.COMMON
        }
    }

    /**
     * Segments mixed-language sentences at script boundaries (e.g. Russian Cyrillic words
     * within Latin English sentences) into script-homogeneous fragments (VOICE-04).
     * If the input contains only one script (or no letters), returns a single-element list.
     */
    fun segmentByScript(text: String): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()

        var hasLatin = false
        var hasCyrillic = false
        var hasCjk = false
        var hasArabic = false
        var hasOther = false
        for (cp in clean.codePoints()) {
            when (charScriptGroup(cp)) {
                ScriptGroup.LATIN -> hasLatin = true
                ScriptGroup.CYRILLIC -> hasCyrillic = true
                ScriptGroup.CJK -> hasCjk = true
                ScriptGroup.ARABIC -> hasArabic = true
                ScriptGroup.OTHER -> hasOther = true
                ScriptGroup.COMMON -> Unit
            }
        }
        val distinctCount = (if (hasLatin) 1 else 0) +
            (if (hasCyrillic) 1 else 0) +
            (if (hasCjk) 1 else 0) +
            (if (hasArabic) 1 else 0) +
            (if (hasOther) 1 else 0)

        if (distinctCount <= 1) {
            return listOf(clean)
        }

        val tokens = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val fragments = mutableListOf<String>()
        var currentScript: ScriptGroup? = null
        val currentBatch = mutableListOf<String>()

        for (token in tokens) {
            val script = tokenScriptGroup(token)
            if (script == ScriptGroup.COMMON) {
                currentBatch.add(token)
            } else if (currentScript == null) {
                currentScript = script
                currentBatch.add(token)
            } else if (script == currentScript) {
                currentBatch.add(token)
            } else {
                if (currentBatch.isNotEmpty()) {
                    fragments.add(currentBatch.joinToString(" ").trim())
                    currentBatch.clear()
                }
                currentScript = script
                currentBatch.add(token)
            }
        }
        if (currentBatch.isNotEmpty()) {
            fragments.add(currentBatch.joinToString(" ").trim())
        }
        return fragments.filter { it.isNotBlank() }
    }

    /**
     * Splits into sentences, and further segments mixed-language sentences
     * into script-homogeneous chunks for sequential multi-lingual TTS (VOICE-04).
     */
    fun splitSentencesAndScripts(text: String): List<String> {
        val sentences = SpeechTextSanitizer.splitSentences(text)
        return sentences.flatMap { segmentByScript(it) }.filter { it.isNotBlank() }.ifEmpty {
            if (text.isNotBlank()) segmentByScript(text) else emptyList()
        }
    }

    /**
     * Returns true if [text] can be synthesized by on-device Piper neural TTS
     * (i.e. contains only Latin letters, digits, and common punctuation, with no Cyrillic, CJK, etc.).
     */
    fun isPiperSupported(text: String): Boolean {
        for (cp in text.codePoints()) {
            if (Character.isLetter(cp)) {
                val script = Character.UnicodeScript.of(cp)
                if (script != Character.UnicodeScript.LATIN) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Detects target language locale from character script distribution for platform TTS fallback.
     */
    fun detectLanguageLocale(text: String): java.util.Locale {
        var cyrillic = 0
        var han = 0
        var kana = 0
        var hangul = 0
        var arabic = 0
        for (cp in text.codePoints()) {
            if (Character.isLetter(cp)) {
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.CYRILLIC -> cyrillic++

                    Character.UnicodeScript.HAN -> han++

                    Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA,
                    -> kana++

                    Character.UnicodeScript.HANGUL -> hangul++

                    Character.UnicodeScript.ARABIC -> arabic++

                    else -> Unit
                }
            }
        }
        val cjk = han + kana + hangul
        return when {
            cyrillic > 0 && cyrillic >= cjk && cyrillic >= arabic -> Locale("ru")
            kana > 0 -> Locale.JAPANESE
            hangul > 0 -> Locale.KOREAN
            han > 0 -> Locale.CHINESE
            arabic > 0 && arabic >= cyrillic && arabic >= cjk -> Locale("ar")
            else -> Locale.US
        }
    }
}
