package org.bindx.runtime.common.audio

import java.util.Locale
import org.bindx.runtime.common.ui.MathSymbolFormatter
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
    private val subSupTags = Regex("""</?(?:sub|sup)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val underlineHtmlTags = Regex("""</?u\b[^>]*>""", RegexOption.IGNORE_CASE)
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
        Regex("""\\(?:text|mathrm|mathbf|mathit|textbf|textit|underline)(?![a-zA-Z])""")
    private val latexFrac = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
    private val latexSqrt = Regex("""\\sqrt\{([^{}]+)\}""")
    private val mathBlockDelim = Regex("""\$\$""")
    private val mathInlineDelim = Regex("""(?<![\w\\$])\$\s*([^\$\n]+?)\s*(?<!\\)\$(?![\d\w$])""")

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
        '⁺' to '+', '⁻' to '-', '⁽' to '(', '⁾' to ')', 'ⁿ' to 'n', 'ⁱ' to 'i',
    )
    private val unicodeSuperscripts = Regex("""[⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁽⁾ⁿⁱ]+""")

    // Unicode subscripts (e.g. H₂O, CO₂, x₁, x₂)
    private val unicodeSubscriptMap = mapOf(
        '₀' to '0', '₁' to '1', '₂' to '2', '₃' to '3', '₄' to '4',
        '₅' to '5', '₆' to '6', '₇' to '7', '₈' to '8', '₉' to '9',
        '₊' to '+', '₋' to '-', '₍' to '(', '₎' to ')',
    )
    private val unicodeSubscripts = Regex("""[₀₁₂₃₄₅₆₇₈₉₊₋₍₎]+""")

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

    data class CurrencyInfo(
        val singMaj: String,
        val plurMaj: String,
        val singMin: String,
        val plurMin: String,
    )

    private val currencyMap = mapOf(
        "$" to CurrencyInfo("dollar", "dollars", "cent", "cents"),
        "US$" to CurrencyInfo("dollar", "dollars", "cent", "cents"),
        "USD" to CurrencyInfo("dollar", "dollars", "cent", "cents"),
        "C$" to CurrencyInfo("Canadian dollar", "Canadian dollars", "cent", "cents"),
        "CAD" to CurrencyInfo("Canadian dollar", "Canadian dollars", "cent", "cents"),
        "A$" to CurrencyInfo("Australian dollar", "Australian dollars", "cent", "cents"),
        "AUD" to CurrencyInfo("Australian dollar", "Australian dollars", "cent", "cents"),
        "NZ$" to CurrencyInfo("New Zealand dollar", "New Zealand dollars", "cent", "cents"),
        "HK$" to CurrencyInfo("Hong Kong dollar", "Hong Kong dollars", "cent", "cents"),
        "S$" to CurrencyInfo("Singapore dollar", "Singapore dollars", "cent", "cents"),
        "€" to CurrencyInfo("euro", "euros", "cent", "cents"),
        "EUR" to CurrencyInfo("euro", "euros", "cent", "cents"),
        "£" to CurrencyInfo("pound", "pounds", "penny", "pence"),
        "GBP" to CurrencyInfo("pound", "pounds", "penny", "pence"),
        "¥" to CurrencyInfo("yen", "yen", "sen", "sen"),
        "Y" to CurrencyInfo("yen", "yen", "sen", "sen"),
        "JPY" to CurrencyInfo("yen", "yen", "sen", "sen"),
        "CNY" to CurrencyInfo("yuan", "yuan", "fen", "fen"),
        "RMB" to CurrencyInfo("yuan", "yuan", "fen", "fen"),
        "₽" to CurrencyInfo("ruble", "rubles", "kopeck", "kopecks"),
        "RUB" to CurrencyInfo("ruble", "rubles", "kopeck", "kopecks"),
        "₹" to CurrencyInfo("rupee", "rupees", "paisa", "paise"),
        "INR" to CurrencyInfo("rupee", "rupees", "paisa", "paise"),
        "Rs" to CurrencyInfo("rupee", "rupees", "paisa", "paise"),
        "Re" to CurrencyInfo("rupee", "rupees", "paisa", "paise"),
        "₩" to CurrencyInfo("won", "won", "jeon", "jeon"),
        "W" to CurrencyInfo("won", "won", "jeon", "jeon"),
        "KRW" to CurrencyInfo("won", "won", "jeon", "jeon"),
        "₿" to CurrencyInfo("bitcoin", "bitcoins", "satoshi", "satoshis"),
        "BTC" to CurrencyInfo("bitcoin", "bitcoins", "satoshi", "satoshis"),
        "¢" to CurrencyInfo("cent", "cents", "", ""),
        "₣" to CurrencyInfo("franc", "francs", "centime", "centimes"),
        "CHF" to CurrencyInfo("franc", "francs", "rappen", "rappen"),
        "₺" to CurrencyInfo("lira", "liras", "kurus", "kurus"),
        "TRY" to CurrencyInfo("lira", "liras", "kurus", "kurus"),
        "₪" to CurrencyInfo("shekel", "shekels", "agora", "agorot"),
        "ILS" to CurrencyInfo("shekel", "shekels", "agora", "agorot"),
        "₫" to CurrencyInfo("dong", "dong", "xu", "xu"),
        "VND" to CurrencyInfo("dong", "dong", "", ""),
        "₱" to CurrencyInfo("peso", "pesos", "centavo", "centavos"),
        "PHP" to CurrencyInfo("peso", "pesos", "centavo", "centavos"),
        "฿" to CurrencyInfo("baht", "baht", "satang", "satang"),
        "THB" to CurrencyInfo("baht", "baht", "satang", "satang"),
        "R$" to CurrencyInfo("real", "reais", "centavo", "centavos"),
        "BRL" to CurrencyInfo("real", "reais", "centavo", "centavos"),
        "zł" to CurrencyInfo("zloty", "zlotys", "grosz", "groszy"),
        "PLN" to CurrencyInfo("zloty", "zlotys", "grosz", "groszy"),
        "kr" to CurrencyInfo("krona", "kronor", "ore", "ore"),
        "SEK" to CurrencyInfo("krona", "kronor", "ore", "ore"),
        "NOK" to CurrencyInfo("krone", "kroner", "ore", "ore"),
        "DKK" to CurrencyInfo("krone", "kroner", "ore", "ore"),
        "Kč" to CurrencyInfo("koruna", "korunas", "haler", "halers"),
        "CZK" to CurrencyInfo("koruna", "korunas", "haler", "halers"),
        "Ft" to CurrencyInfo("forint", "forints", "", ""),
        "HUF" to CurrencyInfo("forint", "forints", "", ""),
        "MX$" to CurrencyInfo("Mexican peso", "Mexican pesos", "centavo", "centavos"),
        "MXN" to CurrencyInfo("Mexican peso", "Mexican pesos", "centavo", "centavos"),
    )

    private val currencyPattern =
        Regex("""(?<![\w$€£¥₽₹₩₿¢₣₺₪₫₱฿])([-−])?(US\$|C\$|A\$|NZ\$|HK\$|S\$|MX\$|R\$|zł|kr|Kč|Ft|CHF|BTC|USD|CAD|AUD|NZD|HKD|SGD|EUR|GBP|JPY|CNY|RMB|RUB|INR|KRW|TRY|ILS|VND|PHP|THB|BRL|PLN|SEK|NOK|DKK|CZK|HUF|MXN|Rs|Re|[$€£¥Y₽₹₩W₿¢₣₺₪₫₱฿])\s*([-−])?\s*(\d+(?:,\d{3})*(?:\.\d+)?|\.\d+)\b(?!\^|\{|[$€£¥₽₹₩₿¢₣₺₪₫₱฿])""")

    private val decimalNumber = Regex("""(?<!\w)(?:-|−)?\b\d+\.\d+\b""")
    private val largeInteger = Regex("""\b\d{7,}\b""")
    private val anyInteger = Regex("""\b\d+\b""")
    private val decimalDigitWords = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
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
    private val mdDecor = Regex("""[*_~>`#|\\{}]""")
    private val multiSpace = Regex("\\s{2,}")
    private val sentenceSplit = Regex("(?<=[.!?])\\s+|\\r?\\n+")

    private fun unwrapLatexTextWrappers(text: String): String {
        var s = text
        var searchFrom = 0
        while (true) {
            val match = latexTextWrappers.find(s, searchFrom) ?: break
            val braces = MathSymbolFormatter.extractBalancedBraces(s, match.range.last + 1)
            if (braces == null) {
                searchFrom = match.range.last + 1
                continue
            }
            val (inner, endIdx) = braces
            val unwrappedInner = unwrapLatexTextWrappers(inner)
            val replacement = " $unwrappedInner "
            s = s.substring(0, match.range.first) + replacement + s.substring(endIdx)
            searchFrom = match.range.first + replacement.length
        }
        return s
    }

    internal fun sanitizeMathContent(content: String): String {
        var m = content
        var prev: String
        do {
            prev = m
            m = unwrapLatexTextWrappers(m)
            m = latexFrac.replace(m, " $1 over $2 ")
            m = latexSqrt.replace(m, " square root of $1 ")
        } while (m != prev)

        m = m.replace(Regex("""(?:\s*\\pm\b|\s*\\mp\b|\s*±)"""), " plus or minus ")
        m = m.replace(Regex("""(?:\s*\\approx\b|\s*\\sim\b|\s*≈|\s*~=)"""), " is approximately ")
        m = m.replace(Regex("""(?:\s*\\neq\b|\s*≠|\s*!=)"""), " is not equal to ")
        m = m.replace(Regex("""(?:\s*\\leq\b|\s*\\le\b|\s*≤|\s*<=)"""), " is less than or equal to ")
        m = m.replace(Regex("""(?:\s*\\geq\b|\s*\\ge\b|\s*≥|\s*>=)"""), " is greater than or equal to ")
        m = m.replace(Regex("""(?:\s*\\times\b|\s*\\cdot\b|\s*[×·]|\s*\*\s*)"""), " times ")
        m = m.replace(Regex("""(?:\s*\\div\b|\s*÷|\s*/\s*)"""), " divided by ")
        m = m.replace(Regex("""\s*\+\s*"""), " plus ")
        m = m.replace(Regex("""(?<!\^|\^\{)\s*[-−]\s*"""), " minus ")
        m = m.replace(Regex("""\s*=\s*"""), " equals ")
        m = m.replace(Regex("""(?<=[a-zA-Z\d])\s*<\s*(?=[a-zA-Z\d])"""), " is less than ")
        m = m.replace(Regex("""(?<=[a-zA-Z\d])\s*>\s*(?=[a-zA-Z\d])"""), " is greater than ")
        return m
    }

    internal fun expandMeasurementUnits(text: String): String = SpeechMeasurementUnits.expandMeasurementUnits(text)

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
    private val leadingJunk = Regex("""^[\s?\uFF1F!\uFF01.。,，;；:：\-–—…"'“”‘’]+""")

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
        s = subSupTags.replace(s, " ")
        s = underlineHtmlTags.replace(s, "")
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
            // Stage 1b: Normalize Unicode superscripts to caret notation and subscripts to digits
            s = unicodeSuperscripts.replace(s) { m ->
                val converted = m.value.map { unicodeSuperscriptMap[it] ?: it }.joinToString("")
                "^{$converted}"
            }
            s = unicodeSubscripts.replace(s) { m ->
                val converted = m.value.map { unicodeSubscriptMap[it] ?: it }.joinToString("")
                converted
            }

            // Stage 2: Semantic LaTeX unwrapping (Blocks & Paired Math first for deterministic isolation)
            s = mathBlockDelim.replace(s, " ")
            s = mathInlineDelim.replace(s) { m ->
                " " + sanitizeMathContent(m.groupValues[1]) + " "
            }
            var prev: String
            do {
                prev = s
                s = unwrapLatexTextWrappers(s)
                s = latexFrac.replace(s, " $1 over $2 ")
                s = latexSqrt.replace(s, " square root of $1 ")
            } while (s != prev)

            // Stage 3: Comprehensive World Currency Expansion
            if (options == null || options.currencies) {
                s = currencyPattern.replace(s) { m ->
                    val sign = m.groupValues[1].ifEmpty { m.groupValues[3] }
                    val sym = m.groupValues[2]
                    val valStr = m.groupValues[4].replace(",", "")
                    val info = currencyMap[sym] ?: CurrencyInfo("dollar", "dollars", "cent", "cents")
                    val (dollars, cents) = if (valStr.contains('.')) {
                        val parts = valStr.split('.')
                        val d = parts[0].toLongOrNull() ?: 0L
                        val fracStr = parts.getOrElse(1) { "" }
                        if (sym in setOf("₿", "BTC") || fracStr.length > 2) {
                            val intWords = numberToWords(d)
                            val fracWords = fracStr.map { ch ->
                                if (ch.isDigit()) decimalDigitWords[ch - '0'] else ch.toString()
                            }.joinToString(" ")
                            val unit = if (d == 1L && fracStr.all { it == '0' }) info.singMaj else info.plurMaj
                            val formatted = if (fracWords.isNotEmpty()) "$intWords point $fracWords $unit" else "$intWords $unit"
                            return@replace if (sign.isNotEmpty()) "negative $formatted" else formatted
                        }
                        val cRaw = (fracStr + "0").take(2)
                        val c = cRaw.toLongOrNull() ?: 0L
                        Pair(d, c)
                    } else {
                        Pair(valStr.toLongOrNull() ?: 0L, 0L)
                    }
                    val partsList = mutableListOf<String>()
                    if (dollars > 0L) {
                        val unit = if (dollars == 1L) info.singMaj else info.plurMaj
                        partsList.add("${numberToWords(dollars)} $unit")
                    }
                    if (cents > 0L) {
                        if (info.singMin.isNotEmpty()) {
                            val unit = if (cents == 1L) info.singMin else info.plurMin
                            partsList.add("${numberToWords(cents)} $unit")
                        } else {
                            partsList.add("point ${numberToWords(cents)} ${info.plurMaj}")
                        }
                    }
                    val res = if (partsList.isEmpty()) "zero ${info.plurMaj}" else partsList.joinToString(" and ")
                    if (sign.isNotEmpty()) "negative $res" else res
                }
            }

            // Stage 4: Comprehensive SI, Scientific & American Measurement Units
            if (options == null || options.units) {
                s = expandMeasurementUnits(s)
            }

            // Stage 3: Operators & Symbols to Words
            s = s.replace(Regex("""(?<=[a-zA-Z\d²³⁾\)\]\}]|\bsquared|\bcubed)\s*=\s*(?=[a-zA-Z\d²³⁽\(\[\{])"""), " equals ")
            s = s.replace(Regex("""(?<=[a-zA-Z\d²³⁾\)\]\}]|\bsquared|\bcubed)\s*\+\s*(?=[a-zA-Z\d²³⁽\(\[\{])"""), " plus ")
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
                } else {
                    when {
                        exp < 0 -> " ten to the negative ${numberToWords(-exp)} "
                        exp == 2L -> " ten squared "
                        exp == 3L -> " ten cubed "
                        else -> " ten to the ${numberToWords(exp)} "
                    }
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
            if (options == null || options.numbersDates) {
                s = phoneTenDigit.replace(s) { m ->
                    val g1 = m.groupValues[1].ifEmpty { m.groupValues[2] }
                    val g2 = m.groupValues[3]
                    val g3 = m.groupValues[4]
                    val hasOne = m.value.startsWith("+1") || m.value.startsWith("1-") || m.value.startsWith("1.") || m.value.startsWith("1 ")
                    val prefix = if (hasOne) "one, " else ""
                    val g1Words = g1.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    val g2Words = g2.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    val g3Words = g3.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    "${prefix}$g1Words, $g2Words, $g3Words"
                }
                s = phoneSevenDigit.replace(s) { m ->
                    val g1 = m.groupValues[1]
                    val g2 = m.groupValues[2]
                    val g1Words = g1.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    val g2Words = g2.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    "$g1Words, $g2Words"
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
                    "${prefix}$intPart point $fracWords"
                }
                val integers = if (options?.numbersDates == true) anyInteger else largeInteger
                s = integers.replace(s) { m ->
                    if (m.value.length < 10) {
                        digitStringToWords(m.value)
                    } else {
                        m.value.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                    }
                }
            }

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
        if (options?.acronyms == true && SpeechWords.isReady()) {
            s = spellInitialisms(s)
        }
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
        s = s.trimStart('?', '!', '.', ',', ';', ':', '-', '—', '…', '"', '\'', '“', '”', '\uFF1F', '\uFF01')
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

    fun segmentByScript(text: String): List<String> = SpeechLanguageSegmentation.segmentByScript(text)

    fun splitSentencesAndScripts(text: String): List<String> = SpeechLanguageSegmentation.splitSentencesAndScripts(text)

    fun isPiperSupported(text: String): Boolean = SpeechLanguageSegmentation.isPiperSupported(text)

    fun detectLanguageLocale(text: String): java.util.Locale = SpeechLanguageSegmentation.detectLanguageLocale(text)

    private val SCALES = NumberWords.SCALES

    private fun triadToWords(n: Int): String = NumberWords.triadToWords(n)

    internal fun spellInitialisms(text: String): String {
        val token = Regex("""\b[A-Za-z0-9]{2,8}\b""")
        return token.replace(text) { m ->
            val tok = m.value
            if (!isAcronym(tok)) return@replace tok
            if (tok.all { it.isLetter() } && tok.length > 6) return@replace tok
            if (SpeechWords.isWord(tok)) return@replace tok
            tok.map { ch ->
                when {
                    ch.isLetter() -> ch.uppercaseChar().toString()
                    ch.isDigit() -> decimalDigitWords[ch - '0']
                    else -> ""
                }
            }.filter { it.isNotEmpty() }.joinToString(" ")
        }
    }

    internal fun digitStringToWords(digits: String): String {
        val trimmed = digits.trim()
        if (trimmed.length > 1 && trimmed[0] == '0' && trimmed.all { it.isDigit() }) {
            return trimmed.map { decimalDigitWords[it - '0'] }.joinToString(" ")
        }
        val clean = trimmed.trimStart('0')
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

    fun numberToWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) {
            if (n == Long.MIN_VALUE) return "negative " + digitStringToWords("9223372036854775808")
            return "negative " + digitStringToWords((-n).toString())
        }
        return digitStringToWords(n.toString())
    }

    fun chunkTextForTts(text: String, maxChars: Int = 180): List<String> = TtsTextChunker.chunkTextForTts(text, maxChars)
}
