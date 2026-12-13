package org.bindx.runtime.storage

import org.json.JSONObject

internal data class TensorFoldPackInfo(
    val dirKey: String,
    val folderName: String,
    val modelId: String,
    val displayName: String,
    val primaryFileUri: String,
    val totalSize: Long,
    val contextWindow: Int,
    val family: String,
    val componentUris: Set<String>,
)

/**
 * Detects multi-file HuggingFace safetensors / NVFP4 directories compatible with
 * TensorFold Vulkan (`ENG-01.9.2`), summing shard bytes and suppressing individual
 * shard files from emitting separate catalog rows.
 */
internal object TensorFoldPackDetector {
    private const val CONFIG_FILE = "config.json"
    private const val INDEX_FILE = "model.safetensors.index.json"
    private const val QUANT_CONFIG_FILE = "hf_quant_config.json"
    private const val TOKENIZER_FILE = "tokenizer.json"

    fun isTensorFoldConfigJson(rawJson: String): Boolean = runCatching {
        val obj = JSONObject(rawJson)
        if (obj.optString("model_type").equals("qwen4_moe", ignoreCase = true)) {
            return@runCatching true
        }
        val archs = obj.optJSONArray("architectures") ?: return@runCatching false
        for (i in 0 until archs.length()) {
            if (archs.optString(i).equals("Qwen4MoeForConditionalGeneration", ignoreCase = true)) {
                return@runCatching true
            }
        }
        false
    }.getOrDefault(false)

    fun extractContextWindow(rawJson: String): Int = runCatching {
        val obj = JSONObject(rawJson)
        val textCfg = obj.optJSONObject("text_config") ?: obj
        val maxPos = textCfg.optInt("max_position_embeddings", 0)
        if (maxPos > 0) maxPos else 0
    }.getOrDefault(0)

    fun detect(
        scannedFiles: List<ScannedFile>,
        claimedDirKeys: Set<String> = emptySet(),
    ): List<TensorFoldPackInfo> {
        if (scannedFiles.isEmpty()) return emptyList()
        val normalizedClaimed = claimedDirKeys.map { normalizeDir(it) }.toSet()
        val byDir = scannedFiles.groupBy { normalizeDir(it.dirKey) }
        val packs = mutableListOf<TensorFoldPackInfo>()

        for ((dirKey, files) in byDir) {
            if (dirKey.isBlank() || dirKey in normalizedClaimed) continue
            val configFile = files.firstOrNull { it.name.equals(CONFIG_FILE, ignoreCase = true) } ?: continue

            val hasIndexOrQuant =
                files.any { it.name.equals(INDEX_FILE, ignoreCase = true) } ||
                    (
                        files.any { it.name.equals(QUANT_CONFIG_FILE, ignoreCase = true) } &&
                            files.any { it.name.endsWith(".safetensors", ignoreCase = true) }
                        )
            if (!hasIndexOrQuant) continue

            val compatDirKey = "$dirKey/tokenizer-compat"
            val compatFiles = byDir[compatDirKey].orEmpty()
            val hasTokenizer =
                files.any { it.name.equals(TOKENIZER_FILE, ignoreCase = true) } ||
                    compatFiles.any { it.name.equals(TOKENIZER_FILE, ignoreCase = true) }
            if (!hasTokenizer) continue

            val configText = runCatching {
                configFile.openStream()?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            if (configText.isBlank() || !isTensorFoldConfigJson(configText)) continue

            val allPackFiles = (files + compatFiles).distinctBy { it.uriString }
            val folderName = configFile.parentDirName?.takeIf { it.isNotBlank() }
                ?: dirKey.substringAfterLast('/').ifBlank { "Qwen4-MoE-TensorFold" }
            val sanitizedId = folderName.lowercase()
                .replace(Regex("[^a-z0-9._-]+"), "-")
                .trim('-')
                .ifBlank { "qwen4-tensorfold" }

            packs.add(
                TensorFoldPackInfo(
                    dirKey = dirKey,
                    folderName = folderName,
                    modelId = "tf-$sanitizedId",
                    displayName = folderName,
                    primaryFileUri = configFile.uriString,
                    totalSize = allPackFiles.sumOf { it.length },
                    contextWindow = extractContextWindow(configText),
                    family = "qwen4",
                    componentUris = allPackFiles.map { it.uriString }.toSet(),
                ),
            )
        }
        return packs
    }

    private fun normalizeDir(dirKey: String): String =
        dirKey.replace('\\', '/').trimEnd('/')
}
