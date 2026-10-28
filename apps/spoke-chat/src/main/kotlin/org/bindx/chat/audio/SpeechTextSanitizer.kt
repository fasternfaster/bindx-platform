package org.bindx.chat.audio

import java.util.Locale
import org.bindx.runtime.common.ui.TtsRuleOptions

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
    private val heading = Regex("""^#{1,6}\s*(.+)$""", RegexOption.MULTILINE)
    private val bullet = Regex("""^\s*[-*+]\s+""", RegexOption.MULTILINE)
    private val numbered = Regex("""^(\s*)(\d+)\.\s+""", RegexOption.MULTILINE)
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
    private val times = Regex("""(?:\s*\\times\b|\s*\\cdot\b|\s*×|\s*·|(?<=\d)\s+[xX]\s+(?=\d))""")
    private val timesBeforePower =
        Regex("""(?<=\d)\s*(?:[xX]|\*|\\times\b|\\cdot\b|[×·])\s*(?=10\s*\^)""")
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
    private val scientificNotationPower = Regex("""\b10\s*\^\{?([+-]?\d+)\}?""")
    private val exponentNegative = Regex("""\^\{?-(\d+)\}?""")
    private val exponentSquared = Regex("""\^\{?2\}?(?!\d)""")
    private val exponentCubed = Regex("""\^\{?3\}?(?!\d)""")
    private val exponentN = Regex("""\^\{?(\d+)\}?""")

    // Phone numbers, IP addresses, Dotted sequences, Decimals, & Integers
    private val phoneTenDigit =
        Regex("""(?:\+?1[-.\s]*)?(?:\((\d{3})\)|\b(\d{3}))[-.\s]*(\d{3})[-.]\s*(\d{4})\b""")
    private val phoneSevenDigit =
        Regex("""\b(\d{3})[-.](\d{4})\b""")
    private val ipv4Address =
        Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
    private val multiDotSequence =
        Regex("""\b\d+(?:\.\d+){2,}\b""")
    private val commaNumber = Regex("""\b\d{1,3}(?:,\d{3})+\b""")
    private val decimalNumber = Regex("""(?<!\w)(?:-|−)?\b\d+\.\d+\b""")
    private val largeInteger = Regex("""\b\d{7,}\b""")
    private val decimalDigitWords = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"
    )

    // Greek letters
    private val greekLetters =
        Regex("""\\(alpha|beta|gamma|delta|epsilon|theta|lambda|mu|pi|sigma|omega)\b""", RegexOption.IGNORE_CASE)

    // Flow arrows
    private val arrowEquivalent = Regex("""\s*(?:<=>|<==>|⇔)\s*""")
    private val arrowImplies = Regex("""\s*(?:=>|==>|⇒)\s*""")
    private val arrowTo = Regex("""\s*(?:->|-->|→)\s*""")
    private val arrowFrom = Regex("""\s*(?:<-|<--|←)\s*""")

    // Acronyms (unwrap parentheses so G2P can process all-caps and alphanumeric tokens cleanly)
    private val parenthesizedAcronym = Regex("""\(([A-Za-z0-9]{2,8})\)""")

    // Engineering & Physics Units
    private val decibelsUnit = Regex("""(?<=\d)\s*dB\b""")
    private val millisecondsUnit = Regex("""(?<=\d)\s*ms\b""")
    private val kilohertzUnit = Regex("""(?<=\d)\s*kHz\b""")
    private val megahertzUnit = Regex("""(?<=\d)\s*MHz\b""")
    private val gigahertzUnit = Regex("""(?<=\d)\s*GHz\b""")
    private val hertzUnit = Regex("""(?<=\d)\s*Hz\b""")

    // Latin abbreviations to natural spoken English
    private val egAbbrev = Regex("""\b(?:e\.g\.|e\.g|eg\.)(?=[,\s]|$)""", RegexOption.IGNORE_CASE)
    private val ieAbbrev = Regex("""\b(?:i\.e\.|i\.e|ie\.)(?=[,\s]|$)""", RegexOption.IGNORE_CASE)

    // Dotted code identifiers (e.g. java.lang.reflect.Method, org.bindx.chat.TtsPlayback)
    private val dottedIdentifier = Regex("""\b[a-zA-Z_][a-zA-Z0-9_]*(?:\.[a-zA-Z_][a-zA-Z0-9_]*)+\b""")

    // Developer code identifiers: pure regex splitting for snake_case and camelCase / PascalCase
    private val snakeCaseJoin = Regex("""(?<=[a-zA-Z0-9])_(?=[a-zA-Z0-9])""")
    private val camelCaseBoundary = Regex("""([a-z]{2,})([A-Z])""")
    private val pascalAcronymBoundary = Regex("""([A-Z]{2,})([A-Z][a-z]{2,})""")

    // Markdown syntax chars and lingering brackets/escapes to strip
    private val mdDecor = Regex("""[*_~>`#|$\\{}]""")
    private val multiSpace = Regex("\\s{2,}")
    private val sentenceSplit = Regex("(?<=[.!?])\\s+|\\r?\\n+")

    internal fun convertParenthesesToPeriods(text: String): String {
        var s = text
        val parenPattern = Regex("""([,;:]?[ \t]*)\(([^()]+)\)([ \t]*[.,;:!?]?)""")
        var prev: String
        do {
            prev = s
            s = parenPattern.replace(s) { m ->
                val lead = m.groupValues[1]
                val inner = m.groupValues[2].trim()
                val trail = m.groupValues[3]
                if (inner.isEmpty()) return@replace " "
                if (isAcronym(inner)) return@replace "$lead$inner$trail"
                val innerClean = if (inner.endsWith('.') || inner.endsWith('!') || inner.endsWith('?')) {
                    inner
                } else {
                    "$inner."
                }
                val innerCap = innerClean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
                ". $innerCap "
            }
        } while (s != prev && s.contains('(') && s.contains(')'))

        s = s.replace(Regex("""[()]"""), " ")
        s = s.replace(Regex("""\.{2,}"""), ".")
        s = s.replace(Regex("""\.[ \t]*\."""), ". ")
        s = s.replace(Regex("""[,;:]+[ \t]*\."""), ".")
        s = s.replace(Regex("""\.[ \t]*[,;:]+"""), ".")
        s = s.replace(Regex("""^[ \t]*\.+[ \t]*"""), "")
        s = s.replace(Regex("""[ \t]{2,}"""), " ")
        s = s.replace(Regex("""[ \t]+([.,;:!?])"""), "$1")
        s = Regex("""([.!?])[ \t]+([a-z])""").replace(s) { match ->
            "${match.groupValues[1]} ${match.groupValues[2].uppercase()}"
        }
        return s.replace(Regex("""\.{2,}"""), ".").trim()
    }

    /** Model echo / chat-template role labels that must never be spoken. */
    private val rolePrefix =
        Regex(
            """^(?i)\s*(?:assistant|ai|bot|system|user|model|human)\s*[:\-–—]\s*""",
        )
    private val leadingJunk = Regex("""^[\s?？!！.。,，;；:：\-–—…"'“”‘’]+""")

    fun sanitizeForSpeech(text: String, options: TtsRuleOptions? = null): String {
        var s = text

        // Stage 0: Strip thinking blocks and data URIs (always stripped)
        s = thinkBlockClosed.replace(s, " ")
        s = thinkBlockUnclosed.replace(s, " ")
        s = thinkTagFragments.replace(s, " ")
        s = htmlComment.replace(s, " ")
        s = dataUri.replace(s, " ")

        // Stage 1: Strip non-speech and structural markers (always applied so markdown syntax is never read aloud)
        s = thinkBlockClosed.replace(s, " ")
        s = thinkBlockUnclosed.replace(s, " ")
        s = thinkTagFragments.replace(s, " ")
        s = htmlComment.replace(s, " ")
        s = dataUri.replace(s, " ")
        s = codeFence.replace(s, " ")
        s = imageMd.replace(s, " ")
        // Format markdown tables row-by-row into comma-separated cells with period row endings
        s = tableRow.replace(s) { m ->
            val line = m.value.trim()
            val rawCells = line.removePrefix("|").removeSuffix("|").split(Regex("""(?<!\\)\|"""))
            val cells = rawCells.map { it.trim().replace("\\|", "|") }.filter { it.isNotEmpty() }
            if (cells.isEmpty() || cells.all { cell -> cell.all { it == '-' || it == ':' } }) {
                ""
            } else {
                val rowText = cells.joinToString(", ").trimEnd(',', ';')
                if (rowText.endsWith(".") || rowText.endsWith("!") || rowText.endsWith("?")) {
                    rowText
                } else {
                    "$rowText."
                }
            }
        }
        s = tableSep.replace(s, "")
        // Format headings as clear section statements with a colon pause so they flow into the content without becoming isolated 2-word chunks
        s = heading.replace(s) { m ->
            val h = m.groupValues[1].trim().trimEnd(':', '.')
            if (h.endsWith("!") || h.endsWith("?")) "$h\n\n" else "$h:\n"
        }
        s = bullet.replace(s, "")
        // Preserve numbered list items as spoken numbers rather than skipping them
        s = numbered.replace(s) { m ->
            val num = m.groupValues[2].toLongOrNull()
            val spoken = if (num != null && num in 1..20) {
                numberToWords(num).replaceFirstChar { it.uppercaseChar() }
            } else {
                m.groupValues[2]
            }
            "$spoken, "
        }

        // When "None" preset is selected, bypass phonetic and linguistic expansion but keep clean prose
        if (options == null || options.preset != "None") {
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
        s = timesBeforePower.replace(s, " times ")
        s = times.replace(s, " times ")
        s = degree.replace(s, " degrees ")
        s = percent.replace(s, " percent")
        s = ampersand.replace(s, " and ")

        // Base-10 scientific notation powers: 10^{22} -> "ten to the twenty-two", 10^{-35} -> "ten to the negative thirty-five"
        s = scientificNotationPower.replace(s) { m ->
            val exp = m.groupValues[1].toLongOrNull()
            if (exp == null) {
                m.value
            } else when {
                exp < 0 -> " ten to the negative ${numberToWords(-exp)} "
                exp == 2L -> " ten squared "
                exp == 3L -> " ten cubed "
                else -> " ten to the ${numberToWords(exp)} "
            }
        }
        // General negative powers: x^{-2} -> "x to the power of negative two"
        s = exponentNegative.replace(s) { m ->
            val exp = m.groupValues[1].toLongOrNull()
            if (exp != null) " to the power of negative ${numberToWords(exp)} " else m.value
        }
        s = exponentSquared.replace(s, " squared")
        s = exponentCubed.replace(s, " cubed")
        s = exponentN.replace(s) { m ->
            val exp = m.groupValues[1].toLongOrNull()
            if (exp != null) " to the power of ${numberToWords(exp)}" else " to the power of ${m.groupValues[1]}"
        }
        s = greekLetters.replace(s, " $1 ")

        // Stage 3a: Phone numbers, IP addresses, Dotted sequences, Decimals, & Integers to Spoken Words
        s = phoneTenDigit.replace(s) { m ->
            val g1 = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val g2 = m.groupValues[3]
            val g3 = m.groupValues[4]
            val hasOne = m.value.startsWith("+1") || m.value.startsWith("1-") || m.value.startsWith("1.") || m.value.startsWith("1 ")
            val prefix = if (hasOne) "one, " else ""
            val g1Words = g1.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            val g2Words = g2.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            val g3Words = g3.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            "${prefix}${g1Words}, ${g2Words}, ${g3Words}"
        }
        s = phoneSevenDigit.replace(s) { m ->
            val g1 = m.groupValues[1]
            val g2 = m.groupValues[2]
            val g1Words = g1.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            val g2Words = g2.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            "${g1Words}, ${g2Words}"
        }
        s = ipv4Address.replace(s) { m ->
            val octets = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            if (octets.all { (it.toIntOrNull() ?: 999) in 0..255 }) {
                // No comma: Ryan spoke "1 9 2 point 1 6 8 point 1 point 1" fast and smooth.
                // "dot" (dˈɑːt) after a comma collapses that voice.
                octets.joinToString(" point ") { octet ->
                    octet.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                }
            } else {
                m.value
            }
        }
        s = multiDotSequence.replace(s) { m ->
            m.value.split('.').joinToString(" dot ") { segment ->
                if (segment.length < 10) digitStringToWords(segment) else segment.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            }
        }
        s = commaNumber.replace(s) { m ->
            val uncomma = m.value.replace(",", "")
            digitStringToWords(uncomma)
        }
        s = decimalNumber.replace(s) { m ->
            val isNegative = m.value.startsWith("-") || m.value.startsWith("−")
            val cleanVal = m.value.removePrefix("-").removePrefix("−")
            val parts = cleanVal.split('.')
            if (parts.size != 2) return@replace m.value
            val intPart = digitStringToWords(parts[0])
            val fracPart = parts[1]
            val fracWords = fracPart.map { ch ->
                if (ch.isDigit()) decimalDigitWords[ch - '0'] else ch.toString()
            }.joinToString(" ")
            val prefix = if (isNegative) "negative " else ""
            "${prefix}${intPart} point $fracWords"
        }
        s = largeInteger.replace(s) { m ->
            if (m.value.length < 10) {
                digitStringToWords(m.value)
            } else {
                m.value.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            }
        }

        // Stage 3b: Units to Spoken Words
        s = decibelsUnit.replace(s, " decibels")
        s = millisecondsUnit.replace(s, " milliseconds")
        s = kilohertzUnit.replace(s, " kilohertz")
        s = megahertzUnit.replace(s, " megahertz")
        s = gigahertzUnit.replace(s, " gigahertz")
        s = hertzUnit.replace(s, " hertz")



        // Stage 4: Flow arrows
        s = arrowEquivalent.replace(s, " is equivalent to ")
        s = arrowImplies.replace(s, " implies ")
        s = arrowTo.replace(s, " to ")
        s = arrowFrom.replace(s, " from ")
        s = egAbbrev.replace(s, "for example")
        s = ieAbbrev.replace(s, "that is")

        }

        // Stage 5: Markdown formatting prose preservation
        s = inlineCode.replace(s, " $1 ")
        s = linkMd.replace(s, " $1 ")
        s = strikethrough.replace(s, " $1 ")

        // Dotted identifiers (e.g. java.lang.reflect.Method -> java dot lang dot reflect dot Method)
        if (options == null || options.preset != "None") {
            s = dottedIdentifier.replace(s) { m ->
                m.value.replace(".", " dot ")
            }
        }

        // Developer code identifiers: pure regex splitting for snake_case and camelCase/PascalCase words
        if (options == null || options.preset == "Developer" || options.codeBlocks || options.preset != "None") {
            s = snakeCaseJoin.replace(s, " ")
            s = camelCaseBoundary.replace(s, "$1 $2")
            s = pascalAcronymBoundary.replace(s, "$1 $2")
        }
        // Convert parentheses to periods for natural pause prosody without double dots
        s = convertParenthesesToPeriods(s)
        s = mdDecor.replace(s, "")

        // Stage 6: Spoken prose normalization
        // Treat linebreaks as pause boundaries so sequential lines pause naturally without colliding numbers
        s = s.replace("\r\n", "\n").replace('\r', '\n')
        s = Regex("""[ \t]+\n""").replace(s, "\n")
        s = Regex("""(?<=[^.!?…:;,\s])\n+""").replace(s, ".\n")
        s = s.replace('\n', ' ')
        s = multiSpace.replace(s, " ").trim()
        s = s.replace(Regex("""\s+([.,;:!?])"""), "$1")
        s = s.replace(Regex("""[,;]+\s*\."""), ".")
        s = s.replace(Regex("""\.\s*[,;]+"""), ".")
        s = s.replace(Regex("""[,;]+\s*([.,!?])"""), "$1")
        s = s.replace(Regex(""",\s*,"""), ",")

        // Strip repeated role prefixes and leading junk in alternation
        repeat(3) {
            s = leadingJunk.replace(s, "").trim()
            s = rolePrefix.replace(s, "").trim()
        }
        s = leadingJunk.replace(s, "").trim()
        s = s.trimStart('?', '!', '.', ',', ';', ':', '-', '—', '…', '"', '\'', '“', '”', '？', '！')
        s = s.replace(Regex("""\.{2,}"""), ".")
        s = s.replace(Regex("""\.\s*\."""), ". ")
        s = s.replace(Regex("""[,;:]+\s*\."""), ".")
        s = s.replace(Regex("""\.\s*[,;:]+"""), ".")
        s = s.replace(Regex("""\s{2,}"""), " ")
        s = s.replace(Regex("""\s+([.,;:!?])"""), "$1")
        return s.trim()
    }

    /** Split into sentence-sized chunks for sequential TTS (post-LLM, not parallel). */
    fun splitSentences(text: String): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val parts = sentenceSplit.split(clean).map { it.trim() }.filter { it.isNotBlank() }
        return if (parts.isEmpty()) listOf(clean) else parts
    }

    internal fun isAcronym(token: String): Boolean {
        if (token.length < 2) return false
        if (token.matches(Regex("""^\d+(?:st|nd|rd|th)$""", RegexOption.IGNORE_CASE))) return false

        val hasLetters = token.any { it.isLetter() }
        val hasDigits = token.any { it.isDigit() }
        val isAlphaNumeric = token.all { it.isLetterOrDigit() }

        // 1. Mixed alphanumeric tokens: e.g. IPv4, IPv6, MP3, 4K, 3D
        if (isAlphaNumeric && hasLetters && hasDigits) {
            return true
        }
        // 2. All-caps letter acronyms: e.g. CPP, QFT, GR, VAD
        if (token.all { it.isLetter() && it.isUpperCase() }) {
            return true
        }
        // 3. Mixed-case letter acronyms: e.g. IPv, QoS, PoC
        if (token.length in 2..5 && token.all { it.isLetter() } && token.count { it.isUpperCase() } >= 2) {
            return true
        }
        return false
    }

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
            Character.UnicodeScript.HANGUL -> ScriptGroup.CJK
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
        val sentences = splitSentences(text)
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
                    Character.UnicodeScript.KATAKANA -> kana++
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

    private val SCALES = arrayOf(
        "",
        "thousand",
        "million",
        "billion",
        "trillion",
        "quadrillion",
        "quintillion",
        "sextillion",
        "septillion",
        "octillion",
        "nonillion",
        "decillion",
        "undecillion",
        "duodecillion",
        "tredecillion",
        "quattuordecillion",
        "quindecillion",
        "sexdecillion",
        "septendecillion",
        "octodecillion",
        "novemdecillion",
        "vigintillion",
    )

    private val UNITS = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )

    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    private fun triadToWords(n: Int): String {
        if (n == 0) return ""
        val h = n / 100
        val rem = n % 100
        val parts = mutableListOf<String>()
        if (h > 0) {
            parts.add("${UNITS[h]} hundred")
        }
        if (rem > 0) {
            if (rem < 20) {
                parts.add(UNITS[rem])
            } else {
                val t = rem / 10
                val u = rem % 10
                parts.add(if (u > 0) "${TENS[t]}-${UNITS[u]}" else TENS[t])
            }
        }
        return parts.joinToString(" ")
    }

    internal fun digitStringToWords(digits: String): String {
        val clean = digits.trim().trimStart('0')
        if (clean.isEmpty()) return "zero"

        val chunks = mutableListOf<Int>()
        var end = clean.length
        while (end > 0) {
            val start = (end - 3).coerceAtLeast(0)
            val chunkVal = clean.substring(start, end).toIntOrNull() ?: 0
            chunks.add(chunkVal)
            end = start
        }

        if (chunks.size > SCALES.size) {
            return clean.map { if (it.isDigit()) decimalDigitWords[it - '0'] else it.toString() }.joinToString(" ")
        }

        val out = mutableListOf<String>()
        for (i in (chunks.size - 1) downTo 0) {
            val c = chunks[i]
            if (c == 0) continue
            val triadWords = triadToWords(c)
            val scale = SCALES[i]
            out.add(if (scale.isNotEmpty()) "$triadWords $scale" else triadWords)
        }
        return out.joinToString(" ")
    }

    internal fun numberToWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) {
            if (n == Long.MIN_VALUE) return "negative " + digitStringToWords("9223372036854775808")
            return "negative " + digitStringToWords((-n).toString())
        }
        return digitStringToWords(n.toString())
    }
}
