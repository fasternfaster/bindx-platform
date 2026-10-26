package org.bindx.runtime.engine

import android.content.Context
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * On-device Grapheme-to-Phoneme (G2P) engine for English Piper neural TTS.
 * Converts raw English text into IPA (International Phonetic Alphabet) phonemes matching Piper's vocoder.
 * Bundles a compressed 126,000-word CMUDict dictionary with fallback to rule-based English digraph phonics.
 */
object EnglishG2P {
    private const val TAG = "EnglishG2P"
    private val dictionary = ConcurrentHashMap<String, String>()

    @Volatile
    private var isLoaded = false
    private val loadLock = Any()

    // Domain-specific acronyms and tech terms with proper stress markers
    private val ACRONYMS =
        mapOf(
            "ai" to "eɪ ˈaɪ",
            "hub" to "hˈʌb",
            "llm" to "ˌɛl ˌɛl ˈɛm",
            "tts" to "tˌiː tˌiː ˈɛs",
            "stt" to "ˌɛs tˌiː ˈt",
            "api" to "ˌeɪ pˌiː ˈaɪ",
            "ui" to "jˌuː ˈaɪ",
            "url" to "jˌuː ɑːɹ ˈɛl",
            "http" to "ˌeɪtʃ tˌiː tˌiː pˈiː",
            "onnx" to "ˈɑnɪks",
            "android" to "ˈændɹɔɪd",
            "antigravity" to "ˌæntɪɡɹˈævɪti",
            "wav" to "wˈæv",
            "cpu" to "sˌiː pˌiː jˈuː",
            "gpu" to "dʒˌiː pˌiː jˈuː",
            "ram" to "ɹˈæm",
            "s" to "ˈɛs",
            "quadrillion" to "kwɑdɹˈɪljən",
            "quintillion" to "kwɪntˈɪljən",
            "sextillion" to "sɛkstˈɪljən",
            "septillion" to "sɛptˈɪljən",
            "octillion" to "ɑktˈɪljən",
            "nonillion" to "noʊnˈɪljən",
            "decillion" to "dɪsˈɪljən",
            "undecillion" to "ˌʌndɪsˈɪljən",
            "duodecillion" to "ˌdjuːoʊdɪsˈɪljən",
            "tredecillion" to "ˌtɹɛdɪsˈɪljən",
            "quattuordecillion" to "ˌkwɑtjuːɔɹdɪsˈɪljən",
            "quindecillion" to "ˌkwɪndɪsˈɪljən",
            "sexdecillion" to "ˌsɛksdɪsˈɪljən",
            "septendecillion" to "ˌsɛptəndɪsˈɪljən",
            "octodecillion" to "ˌɑktoʊdɪsˈɪljən",
            "novemdecillion" to "ˌnoʊvəmdɪsˈɪljən",
            "vigintillion" to "vɪdʒɪntˈɪljən",
            // Slang and tech words matching leetspeak substitutions
            "pwn" to "pˈoʊn",
            "pwned" to "pˈoʊnd",
            "noob" to "nˈuːb",
            "noobs" to "nˈuːbz",
            "eleet" to "ɪlˈiːt",
        )

    private val LEET_DIGITS = setOf('0', '1', '3', '4', '5', '7', '8')

    // Canonical English letter pronunciations (IPA) matching CMUDict letter names
    private val LETTER_IPA =
        mapOf(
            'a' to "ˈeɪ",
            'b' to "bˈiː",
            'c' to "sˈiː",
            'd' to "dˈiː",
            'e' to "ˈiː",
            'f' to "ˈɛf",
            'g' to "dʒˈiː",
            'h' to "ˈeɪtʃ",
            'i' to "ˈaɪ",
            'j' to "dʒˈeɪ",
            'k' to "kˈeɪ",
            'l' to "ˈɛl",
            'm' to "ˈɛm",
            'n' to "ˈɛn",
            'o' to "ˈoʊ",
            'p' to "pˈiː",
            'q' to "kjˈuː",
            'r' to "ˈɑːɹ",
            's' to "ˈɛs",
            't' to "tˈiː",
            'u' to "jˈuː",
            'v' to "vˈiː",
            'w' to "dˈʌbəljˌuː",
            'x' to "ˈɛks",
            'y' to "wˈaɪ",
            'z' to "zˈiː",
        )

    private val DIGIT_IPA =
        mapOf(
            '0' to "zˈɪɹoʊ",
            '1' to "wˈʌn",
            '2' to "tˈuː",
            '3' to "θɹˈiː",
            '4' to "fˈɔɹ",
            '5' to "fˈaɪv",
            '6' to "sˈɪks",
            '7' to "sˈɛvən",
            '8' to "ˈeɪt",
            '9' to "nˈaɪn",
        )

    private fun charToAcronymIpa(ch: Char): String {
        return if (ch.isDigit()) {
            DIGIT_IPA[ch] ?: ch.toString()
        } else {
            val lowerCh = ch.lowercaseChar()
            dictionary[lowerCh.toString()] ?: LETTER_IPA[lowerCh] ?: lowerCh.toString()
        }
    }

    internal fun isAcronym(baseWord: String): Boolean {
        if (baseWord.length < 2) return false
        if (baseWord.matches(Regex("""^\d+(?:st|nd|rd|th)$""", RegexOption.IGNORE_CASE))) return false

        val hasLetters = baseWord.any { it.isLetter() }
        val hasDigits = baseWord.any { it.isDigit() }
        val isAlphaNumeric = baseWord.all { it.isLetterOrDigit() }

        // 1. Mixed alphanumeric tokens: e.g. IPv4, IPv6, MP3, 4K, 3D
        if (isAlphaNumeric && hasLetters && hasDigits) {
            return true
        }
        // 2. All-caps letter acronyms: e.g. CPP, QFT, GR, VAD
        if (baseWord.all { it.isLetter() && it.isUpperCase() }) {
            return true
        }
        // 3. Mixed-case letter acronyms: e.g. IPv, QoS, PoC
        if (baseWord.length in 2..5 && baseWord.all { it.isLetter() } && baseWord.count { it.isUpperCase() } >= 2) {
            return true
        }
        return false
    }

    /**
     * Checks if a word is leetspeak (e.g. "1337", "h4ck3r", "l33t", "gr33n", "pwn3d")
     * by substituting numbers for letters and checking if the result matches in the
     * 126,000-word CMUDict pronunciation dictionary or ACRONYMS map.
     */
    internal fun decodeLeetWord(word: String): String? {
        if (word.length < 3) return null
        if (word.startsWith("#") || word.startsWith("0x", ignoreCase = true)) return null
        if (word.contains("://") || word.contains("@") || word.contains("/") || word.contains("\\")) return null
        if (word.none { it in LEET_DIGITS }) return null
        if (word.none { it.isLetter() } && word != "1337") return null

        val lower = word.lowercase()
        var candidates = listOf("")
        for (ch in lower) {
            val replacements: List<Char> = when (ch) {
                '0' -> listOf('o')
                '1' -> listOf('l', 'i')
                '3' -> listOf('e')
                '4' -> listOf('a')
                '5' -> listOf('s')
                '7' -> listOf('t')
                '8' -> listOf('b')
                else -> listOf(ch)
            }
            candidates = candidates.flatMap { prefix ->
                replacements.map { prefix + it }
            }
            if (candidates.size > 16) {
                candidates = candidates.take(16)
            }
        }

        for (candidate in candidates) {
            if (dictionary.containsKey(candidate) || ACRONYMS.containsKey(candidate)) {
                return candidate
            }
        }
        return null
    }

    internal fun restoreCasing(original: String, decoded: String): String {
        return when {
            original.any { it.isLetter() } && original.all { it.isUpperCase() || it.isDigit() } -> decoded.uppercase()
            original.firstOrNull()?.isUpperCase() == true -> decoded.replaceFirstChar { it.uppercaseChar() }
            else -> decoded.lowercase()
        }
    }

    /**
     * Replaces leetspeak tokens in natural text with their dictionary-validated word equivalents.
     */
    fun decodeLeetspeakInText(text: String, context: Context? = null): String {
        if (!isLoaded && context != null) {
            initialize(context)
        }
        val wordRegex = Regex("""\b[A-Za-z0-9#_]+\b""")
        return wordRegex.replace(text) { matchResult ->
            val token = matchResult.value
            val decoded = decodeLeetWord(token)
            if (decoded != null) {
                restoreCasing(token, decoded)
            } else {
                token
            }
        }
    }

    fun initialize(context: Context) {
        if (isLoaded) return
        synchronized(loadLock) {
            if (isLoaded) return
            try {
                val start = System.currentTimeMillis()
                val assetList = context.assets.list("") ?: emptyArray()
                val assetName =
                    when {
                        assetList.contains("cmudict_ipa.txt") -> "cmudict_ipa.txt"
                        assetList.contains("cmudict_ipa.txt.gz") -> "cmudict_ipa.txt.gz"
                        else -> "cmudict_ipa.txt"
                    }
                context.assets.open(assetName).use { rawIn ->
                    val bis = java.io.BufferedInputStream(rawIn)
                    bis.mark(4)
                    val magic1 = bis.read()
                    val magic2 = bis.read()
                    bis.reset()
                    val inStream: java.io.InputStream =
                        if (magic1 == 0x1f && magic2 == 0x8b) {
                            GZIPInputStream(bis)
                        } else {
                            bis
                        }
                    inStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        for (line in lines) {
                            val spaceIdx = line.indexOf(' ')
                            if (spaceIdx > 0) {
                                val word = line.substring(0, spaceIdx)
                                val ipa = line.substring(spaceIdx + 1)
                                dictionary[word] = ipa
                            }
                        }
                    }
                }
                isLoaded = true
                val duration = System.currentTimeMillis() - start
                Log.i(TAG, "Loaded ${dictionary.size} words from $assetName in ${duration}ms")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load cmudict dictionary: ${e.message}", e)
            }
        }
    }

    /**
     * Converts raw text into a sequence of Piper token IDs.
     */
    fun textToPhonemeIds(
        text: String,
        idMap: Map<String, LongArray>,
        context: Context? = null,
    ): LongArray {
        if (!isLoaded && context != null) {
            initialize(context)
        }

        val bosId = idMap["^"]?.firstOrNull() ?: 1L
        val eosId = idMap["$"]?.firstOrNull() ?: 2L
        val padId = idMap["_"]?.firstOrNull() ?: 0L
        val spaceId = idMap[" "]?.firstOrNull() ?: 3L

        val ipaString = textToIpa(text, context = context)
        val tokens = mutableListOf<Long>()
        tokens.add(bosId)
        tokens.add(padId)

        fun emitIds(ids: LongArray) {
            for (id in ids) {
                tokens.add(id)
                tokens.add(padId)
            }
        }

        fun emitPause(spaces: Int) {
            repeat(spaces.coerceAtLeast(1)) {
                tokens.add(spaceId)
                tokens.add(padId)
            }
        }

        for (ch in ipaString) {
            val key = ch.toString()
            when {
                ch == ' ' -> {
                    emitPause(1)
                }

                // Intra-WAV pauses only. Inter-sentence dead air must not come from OrtSession reload.
                // Tuned ~400–600ms period / ~150–300ms comma (see docs/STREAMING_TTS.md).
                ch == '.' || ch == '?' || ch == '!' -> {
                    idMap[key]?.let { emitIds(it) }
                    emitPause(3)
                }

                ch == ';' || ch == ':' -> {
                    idMap[key]?.let { emitIds(it) }
                    emitPause(2)
                }

                ch == ',' -> {
                    idMap[key]?.let { emitIds(it) }
                    emitPause(2)
                }

                ch == '\u2026' || ch == '\u2014' || ch == '-' -> {
                    idMap[key]?.let { emitIds(it) }
                    emitPause(2)
                }

                // Stress marks: use map entry if present; otherwise drop (phonemes already chosen)
                ch == '\u02C8' || ch == '\u02CC' -> {
                    idMap[key]?.let { emitIds(it) }
                }

                idMap.containsKey(key) -> {
                    emitIds(idMap.getValue(key))
                }

                else -> {
                    // Skip unknown combining marks / unmapped glyphs
                }
            }
        }

        tokens.add(eosId)
        return tokens.toLongArray()
    }

    /**
     * Converts input English sentence into IPA phoneme string.
     */
    fun textToIpa(text: String, context: Context? = null, enableLeetspeak: Boolean = false): String {
        val leetDecoded = if (enableLeetspeak) decodeLeetspeakInText(text, context) else text
        val normalized = normalizeNumbers(leetDecoded)
        val tokens = tokenize(normalized)
        val result = StringBuilder()

        for ((index, token) in tokens.withIndex()) {
            if (index > 0) {
                val prev = tokens[index - 1]
                if (!isPunctuation(prev) && !isPunctuation(token)) {
                    result.append(' ')
                }
            }

            if (isPunctuation(token)) {
                result.append(token)
            } else {
                val ipa = wordToIpa(token, enableLeetspeak = enableLeetspeak)
                result.append(ipa)
            }
        }

        return result.toString()
    }

    internal fun wordToIpa(word: String, enableLeetspeak: Boolean = false): String {
        val trimmed = word.trim()
        val lower = trimmed.lowercase()
        if (lower.isEmpty()) return ""

        // 1. Acronym check
        ACRONYMS[lower]?.let { return it }

        // 2. Dictionary lookup (e.g. "roadmap", "ram", "nasa" in all-caps or lowercase)
        dictionary[lower]?.let { return it }

        // 2b. Leetspeak decode check against dictionary & ACRONYMS
        if (enableLeetspeak) decodeLeetWord(lower)?.let { decoded ->
            dictionary[decoded]?.let { return it }
            ACRONYMS[decoded]?.let { return it }
        }

        // 3. Compound word decomposition fallback (e.g. spacetime -> space-time or space + time)
        findCompoundIpa(lower)?.let { return it }

        // 4. Acronym check (all-caps non-dictionary acronyms and alphanumeric acronyms):
        // Spells out letter-by-letter and digit-by-digit (e.g. "CPP", "IPv4", "IPv6", "MP3", "4K", "3D").
        // Real words in all-caps (e.g. "ROADMAP", "RAM") are resolved in step 2.
        val hasPossessive = trimmed.endsWith("'s", ignoreCase = true) || trimmed.endsWith("’s", ignoreCase = true)
        val baseWord = if (hasPossessive) trimmed.dropLast(2) else trimmed
        if (isAcronym(baseWord)) {
            val acronymIpa = baseWord.map { charToAcronymIpa(it) }.joinToString(" ")
            return if (hasPossessive) "$acronymIpa s" else acronymIpa
        }
        if (baseWord.length == 1 && baseWord[0].isLetter() && baseWord[0].isUpperCase()) {
            val letterIpa = charToAcronymIpa(baseWord[0])
            return if (hasPossessive) "$letterIpa s" else letterIpa
        }

        // 5. Fallback to rule-based English G2P
        return ruleBasedG2P(lower)
    }

    /**
     * Recursively decomposes compound words (e.g. "spacetime", "wormhole", "timescale")
     * into dictionary subwords. Supports hyphenated dictionary match, 2-word, and 3+ word compounds.
     */
    internal fun findCompoundIpa(word: String, depth: Int = 1, maxDepth: Int = 3): String? {
        if (word.length < 6 || depth > maxDepth) return null

        for (i in 3..(word.length - 3)) {
            val head = word.substring(0, i)
            val tail = word.substring(i)

            // Direct hyphenated match in dictionary (e.g. "space-time")
            dictionary["$head-$tail"]?.let { return it }

            // If head is a valid word, check tail
            val headIpa = dictionary[head]
            if (headIpa != null) {
                // (a) Tail is a single valid word
                val tailIpa = dictionary[tail]
                if (tailIpa != null) {
                    return "$headIpa ${tailIpa.replace('ˈ', 'ˌ')}"
                }
                // (b) Tail decomposes further (3+ word compound: head + mid + end)
                val tailCompoundIpa = findCompoundIpa(tail, depth + 1, maxDepth)
                if (tailCompoundIpa != null) {
                    return "$headIpa ${tailCompoundIpa.replace('ˈ', 'ˌ')}"
                }
            }
        }
        return null
    }

    internal fun setWordForTesting(word: String, ipa: String) {
        dictionary[word] = ipa
    }

    internal fun clearDictionaryForTesting() {
        dictionary.clear()
    }

    /**
     * Rule-based G2P phonics parser for out-of-vocabulary English words.
     */
    fun ruleBasedG2P(word: String): String {
        val sb = StringBuilder()
        var i = 0
        val len = word.length

        while (i < len) {
            // Check 4-letter patterns
            if (i + 4 <= len) {
                val sub4 = word.substring(i, i + 4)
                when (sub4) {
                    "tion" -> {
                        sb.append("ʃən")
                        i += 4
                        continue
                    }

                    "sion" -> {
                        sb.append("ʒən")
                        i += 4
                        continue
                    }
                }
            }

            // Check 3-letter patterns
            if (i + 3 <= len) {
                val sub3 = word.substring(i, i + 3)
                when (sub3) {
                    "ing" -> {
                        sb.append("ɪŋ")
                        i += 3
                        continue
                    }

                    "tch" -> {
                        sb.append("tʃ")
                        i += 3
                        continue
                    }

                    "all" -> {
                        sb.append("ɔl")
                        i += 3
                        continue
                    }

                    "igh" -> {
                        sb.append("aɪ")
                        i += 3
                        continue
                    }
                }
            }

            // Check 2-letter digraphs
            if (i + 2 <= len) {
                val sub2 = word.substring(i, i + 2)
                when (sub2) {
                    "th" -> {
                        sb.append("θ")
                        i += 2
                        continue
                    }

                    "sh" -> {
                        sb.append("ʃ")
                        i += 2
                        continue
                    }

                    "ch" -> {
                        sb.append("tʃ")
                        i += 2
                        continue
                    }

                    "ph" -> {
                        sb.append("f")
                        i += 2
                        continue
                    }

                    "wh" -> {
                        sb.append("w")
                        i += 2
                        continue
                    }

                    "ck" -> {
                        sb.append("k")
                        i += 2
                        continue
                    }

                    "ng" -> {
                        sb.append("ŋ")
                        i += 2
                        continue
                    }

                    "qu" -> {
                        sb.append("kw")
                        i += 2
                        continue
                    }

                    "wr" -> {
                        sb.append("ɹ")
                        i += 2
                        continue
                    }

                    "kn" -> {
                        sb.append("n")
                        i += 2
                        continue
                    }

                    "ee", "ea" -> {
                        sb.append("i")
                        i += 2
                        continue
                    }

                    "oo" -> {
                        sb.append("u")
                        i += 2
                        continue
                    }

                    "ai", "ay" -> {
                        sb.append("eɪ")
                        i += 2
                        continue
                    }

                    "oi", "oy" -> {
                        sb.append("ɔɪ")
                        i += 2
                        continue
                    }

                    "oa" -> {
                        sb.append("oʊ")
                        i += 2
                        continue
                    }

                    "ou", "ow" -> {
                        sb.append("aʊ")
                        i += 2
                        continue
                    }

                    "au", "aw" -> {
                        sb.append("ɔ")
                        i += 2
                        continue
                    }

                    "er", "ir", "ur" -> {
                        sb.append("ɚ")
                        i += 2
                        continue
                    }

                    "ar" -> {
                        sb.append("ɑɹ")
                        i += 2
                        continue
                    }

                    "or" -> {
                        sb.append("ɔɹ")
                        i += 2
                        continue
                    }
                }
            }

            // Single letters
            val c = word[i]
            when (c) {
                'a' -> {
                    sb.append("æ")
                }

                'e' -> {
                    sb.append("ɛ")
                }

                'i' -> {
                    sb.append("ɪ")
                }

                'o' -> {
                    sb.append("ɑ")
                }

                'u' -> {
                    sb.append("ʌ")
                }

                'r' -> {
                    sb.append("ɹ")
                }

                'c' -> {
                    val next = if (i + 1 < len) word[i + 1] else ' '
                    if (next in listOf('e', 'i', 'y')) sb.append("s") else sb.append("k")
                }

                'g' -> {
                    val next = if (i + 1 < len) word[i + 1] else ' '
                    if (next in listOf('e', 'i', 'y')) sb.append("dʒ") else sb.append("ɡ")
                }

                'x' -> {
                    sb.append("ks")
                }

                'y' -> {
                    if (i == 0) sb.append("j") else sb.append("i")
                }

                in 'a'..'z' -> {
                    sb.append(c)
                }

                '0' -> sb.append("zˈɪɹoʊ")
                '1' -> sb.append("wˈʌn")
                '2' -> sb.append("tˈuː")
                '3' -> sb.append("θɹˈiː")
                '4' -> sb.append("fˈɔɹ")
                '5' -> sb.append("fˈaɪv")
                '6' -> sb.append("sˈɪks")
                '7' -> sb.append("sˈɛvən")
                '8' -> sb.append("ˈeɪt")
                '9' -> sb.append("nˈaɪn")

                else -> {}
            }
            i++
        }

        return sb.toString()
    }

    private fun tokenize(text: String): List<String> {
        val result = mutableListOf<String>()
        val currentWord = StringBuilder()

        for (ch in text) {
            if (ch.isLetterOrDigit() || ch == '\'') {
                currentWord.append(ch)
            } else {
                if (currentWord.isNotEmpty()) {
                    result.add(currentWord.toString())
                    currentWord.clear()
                }
                if (ch in listOf('.', ',', '!', '?', ';', ':')) {
                    result.add(ch.toString())
                }
            }
        }
        if (currentWord.isNotEmpty()) {
            result.add(currentWord.toString())
        }
        return result
    }

    private fun isPunctuation(str: String): Boolean = str.length == 1 && str[0] in listOf('.', ',', '!', '?', ';', ':')

    private val decimalDigitWords = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"
    )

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
    private val plainInteger = Regex("""\b\d+\b""")

    internal fun normalizeNumbers(text: String): String {
        var s = text

        // 1. Phone numbers: 123-456-7890, 123.456.7890, (123) 456-7890, 1-800-555-0199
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

        // 2. IPv4 addresses: 192.168.1.1 -> digit words separated by "point", no comma.
        // Ryan spoke that cadence cleanly. "dot" (dˈɑːt) after a comma collapses it.
        s = ipv4Address.replace(s) { m ->
            val octets = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            if (octets.all { (it.toIntOrNull() ?: 999) in 0..255 }) {
                octets.joinToString(" point ") { octet ->
                    octet.map { decimalDigitWords[it - '0'] }.joinToString(" ")
                }
            } else {
                m.value
            }
        }

        // 3. Multi-dot sequences (software versions like 2.4.1)
        s = multiDotSequence.replace(s) { m ->
            m.value.split('.').joinToString(" dot ") { segment ->
                if (segment.length < 10) digitStringToWords(segment) else segment.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            }
        }

        // 4. Comma-formatted numbers: 100,000,000,000,000 -> "one hundred trillion"
        s = commaNumber.replace(s) { m ->
            val uncomma = m.value.replace(",", "")
            digitStringToWords(uncomma)
        }


        // 5. Decimals: 5.3 -> "five point three", -5.3 -> "negative five point three"
        s = decimalNumber.replace(s) { m ->
            val isNegative = m.value.startsWith("-") || m.value.startsWith("−")
            val cleanVal = m.value.removePrefix("-").removePrefix("−")
            val parts = cleanVal.split('.')
            if (parts.size != 2) return@replace m.value
            val intPart = digitStringToWords(parts[0])
            val fracWords = parts[1].map { ch ->
                if (ch.isDigit()) decimalDigitWords[ch - '0'] else ch.toString()
            }.joinToString(" ")
            val prefix = if (isNegative) "negative " else ""
            "${prefix}${intPart} point $fracWords"
        }

        // 6. Split letter-digit and digit-letter boundaries for non-acronym words, keeping alphanumeric acronyms intact
        val separated = Regex("""\b[A-Za-z0-9]+\b""").replace(s) { m ->
            val token = m.value
            if (isAcronym(token)) {
                token
            } else {
                token.replace(Regex("(?<=[a-zA-Z])(?=\\d)|(?<=\\d)(?=[a-zA-Z])"), " ")
            }
        }

        // 7. Plain integers: < 1 billion (1..9 digits) -> scale words; >= 1 billion (10+ digits) -> digit-by-digit
        return plainInteger.replace(separated) { matchResult ->
            val digits = matchResult.value
            if (digits.length < 10) {
                digitStringToWords(digits)
            } else {
                digits.map { decimalDigitWords[it - '0'] }.joinToString(" ")
            }
        }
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
