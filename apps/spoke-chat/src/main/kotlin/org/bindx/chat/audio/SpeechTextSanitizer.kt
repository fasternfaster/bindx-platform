package org.bindx.chat.audio

/**
 * Converts chat/markdown assistant text into speakable prose for TTS.
 * Display UI should keep the original markdown; only the synth path uses this.
 */
object SpeechTextSanitizer {
    // Closed blocks + unclosed/mangled think tags (and redacted_reasoning) from some models
    private val thinkBlockClosed =
        Regex(
            """<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>[\s\S]*?<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""",
            RegexOption.IGNORE_CASE,
        )
    private val thinkBlockUnclosed =
        Regex(
            """<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?[\s\S]*$""",
            RegexOption.IGNORE_CASE,
        )
    private val thinkTagFragments =
        Regex(
            """<\s*/?\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""",
            RegexOption.IGNORE_CASE,
        )
    private val codeFence = Regex("```[\\s\\S]*?```")
    private val inlineCode = Regex("`([^`]+)`")
    private val imageMd = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
    private val linkMd = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
    private val heading = Regex("^#{1,6}\\s*", RegexOption.MULTILINE)
    private val bullet = Regex("^\\s*[-*+]\\s+", RegexOption.MULTILINE)
    private val numbered = Regex("^\\s*\\d+\\.\\s+", RegexOption.MULTILINE)
    private val tableRow = Regex("^\\s*\\|.*\\|\\s*$", RegexOption.MULTILINE)
    private val tableSep = Regex("^\\s*[-|:\\s]{3,}\\s*$", RegexOption.MULTILINE)
    private val mdDecor = Regex("[*_~>`#|]")
    private val multiSpace = Regex("\\s{2,}")
    private val sentenceSplit = Regex("(?<=[.!?])\\s+")

    /** Model echo / chat-template role labels that must never be spoken. */
    private val rolePrefix =
        Regex(
            """^(?i)\s*(?:assistant|ai|bot|system|user|model|human)\s*[:\-–—]\s*""",
        )
    private val leadingJunk = Regex("""^[\s?？!！.。,，;；:：\-–—…"'“”‘’]+""")

    fun sanitizeForSpeech(text: String): String {
        var s = text
        s = thinkBlockClosed.replace(s, " ")
        s = thinkBlockUnclosed.replace(s, " ")
        s = thinkTagFragments.replace(s, " ")
        s = codeFence.replace(s, " ")
        s = inlineCode.replace(s, " $1 ")
        s = imageMd.replace(s, " ")
        s = linkMd.replace(s, " $1 ")
        s = tableRow.replace(s, " ")
        s = tableSep.replace(s, " ")
        s = heading.replace(s, "")
        s = bullet.replace(s, "")
        s = numbered.replace(s, "")
        s = mdDecor.replace(s, "")
        s = s.replace('\r', ' ').replace('\n', ' ')
        s = multiSpace.replace(s, " ").trim()
        // Strip repeated role prefixes and leading junk in alternation
        repeat(3) {
            s = leadingJunk.replace(s, "").trim()
            s = rolePrefix.replace(s, "").trim()
        }
        s = leadingJunk.replace(s, "").trim()
        s = s.trimStart('?', '!', '.', ',', ';', ':', '-', '—', '…', '"', '\'', '“', '”', '？', '！')
        return s.trim()
    }

    /** Split into sentence-sized chunks for sequential TTS (post-LLM, not parallel). */
    fun splitSentences(text: String): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val parts = sentenceSplit.split(clean).map { it.trim() }.filter { it.isNotBlank() }
        return if (parts.isEmpty()) listOf(clean) else parts
    }
}
