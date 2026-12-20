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
 * Detects HuggingFace safetensors directories compatible with TensorFold Vulkan (`ENG-01.9.2`,
 * `android-0.6`: Qwen 4 MoE, MiniCPM5-15B MoE, Inkling 2 Mini EXL3, LFM3-1.7B, MiniCPM5-2B / Llama),
 * summing shard bytes and suppressing individual shard files from emitting separate catalog rows.
 */
internal object TensorFoldPackDetector {
    private const val CONFIG_FILE = "config.json"
    private const val INDEX_FILE = "model.safetensors.index.json"
    private const val TOKENIZER_FILE = "tokenizer.json"

    fun detectFamily(rawJson: String): String? = runCatching {
        val obj = JSONObject(rawJson)
        val modelType = obj.optString("model_type").lowercase()
        when (modelType) {
            "qwen4_moe" -> return@runCatching "qwen4"
            "minicpm5_moe" -> return@runCatching "minicpm5"
            "inkling2_loop" -> return@runCatching "inkling2"
        }
        val archs = obj.optJSONArray("architectures") ?: return@runCatching null
        for (i in 0 until archs.length()) {
            val arch = archs.optString(i)
            when {
                arch.equals("Qwen4MoeForConditionalGeneration", ignoreCase = true) -> return@runCatching "qwen4"
                arch.equals("MiniCPM5MoEForCausalLM", ignoreCase = true) -> return@runCatching "minicpm5"
                arch.equals("Inkling2LoopForConditionalGeneration", ignoreCase = true) -> return@runCatching "inkling2"
                arch.equals("Lfm3ForCausalLM", ignoreCase = true) -> return@runCatching "lfm3"
                arch.equals("LlamaForCausalLM", ignoreCase = true) -> {
                    return@runCatching if (modelType.contains("minicpm")) "minicpm5" else "llama"
                }
            }
        }
        null
    }.getOrNull()

    fun isTensorFoldConfigJson(rawJson: String): Boolean = detectFamily(rawJson) != null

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

            val hasWeights =
                files.any { it.name.equals(INDEX_FILE, ignoreCase = true) } ||
                    files.any { it.name.endsWith(".safetensors", ignoreCase = true) }
            if (!hasWeights) continue

            val compatDirKey = "$dirKey/tokenizer-compat"
            val compatFiles = byDir[compatDirKey].orEmpty()
            val hasTokenizer =
                files.any { it.name.equals(TOKENIZER_FILE, ignoreCase = true) } ||
                    compatFiles.any { it.name.equals(TOKENIZER_FILE, ignoreCase = true) }
            if (!hasTokenizer) continue

            val configText = runCatching {
                configFile.openStream()?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            val family = if (configText.isNotBlank()) detectFamily(configText) else null
            if (family == null) continue

            val allPackFiles = (files + compatFiles).distinctBy { it.uriString }
            val folderName = configFile.parentDirName?.takeIf { it.isNotBlank() }
                ?: dirKey.substringAfterLast('/').ifBlank { "TensorFold-Model" }
            val sanitizedId = folderName.lowercase()
                .replace(Regex("[^a-z0-9._-]+"), "-")
                .trim('-')
                .ifBlank { "tensorfold-model" }

            packs.add(
                TensorFoldPackInfo(
                    dirKey = dirKey,
                    folderName = folderName,
                    modelId = "tf-$sanitizedId",
                    displayName = folderName,
                    primaryFileUri = configFile.uriString,
                    totalSize = allPackFiles.sumOf { it.length },
                    contextWindow = extractContextWindow(configText),
                    family = family,
                    componentUris = allPackFiles.map { it.uriString }.toSet(),
                ),
            )
        }
        return packs
    }

    private fun normalizeDir(dirKey: String): String =
        dirKey.replace('\\', '/').trimEnd('/')
}
