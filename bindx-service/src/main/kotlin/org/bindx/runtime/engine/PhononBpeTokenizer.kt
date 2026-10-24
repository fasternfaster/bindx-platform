package org.bindx.runtime.engine

import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * Byte-Pair Encoding (BPE) tokenizer for Phonon / Pocket-TTS models.
 * Parses Hugging Face tokenizer.json (or vocab.json) and maps input text to token IDs.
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

    private val bpeRanks: Map<Pair<String, String>, Int> = merges.mapIndexed { idx, pair -> pair to idx }.toMap()

    fun encode(text: String): LongArray {
        val clean = text.trim()
        if (clean.isEmpty()) return LongArray(0)

        val words = clean.split(Regex("\\s+"))
        val tokenIds = mutableListOf<Long>()

        bosId?.let { tokenIds.add(it) }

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

        eosId?.let { tokenIds.add(it) }

        return tokenIds.toLongArray()
    }

    private fun bpeTokenizeWord(word: String): List<String> {
        if (word.isEmpty()) return emptyList()
        if (vocab.containsKey(word)) return listOf(word)

        // Split into characters
        var symbols = word.map { it.toString() }.toMutableList()
        if (symbols.size <= 1) return symbols

        while (symbols.size > 1) {
            // Find lowest rank pair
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

            // Merge bestPair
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
            val vocabObj = modelObj?.optJSONObject("vocab")
                ?: json.optJSONObject("vocab")

            if (vocabObj != null) {
                val keys = vocabObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    vocabMap[k] = vocabObj.getLong(k)
                }
            }

            val mergesArr = modelObj?.optJSONArray("merges")
                ?: json.optJSONArray("merges")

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
