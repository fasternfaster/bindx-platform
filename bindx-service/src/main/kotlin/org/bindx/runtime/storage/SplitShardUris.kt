package org.bindx.runtime.storage

/**
 * Sibling GGUF split URIs for a primary `-00001-of-000NN.gguf`.
 * The names stay in the same directory as the primary. No file is opened here.
 */
internal object SplitShardUris {
    private val SPLIT_NAME = Regex("""^(.*)-(\d+)-of-(\d+)(\.gguf)$""", RegexOption.IGNORE_CASE)

    /** Part 2..N URIs in split order. Empty when [primaryUri] is not the first part of a numbered split. */
    fun siblingUris(primaryUri: String): List<String> {
        val name = fileNameOf(primaryUri)
        val match = SPLIT_NAME.matchEntire(name) ?: return emptyList()
        val indexRaw = match.groupValues[2]
        val totalRaw = match.groupValues[3]
        val index = indexRaw.toIntOrNull() ?: return emptyList()
        val total = totalRaw.toIntOrNull() ?: return emptyList()
        if (total <= 1) return emptyList()
        if (index != 1) {
            throw IllegalArgumentException(
                "Split model must be opened from the first shard (...-00001-of-....gguf), got $name",
            )
        }
        val prefix = match.groupValues[1]
        val ext = match.groupValues[4]
        val indexWidth = indexRaw.length
        val totalWidth = totalRaw.length
        val totalText = total.toString().padStart(totalWidth, '0')
        return (2..total).map { part ->
            val partText = part.toString().padStart(indexWidth, '0')
            val sibling = "$prefix-$partText-of-$totalText$ext"
            withFileName(primaryUri, name, sibling)
                ?: throw IllegalArgumentException("Cannot build split shard URI for $sibling from $primaryUri")
        }
    }

    internal fun fileNameOf(uri: String): String {
        var name = ModelFolderUris.decodeUri(uri).substringAfterLast('/')
        val colon = name.lastIndexOf(':')
        if (colon >= 0) name = name.substring(colon + 1)
        return name
    }

    private fun withFileName(uri: String, fromName: String, toName: String): String? {
        if (fromName.isEmpty() || fromName == toName) return null
        if (uri.contains(fromName)) return uri.replace(fromName, toName)
        val encodedFrom = encode(fromName)
        if (encodedFrom != fromName && uri.contains(encodedFrom)) {
            return uri.replace(encodedFrom, encode(toName))
        }
        return null
    }

    private fun encode(name: String): String =
        java.net.URLEncoder.encode(name, Charsets.UTF_8.name()).replace("+", "%20")
}
