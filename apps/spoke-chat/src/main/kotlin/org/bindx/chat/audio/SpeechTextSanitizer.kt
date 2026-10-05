package org.bindx.chat.audio

/**
 * Converts chat/markdown/LaTeX assistant text into natural speakable prose for TTS.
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
    private val htmlComment = Regex("""<!--[\s\S]*?-->""")
    private val dataUri = Regex("""data:image/[A-Za-z0-9+/=;,._\-]+""")
    private val codeFence = Regex("```[\\s\\S]*?```")
    private val inlineCode = Regex("`([^`]+)`")
    private val imageMd = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
    private val linkMd = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
    private val heading = Regex("^#{1,6}\\s*", RegexOption.MULTILINE)
    private val bullet = Regex("^\\s*[-*+]\\s+", RegexOption.MULTILINE)
    private val numbered = Regex("^\\s*\\d+\\.\\s+", RegexOption.MULTILINE)
    private val tableRow = Regex("^\\s*\\|.*\\|\\s*$", RegexOption.MULTILINE)
    private val tableSep = Regex("^\\s*[-|:\\s]{3,}\\s*$", RegexOption.MULTILINE)
    private val strikethrough = Regex("~~([^~]+)~~")

    // Semantic LaTeX unwrapping
    private val latexTextWrappers =
        Regex("""\\(?:text|mathrm|mathbf|mathit|textbf|textit)\{([^{}]+)\}""")
    private val latexFrac = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
    private val latexSqrt = Regex("""\\sqrt\{([^{}]+)\}""")
    private val mathBlockDelim = Regex("""\$\$""")
    private val mathInlineDelim = Regex("""(?<!\\)\$""")

    // Mathematical operators & comparisons to spoken words
    private val approx = Regex("""(?:\s*\\approx\b|\s*\\sim\b|\s*≈|\s*~=)""")
    private val notEqual = Regex("""(?:\s*\\neq\b|\s*≠|\s*!=)""")
    private val lessOrEqual = Regex("""(?:\s*\\leq\b|\s*\\le\b|\s*≤|\s*<=)""")
    private val greaterOrEqual = Regex("""(?:\s*\\geq\b|\s*\\ge\b|\s*≥|\s*>=)""")
    private val plusMinus = Regex("""(?:\s*\\pm\b|\s*\\mp\b|\s*±)""")
    private val times = Regex("""(?:\s*\\times\b|\s*\\cdot\b|\s*×|\s*·)""")
    private val degree = Regex("""(?:\s*\\degree\b|\s*\^\\circ\b|°)""")
    private val percent = Regex("""(?<=\d)\s*%""")
    private val ampersand = Regex("""\s*&\s*""")

    // Unicode superscripts
    private val unicodeSuperscriptMap = mapOf(
        '⁰' to '0', '¹' to '1', '²' to '2', '³' to '3', '⁴' to '4',
        '⁵' to '5', '⁶' to '6', '⁷' to '7', '⁸' to '8', '⁹' to '9',
        '⁺' to '+', '⁻' to '-', '⁽' to '(', '⁾' to ')', 'ⁿ' to 'n', 'ⁱ' to 'i'
    )
    private val unicodeSuperscripts = Regex("""[⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁽⁾ⁿⁱ]+""")

    // Exponents / Powers & Scientific Notation
    private val scientificNotationNegative = Regex("""\b10\s*\^\{?-(\d+)\}?""")
    private val exponentNegative = Regex("""\^\{?-(\d+)\}?""")
    private val exponentSquared = Regex("""\^\{?2\}?""")
    private val exponentCubed = Regex("""\^\{?3\}?""")
    private val exponentN = Regex("""\^\{?(\d+)\}?""")

    // Greek letters
    private val greekLetters =
        Regex("""\\(alpha|beta|gamma|delta|epsilon|theta|lambda|mu|pi|sigma|omega)\b""", RegexOption.IGNORE_CASE)

    // Flow arrows
    private val arrowEquivalent = Regex("""\s*(?:<=>|<==>|⇔)\s*""")
    private val arrowImplies = Regex("""\s*(?:=>|==>|⇒)\s*""")
    private val arrowTo = Regex("""\s*(?:->|-->|→)\s*""")
    private val arrowFrom = Regex("""\s*(?:<-|<--|←)\s*""")

    // Acronyms & Letter-by-Letter Pronunciation
    private val parenthesizedAcronym = Regex("""\(([A-Z]{2,6})\)""")
    private val standaloneAcronym = Regex("""\b([A-Z]{2,5})\b""")
    private val knownAcronyms = setOf(
        "GR", "QM", "QFT", "SR", "AEC", "VAD", "LLM", "TTS", "STT", "ASR",
        "NPU", "CPU", "GPU", "TPU", "RAM", "ROM", "API", "SDK", "UI", "UX",
        "URL", "URI", "JSON", "YAML", "XML", "HTML", "CSS", "SQL", "AI", "ML",
        "DL", "NLP", "RMS", "DSP", "AOSP", "HAL", "IPC", "AIDL", "PCM", "WAV",
        "MP3", "FPS", "TPS", "TTFT", "QNN", "RGB", "RGBA", "PNG", "JPEG",
        "PDF", "HTTP", "HTTPS", "TCP", "UDP", "IP", "DNS", "SSH", "ID", "TV",
    )
    private const val ENGLISH_VOWELS = "AEIOUY"

    // Engineering & Physics Units
    private val decibelsUnit = Regex("""(?<=\d)\s*dB\b""")
    private val millisecondsUnit = Regex("""(?<=\d)\s*ms\b""")
    private val kilohertzUnit = Regex("""(?<=\d)\s*kHz\b""")
    private val megahertzUnit = Regex("""(?<=\d)\s*MHz\b""")
    private val gigahertzUnit = Regex("""(?<=\d)\s*GHz\b""")
    private val hertzUnit = Regex("""(?<=\d)\s*Hz\b""")

    // Markdown syntax chars and lingering brackets/escapes to strip
    private val mdDecor = Regex("""[*_~>`#|$\\{}]""")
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

        // Stage 1: Strip non-speech and structural markers
        s = thinkBlockClosed.replace(s, " ")
        s = thinkBlockUnclosed.replace(s, " ")
        s = thinkTagFragments.replace(s, " ")
        s = htmlComment.replace(s, " ")
        s = dataUri.replace(s, " ")
        s = codeFence.replace(s, " ")
        s = imageMd.replace(s, " ")
        s = tableRow.replace(s, " ")
        s = tableSep.replace(s, " ")
        s = heading.replace(s, "")
        s = bullet.replace(s, "")
        s = numbered.replace(s, "")

        // Stage 1b: Normalize Unicode superscripts to caret notation
        s = unicodeSuperscripts.replace(s) { m ->
            val converted = m.value.map { unicodeSuperscriptMap[it] ?: it }.joinToString("")
            "^{$converted}"
        }

        // Stage 2: Semantic LaTeX unwrapping
        var prev: String
        do {
            prev = s
            s = latexTextWrappers.replace(s, " $1 ")
            s = latexFrac.replace(s, " $1 over $2 ")
            s = latexSqrt.replace(s, " square root of $1 ")
        } while (s != prev)
        s = mathBlockDelim.replace(s, " ")
        s = mathInlineDelim.replace(s, "")

        // Stage 3: Operators & Symbols to Words
        s = approx.replace(s, " approximately ")
        s = notEqual.replace(s, " is not equal to ")
        s = lessOrEqual.replace(s, " is less than or equal to ")
        s = greaterOrEqual.replace(s, " is greater than or equal to ")
        s = plusMinus.replace(s, " plus or minus ")
        s = times.replace(s, " times ")
        s = degree.replace(s, " degrees ")
        s = percent.replace(s, " percent")
        s = ampersand.replace(s, " and ")

        // Scientific notation: 10^{-35} or 10^-35 -> "ten to the negative thirty-five"
        s = scientificNotationNegative.replace(s) { m ->
            val exp = m.groupValues[1].toLongOrNull()
            if (exp != null) " ten to the negative ${numberToWords(exp)} " else m.value
        }
        // General negative powers: x^{-2} -> "x to the power of negative two"
        s = exponentNegative.replace(s) { m ->
            val exp = m.groupValues[1].toLongOrNull()
            if (exp != null) " to the power of negative ${numberToWords(exp)} " else m.value
        }
        s = exponentSquared.replace(s, " squared")
        s = exponentCubed.replace(s, " cubed")
        s = exponentN.replace(s, " to the power of $1")
        s = greekLetters.replace(s, " $1 ")

        // Stage 3b: Units to Spoken Words
        s = decibelsUnit.replace(s, " decibels")
        s = millisecondsUnit.replace(s, " milliseconds")
        s = kilohertzUnit.replace(s, " kilohertz")
        s = megahertzUnit.replace(s, " megahertz")
        s = gigahertzUnit.replace(s, " gigahertz")
        s = hertzUnit.replace(s, " hertz")

        // Stage 3c: Acronym Letter-by-Letter Expansion
        s = parenthesizedAcronym.replace(s) { m ->
            " " + m.groupValues[1].toCharArray().joinToString(" ") + " "
        }
        s = standaloneAcronym.replace(s) { m ->
            val word = m.groupValues[1]
            val hasNoVowels = !word.any { it in ENGLISH_VOWELS }
            if (hasNoVowels || word in knownAcronyms) {
                word.toCharArray().joinToString(" ")
            } else {
                word
            }
        }

        // Stage 4: Flow arrows
        s = arrowEquivalent.replace(s, " is equivalent to ")
        s = arrowImplies.replace(s, " implies ")
        s = arrowTo.replace(s, " to ")
        s = arrowFrom.replace(s, " from ")

        // Stage 5: Markdown formatting prose preservation
        s = inlineCode.replace(s, " $1 ")
        s = linkMd.replace(s, " $1 ")
        s = strikethrough.replace(s, " $1 ")
        s = mdDecor.replace(s, "")

        // Stage 6: Spoken prose normalization
        s = s.replace('\r', ' ').replace('\n', ' ')
        s = multiSpace.replace(s, " ").trim()
        s = s.replace(Regex("""\s+([.,;:!?])"""), "$1")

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

    internal fun numberToWords(n: Long): String {
        if (n < 0) return "negative " + numberToWords(-n)
        val units = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
        )
        val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        return when {
            n < 20 -> units[n.toInt()]
            n < 100 -> tens[(n / 10).toInt()] + (if (n % 10 != 0L) "-" + units[(n % 10).toInt()] else "")
            n < 1000 -> units[(n / 100).toInt()] + " hundred" + (if (n % 100 != 0L) " " + numberToWords(n % 100) else "")
            n < 1000000 -> numberToWords(n / 1000) + " thousand" + (if (n % 1000 != 0L) " " + numberToWords(n % 1000) else "")
            else -> n.toString()
        }
    }
}
