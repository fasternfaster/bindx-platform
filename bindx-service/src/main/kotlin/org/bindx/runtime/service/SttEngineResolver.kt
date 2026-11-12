package org.bindx.runtime.service

import android.content.Context
import java.io.File
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.LiveSpeechIn

/** [sttMode] is how BindX runs the engine (same values as HubSttMode.json): Sherpa streams on Lane 4, Whisper is batch. */
internal enum class SttEngineType(val sttMode: String) {
    WHISPER("batch"),
    SHERPA("streaming"),

    /**
     * A multimodal pack whose projector recognises while audio arrives (SPEC STT-05.2). Same `sttMode` as
     * Sherpa, because the lane, the ring and the callbacks are the same; only the engine behind the slot
     * differs, and nothing above the lane is allowed to care. When the pack is also the text model, the same
     * weights stay resident and recognition runs in its own key-value slot, as speech-out does.
     */
    LLAMA_LIVE("streaming"),
}

internal object SttEngineResolver {

    /** Shown when a selected model's files do not publish streaming or batch. */
    fun unclassifiedMessage(modelId: String): String = "STT model $modelId files do not say streaming or batch."

    /**
     * Engine from the files. A null model is the whisper route used before "No STT model is installed".
     * A model whose files do not say throws.
     */
    fun resolve(model: LocalModelEntity?, context: Context? = null): SttEngineType {
        if (model == null) return SttEngineType.WHISPER
        return detect(model, context) ?: throw IllegalStateException(unclassifiedMessage(model.modelId))
    }

    /** The folder this model names, when the model is a folder. Nothing beside it is considered. */
    private fun modelFolder(model: LocalModelEntity, context: Context?): File? {
        val raw = if (model.fileUriString.startsWith("file://", ignoreCase = true)) {
            model.fileUriString.substring(7)
        } else {
            model.fileUriString
        }
        if (raw.isNotBlank()) {
            val file = File(raw)
            if (file.isDirectory) return file
            // A row is usually the weights file inside a pack folder, addressed through the storage framework
            // as a percent-encoded content URI. Its parent is the pack, and that is where the projector is.
            val decoded = LiveSpeechIn.resolveExistingUriPath(model.fileUriString)?.let { File(it) }
            decoded?.parentFile?.takeIf { it.isDirectory }?.let { return it }
            if (decoded?.isDirectory == true) return decoded
            file.parentFile?.takeIf { file.isFile && file.extension.equals("gguf", true) && !file.name.contains("mmproj") }
                ?.let { return it }
        }
        if (model.modelId.isNotBlank()) {
            for (dir in listOf(
                File("/sdcard/Documents/LLM Models/${model.modelId}"),
                runCatching { context?.filesDir }.getOrNull()?.let { File(it, "models/${model.modelId}") },
                runCatching { context?.getExternalFilesDir(null) }.getOrNull()
                    ?.let { File(it, "models/${model.modelId}") },
            )) {
                if (dir != null && dir.isDirectory) return dir
            }
        }
        return null
    }

    /**
     * The engine from the model's files only (weight file extension, or a Sherpa pack's tokens.txt), or null when
     * the files do not say. No model names. Used for the catalog's sttMode, which is omitted when null.
     */
    fun detect(model: LocalModelEntity, context: Context? = null): SttEngineType? {
        // (live packs are read last - see below)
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

        // 4. A pack that declares a streaming audio encoder in its own headers (SPEC STT-05.2). Last on
        //    purpose: it may only ever turn an "the files do not say" into an answer, never re-classify a
        //    folder Whisper or Sherpa already claimed, and it never looks beside the model - a Whisper .bin
        //    stored in a folder that also holds a GGUF pair is not that GGUF's pack.
        modelFolder(model, context)?.let { if (LiveSpeechIn.isLive(it)) return SttEngineType.LLAMA_LIVE }

        // 5. DocumentFile check if content:// tree URI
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
