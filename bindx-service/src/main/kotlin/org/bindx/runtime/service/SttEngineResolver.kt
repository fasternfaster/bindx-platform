package org.bindx.runtime.service

import android.content.Context
import java.io.File
import org.bindx.runtime.data.db.LocalModelEntity

/** [sttMode] is how BindX runs the engine (same values as HubSttMode.json): Sherpa streams on Lane 4, Whisper is batch. */
internal enum class SttEngineType(val sttMode: String) {
    WHISPER("batch"),
    SHERPA("streaming"),
}

internal object SttEngineResolver {

    /**
     * Deterministically resolves whether an STT catalog model uses Sherpa-ONNX
     * (transducer directory pack with tokens.txt + ONNX graphs) or Whisper (whisper.cpp GGML/GGUF binary).
     */
    fun resolve(model: LocalModelEntity?, context: Context? = null): SttEngineType {
        if (model == null) return SttEngineType.WHISPER
        detect(model, context)?.let { return it }

        // Legacy routing for packs whose files could not be inspected: explicit engine identifier in the model ID.
        if (model.modelId.contains("sherpa", ignoreCase = true) || model.modelId.contains("zipformer", ignoreCase = true)) {
            return SttEngineType.SHERPA
        }

        return SttEngineType.WHISPER
    }

    /**
     * The engine from the model's files only (weight file extension, or a Sherpa pack's tokens.txt), or null when
     * the files do not say. No model names. Used for the catalog's sttMode, which is omitted when null.
     */
    fun detect(model: LocalModelEntity, context: Context? = null): SttEngineType? {
        // 1. File extension check: Whisper models are standalone binary weight files (.bin, .ggml, .pt, .gguf)
        val cleanUri = model.fileUriString.lowercase()
        val leaf = cleanUri.substringAfterLast('/').substringAfterLast('\\')
        if (leaf.endsWith(".bin") || leaf.endsWith(".ggml") || leaf.endsWith(".pt")) {
            return SttEngineType.WHISPER
        }

        // 2. Direct artifact check: A Sherpa pack is a directory containing tokens.txt
        val rawPath = if (model.fileUriString.startsWith("file://", ignoreCase = true)) {
            model.fileUriString.substring(7)
        } else {
            model.fileUriString
        }
        if (rawPath.isNotBlank()) {
            val file = File(rawPath)
            if (file.isDirectory && File(file, "tokens.txt").exists()) {
                return SttEngineType.SHERPA
            }
            val parent = file.parentFile
            if (parent != null && File(parent, "tokens.txt").exists()) {
                return SttEngineType.SHERPA
            }
        }

        // 3. Check standard model storage locations for tokens.txt
        if (model.modelId.isNotBlank()) {
            val defaultDoc = File("/sdcard/Documents/LLM Models/${model.modelId}")
            if (defaultDoc.isDirectory && File(defaultDoc, "tokens.txt").exists()) {
                return SttEngineType.SHERPA
            }
            val appFiles = runCatching { context?.filesDir }.getOrNull()
            if (appFiles != null) {
                val appDir = File(appFiles, "models/${model.modelId}")
                if (appDir.isDirectory && File(appDir, "tokens.txt").exists()) {
                    return SttEngineType.SHERPA
                }
            }
            val extFiles = runCatching { context?.getExternalFilesDir(null) }.getOrNull()
            if (extFiles != null) {
                val extDir = File(extFiles, "models/${model.modelId}")
                if (extDir.isDirectory && File(extDir, "tokens.txt").exists()) {
                    return SttEngineType.SHERPA
                }
            }
        }

        // 4. DocumentFile check if content:// tree URI
        if (context != null && model.fileUriString.startsWith("content://", ignoreCase = true)) {
            try {
                val uri = android.net.Uri.parse(model.fileUriString)
                val doc = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri)
                if (doc != null && doc.isDirectory && doc.findFile("tokens.txt") != null) {
                    return SttEngineType.SHERPA
                }
            } catch (_: Exception) {
            }
        }

        return null
    }
}
