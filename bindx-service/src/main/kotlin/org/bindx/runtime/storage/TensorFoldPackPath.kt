package org.bindx.runtime.storage

import java.io.File
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Resolves a TensorFold sharded safetensors/NVFP4 catalog URI to its directory on disk
 * (`ENG-01.9.2`), mirroring [org.bindx.runtime.engine.DiffusionPackPath].
 */
internal object TensorFoldPackPath {
    private const val EXTERNAL_ROOT = "/sdcard"

    fun directory(modelUri: String): String? {
        val path = LiveSpeechIn.decodeUriToPath(modelUri) ?: return null
        val file = File(path)
        val name = file.name
        val dir =
            if (name.endsWith(".json", ignoreCase = true) || name.endsWith(".safetensors", ignoreCase = true)) {
                file.parentFile
            } else {
                file
            } ?: return null
        val dirPath = dir.path
        if (dirPath.isBlank() || dirPath == File(EXTERNAL_ROOT).path) return null
        return dirPath
    }

    fun isTensorFoldDir(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val configFile = File(dir, "config.json")
        if (!configFile.isFile) return false
        val hasWeights =
            File(dir, "model.safetensors.index.json").isFile ||
                File(dir, "hf_quant_config.json").isFile ||
                dir.listFiles()?.any { it.isFile && it.name.endsWith(".safetensors", ignoreCase = true) } == true
        if (!hasWeights) return false
        val hasTokenizer =
            File(dir, "tokenizer.json").isFile ||
                File(dir, "tokenizer-compat/tokenizer.json").isFile
        if (!hasTokenizer) return false
        val text = runCatching { configFile.readText() }.getOrNull().orEmpty()
        return text.isNotBlank() && TensorFoldPackDetector.isTensorFoldConfigJson(text)
    }

    fun isTensorFoldUri(modelUri: String): Boolean {
        val dirPath = directory(modelUri) ?: return false
        return isTensorFoldDir(File(dirPath))
    }

    fun isTensorFoldModel(model: LocalModelEntity): Boolean {
        val cleanLeaf = model.fileUriString
            .substringBefore('?')
            .substringBefore('#')
            .lowercase()
            .trimEnd('/')
            .substringAfterLast('/')
            .substringAfterLast('\\')
        if (cleanLeaf == "config.json" || cleanLeaf.endsWith("%2fconfig.json")) {
            return true
        }
        return isTensorFoldUri(model.fileUriString)
    }
}
