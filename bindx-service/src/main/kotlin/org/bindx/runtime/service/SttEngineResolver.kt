package org.bindx.runtime.service

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.ManifestPackGrouper
import org.json.JSONObject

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

    /**
     * A `.litertlm` bundle whose header declares an audio encoder (`tf_lite_audio_encoder`),
     * running pause-triggered phrase-flush transcription on Lane 4.
     */
    LITERT_LIVE("streaming"),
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
        val raw = LiveSpeechIn.decodeUriToPath(model.fileUriString)
            ?: model.fileUriString.removePrefix("file://")
        if (raw.isNotBlank()) {
            val file = File(raw)
            if (file.isDirectory) return file
            val decoded = LiveSpeechIn.resolveExistingUriPath(model.fileUriString)?.let { File(it) }
            decoded?.parentFile?.takeIf { it.isDirectory }?.let { return it }
            if (decoded?.isDirectory == true) return decoded
            file.parentFile?.takeIf { file.isFile && file.extension.equals("gguf", true) && !file.name.contains("mmproj") }
                ?.let { return it }
        }
        if (model.modelId.isNotBlank()) {
            val roots = storageRoots(context)
            roots.map { File(it, model.modelId) }.firstOrNull { it.isDirectory }?.let { return it }
            roots.forEach { root ->
                findManifestFolderById(root, model.modelId)?.let { return it }
            }
        }
        return null
    }

    private fun storageRoots(context: Context?): List<File> = listOfNotNull(
        File("/sdcard/Documents/LLM Models"),
        runCatching { context?.filesDir?.let { File(it, "models") } }.getOrNull(),
        runCatching { context?.getExternalFilesDir(null)?.let { File(it, "models") } }.getOrNull(),
    )

    private fun findManifestFolderById(root: File, modelId: String): File? {
        if (!root.isDirectory) return null
        val children = root.listFiles()?.filter { it.isDirectory } ?: return null
        children.firstOrNull { ManifestPackGrouper.readManifestId(it).equals(modelId, ignoreCase = true) }?.let { return it }
        for (sub in children) {
            sub.listFiles()?.filter { it.isDirectory }?.firstOrNull {
                ManifestPackGrouper.readManifestId(it).equals(modelId, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private fun engineFromManifestDir(dir: File): SttEngineType? {
        val engine = ManifestPackGrouper.readEngine(dir) ?: return null
        return when {
            engine.equals(ManifestPackGrouper.ENGINE_SHERPA, ignoreCase = true) &&
                ManifestPackGrouper.isSherpaPack(dir) -> SttEngineType.SHERPA
            engine.equals(ManifestPackGrouper.ENGINE_WHISPER, ignoreCase = true) -> SttEngineType.WHISPER
            else -> null
        }
    }

    private const val PREFS_NAME = "stt_engine_caps"
    private const val NONE_SENTINEL = "NONE"
    private val cache = ConcurrentHashMap<String, String>()

    fun invalidateCache(context: Context? = null) {
        cache.clear()
        runCatching { context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()?.clear()?.apply() }
    }

    /**
     * The engine from the model's files only (weight file extension, or canonical `bindx.json` manifest),
     * or null when the files do not say. No filename heuristics. Used for catalog `sttMode`.
     */
    fun detect(model: LocalModelEntity, context: Context? = null): SttEngineType? {
        if (model.isCloud || model.fileUriString.startsWith("webapi://")) {
            return null
        }
        val key = "${model.modelId}|${model.fileUriString}|${model.sizeBytes}"
        cache[key]?.let { cached ->
            return if (cached == NONE_SENTINEL) null else runCatching { SttEngineType.valueOf(cached) }.getOrNull()
        }
        val prefs = runCatching { context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        val persisted = prefs?.getString(key, null)
        if (persisted == NONE_SENTINEL && !model.fileUriString.startsWith("content://", ignoreCase = true)) {
            cache[key] = persisted
            return null
        }
        val persistedType = persisted?.let { name -> SttEngineType.entries.firstOrNull { it.name == name } }
        if (persistedType != null) {
            cache[key] = persistedType.name
            return persistedType
        }

        val detected = detectUncached(model, context)
        val encoded = detected?.name ?: NONE_SENTINEL
        cache[key] = encoded
        prefs?.edit()?.putString(key, encoded)?.apply()
        return detected
    }

    private fun detectUncached(model: LocalModelEntity, context: Context? = null): SttEngineType? {
        // 1. Standalone Whisper binary weight extensions or GGML magic header (0x67676d6c / "lmgg")
        val cleanUri = model.fileUriString.lowercase()
        val leaf = cleanUri.substringAfterLast('/').substringAfterLast('\\')
        if (leaf.endsWith(".bin") || leaf.endsWith(".ggml") || leaf.endsWith(".pt")) {
            return SttEngineType.WHISPER
        }
        if (isWhisperGgmlMagic(model, context)) {
            return SttEngineType.WHISPER
        }

        // 2. Canonical bindx.json check at resolved path or parent directory
        val rawPath = LiveSpeechIn.decodeUriToPath(model.fileUriString)
            ?: model.fileUriString.removePrefix("file://")
        if (cleanUri.contains(".litertlm") || leaf.endsWith(".litertlm")) {
            if (context != null && model.fileUriString.startsWith("content://", ignoreCase = true)) {
                if (LiveSpeechIn.isLiteRtAudio(context, android.net.Uri.parse(model.fileUriString))) {
                    return SttEngineType.LITERT_LIVE
                }
            } else if (rawPath.isNotBlank() && LiveSpeechIn.isLiteRtAudio(File(rawPath))) {
                return SttEngineType.LITERT_LIVE
            }
        }
        if (rawPath.isNotBlank()) {
            val file = File(rawPath)
            if (file.isDirectory) {
                engineFromManifestDir(file)?.let { return it }
            }
            file.parentFile?.takeIf { it.isDirectory }?.let { parent ->
                engineFromManifestDir(parent)?.let { return it }
            }
        }

        // 3. Check standard model storage locations by modelId folder or manifest id
        if (model.modelId.isNotBlank()) {
            val roots = storageRoots(context)
            for (root in roots) {
                val direct = File(root, model.modelId)
                if (direct.isDirectory) {
                    engineFromManifestDir(direct)?.let { return it }
                }
                findManifestFolderById(root, model.modelId)?.let { dir ->
                    engineFromManifestDir(dir)?.let { return it }
                }
            }
        }

        // 4. SafPackAccessor check if content:// URI (read canonical bindx.json via SAF)
        if (context != null && model.fileUriString.startsWith("content://", ignoreCase = true)) {
            try {
                val uri = android.net.Uri.parse(model.fileUriString)
                val accessor = org.bindx.runtime.storage.SafPackAccessor.fromUri(context, uri)
                val json = ManifestPackGrouper.readManifestJson(accessor)
                if (json != null) {
                    val engine = json.optString("engine")
                    if (engine.equals(ManifestPackGrouper.ENGINE_SHERPA, ignoreCase = true)) {
                        val ep = json.optJSONObject("entry_points")
                        val complete = ep != null &&
                            listOf("encoder", "decoder", "joiner", "tokens").all { k -> ep.optString(k).isNotBlank() }
                        if (complete) return SttEngineType.SHERPA
                    } else if (engine.equals(ManifestPackGrouper.ENGINE_WHISPER, ignoreCase = true)) {
                        return SttEngineType.WHISPER
                    }
                }
                if (LiveSpeechIn.isLive(accessor)) return SttEngineType.LLAMA_LIVE
            } catch (_: Exception) {
            }
        }

        // 5. A pack that declares a streaming audio encoder in its own headers (SPEC STT-05.2).
        modelFolder(model, context)?.let { if (LiveSpeechIn.isLive(it)) return SttEngineType.LLAMA_LIVE }

        return null
    }

    private fun isWhisperGgmlMagic(model: LocalModelEntity, context: Context?): Boolean {
        val header = ByteArray(4)
        val bytesRead = runCatching {
            if (context != null && model.fileUriString.startsWith("content://", ignoreCase = true)) {
                context.contentResolver.openInputStream(android.net.Uri.parse(model.fileUriString))?.use { input ->
                    input.read(header)
                } ?: -1
            } else {
                val path = LiveSpeechIn.decodeUriToPath(model.fileUriString)
                    ?: model.fileUriString.removePrefix("file://")
                val file = File(path)
                if (file.isFile && file.canRead()) {
                    file.inputStream().use { input -> input.read(header) }
                } else {
                    -1
                }
            }
        }.getOrDefault(-1)
        return bytesRead == 4 &&
            header[0] == 0x6c.toByte() &&
            header[1] == 0x6d.toByte() &&
            header[2] == 0x67.toByte() &&
            header[3] == 0x67.toByte()
    }
}
