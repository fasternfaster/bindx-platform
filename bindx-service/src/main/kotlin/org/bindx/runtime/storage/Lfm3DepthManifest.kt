package org.bindx.runtime.storage

import java.io.File
import java.net.URLDecoder
import org.json.JSONObject

/**
 * LFM3 speech-out graph declared beside the weights GGUF.
 *
 * A QAIRT conversion is chipset-specific. The folder's `bindx.json` names the graph for TTS
 * and that chipset: `tts_sm8750` is `tts-sm8750.onnx`, and `tts_sm8750_context` is `tts-sm8750.bin`.
 * [BACKEND_KEY] is `npu` (that graph) or `gguf` (the speech graph inside the mmproj, on llama.cpp).
 * When the entry for this device exists and the key is absent, `npu` is the default. A stored `htp`
 * is the same choice as `npu`. A tuning override replaces the manifest. No path is built in.
 * Another chipset's entry is not opened.
 */
internal object Lfm3DepthManifest {
    const val ENGINE_LLAMA = "LLAMA_CPP"
    const val ENTRY_WEIGHTS = "weights"
    const val BACKEND_KEY = "tts_backend"
    const val NPU = "npu"
    const val GGUF = "gguf"

    /** First tuning control stored this. Read as [NPU]. */
    const val HTP = "htp"

    data class Choice(
        val backend: String,
        val directory: File?,
        val wrapper: File?,
        val contextBin: File?,
        val error: String?,
    )

    fun gguf(): Choice = Choice(GGUF, null, null, null, null)

    /** `sm8750` from `SM8750` or `SM8750`. Empty when the SoC string has no letters or digits. */
    fun socToken(socModel: String): String = socModel.uppercase().filter { it.isLetterOrDigit() }.lowercase()

    /**
     * Speech-rule tokens from `tts_rules`. Only `numbers` is accepted.
     * Unknown tokens are ignored. Empty when the manifest has no list.
     */
    fun ttsRules(modelUri: String?, context: android.content.Context? = null): String {
        val dir = modelDirectory(modelUri)
        val fileJson = dir?.let { ManifestPackGrouper.readManifestJson(it) }
        val json = fileJson ?: run {
            if (context == null || modelUri.isNullOrBlank()) return ""
            val accessor = SafPackAccessor.fromUri(context, android.net.Uri.parse(modelUri))
            ManifestPackGrouper.readManifestJson(accessor) ?: return ""
        }
        return parseTtsRules(json)
    }

    private fun parseTtsRules(json: JSONObject): String {
        if (json.optInt("manifest_version", 0) < 1) return ""
        val arr = json.optJSONArray("tts_rules") ?: return ""
        val kept = ArrayList<String>(1)
        for (i in 0 until arr.length()) {
            val token = arr.optString(i).trim().lowercase()
            if (token == "numbers" && token !in kept) kept.add(token)
        }
        return kept.joinToString(",")
    }

    /** Manifest key for this device, for example `tts_sm8750`. */
    fun entryKey(socModel: String): String = "tts_${socToken(socModel)}"

    fun contextKey(socModel: String): String = "${entryKey(socModel)}_context"

    /** `npu` or `gguf`. A stored `htp` is `npu`. Anything else is ignored. */
    fun normalizeBackend(raw: String?): String? = when (raw?.lowercase()) {
        NPU, HTP -> NPU
        GGUF -> GGUF
        else -> null
    }

    /**
     * Manifest backend when this folder declares a TTS graph for [socModel], otherwise null.
     * `npu` when the entry exists and [BACKEND_KEY] is absent.
     */
    fun peek(modelUri: String?, socModel: String, context: android.content.Context? = null): String? {
        val dir = modelDirectory(modelUri)
        val read = read(dir, socModel) ?: run {
            if (context == null || modelUri.isNullOrBlank()) return null
            val accessor = SafPackAccessor.fromUri(context, android.net.Uri.parse(modelUri))
            ManifestPackGrouper.readManifestJson(accessor)?.let { parseRead(it, socModel) }
        } ?: return null
        if (read.wrapperName.isNullOrBlank()) return null
        return read.backend ?: NPU
    }

    /**
     * [override] is the Model Tuning value (`npu`, legacy `htp`, or `gguf`), or null to follow the manifest.
     * `npu` with no entry for [socModel], a missing wrapper, a missing context binary, or a wrapper that
     * does not name that binary is an error. `gguf` never requires those files.
     */
    fun resolve(
        modelUri: String?,
        override: String?,
        socModel: String,
        context: android.content.Context? = null,
    ): Choice {
        val dir = modelDirectory(modelUri)
        val accessor = if (context != null && !modelUri.isNullOrBlank()) {
            SafPackAccessor.fromUri(context, android.net.Uri.parse(modelUri))
        } else {
            null
        }
        val read = read(dir, socModel)
            ?: accessor?.let { ManifestPackGrouper.readManifestJson(it) }?.let { parseRead(it, socModel) }
        val hasEntry = !read?.wrapperName.isNullOrBlank()
        val picked = normalizeBackend(override)
            ?: read?.backend
            ?: if (hasEntry) NPU else GGUF
        if (picked == GGUF) return gguf()
        val label = socLabel(socModel)
        if (dir == null && accessor == null) {
            return npuError("the loaded model has no readable folder, so the bundled TTS graph cannot be opened")
        }
        if (!hasEntry) {
            return npuError("this model's manifest has no TTS graph for $label")
        }
        val token = socToken(socModel)
        val expectedOnnx = "tts-$token.onnx"
        val expectedBin = "tts-$token.bin"
        val wrapperName = read?.wrapperName.orEmpty()
        if (!wrapperName.equals(expectedOnnx, ignoreCase = true)) {
            return npuError("TTS graph for $label must be $expectedOnnx")
        }
        val contextName = read?.contextName
        if (!contextName.isNullOrBlank() && !contextName.equals(expectedBin, ignoreCase = true)) {
            return npuError("TTS context binary for $label must be $expectedBin")
        }
        if (contextName.isNullOrBlank()) {
            val prefix = dir?.let { File(it, expectedBin).absolutePath } ?: expectedBin
            return npuError("missing $prefix")
        }
        val directOnnx = dir?.let { File(it, wrapperName) }
            ?.takeIf { it.parentFile?.absolutePath == dir.absolutePath && it.isFile && runCatching { it.inputStream().use { true } }.getOrDefault(false) }
        val directBin = dir?.let { File(it, contextName) }
            ?.takeIf { it.parentFile?.absolutePath == dir.absolutePath && it.isFile && runCatching { it.inputStream().use { true } }.getOrDefault(false) }
        val onnx = directOnnx ?: if (accessor != null && context != null && !modelUri.isNullOrBlank()) {
            accessor.stageFile(context, modelUri, wrapperName)
        } else {
            null
        } ?: return npuError("missing ${dir?.let { File(it, expectedOnnx).absolutePath } ?: expectedOnnx}")
        val bin = directBin ?: if (accessor != null && context != null && !modelUri.isNullOrBlank()) {
            accessor.stageFile(context, modelUri, contextName)
        } else {
            null
        } ?: return npuError("missing ${dir?.let { File(it, expectedBin).absolutePath } ?: expectedBin}")
        val named = contextName.toByteArray(Charsets.ISO_8859_1)
        if (!onnx.readBytes().containsSlice(named)) {
            return npuError("TTS graph ${onnx.name} does not name $contextName")
        }
        return Choice(NPU, onnx.parentFile ?: dir, onnx, bin, null)
    }

    /** Parent directory of a file URI or path, or the canonical storage path of a content URI. */
    fun modelDirectory(uriOrPath: String?): File? {
        if (uriOrPath.isNullOrBlank()) return null
        if (uriOrPath.startsWith("file:")) {
            val file = runCatching { File(java.net.URI(uriOrPath)) }.getOrNull()
            if (file != null) {
                val dir = if (file.isDirectory) file else file.parentFile
                if (dir != null && dir.isDirectory) return dir
            }
        }
        val decoded = try {
            URLDecoder.decode(uriOrPath, "UTF-8")
        } catch (_: Exception) {
            uriOrPath
        }
        if (!decoded.contains("://")) {
            val file = File(decoded)
            val dir = if (file.isDirectory) file else file.parentFile
            if (dir != null && dir.isDirectory) return dir
        }
        val canon = ModelFolderUris.getCanonicalPath(decoded)
        if (canon.isBlank()) return null
        for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
            val file = File("$prefix/$canon")
            val dir = if (file.isDirectory) file else file.parentFile
            if (dir != null && dir.isDirectory) return dir
        }
        return null
    }

    private fun npuError(message: String): Choice = Choice(NPU, null, null, null, message)

    private fun socLabel(socModel: String): String {
        val token = socToken(socModel)
        return if (token.isEmpty()) "this device" else token.uppercase()
    }

    private data class Read(val wrapperName: String?, val contextName: String?, val backend: String?)

    private fun read(dir: File?, socModel: String): Read? {
        if (dir == null || !dir.isDirectory) return null
        val manifest = File(dir, ManifestPackGrouper.MANIFEST_FILE)
        if (!manifest.isFile) return null
        val json = try {
            JSONObject(manifest.readText())
        } catch (_: Exception) {
            return null
        }
        return parseRead(json, socModel)
    }

    private fun parseRead(json: JSONObject, socModel: String): Read? {
        if (json.optInt("manifest_version", 0) < 1) return null
        val points = json.optJSONObject("entry_points")
        val wrapperName = points?.optString(entryKey(socModel))?.takeIf { it.isNotBlank() }
        val contextName = points?.optString(contextKey(socModel))?.takeIf { it.isNotBlank() }
        val backend = normalizeBackend(json.optString(BACKEND_KEY).takeIf { it.isNotBlank() })
        return Read(wrapperName, contextName, backend)
    }

    private fun ByteArray.containsSlice(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        val last = size - needle.size
        for (i in 0..last) {
            var matches = true
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) {
                    matches = false
                    break
                }
            }
            if (matches) return true
        }
        return false
    }
}
