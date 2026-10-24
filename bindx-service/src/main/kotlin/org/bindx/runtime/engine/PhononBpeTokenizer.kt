package org.bindx.runtime.engine

import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * Tokenizer for Phonon / Pocket-TTS models.
 * Supports Hugging Face tokenizer.json (Unigram with Metaspace and byte fallback, or BPE).
 */
class PhononBpeTokenizer(
    val vocab: Map<String, Long>,
    val merges: List<Pair<String, String>> = emptyList(),
    val unkToken: String = "<unk>",
    val bosToken: String? = null,
    val eosToken: String? = null,
) {
    private val unkId: Long = vocab[unkToken] ?: vocab["[UNK]"] ?: 0L
    private val bosId: Long? = bosToken?.let { vocab[it] }
    private val eosId: Long? = eosToken?.let { vocab[it] }

    private val isMetaspace = vocab.keys.any { it.contains("\u2581") }
    private val bpeRanks: Map<Pair<String, String>, Int> = merges.mapIndexed { idx, pair -> pair to idx }.toMap()

    fun encode(text: String): LongArray {
        val clean = text.trim()
        if (clean.isEmpty()) return LongArray(0)

        return if (isMetaspace) {
            encodeMetaspace(clean)
        } else {
            encodeBpe(clean)
        }
    }

    private fun encodeMetaspace(text: String): LongArray {
        val normalized = normalizeTextForPhonon(text)
        if (normalized.isEmpty()) return LongArray(0)
        val target = "\u2581" + normalized.replace(" ", "\u2581")
        val tokenIds = mutableListOf<Long>()

        bosId?.let { tokenIds.add(it) }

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

        eosId?.let { tokenIds.add(it) }
        return tokenIds.toLongArray()
    }

    private fun normalizeTextForPhonon(text: String): String {
        var s = text.trim()
        if (s.isEmpty()) return ""

        // 1. Unwrap/replace parentheses and semicolons: (media) -> media, ; -> ,
        s = s.replace(Regex("""[;()]"""), " ")

        // 2. Normalize ellipses and multiple dots: ... -> .
        s = s.replace("…", ".").replace("...", ".")
        s = s.replace(Regex("""\.{2,}"""), ".")

        // 3. Remove raw markdown syntax: *, _, `, #, ~, [, ], {, }
        s = s.replace(Regex("""[*_`#~\[\]{}]"""), "")

        // 4. Collapse whitespace
        s = s.replace(Regex("""\s+"""), " ").trim()

        // 5. Clean punctuation spacing before period or comma: e.g. " ," -> ","
        s = s.replace(Regex("""\s+([.,!?])"""), "$1")

        // 6. Ensure first letter is capitalized (Phonon vocabulary expects capitalized initial tokens like \u2581Tra, \u2581So)
        if (s.isNotEmpty()) {
            val firstChar = s[0]
            if (firstChar.isLowerCase()) {
                s = firstChar.uppercaseChar() + s.substring(1)
            }
        }

        // 6b. Map common pronunciation pitfalls in Phonon BPE vocab (e.g. \btravel -> Travel splits into _Tra + vel instead of _tr + av + el)
        s = s.replace(Regex("""\btravel""", RegexOption.IGNORE_CASE), "Travel")

        // 7. Ensure ending punctuation
        if (s.isNotEmpty() && s.last().isLetterOrDigit()) {
            s += "."
        }

        return s
    }

    private fun encodeBpe(clean: String): LongArray {
        val words = clean.split(Regex("\\s+"))
        val tokenIds = mutableListOf<Long>()

        bosId?.let { tokenIds.add(it) }

        for (word in words) {
            val subwords = bpeTokenizeWord(word)
            for (sub in subwords) {
                val id = vocab[sub]
                    ?: vocab["\u0120$sub"]
                    ?: vocab[sub.lowercase()]
                    ?: vocab["\u0120${sub.lowercase()}"]
                    ?: unkId
                tokenIds.add(id)
            }
        }

        eosId?.let { tokenIds.add(it) }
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
                ?: if (vocabMap.containsKey("<s>")) "<s>" else null
            val eos = json.optString("eos_token").takeIf { it.isNotBlank() }
                ?: if (vocabMap.containsKey("</s>")) "</s>" else null

            return PhononBpeTokenizer(
                vocab = vocabMap,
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
