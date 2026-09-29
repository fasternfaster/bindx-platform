package org.bindx.runtime.storage

/**
 * Sherpa-ONNX transducer pack detection extracted from [SafModelLoader]. Behavior unchanged.
 * One catalog model per folder (AST-01.5): encoder/decoder/joiner ONNX + tokens, not filename modality.
 */
internal data class SherpaPackInfo(
    val dirKey: String,
    val parentDirName: String?,
    val directoryUri: String,
    val totalSize: Long,
    val complete: Boolean,
    val missing: List<String>,
    val componentUris: Set<String>,
)

internal object SherpaPackGrouper {
    fun isComponent(name: String) = isEncoder(name) || isDecoder(name) || isJoiner(name) || isTokens(name)

    fun group(scannedFiles: List<ScannedFile>): Map<String, SherpaPackInfo> {
        val sherpaPacksByDir = mutableMapOf<String, SherpaPackInfo>()
        scannedFiles.groupBy { it.dirKey }.forEach { (dirKey, filesInDir) ->
            if (dirKey.isBlank()) return@forEach
            val enc = filesInDir.filter { isEncoder(it.name) }
            val dec = filesInDir.filter { isDecoder(it.name) }
            val joi = filesInDir.filter { isJoiner(it.name) }
            val tok = filesInDir.filter { isTokens(it.name) }
            val roleCount = listOf(enc.isNotEmpty(), dec.isNotEmpty(), joi.isNotEmpty()).count { it }
            val hasTok = tok.isNotEmpty()
            // Pack attempt: >=2 transducer roles, or any role + tokens, or all three roles
            val isPackAttempt = roleCount >= 2 || (roleCount >= 1 && hasTok)
            if (!isPackAttempt) return@forEach

            val missing = mutableListOf<String>()
            if (enc.isEmpty()) missing += "encoder*.onnx"
            if (dec.isEmpty()) missing += "decoder*.onnx"
            if (joi.isEmpty()) missing += "joiner*.onnx"
            if (!hasTok) missing += "tokens.txt"
            val complete = missing.isEmpty()

            val components = enc + dec + joi + tok
            val anchor = components.firstOrNull() ?: return@forEach
            val directoryUri =
                when {
                    anchor.uriString.contains("://") && anchor.uriString.contains("/") -> {
                        anchor.uriString.substringBeforeLast('/')
                    }

                    else -> {
                        anchor.uriString.substringBeforeLast('\\').substringBeforeLast('/')
                    }
                }
            val totalSize = components.sumOf { it.length }
            val info =
                SherpaPackInfo(
                    dirKey = dirKey,
                    parentDirName = anchor.parentDirName,
                    directoryUri = directoryUri,
                    totalSize = totalSize,
                    complete = complete,
                    missing = missing,
                    componentUris = components.map { it.uriString }.toSet(),
                )
            sherpaPacksByDir[dirKey] = info
            anchor.parentDirName?.let { sherpaPacksByDir.putIfAbsent(it, info) }
            android.util.Log.i(
                "SafModelLoader",
                "Sherpa pack dirKey=$dirKey complete=$complete missing=$missing size=$totalSize uri=$directoryUri",
            )
        }
        return sherpaPacksByDir
    }

    private fun isEncoder(name: String) = name.endsWith(".onnx", ignoreCase = true) && name.contains("encoder", ignoreCase = true)

    private fun isDecoder(name: String) = name.endsWith(".onnx", ignoreCase = true) && name.contains("decoder", ignoreCase = true)

    private fun isJoiner(name: String) = name.endsWith(".onnx", ignoreCase = true) && name.contains("joiner", ignoreCase = true)

    private fun isTokens(name: String): Boolean {
        val lower = name.lowercase()
        return lower == "tokens.txt" ||
            (lower.startsWith("tokens") && !lower.endsWith(".onnx") && !lower.endsWith(".json"))
    }
}
