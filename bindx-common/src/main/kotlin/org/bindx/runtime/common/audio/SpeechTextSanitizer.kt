package org.bindx.runtime.common.audio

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

    internal fun sanitizeMathContent(content: String): String {
        var m = content
        var prev: String
        do {
            prev = m
            m = latexTextWrappers.replace(m, " $1 ")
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

    internal fun expandMeasurementUnits(text: String): String {
        var s = text

        // 1. Height & Length: Feet & Inches (e.g. 6'2", 6', 10", 6 ft, 10 in)
        s = s.replace(Regex("""(?<=\d)\s*['′]\s*(\d+)\s*["″](?!\w)"""), " feet $1 inches")
        s = s.replace(Regex("""(?<=\d)\s*['′](?!\w)"""), " feet")
        s = s.replace(Regex("""(?<=\d)\s*ft\b"""), " feet")
        s = s.replace(Regex("""(?<=\d)\s*["″](?!\w)"""), " inches")

        // 2. Temperature & Angles
        s = s.replace(Regex("""(?<=\d)\s*°\s*[cC]\b"""), " degrees Celsius")
        s = s.replace(Regex("""(?<=\d)\s*°\s*[fF]\b"""), " degrees Fahrenheit")
        s = s.replace(Regex("""(?<=\d)\s+K\b"""), " kelvin")
        s = s.replace(Regex("""(?<=\d)\s*°(?!\w)"""), " degrees")
        s = s.replace(Regex("""(?<=\d)\s*deg\b"""), " degrees")
        s = s.replace(Regex("""(?<=\d)\s*rad\b"""), " radians")
        s = s.replace(Regex("""(?<=\d)\s*mrad\b"""), " milli-radians")

        // 3. Speed & Acceleration
        s = s.replace(Regex("""(?<=\d)\s*(?:km/h|kph)\b"""), " kilometers per hour")
        s = s.replace(Regex("""(?<=\d)\s*mph\b"""), " miles per hour")
        s = s.replace(Regex("""(?<=\d)\s*(?:m/s\^2|m/s²)\b"""), " meters per second squared")
        s = s.replace(Regex("""(?<=\d)\s*m/s\b"""), " meters per second")
        s = s.replace(Regex("""(?<=\d)\s*knots\b"""), " knots")

        // 4. Acoustic & Decibels
        s = s.replace(Regex("""(?<=\d)\s*dBA\b"""), " A-weighted decibels")
        s = s.replace(Regex("""(?<=\d)\s*dBFS\b"""), " decibels full scale")
        s = s.replace(Regex("""(?<=\d)\s*dBm\b"""), " decibel-milliwatts")
        s = s.replace(Regex("""(?<=\d)\s*dB\b"""), " decibels")

        // 5. Frequency
        s = s.replace(Regex("""(?<=\d)\s*THz\b"""), " tera-hertz")
        s = s.replace(Regex("""(?<=\d)\s*GHz\b"""), " giga-hertz")
        s = s.replace(Regex("""(?<=\d)\s*MHz\b"""), " mega-hertz")
        s = s.replace(Regex("""(?<=\d)\s*kHz\b"""), " kilo-hertz")
        s = s.replace(Regex("""(?<=\d)\s*Hz\b"""), " hertz")

        // 6. Electrical: R, L, C, V, I, Q, Magnetic, Energy, Power
        s = s.replace(Regex("""(?<=\d)\s*(?:kΩ|kohm|kohms)\b"""), " kilo-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:MΩ|Mohm|Mohms)\b"""), " mega-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:mΩ|mohm|mohms)\b"""), " milli-ohms")
        s = s.replace(Regex("""(?<=\d)\s*(?:Ω|ohm|ohms)\b"""), " ohms")

        s = s.replace(Regex("""(?<=\d)\s*pF\b"""), " pico-farads")
        s = s.replace(Regex("""(?<=\d)\s*nF\b"""), " nano-farads")
        s = s.replace(Regex("""(?<=\d)\s*(?:μF|uF)\b"""), " micro-farads")
        s = s.replace(Regex("""(?<=\d)\s*mF\b"""), " milli-farads")
        s = s.replace(Regex("""(?<=\d)\s*F\b"""), " farads")

        s = s.replace(Regex("""(?<=\d)\s*(?:μH|uH)\b"""), " micro-henries")
        s = s.replace(Regex("""(?<=\d)\s*mH\b"""), " milli-henries")
        s = s.replace(Regex("""(?<=\d)\s*H\b"""), " henries")

        s = s.replace(Regex("""(?<=\d)\s*kV\b"""), " kilo-volts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μV|uV)\b"""), " micro-volts")
        s = s.replace(Regex("""(?<=\d)\s*mV\b"""), " milli-volts")
        s = s.replace(Regex("""(?<=\d)\s*V\b"""), " volts")

        s = s.replace(Regex("""(?<=\d)\s*kA\b"""), " kilo-amps")
        s = s.replace(Regex("""(?<=\d)\s*(?:μA|uA)\b"""), " micro-amps")
        s = s.replace(Regex("""(?<=\d)\s*mA\b"""), " milli-amps")
        s = s.replace(Regex("""(?<=\d)\s*A\b"""), " amps")

        s = s.replace(Regex("""(?<=\d)\s*mAh\b"""), " milliamp-hours")
        s = s.replace(Regex("""(?<=\d)\s*Ah\b"""), " amp-hours")

        s = s.replace(Regex("""(?<=\d)\s*mT\b"""), " milli-teslas")
        s = s.replace(Regex("""(?<=\d)\s*(?:μT|uT)\b"""), " micro-teslas")
        s = s.replace(Regex("""(?<=\d)\s*T\b"""), " tesla")
        s = s.replace(Regex("""(?<=\d)\s*gauss\b"""), " gauss")
        s = s.replace(Regex("""(?<=\d)\s*Wb\b"""), " webers")

        s = s.replace(Regex("""(?<=\d)\s*MWh\b"""), " megawatt-hours")
        s = s.replace(Regex("""(?<=\d)\s*kWh\b"""), " kilowatt-hours")
        s = s.replace(Regex("""(?<=\d)\s*Wh\b"""), " watt-hours")
        s = s.replace(Regex("""(?<=\d)\s*GW\b"""), " giga-watts")
        s = s.replace(Regex("""(?<=\d)\s*MW\b"""), " mega-watts")
        s = s.replace(Regex("""(?<=\d)\s*kW\b"""), " kilo-watts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μW|uW)\b"""), " micro-watts")
        s = s.replace(Regex("""(?<=\d)\s*mW\b"""), " milli-watts")
        s = s.replace(Regex("""(?<=\d)\s*W\b"""), " watts")
        s = s.replace(Regex("""(?<=\d)\s*hp\b"""), " horsepower")

        s = s.replace(Regex("""(?<=\d)\s*GeV\b"""), " gigaelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*MeV\b"""), " megaelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*keV\b"""), " kiloelectron-volts")
        s = s.replace(Regex("""(?<=\d)\s*eV\b"""), " electron-volts")
        s = s.replace(Regex("""(?<=\d)\s*GJ\b"""), " giga-joules")
        s = s.replace(Regex("""(?<=\d)\s*MJ\b"""), " mega-joules")
        s = s.replace(Regex("""(?<=\d)\s*kJ\b"""), " kilo-joules")
        s = s.replace(Regex("""(?<=\d)\s*mJ\b"""), " milli-joules")
        s = s.replace(Regex("""(?<=\d)\s*J\b"""), " joules")
        s = s.replace(Regex("""(?<=\d)\s*kcal\b"""), " kilo-calories")

        s = s.replace(Regex("""(?<=\d)\s*BTU\b"""), " B-T-U")

        // 7. Pressure
        s = s.replace(Regex("""(?<=\d)\s*GPa\b"""), " giga-pascals")
        s = s.replace(Regex("""(?<=\d)\s*MPa\b"""), " mega-pascals")
        s = s.replace(Regex("""(?<=\d)\s*kPa\b"""), " kilo-pascals")
        s = s.replace(Regex("""(?<=\d)\s*hPa\b"""), " hecto-pascals")
        s = s.replace(Regex("""(?<=\d)\s*Pa\b"""), " pascals")
        s = s.replace(Regex("""(?<=\d)\s*mbar\b"""), " milli-bars")

        s = s.replace(Regex("""(?<=\d)\s*psi\b"""), " psi")

        s = s.replace(Regex("""(?<=\d)\s*mmHg\b"""), " milli-meters of mercury")
        s = s.replace(Regex("""(?<=\d)\s*Torr\b"""), " torr")

        // 8. Distance & Mass
        s = s.replace(Regex("""(?<=\d)\s*km\b"""), " kilo-meters")
        s = s.replace(Regex("""(?<=\d)\s*dm\b"""), " deci-meters")
        s = s.replace(Regex("""(?<=\d)\s*cm\b"""), " centi-meters")
        s = s.replace(Regex("""(?<=\d)\s*mm\b"""), " milli-meters")
        s = s.replace(Regex("""(?<=\d)\s*(?:μm|um)\b"""), " micro-meters")
        s = s.replace(Regex("""(?<=\d)\s*nm\b"""), " nano-meters")
        s = s.replace(Regex("""(?<=\d)\s*pm\b"""), " pico-meters")
        s = s.replace(Regex("""(?<=\d)\s*Å\b"""), " angstroms")
        s = s.replace(Regex("""(?<=\d)\s*mi\b"""), " miles")
        s = s.replace(Regex("""(?<=\d)\s*yd\b"""), " yards")
        s = s.replace(Regex("""(?<=\d)\s+m\b(?![a-zA-Z/])"""), " meters")
        s = s.replace(Regex("""(?<=\d)\s*kg\b"""), " kilo-grams")
        s = s.replace(Regex("""(?<=\d)\s*dg\b"""), " deci-grams")
        s = s.replace(Regex("""(?<=\d)\s*cg\b"""), " centi-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:mg/dL|mg/dl)\b"""), " milli-grams per deci-liter")
        s = s.replace(Regex("""(?<=\d)\s*mg\b(?![/])"""), " milli-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:μg|ug)\b"""), " micro-grams")
        s = s.replace(Regex("""(?<=\d)\s*ng\b"""), " nano-grams")
        s = s.replace(Regex("""(?<=\d)\s*(?:tonne|tonnes)\b"""), " metric tons")
        s = s.replace(Regex("""(?<=\d)\s*(?:lbs|lb)\b"""), " pounds")
        s = s.replace(Regex("""(?<=\d)\s*oz\b"""), " ounces")
        s = s.replace(Regex("""(?<=\d)\s+g\b(?![a-zA-Z/])"""), " grams")

        // 9. Time units
        s = s.replace(Regex("""(?<=\d)\s*ms\b"""), " milli-seconds")
        s = s.replace(Regex("""(?<=\d)\s*(?:μs|us)\b"""), " micro-seconds")
        s = s.replace(Regex("""(?<=\d)\s*ns\b"""), " nano-seconds")
        s = s.replace(Regex("""(?<=\d)\s*ps\b"""), " pico-seconds")

        // 9. Volume
        s = s.replace(Regex("""(?<=\d)\s*(?:mL|ml)\b"""), " milli-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:μL|uL)\b"""), " micro-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:dL|dl)\b"""), " deci-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:cL|cl)\b"""), " centi-liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:m\^3|m³)\b"""), " cubic meters")
        s = s.replace(Regex("""(?<=\d)\s*(?:cm\^3|cm³|cc)\b"""), " cubic centimeters")
        s = s.replace(Regex("""(?<=\d)\s*L\b"""), " liters")
        s = s.replace(Regex("""(?<=\d)\s*(?:gal|gallon|gallons)\b"""), " gallons")
        s = s.replace(Regex("""(?<=\d)\s*(?:qt|quarts)\b"""), " quarts")
        s = s.replace(Regex("""(?<=\d)\s*(?:pint|pints)\b"""), " pints")
        s = s.replace(Regex("""(?<=\d)\s*(?:fl\s*oz|fl\.\s*oz\.)\b"""), " fluid ounces")

        // 10. Data & Computing
        s = s.replace(Regex("""(?<=\d)\s*PB\b"""), " petabytes")
        s = s.replace(Regex("""(?<=\d)\s*TB\b"""), " terabytes")
        s = s.replace(Regex("""(?<=\d)\s*GB\b"""), " gigabytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:MB|mb)\b"""), " megabytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:KB|kB|kb)\b"""), " kilobytes")
        s = s.replace(Regex("""(?<=\d)\s*(?:Gbps|gbps)\b"""), " gigabits per second")
        s = s.replace(Regex("""(?<=\d)\s*(?:Mbps|mbps)\b"""), " megabits per second")
        s = s.replace(Regex("""(?<=\d)\s*(?:Kbps|kbps)\b"""), " kilobits per second")

        s = s.replace(Regex("""(?<=\d)\s*(?:t/s|tokens/s)\b"""), " tokens per second")
        s = s.replace(Regex("""(?<=\d)\s*IOPS\b"""), " I-O-P-S")

        // 11. Force & Torque
        s = s.replace(Regex("""(?<=\d)\s*kN\b"""), " kilo-newtons")
        s = s.replace(Regex("""(?<=\d)\s*MN\b"""), " mega-newtons")
        s = s.replace(Regex("""(?<=\d)\s+N\b(?![a-zA-Z/])"""), " newtons")
        s = s.replace(Regex("""(?<=\d)\s*(?:Nm|N·m|N-m)\b"""), " newton-meters")
        s = s.replace(Regex("""(?<=\d)\s*lbf\b"""), " pound-force")
        s = s.replace(Regex("""(?<=\d)\s*(?:ft-lb|ft-lbs)\b"""), " foot-pounds")

        // 12. Chemistry & Radiation
        s = s.replace(Regex("""(?<=\d)\s*mmol\b"""), " milli-moles")
        s = s.replace(Regex("""(?<=\d)\s*(?:μmol|umol)\b"""), " micro-moles")
        s = s.replace(Regex("""(?<=\d)\s*mol\b"""), " moles")
        s = s.replace(Regex("""(?<=\d)\s*Bq\b"""), " becquerels")
        s = s.replace(Regex("""(?<=\d)\s*cGy\b"""), " centi-grays")
        s = s.replace(Regex("""(?<=\d)\s*Gy\b"""), " grays")
        s = s.replace(Regex("""(?<=\d)\s*mSv\b"""), " milli-sieverts")
        s = s.replace(Regex("""(?<=\d)\s*(?:μSv|uSv)\b"""), " micro-sieverts")
        s = s.replace(Regex("""(?<=\d)\s*Sv\b"""), " sieverts")

        // 13. Parts per & Ratios
        s = s.replace(Regex("""(?<=\d)\s*ppm\b"""), " parts per million")
        s = s.replace(Regex("""(?<=\d)\s*ppb\b"""), " parts per billion")
        s = s.replace(Regex("""(?<=\d)\s*%\b"""), " percent")
        s = s.replace(Regex("""(?<=\d)\s*‰\b"""), " per mille")

        // 14. Universal Hyphenation for SI and Scientific prefixes (milli, micro, nano, pico, centi, deci, kilo, mega, giga, tera, hecto)
        val prefixHyphenator = Regex(
            """\b(milli|micro|nano|pico|centi|deci|kilo|mega|giga|tera|hecto)(henries|henry|farads|farad|volts|volt|amps|amp|ohms|ohm|teslas|tesla|watts|watt|joules|joule|meters|meter|grams|gram|seconds|second|liters|liter|moles|mole|sieverts|sievert|bars|bar|pascals|pascal|grays|gray|radians|radian|newtons|newton|calories|calorie|hertz|electron-volts)\b""",
            RegexOption.IGNORE_CASE,
        )
        s = prefixHyphenator.replace(s) { m ->
            "${m.groupValues[1]}-${m.groupValues[2]}"
        }
        return agreeUnitNumber(s)
    }

    // A measure in front of a singular noun takes the singular unit: 10" tablet → "10 inch tablet".
    // Standing alone, or in front of a plural, it stays plural: 123" → "123 inches".
    private val unitFollowers = setOf(
        "tall", "wide", "long", "high", "deep", "thick", "heavy", "old",
        "away", "apart", "across", "above", "below", "ago", "more", "less",
    )
    private val unitFunctionWords = setOf(
        "of", "per", "a", "an", "the", "and", "or", "to", "in", "on", "at",
        "for", "from", "with", "by", "into", "over", "under", "than", "as",
        "but", "nor", "via", "vs", "versus", "out", "up", "down", "off",
    )
    // End in s and are already singular.
    private val uninflectedEndingInS = setOf(
        "bus", "gas", "lens", "series", "species", "news",
    )
    private val unitAgreement = Regex(
        """\b(\d+(?:\.\d+)?)(\s+)([A-Za-z]+(?:-[A-Za-z]+)*)\b(?:\s+([A-Za-z][A-Za-z'-]*))?""",
    )

    private fun agreeUnitNumber(text: String): String =
        unitAgreement.replace(text) { m ->
            val number = m.groupValues[1]
            val word = m.groupValues[3]
            val next = m.groupValues[4].ifBlank { null }
            if (!isPluralUnit(word) || !unitIsSingular(number, next)) return@replace m.value
            val tail = if (next != null) " $next" else ""
            "$number${m.groupValues[2]}${singularUnit(word)}$tail"
        }

    private fun isPluralUnit(word: String): Boolean {
        val w = word.lowercase()
        if (w == "feet" || w.endsWith("-feet")) return true
        if (!w.endsWith("s") && !w.endsWith("es")) return false
        if (w.endsWith("ss") || w.endsWith("sis") || w.endsWith("us") || w.endsWith("is")) return false
        // Spelled letters (I-O-P-S) and vowelless abbreviations (fps).
        if (w.split('-').all { it.length == 1 }) return false
        if (!w.any { it in "aeiou" }) return false
        if (w.substringAfterLast('-') in uninflectedEndingInS) return false
        return true
    }

    private fun unitIsSingular(numberRaw: String, next: String?): Boolean {
        val quantity = numberRaw.toDoubleOrNull()
        if (quantity == 1.0) return true
        if (next.isNullOrBlank()) return false
        val follower = next.lowercase()
        if (follower in unitFunctionWords || follower in unitFollowers || looksPlural(follower)) return false
        // "5 participants finished" is a verb, not a thing being measured.
        if (follower.endsWith("ed") || follower.endsWith("ing")) return false
        return true
    }

    private fun looksPlural(word: String): Boolean {
        if (word in setOf("men", "women", "children", "people", "feet", "teeth", "mice", "geese")) return true
        if (word.endsWith("ss") || word.endsWith("sis") || word.endsWith("us") || word.endsWith("is")) return false
        return word.endsWith("s")
    }

    private fun singularUnit(plural: String): String {
        val lower = plural.lowercase()
        val mapped = when {
            lower.endsWith("inches") -> lower.dropLast(2)
            lower.endsWith("feet") -> lower.dropLast(4) + "foot"
            lower.endsWith("henries") -> lower.dropLast(3) + "y"
            // sibilant + es: inches is already handled; boxes → box. ounce+s stays "ounce".
            lower.endsWith("es") && run {
                val stem = lower.dropLast(2)
                stem.endsWith("ch") || stem.endsWith("sh") || (stem.lastOrNull() ?: ' ') in "sxz"
            } -> lower.dropLast(2)
            lower.endsWith("s") && !lower.endsWith("ss") -> lower.dropLast(1)
            else -> lower
        }
        return if (plural.any { it.isUpperCase() }) {
            mapped.replaceFirstChar { it.uppercaseChar() }
        } else {
            mapped
        }
    }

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
                s = latexTextWrappers.replace(s, " $1 ")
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
        "seventeen", "eighteen", "nineteen",
    )

    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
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

    /**
     * Chunks text into speech-friendly segments capped at [maxChars] (default 180 chars / ~30 words / ~4-6s audio).
     *
     * Hierarchy of boundaries:
     * 1. Sentence boundary (. ! ? \n) followed by whitespace
     * 2. Clause boundary (, ; : —) followed by whitespace
     * 3. Word boundary (space ' ') to safely handle unpunctuated run-on text
     * 4. Hard character boundary as last resort
     */
    fun chunkTextForTts(text: String, maxChars: Int = 180): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        var remaining = trimmed

        while (remaining.isNotEmpty()) {
            if (remaining.length <= maxChars) {
                val lastChunk = remaining.trim()
                if (lastChunk.isNotEmpty()) {
                    chunks.add(lastChunk)
                }
                break
            }

            val window = remaining.substring(0, maxChars)
            var splitIdx = -1

            // 1. Sentence ending (. ! ? \n)
            for (i in (window.length - 1) downTo 20) {
                val c = window[i]
                if (c == '\n') {
                    splitIdx = i + 1
                    break
                }
                if (c == '.' || c == '!' || c == '?') {
                    // Avoid false positives like decimal points (e.g. 3.50)
                    val isDecimal = (i > 0 && i < window.length - 1 && window[i - 1].isDigit() && window[i + 1].isDigit())
                    if (!isDecimal) {
                        splitIdx = i + 1
                        break
                    }
                }
            }

            // 2. Clause boundary (, ; : —)
            if (splitIdx == -1) {
                for (i in (window.length - 1) downTo 20) {
                    val c = window[i]
                    if (c == ',' || c == ';' || c == ':' || c == '—') {
                        val isDecimal = (c == ',' && i > 0 && i < window.length - 1 && window[i - 1].isDigit() && window[i + 1].isDigit())
                        if (!isDecimal) {
                            splitIdx = i + 1
                            break
                        }
                    }
                }
            }

            // 3. Word boundary (space) to handle unpunctuated text safely without cutting words
            if (splitIdx == -1) {
                val lastSpace = window.lastIndexOf(' ')
                if (lastSpace >= 20) {
                    splitIdx = lastSpace
                }
            }

            // 4. Hard fallback if no spaces or punctuation found
            if (splitIdx == -1) {
                splitIdx = maxChars
            }

            val chunk = remaining.substring(0, splitIdx).trim()
            if (chunk.isNotEmpty()) {
                chunks.add(chunk)
            }
            remaining = remaining.substring(splitIdx).trim()
        }

        return chunks
    }
}
