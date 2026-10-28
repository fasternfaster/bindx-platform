package org.bindx.runtime.engine

import java.io.File
import java.io.InputStream
import org.json.JSONObject

/**
 * Tokenizer for Phonon / Pocket-TTS models.
 * Supports Hugging Face tokenizer.json (Unigram with Metaspace and Viterbi DP, or BPE).
 */
class PhononBpeTokenizer(
    val vocab: Map<String, Long>,
    val scores: Map<String, Float> = emptyMap(),
    val merges: List<Pair<String, String>> = emptyList(),
    val unkToken: String = "<unk>",
    val bosToken: String? = null,
    val eosToken: String? = null,
) {
    private val unkId: Long = vocab[unkToken] ?: vocab["[UNK]"] ?: 0L
    private val bosId: Long? = bosToken?.let { vocab[it] }
    private val eosId: Long? = eosToken?.let { vocab[it] }

    private val isUnigram = scores.isNotEmpty()
    private val isMetaspace = vocab.keys.any { it.contains("\u2581") }
    private val bpeRanks: Map<Pair<String, String>, Int> = merges.mapIndexed { idx, pair -> pair to idx }.toMap()

    fun encode(text: String): LongArray {
        val clean = text.trim()
        if (clean.isEmpty()) return LongArray(0)

        return when {
            isUnigram -> encodeUnigramViterbi(clean)
            isMetaspace -> encodeMetaspaceGreedy(clean)
            else -> encodeBpe(clean)
        }
    }

    /**
     * Official SentencePiece / Hugging Face Unigram Viterbi algorithm.
     * Computes optimal token segmentation maximizing the sum of token negative log probabilities.
     */
    private fun encodeUnigramViterbi(text: String): LongArray {
        val normalized = normalizeTextForPhonon(text)
        if (normalized.isEmpty()) return LongArray(0)
        val target = "\u2581" + normalized.replace(" ", "\u2581")
        val n = target.length

        val bestScore = FloatArray(n + 1) { -1e9f }
        val bestPrev = IntArray(n + 1) { -1 }
        val bestTokenId = LongArray(n + 1) { -1L }
        bestScore[0] = 0.0f

        for (i in 0 until n) {
            if (bestScore[i] < -1e8f) continue
            val maxLen = minOf(32, n - i)
            for (len in 1..maxLen) {
                val sub = target.substring(i, i + len)
                val sc = scores[sub]
                if (sc != null) {
                    val candidateScore = bestScore[i] + sc
                    if (candidateScore > bestScore[i + len]) {
                        bestScore[i + len] = candidateScore
                        bestPrev[i + len] = i
                        bestTokenId[i + len] = vocab[sub] ?: unkId
                    }
                }
            }
            // Byte fallback if no subword advanced from index i
            if (bestPrev[i + 1] == -1) {
                val ch = target[i]
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    val hex = String.format("<0x%02X>", b.toInt() and 0xFF)
                    val sc = scores[hex] ?: -100.0f
                    val candidateScore = bestScore[i] + sc
                    if (candidateScore > bestScore[i + 1]) {
                        bestScore[i + 1] = candidateScore
                        bestPrev[i + 1] = i
                        bestTokenId[i + 1] = vocab[hex] ?: unkId
                    }
                }
            }
        }

        // Backtrack
        val tokenIds = mutableListOf<Long>()
        var curr = n
        while (curr > 0) {
            val prev = bestPrev[curr]
            val tid = bestTokenId[curr]
            if (prev == -1 || tid == -1L) {
                curr--
            } else {
                tokenIds.add(tid)
                curr = prev
            }
        }
        tokenIds.reverse()

        val result = mutableListOf<Long>()
        bosId?.let { result.add(it) }
        result.addAll(tokenIds)
        eosId?.let { result.add(it) }
        return result.toLongArray()
    }

    private fun encodeMetaspaceGreedy(text: String): LongArray {
        val normalized = normalizeTextForPhonon(text)
        if (normalized.isEmpty()) return LongArray(0)
        val target = "\u2581" + normalized.replace(" ", "\u2581")
        val tokenIds = mutableListOf<Long>()

        // No BOS/EOS in Phonon text_ids (causes tail murmurs)

        var i = 0
        while (i < target.length) {
            var matched = false
            val maxLen = minOf(30, target.length - i)
            for (len in maxLen downTo 1) {
                val sub = target.substring(i, i + len)
                val id = vocab[sub]
                if (id != null) {
                    tokenIds.add(id)
                    i += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                val ch = target[i]
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    val hex = String.format("<0x%02X>", b.toInt() and 0xFF)
                    val id = vocab[hex] ?: unkId
                    tokenIds.add(id)
                }
                i += 1
            }
        }

        return tokenIds.toLongArray()
    }

    private fun normalizeTextForPhonon(text: String): String {
        var s = text.trim()
        if (s.isEmpty()) return ""

        // 1. Convert parentheses to periods for natural pause prosody without double dots
        val parenPattern = Regex("""([,;:]?\s*)\(([^()]+)\)(\s*[.,;:!?]?)""")
        var prev: String
        do {
            prev = s
            s = parenPattern.replace(s) { m ->
                val inner = m.groupValues[2].trim()
                if (inner.isEmpty()) return@replace " "
                val innerClean = if (inner.endsWith('.') || inner.endsWith('!') || inner.endsWith('?')) {
                    inner
                } else {
                    "$inner."
                }
                val innerCap = innerClean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.US) else it.toString() }
                ". $innerCap "
            }
        } while (s != prev && s.contains('(') && s.contains(')'))

        s = s.replace(Regex("""(?<!\S):|:(?!\S)|[;]"""), ", ")
        s = s.replace(Regex("""[()]"""), " ")

        // 2. Normalize ellipses and multiple dots: ... -> .
        s = s.replace("…", ".").replace("...", ".")
        s = s.replace(Regex("""\.{2,}"""), ".")
        s = s.replace(Regex("""\.\s*\."""), ". ")
        s = s.replace(Regex("""[,;:]+\s*\."""), ".")
        s = s.replace(Regex("""\.\s*[,;:]+"""), ".")

        // 3. Remove raw markdown syntax: *, _, `, #, ~, [, ], {, }
        s = s.replace(Regex("""[*_`#~\[\]{}]"""), "")

        // 4. Collapse whitespace
        s = s.replace(Regex("""\s+"""), " ").trim()

        // 5. Clean punctuation spacing before period or comma: e.g. " ," -> ","
        s = s.replace(Regex("""[,;]+\s*\."""), ".")
        s = s.replace(Regex("""\.\s*[,;]+"""), ".")
        s = s.replace(Regex("""\s+([.,!?])"""), "$1")
        s = s.replace(Regex("""[,;]+\s*([.,!?])"""), "$1")
        s = s.replace(Regex(""",\s*,"""), ",")

        // 6. Ensure first letter is capitalized
        if (s.isNotEmpty()) {
            val firstChar = s[0]
            if (firstChar.isLowerCase()) {
                s = firstChar.uppercaseChar() + s.substring(1)
            }
        }

        // 7. Ensure terminal punctuation (Gradium/Pocket-TTS reference: models are trained on sentences
        // ending with terminal punctuation; without it or with double punctuation, tail artifacts occur).
        s = s.replace(Regex("""[,;:]+\s*$"""), "")
        s = s.replace(Regex("""\.{2,}\s*$"""), ".").trim()
        if (s.isNotEmpty() && s.last().isLetterOrDigit()) {
            s += "."
        }

        return s
    }

    private fun encodeBpe(clean: String): LongArray {
        val words = clean.split(Regex("\\s+"))
        val tokenIds = mutableListOf<Long>()

        // No BOS/EOS in Phonon text_ids (causes tail murmurs)

        for (word in words) {
            val subwords = bpeTokenizeWord(word)
            for (sub in subwords) {
                val id = vocab[sub]
                    ?: vocab["Ġ$sub"]
                    ?: vocab[sub.lowercase()]
                    ?: vocab["Ġ${sub.lowercase()}"]
                    ?: unkId
                tokenIds.add(id)
            }
        }

        return tokenIds.toLongArray()
    }

    private fun bpeTokenizeWord(word: String): List<String> {
        if (word.isEmpty()) return emptyList()
        if (vocab.containsKey(word)) return listOf(word)

        var symbols = word.map { it.toString() }.toMutableList()
        if (symbols.size <= 1) return symbols

        while (symbols.size > 1) {
            var minRank = Int.MAX_VALUE
            var bestPair: Pair<String, String>? = null

            for (i in 0 until symbols.size - 1) {
                val pair = symbols[i] to symbols[i + 1]
                val rank = bpeRanks[pair] ?: Int.MAX_VALUE
                if (rank < minRank) {
                    minRank = rank
                    bestPair = pair
                }
            }

            if (bestPair == null || minRank == Int.MAX_VALUE) break

            val newSymbols = mutableListOf<String>()
            var i = 0
            while (i < symbols.size) {
                if (i < symbols.size - 1 && symbols[i] == bestPair.first && symbols[i + 1] == bestPair.second) {
                    newSymbols.add(bestPair.first + bestPair.second)
                    i += 2
                } else {
                    newSymbols.add(symbols[i])
                    i++
                }
            }
            symbols = newSymbols
        }

        return symbols
    }

    companion object {
        fun fromJson(jsonText: String): PhononBpeTokenizer {
            val json = JSONObject(jsonText)
            val vocabMap = mutableMapOf<String, Long>()
            val scoresMap = mutableMapOf<String, Float>()
            val mergesList = mutableListOf<Pair<String, String>>()

            val modelObj = json.optJSONObject("model")
            val vocabObj = modelObj?.optJSONObject("vocab") ?: json.optJSONObject("vocab")
            val vocabArr = modelObj?.optJSONArray("vocab") ?: json.optJSONArray("vocab")

            if (vocabArr != null) {
                for (i in 0 until vocabArr.length()) {
                    val item = vocabArr.optJSONArray(i)
                    val token = if (item != null) item.optString(0) else vocabArr.optString(i)
                    val cleanToken = if (token.startsWith("\u0000")) token.substring(1) else token
                    vocabMap[cleanToken] = i.toLong()
                    if (item != null && item.length() > 1) {
                        scoresMap[cleanToken] = item.optDouble(1).toFloat()
                    }
                }
            } else if (vocabObj != null) {
                val keys = vocabObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val cleanToken = if (k.startsWith("\u0000")) k.substring(1) else k
                    vocabMap[cleanToken] = vocabObj.getLong(k)
                }
            }

            val mergesArr = modelObj?.optJSONArray("merges") ?: json.optJSONArray("merges")
            if (mergesArr != null) {
                for (i in 0 until mergesArr.length()) {
                    val line = mergesArr.getString(i).trim()
                    val parts = line.split(" ")
                    if (parts.size >= 2) {
                        mergesList.add(parts[0] to parts[1])
                    }
                }
            }

            val unk = json.optString("unk_token", "<unk>")
            val bos = json.optString("bos_token").takeIf { it.isNotBlank() }
            val eos = json.optString("eos_token").takeIf { it.isNotBlank() }

            return PhononBpeTokenizer(
                vocab = vocabMap,
                scores = scoresMap,
                merges = mergesList,
                unkToken = unk,
                bosToken = bos,
                eosToken = eos,
            )
        }

        fun fromFile(file: File): PhononBpeTokenizer = fromJson(file.readText())

        fun fromStream(stream: InputStream): PhononBpeTokenizer = fromJson(stream.bufferedReader().use { it.readText() })
    }
}
