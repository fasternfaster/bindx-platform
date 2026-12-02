package org.bindx.runtime.storage

import java.io.File

/**
 * Does this model folder recognise speech while it arrives (SPEC STT-05.2)?
 *
 * Determined by the projector GGUF's `clip.has_audio_encoder` + `clip.projector_type` metadata
 * (matching upstream `llama.cpp` `mtmd_support_audio_stream`), never by model names.
 */
internal object LiveSpeechIn {

    /**
     * Projector types supported by `mtmd_support_audio_stream` in upstream `llama.cpp`
     * (`tools/mtmd/mtmd-impl.h` / `mtmd.cpp`).
     */
    private val STREAMING_AUDIO_PROJECTOR_TYPES = setOf(
        "voxtral_rt",
        "lfm3a",
        "gemma4a",
        "higgs_audio",
        "vibevoice_asr",
        "moshi",
    )

    private fun isStreamingProjector(
        weightsInfo: WeightFileInspector.GgufInfo,
        projInfo: WeightFileInspector.GgufInfo,
    ): Boolean {
        if (projInfo.hasAudioEncoder != true) return false
        val projType = (projInfo.audioProjectorType ?: projInfo.projectorType)?.trim()?.lowercase()
        if (!projType.isNullOrEmpty()) {
            return projType in STREAMING_AUDIO_PROJECTOR_TYPES
        }
        // Legacy/synthetic GGUFs that omit clip.projector_type fall back to Lfm3Family header metadata.
        return Lfm3Family.hearsLive(Lfm3Family.variant(weightsInfo))
    }

    /** Where the model library lives on device; matches the folders the worker and the picker use. */
    private const val EXTERNAL_ROOT = "/sdcard"

    /**
     * The real path a catalog URI names, or null. A row imported through the storage framework stores
     * `content://…externalstorage.documents/…/primary%3ADocuments%2F…` - percent-encoded, with the volume baked
     * into the document id - while a row imported as a plain file stores `file:///sdcard/…`. Room keeps both
     * verbatim, so every consumer that wants the folder a pack lives in has to decode them the same way
     * (SPEC STT-05.2 reads the pack's own files, and cannot do that without finding them).
     */
    fun decodeUriToPath(uriString: String): String? {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty()) return null
        // A document URI is volume-relative ("primary:Documents/…") and needs the external root put back; a
        // file URI is already absolute and must not be re-rooted, or "/sdcard" ends up twice.
        val isDocument = trimmed.contains("/document/") || trimmed.contains("/tree/")
        val raw = when {
            trimmed.contains("/document/") -> trimmed.substringAfterLast("/document/")
            trimmed.contains("/tree/") -> trimmed.substringAfterLast("/tree/")
            trimmed.startsWith("file://") -> trimmed.removePrefix("file://")
            trimmed.startsWith("content://") -> null
            trimmed.startsWith("/") -> trimmed
            else -> null
        } ?: return null
        val decoded = percentDecode(raw)
        val path = if (isDocument) {
            File(EXTERNAL_ROOT, decoded.substringAfter(':', decoded).trimStart('/')).path
        } else {
            decoded
        }
        return path.takeIf { it.isNotBlank() && it != File(EXTERNAL_ROOT).path }
    }

    /** [decodeUriToPath] plus the honesty check: null unless that path is actually there. */
    fun resolveExistingUriPath(uriString: String): String? = decodeUriToPath(uriString)?.let { if (File(it).isFile || File(it).isDirectory) it else null }

    /** Percent-decoding without `Uri`, which is not available to a JVM unit test. */
    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value.replace('/', File.separatorChar)
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3)
                val code = hex.toIntOrNull(16)
                if (code == null) {
                    out.append(c)
                    i++
                } else {
                    out.append(code.toInt().toChar())
                    i += 3
                }
            } else {
                out.append(if (c == '/') File.separatorChar else c)
                i++
            }
        }
        return out.toString()
    }

    /**
     * The weights GGUF of a folder: prefers explicit `entry_points.weights` (or `model`) in `bindx.json`,
     * falling back to a single non-mmproj `.gguf` in the folder when omitted (SPEC AST-02.1).
     */
    fun weightsFile(folder: File): File? {
        ManifestPackGrouper.readManifestJson(folder)?.optJSONObject("entry_points")?.let { ep ->
            val rel = ep.optString(Lfm3DepthManifest.ENTRY_WEIGHTS).ifBlank { ep.optString("model") }
            if (rel.isNotBlank()) return ManifestPackGrouper.resolveEntryFile(folder, rel)
        }
        return folder.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && !isProjector(f.name) }
            ?.firstOrNull()
    }

    /**
     * The projector GGUF of a folder: prefers explicit `entry_points.mmproj` in `bindx.json`,
     * falling back to the single `mmproj*.gguf` in the folder when omitted (SPEC AST-02.1).
     */
    fun projectorFile(folder: File): File? {
        ManifestPackGrouper.readManifestJson(folder)?.optJSONObject("entry_points")?.let { ep ->
            val rel = ep.optString("mmproj")
            if (rel.isNotBlank()) return ManifestPackGrouper.resolveEntryFile(folder, rel)
        }
        return folder.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && isProjector(f.name) }
            ?.firstOrNull()
    }

    private fun isProjector(name: String) = name.contains("mmproj", ignoreCase = true)

    /**
     * True when the folder holds an LFM3 pack that hears. Reads only the two GGUF headers; never a filename
     * other than the weights/projector split, and never a model name.
     */
    fun isLive(folder: File): Boolean {
        val weights = weightsFile(folder) ?: return false
        val projector = projectorFile(folder) ?: return false
        val info = weights.inputStream().use { WeightFileInspector.inspectGgufInfo(it, weights.name) } ?: return false
        val proj = projector.inputStream().use { WeightFileInspector.inspectGgufInfo(it, projector.name) } ?: return false
        return isStreamingProjector(info, proj)
    }

    /** SAF-compatible [weightsFile] equivalent. */
    fun weightsEntry(accessor: SafPackAccessor): SafPackAccessor.Entry? {
        ManifestPackGrouper.readManifestJson(accessor)?.optJSONObject("entry_points")?.let { ep ->
            val rel = ep.optString(Lfm3DepthManifest.ENTRY_WEIGHTS).ifBlank { ep.optString("model") }
            if (rel.isNotBlank() && accessor.exists(rel)) {
                return SafPackAccessor.Entry(name = rel.substringAfterLast('/'), relPath = rel)
            }
        }
        return accessor.listFiles()
            .firstOrNull { it.name.endsWith(".gguf", ignoreCase = true) && !isProjector(it.name) }
    }

    /** SAF-compatible [projectorFile] equivalent. */
    fun projectorEntry(accessor: SafPackAccessor): SafPackAccessor.Entry? {
        ManifestPackGrouper.readManifestJson(accessor)?.optJSONObject("entry_points")?.let { ep ->
            val rel = ep.optString("mmproj")
            if (rel.isNotBlank() && accessor.exists(rel)) {
                return SafPackAccessor.Entry(name = rel.substringAfterLast('/'), relPath = rel)
            }
        }
        return accessor.listFiles()
            .firstOrNull { it.name.endsWith(".gguf", ignoreCase = true) && isProjector(it.name) }
    }

    /** SAF-compatible [isLive] equivalent reading GGUF headers through [SafPackAccessor]. */
    fun isLive(accessor: SafPackAccessor): Boolean {
        val weights = weightsEntry(accessor) ?: return false
        val projector = projectorEntry(accessor) ?: return false
        val info = accessor.openInputStream(weights.relPath)
            ?.use { WeightFileInspector.inspectGgufInfo(it, weights.name) }
            ?: return false
        val proj = accessor.openInputStream(projector.relPath)
            ?.use { WeightFileInspector.inspectGgufInfo(it, projector.name) }
            ?: return false
        return isStreamingProjector(info, proj)
    }

    /** True when a `.litertlm` stream's first 64 KB header declares an audio encoder (`tf_lite_audio_encoder`). */
    fun hasLiteRtAudioEncoder(stream: java.io.InputStream): Boolean {
        val buf = ByteArray(65536)
        val read = runCatching { stream.read(buf) }.getOrDefault(-1)
        if (read <= 0) return false
        return String(buf, 0, read, Charsets.ISO_8859_1).contains("tf_lite_audio_encoder", ignoreCase = true)
    }

    fun isLiteRtAudio(file: File): Boolean {
        if (!file.isFile || !file.name.endsWith(".litertlm", ignoreCase = true)) return false
        return runCatching { file.inputStream().use { hasLiteRtAudioEncoder(it) } }.getOrDefault(false)
    }

    fun isLiteRtAudio(context: android.content.Context, uri: android.net.Uri): Boolean {
        val uriStr = uri.toString()
        val decoded = decodeUriToPath(uriStr)
        if (!uriStr.contains(".litertlm", ignoreCase = true) &&
            decoded?.endsWith(".litertlm", ignoreCase = true) != true
        ) {
            return false
        }
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return false)
            return isLiteRtAudio(f)
        }
        if (decoded != null) {
            val f = File(decoded)
            if (f.isFile && f.canRead()) return isLiteRtAudio(f)
        }
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { hasLiteRtAudioEncoder(it) } == true
        }.getOrDefault(false)
    }
}
