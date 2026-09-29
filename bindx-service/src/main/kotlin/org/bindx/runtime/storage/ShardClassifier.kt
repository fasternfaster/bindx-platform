package org.bindx.runtime.storage

/**
 * Multi-part weight names extracted from [SafModelLoader]. Behavior unchanged.
 */
internal object ShardClassifier {
    // e.g. part1_of_4.bin, model_part1_of_4.bin, model.part1.of.4.bin
    private val PART_OF_REGEX = Regex("""^(.*?)(?:^|[-._])part0*(\d+)[-._]of[-._]0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)

    // e.g. llama-3-8b-00001-of-00003.gguf
    private val GGUF_SHARD_REGEX = Regex("""^(.*?)-0*(\d{1,5})-of-0*(\d{1,5})\.(gguf|bin)$""", RegexOption.IGNORE_CASE)

    // e.g. model.part-01.gguf, model.part1.bin
    private val PART_NUM_REGEX = Regex("""^(.*?)[-._]part[-._]?0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)

    fun classify(
        fileName: String,
        ctxBins: List<String> = emptyList(),
    ): ShardInfo {
        val ctxIndex = ctxBins.indexOfFirst { it.equals(fileName, ignoreCase = true) }
        if (ctxIndex >= 0) {
            return ShardInfo(
                isShard = true,
                isPrimary = (ctxIndex == 0),
                groupKey = "genie_ctx_bins",
                partIndex = ctxIndex + 1,
                totalParts = ctxBins.size,
            )
        }

        val partOfMatch = PART_OF_REGEX.matchEntire(fileName)
        if (partOfMatch != null) {
            val prefix = partOfMatch.groupValues[1].trimEnd('-', '.', '_')
            val partIndex = partOfMatch.groupValues[2].toIntOrNull() ?: 1
            val totalParts = partOfMatch.groupValues[3].toIntOrNull() ?: 1
            val key = prefix.ifBlank { "part_of_$totalParts" }
            return ShardInfo(
                isShard = true,
                isPrimary = (partIndex == 1),
                groupKey = key,
                partIndex = partIndex,
                totalParts = totalParts,
            )
        }

        val ggufMatch = GGUF_SHARD_REGEX.matchEntire(fileName)
        if (ggufMatch != null) {
            val prefix = ggufMatch.groupValues[1].trimEnd('-', '.', '_')
            val partIndex = ggufMatch.groupValues[2].toIntOrNull() ?: 1
            val totalParts = ggufMatch.groupValues[3].toIntOrNull() ?: 1
            return ShardInfo(
                isShard = true,
                isPrimary = (partIndex == 1),
                groupKey = prefix,
                partIndex = partIndex,
                totalParts = totalParts,
            )
        }

        val partNumMatch = PART_NUM_REGEX.matchEntire(fileName)
        if (partNumMatch != null) {
            val prefix = partNumMatch.groupValues[1].trimEnd('-', '.', '_')
            val partIndex = partNumMatch.groupValues[2].toIntOrNull() ?: 1
            return ShardInfo(
                isShard = true,
                isPrimary = (partIndex == 1),
                groupKey = prefix,
                partIndex = partIndex,
                totalParts = 0,
            )
        }

        return ShardInfo(
            isShard = false,
            isPrimary = true,
            groupKey = fileName.substringBeforeLast('.'),
            partIndex = 1,
            totalParts = 1,
        )
    }
}
