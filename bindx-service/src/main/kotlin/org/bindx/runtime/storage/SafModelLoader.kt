package org.bindx.runtime.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONObject

class SafModelLoader(private val context: Context) {

    data class ModelSidecar(
        val id: String,
        val displayName: String?,
        val modality: String?,
        val tier: String,
        val contextWindow: Int,
        val engine: String,
        /** Comma-separated modality tags for UI chips (may include ANY_TO_ANY / extras). */
        val modalitiesCsv: String = ""
    )

    fun persistUriPermission(treeUri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        } catch (_: Exception) {
            // Might already be persisted or not granted
        }
    }

    fun scanFolder(treeUri: Uri): List<LocalModelEntity> {
        if (treeUri.scheme == "file" || treeUri.scheme == null) {
            val path = treeUri.path ?: treeUri.toString()
            return scanDirectory(java.io.File(path))
        }

        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val allFiles = mutableListOf<DocumentFile>()

        fun collectFilesRecursively(dir: DocumentFile, depth: Int = 0) {
            if (depth > 4) return
            dir.listFiles().forEach { f ->
                if (f.isDirectory) {
                    collectFilesRecursively(f, depth + 1)
                } else {
                    val n = f.name ?: ""
                    if (!n.endsWith(".ignore") && !n.endsWith(".tmp")) {
                        allFiles.add(f)
                    }
                }
            }
        }
        try {
            collectFilesRecursively(root)
        } catch (e: Exception) {
            android.util.Log.w("SafModelLoader", "Failed listing files in $treeUri: ${e.message}")
        }

        val sidecarMap = mutableMapOf<String, ModelSidecar>()

        // Pass 1: Parse JSON sidecar metadata
        allFiles.filter { it.name?.endsWith(".json") == true }.forEach { file ->
            try {
                val content = context.contentResolver.openInputStream(file.uri)?.bufferedReader().use { it?.readText() }
                ingestSidecarJson(sidecarMap, file.name ?: "", content)
            } catch (_: Exception) {}
        }

        // Pass 2: Separate auxiliary multimodal projectors (mmproj) from base models
        val mmprojFiles = allFiles.filter { it.name?.contains("mmproj", ignoreCase = true) == true }

        val models = mutableListOf<LocalModelEntity>()
        allFiles.filter { file ->
            val name = file.name ?: ""
            !name.contains("mmproj", ignoreCase = true) && (
                name.endsWith(".gguf") || name.endsWith(".bin") || name.endsWith(".task") ||
                name.endsWith(".onnx") || name.endsWith(".tflite") || name.endsWith(".safetensors")
            )
        }.forEach { weightFile ->
            val fullName = weightFile.name ?: return@forEach
            val baseName = fullName.substringBeforeLast(".")
            val sidecar = lookupSidecar(sidecarMap, fullName)

            // Match projector: by common model prefix or single folder projector
            val matchingProjector = mmprojFiles.find { proj ->
                val projName = proj.name ?: ""
                val prefix = baseName.take(6).lowercase()
                projName.lowercase().contains(prefix) || mmprojFiles.size == 1
            }

            val fileModality = try {
                context.contentResolver.openInputStream(weightFile.uri)?.use { stream ->
                    WeightFileInspector.inspect(stream, fullName)
                }
            } catch (_: Exception) {
                null
            }
            val modality = ModelModalityClassifier.resolveModality(
                sidecarModality = sidecar?.modality,
                fileModality = fileModality,
                hasProjector = matchingProjector != null
            )

            val tier = sidecar?.tier ?: when {
                weightFile.length() < 800_000_000L -> ModelTier.NANO
                weightFile.length() < 2_000_000_000L -> ModelTier.SMALL
                weightFile.length() < 4_500_000_000L -> ModelTier.MEDIUM
                else -> ModelTier.LARGE
            }

            models.add(
                LocalModelEntity(
                    modelId = baseName,
                    displayName = formatModelDisplayName(sidecar, baseName),
                    modality = modality,
                    tier = tier,
                    contextWindow = sidecar?.contextWindow ?: 2048,
                    fileUriString = weightFile.uri.toString(),
                    sizeBytes = weightFile.length(),
                    isAvailable = Modality.isUsable(modality),
                    pairedProjectorUriString = matchingProjector?.uri?.toString(),
                    hasSidecar = sidecar != null,
                    modalitiesCsv = sidecar?.modalitiesCsv.orEmpty()
                )
            )
        }

        return models
    }

    /**
     * Scans a local filesystem directory recursively (for file:// URIs and test automation).
     */
    fun scanDirectory(dir: java.io.File): List<LocalModelEntity> {
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val allFiles = mutableListOf<java.io.File>()

        fun collectFilesRecursively(f: java.io.File, depth: Int = 0) {
            if (depth > 4) return
            val children = f.listFiles() ?: return
            for (c in children) {
                if (c.isDirectory) {
                    collectFilesRecursively(c, depth + 1)
                } else {
                    if (!c.name.endsWith(".ignore") && !c.name.endsWith(".tmp")) {
                        allFiles.add(c)
                    }
                }
            }
        }
        collectFilesRecursively(dir)

        val sidecarMap = mutableMapOf<String, ModelSidecar>()

        // Pass 1: Parse JSON sidecar metadata
        allFiles.filter { it.name.endsWith(".json") }.forEach { file ->
            try {
                ingestSidecarJson(sidecarMap, file.name, file.readText())
            } catch (_: Exception) {}
        }

        // Pass 2: Separate auxiliary multimodal projectors (mmproj) from base models
        val mmprojFiles = allFiles.filter { it.name.contains("mmproj", ignoreCase = true) }

        val models = mutableListOf<LocalModelEntity>()
        allFiles.filter { file ->
            val name = file.name
            !name.contains("mmproj", ignoreCase = true) && (
                name.endsWith(".gguf") || name.endsWith(".bin") || name.endsWith(".task") ||
                name.endsWith(".onnx") || name.endsWith(".tflite") || name.endsWith(".safetensors")
            )
        }.forEach { file ->
            val baseName = file.name.substringBeforeLast(".")
            val sidecar = lookupSidecar(sidecarMap, file.name)

            // Match projector: by common model prefix or single folder projector
            val matchingProjector = mmprojFiles.find { proj ->
                val projName = proj.name
                val prefix = baseName.take(6).lowercase()
                projName.lowercase().contains(prefix) || mmprojFiles.size == 1
            }

            val fileModality = try {
                file.inputStream().use { WeightFileInspector.inspect(it, file.name) }
            } catch (_: Exception) {
                null
            }
            val modality = ModelModalityClassifier.resolveModality(
                sidecarModality = sidecar?.modality,
                fileModality = fileModality,
                hasProjector = matchingProjector != null
            )

            val tier = sidecar?.tier ?: when {
                file.length() < 800_000_000L -> ModelTier.NANO
                file.length() < 2_000_000_000L -> ModelTier.SMALL
                file.length() < 4_500_000_000L -> ModelTier.MEDIUM
                else -> ModelTier.LARGE
            }

            models.add(
                LocalModelEntity(
                    modelId = baseName,
                    displayName = formatModelDisplayName(sidecar, baseName),
                    modality = modality,
                    tier = tier,
                    contextWindow = sidecar?.contextWindow ?: 2048,
                    fileUriString = fileToUriString(file),
                    sizeBytes = file.length(),
                    isAvailable = Modality.isUsable(modality),
                    pairedProjectorUriString = matchingProjector?.let { fileToUriString(it) },
                    hasSidecar = sidecar != null,
                    modalitiesCsv = sidecar?.modalitiesCsv.orEmpty()
                )
            )
        }

        return models
    }

    private fun ingestSidecarJson(
        sidecarMap: MutableMap<String, ModelSidecar>,
        fileName: String,
        content: String?
    ) {
        if (content.isNullOrEmpty()) return
        val json = JSONObject(content)
        val id = json.optString("id").ifBlank { fileName.removeSuffix(".json") }
        val displayName = json.optString("display_name").ifBlank { json.optString("name") }.takeIf { it.isNotBlank() }
        val modality = ModelModalityClassifier.classifyFromSidecar(json)
        val modalitiesCsv = ModelModalityClassifier.modalitiesCsvFromSidecar(json)
        val sidecar = ModelSidecar(
            id = id,
            displayName = displayName,
            modality = modality,
            tier = json.optString("tier", ModelTier.SMALL),
            contextWindow = ModelModalityClassifier.parseContextWindow(json),
            engine = json.optString("engine", if (modality == Modality.TTS) "PIPER" else "LLAMA_CPP"),
            modalitiesCsv = modalitiesCsv
        )
        ModelModalityClassifier.sidecarLookupKeys(id, fileName).forEach { key ->
            sidecarMap[key] = sidecar
        }
    }

    private fun lookupSidecar(
        sidecarMap: Map<String, ModelSidecar>,
        weightFileName: String
    ): ModelSidecar? {
        val baseName = weightFileName.substringBeforeLast('.')
        return sidecarMap[baseName]
            ?: sidecarMap[weightFileName]
            ?: sidecarMap["config"]
            ?: sidecarMap["model"]
    }

    private fun fileToUriString(file: java.io.File): String {
        return Uri.fromFile(file)?.toString() ?: file.toURI().toString()
    }

    private fun formatModelDisplayName(sidecar: ModelSidecar?, baseName: String): String {
        if (!sidecar?.displayName.isNullOrBlank()) return sidecar!!.displayName
        return baseName.replace("-", " ").replace("_", " ")
    }

    fun applyUserOverrides(models: List<LocalModelEntity>): List<LocalModelEntity> {
        val namePrefs = context.getSharedPreferences("ai_hub_model_display_names", Context.MODE_PRIVATE)
        val classPrefs = context.getSharedPreferences(PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE)
        return models.map { model ->
            val customName = namePrefs.getString("name_${model.modelId}", null)
            val customMod = classPrefs.getString("modality_${model.modelId}", null)
                ?.takeIf { Modality.isUsable(it) }
            var out = model
            if (!customName.isNullOrBlank()) out = out.copy(displayName = customName)
            if (customMod != null) out = out.copy(modality = customMod, isAvailable = true)
            out
        }
    }

    fun getConfiguredFolderUris(): Set<String> {
        val prefs = context.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
        val singleFolderUri = prefs.getString("selected_folder_uri", null)
        val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
        val combined = if (!singleFolderUri.isNullOrBlank() && !savedSet.contains(singleFolderUri)) {
            savedSet + singleFolderUri
        } else {
            savedSet
        }
        val deduped = dedupeFolderUris(combined)
        // Persist collapse when size shrinks or any URI was replaced by a preferred alias.
        val needsPersist = combined.isNotEmpty() && (
            deduped.size < combined.size ||
                deduped != combined ||
                folderDisplayKeys(combined) != folderDisplayKeys(deduped)
            )
        if (needsPersist) {
            prefs.edit().putStringSet("configured_folder_uris", deduped.toHashSet()).apply()
            val singleFolder = prefs.getString("selected_folder_uri", null)
            if (singleFolder != null && singleFolder !in deduped) {
                prefs.edit().putString("selected_folder_uri", deduped.firstOrNull()).apply()
            }
        }
        if (deduped.isNotEmpty()) return deduped
        val defaultDocDir = java.io.File("/sdcard/Documents/LLM Models")
        return if (defaultDocDir.exists()) setOf(Uri.fromFile(defaultDocDir).toString()) else emptySet()
    }

    /**
     * Collapse file:// / content:// (and alternate tree IDs) that share the same
     * display/canonical path. Prefers content:// so persisted SAF grants win.
     */
    fun dedupeFolderUris(uris: Set<String>): Set<String> = Companion.dedupeFolderUris(uris)

    fun dedupeFolderUris(uris: Collection<String>): Set<String> = Companion.dedupeFolderUris(uris)

    /** Remove [targetUri] and every alias that shares its display/canonical path. */
    fun removeFolderAliases(uris: Set<String>, targetUri: String): Set<String> =
        Companion.removeFolderAliases(uris, targetUri)

    /** UI-facing collapse by display label; prefers content:// over file://. */
    fun dedupeByDisplayLabel(uris: Collection<String>): List<String> =
        Companion.dedupeByDisplayLabel(uris)

    private fun folderDisplayKeys(uris: Collection<String>): Set<String> =
        Companion.folderDisplayKeys(uris)

    /**
     * Unified discovery: Scans user-configured SAF tree directories or direct storage paths.
     * Automatically falls back to all configured directories if treeUris is empty.
     */
    fun scanAllAvailableModels(treeUris: Collection<Uri> = emptyList()): List<LocalModelEntity> {
        val urisToScan = if (treeUris.isNotEmpty()) treeUris else getConfiguredFolderUris().map { Uri.parse(it) }
        return urisToScan.flatMap { uri ->
            try {
                scanFolder(uri)
            } catch (e: Exception) {
                android.util.Log.w("SafModelLoader", "Failed scanning folder $uri: ${e.message}")
                emptyList()
            }
        }.distinctBy { it.modelId }
    }

    fun scanAllAvailableModels(treeUri: Uri?): List<LocalModelEntity> {
        return scanAllAvailableModels(if (treeUri != null) listOf(treeUri) else emptyList())
    }

    companion object {
        const val PREFS_MODEL_CLASSIFICATIONS = "ai_hub_model_classifications"

        /** JVM-safe decode (android.net.Uri.decode is null in plain unit tests). */
        fun decodeUri(s: String): String {
            return try {
                java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8.name())
            } catch (_: Exception) {
                s
            }
        }

        fun dedupeFolderUris(uris: Collection<String>): Set<String> {
            val seen = linkedMapOf<String, String>() // display/canonical key -> best URI
            for (uri in uris) {
                if (uri.isBlank()) continue
                val key = normalizeFolderUriKey(uri)
                val existing = seen[key]
                if (existing == null) {
                    seen[key] = uri
                } else if (preferContentUri(uri, existing)) {
                    seen[key] = uri
                }
            }
            return LinkedHashSet(seen.values)
        }

        fun removeFolderAliases(uris: Set<String>, targetUri: String): Set<String> {
            if (targetUri.isBlank()) return uris
            val targetKey = normalizeFolderUriKey(targetUri)
            val targetDisplay = formatDisplayPath(targetUri).trim().lowercase()
            return uris.filterNot { uri ->
                if (uri.isBlank()) return@filterNot true
                normalizeFolderUriKey(uri) == targetKey ||
                    formatDisplayPath(uri).trim().lowercase() == targetDisplay
            }.toSet()
        }

        /**
         * UI-facing collapse by [formatDisplayPath] so twins never render even if
         * prefs briefly still hold aliases. Prefers content:// over file://.
         */
        fun dedupeByDisplayLabel(uris: Collection<String>): List<String> {
            val seen = linkedMapOf<String, String>()
            for (uri in uris) {
                if (uri.isBlank()) continue
                val label = formatDisplayPath(uri).trim().lowercase()
                val existing = seen[label]
                if (existing == null) {
                    seen[label] = uri
                } else if (preferContentUri(uri, existing)) {
                    seen[label] = uri
                }
            }
            return seen.values.toList()
        }

        fun folderDisplayKeys(uris: Collection<String>): Set<String> =
            uris.filter { it.isNotBlank() }.map { normalizeFolderUriKey(it) }.toSet()

        fun preferContentUri(candidate: String, incumbent: String): Boolean {
            val candContent = candidate.startsWith("content://", ignoreCase = true)
            val incContent = incumbent.startsWith("content://", ignoreCase = true)
            return candContent && !incContent
        }

        /** Key by canonical/display path for ALL schemes so file:// + content:// twins collapse. */
        fun normalizeFolderUriKey(uriStr: String): String {
            val canon = getCanonicalPath(uriStr).trim().lowercase()
            if (canon.isNotBlank()) return "path:$canon"
            val display = formatDisplayPath(uriStr).trim().lowercase()
            if (display.isNotBlank()) return "display:$display"
            return decodeUri(uriStr).trim().trimEnd('/').lowercase()
        }

        fun formatDisplayPath(uriString: String): String {
            val decoded = decodeUri(uriString)
            return when {
                decoded.startsWith("content://") -> {
                    val docPart = decoded.substringAfter("/document/", "").ifEmpty {
                        decoded.substringAfter("/tree/", "")
                    }
                    if (docPart.contains(":")) {
                        val volume = docPart.substringBefore(":")
                        val relPath = docPart.substringAfter(":").trimStart('/')
                        val volumePrefix = if (volume.equals("primary", ignoreCase = true)) "Internal Storage" else "SD Card"
                        if (relPath.isNotEmpty()) "$volumePrefix/$relPath" else volumePrefix
                    } else {
                        decoded.substringAfterLast("/")
                    }
                }
                decoded.startsWith("file://") -> {
                    val path = decoded.removePrefix("file://")
                    val clean = when {
                        path.startsWith("/storage/emulated/0/") -> path.removePrefix("/storage/emulated/0/")
                        path.startsWith("/sdcard/") -> path.removePrefix("/sdcard/")
                        else -> path.trimStart('/')
                    }
                    "Internal Storage/$clean"
                }
                else -> decoded
            }
        }

        fun getCanonicalPath(uriStr: String): String {
            val decoded = decodeUri(uriStr).trim()
            val raw = when {
                decoded.startsWith("content://") -> {
                    val doc = decoded.substringAfter("/document/", "").ifEmpty {
                        decoded.substringAfter("/tree/", "")
                    }
                    if (doc.contains(":")) {
                        doc.substringAfter(":")
                    } else {
                        doc.substringAfterLast("/")
                    }
                }
                decoded.startsWith("file://") || decoded.startsWith("/") -> {
                    decoded.removePrefix("file://")
                        .replace("/storage/emulated/0/", "")
                        .replace("/sdcard/", "")
                }
                else -> decoded
            }
            return raw.trim('/')
        }

        fun isModelInFolder(modelFileUri: String, folderUri: String): Boolean {
            val decModel = decodeUri(modelFileUri).trim()
            val decFolder = decodeUri(folderUri).trim()

            // 1. Direct prefix match after decode
            val cleanFolder = decFolder.trimEnd('/')
            if (decModel.startsWith("$cleanFolder/")) return true
            if (decModel.startsWith(cleanFolder)) return true

            // 2. Canonical relative path match
            val modelCanon = getCanonicalPath(decModel)
            val folderCanon = getCanonicalPath(decFolder)
            val modelDirCanon = modelCanon.substringBeforeLast('/', "")

            if (folderCanon.isNotBlank()) {
                // Exact directory match or subdirectory
                if (modelDirCanon == folderCanon || modelDirCanon.startsWith("$folderCanon/")) {
                    return true
                }
                // Match if model directory ends with folder relative path (e.g. Documents/LLM Models matching LLM Models)
                if (modelDirCanon.endsWith("/$folderCanon") || modelDirCanon == folderCanon) {
                    return true
                }
                // Or if folder base name matches model directory leaf (e.g. LLM Models)
                val folderBase = folderCanon.substringAfterLast('/')
                if (folderBase.isNotBlank() && modelDirCanon.endsWith("/$folderBase")) {
                    return true
                }
            }

            return false
        }
    }

    /**
     * Resolves a file or SAF content URI into a detached POSIX file descriptor integer
     * that can be passed directly into JNI mmap().
     */
    fun openNativeFd(fileUri: Uri): Int {
        return try {
            if (fileUri.scheme == "file") {
                val file = java.io.File(fileUri.path ?: "")
                val pfd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                pfd.detachFd()
            } else {
                val pfd = context.contentResolver.openFileDescriptor(fileUri, "r")
                    ?: throw IllegalArgumentException("Cannot open ParcelFileDescriptor for URI: $fileUri")
                pfd.detachFd()
            }
        } catch (e: Exception) {
            android.util.Log.e("SafModelLoader", "Failed to open native FD for URI $fileUri: ${e.message}")
            throw e
        }
    }
}

/**
 * Classifies models from sidecar JSON fields and weight-file metadata only.
 * Filenames are never used as a classification signal.
 */
internal object ModelModalityClassifier {
    const val CLASSIFICATION_SCHEMA = 2

    fun sidecarLookupKeys(id: String, jsonFileName: String): List<String> {
        val keys = linkedSetOf<String>()
        if (id.isNotBlank()) keys.add(id)
        val withoutJson = jsonFileName.removeSuffix(".json")
        if (withoutJson.isNotBlank()) keys.add(withoutJson)
        // Voice configs ship as `voice.onnx.json` next to weight `voice.onnx`
        if (withoutJson.endsWith(".onnx", ignoreCase = true)) {
            keys.add(withoutJson.dropLast(".onnx".length))
        }
        return keys.toList()
    }

    fun classifyFromSidecar(json: JSONObject): String? {
        // Prefer first usable entry when modality is comma-separated or modalities[] is present
        val modalityField = json.optString("modality")
        if (modalityField.contains(',') || modalityField.contains(';')) {
            modalityField.split(',', ';').map { it.trim() }.forEach { part ->
                normalizeKnownModality(part)?.let { return it }
            }
        } else {
            normalizeKnownModality(modalityField)?.let { return it }
        }
        val modalitiesArr = json.optJSONArray("modalities")
        if (modalitiesArr != null) {
            for (i in 0 until modalitiesArr.length()) {
                normalizeKnownModality(modalitiesArr.optString(i))?.let { return it }
            }
        }
        normalizeKnownModality(json.optString("task"))?.let { return it }

        val engine = json.optString("engine")
        when {
            engine.equals("PIPER", ignoreCase = true) -> return Modality.TTS
            engine.equals("WHISPER_CPP", ignoreCase = true) || engine.equals("WHISPER", ignoreCase = true) -> return Modality.STT
            engine.equals("STABLE_DIFFUSION_CPP", ignoreCase = true) ||
                engine.equals("STABLE_DIFFUSION", ignoreCase = true) -> return Modality.TEXT_TO_IMAGE
            engine.equals("LLAMA_CPP", ignoreCase = true) -> return Modality.TEXT_LLM
        }

        if (json.has("phoneme_id_map") || json.has("piper_version") ||
            (json.has("espeak") && json.has("audio"))
        ) {
            return Modality.TTS
        }

        val architectures = json.optJSONArray("architectures")
        val arch = when {
            architectures != null && architectures.length() > 0 -> architectures.optString(0)
            else -> json.optString("model_type")
        }
        modalityFromArchitecture(arch)?.let { return it }
        return null
    }

    /**
     * Prefer explicit context_window, then context_length / n_ctx (GGUF/HF sidecars).
     * Returns 2048 only when none are present (weak default — UI must not treat it as a hard max).
     */
    fun parseContextWindow(json: JSONObject): Int {
        val candidates = listOf(
            json.optInt("context_window", 0),
            json.optInt("context_length", 0),
            json.optInt("n_ctx", 0),
            json.optJSONObject("llama")?.optInt("context_length", 0) ?: 0,
            json.optJSONObject("llama")?.optInt("n_ctx", 0) ?: 0
        )
        // 0 = unknown / not applicable (e.g. Whisper). UI must not treat this as a hard max.
        return candidates.firstOrNull { it > 0 } ?: 0
    }

    /**
     * Build a CSV of modality tags for multi-chip UI.
     * Supports `modalities` JSON array, comma-separated `modality`/`task`, and any-to-any / omni flags.
     */
    fun modalitiesCsvFromSidecar(json: JSONObject): String {
        val tags = linkedSetOf<String>()

        fun addRaw(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split(',', ';', '|').map { it.trim() }.filter { it.isNotBlank() }.forEach { part ->
                val omni = part.uppercase().replace('-', '_').replace(' ', '_')
                if (omni in setOf("ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY")) {
                    tags.add("ANY_TO_ANY")
                } else {
                    normalizeKnownModality(part)?.let { tags.add(it) } ?: tags.add(part.trim())
                }
            }
        }

        val arr = json.optJSONArray("modalities")
        if (arr != null) {
            for (i in 0 until arr.length()) addRaw(arr.optString(i))
        }
        addRaw(json.optString("modality"))
        addRaw(json.optString("task"))

        if (json.optBoolean("any_to_any", false) || json.optBoolean("omni", false) ||
            json.optString("architecture").equals("any-to-any", ignoreCase = true) ||
            json.optString("model_type").contains("omni", ignoreCase = true)
        ) {
            tags.add("ANY_TO_ANY")
        }

        return tags.joinToString(",")
    }

    fun normalizeKnownModality(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val key = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
        Modality.ALL.firstOrNull { it.equals(raw.trim(), ignoreCase = true) || it == key }?.let { return it }
        return when (key) {
            "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> Modality.TEXT_LLM
            "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> Modality.TTS
            "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> Modality.STT
            "IMAGE_GENERATION" -> Modality.TEXT_TO_IMAGE
            "IMAGE_TEXT_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE_TO_TEXT" -> Modality.VISION
            else -> null
        }
    }

    fun modalityFromArchitecture(arch: String?): String? {
        if (arch.isNullOrBlank()) return null
        val a = arch.lowercase()
        return when {
            a.contains("whisper") -> Modality.STT
            a.contains("clip") -> Modality.VISION
            a.contains("diffusion") || a == "ldm" -> Modality.TEXT_TO_IMAGE
            else -> Modality.TEXT_LLM
        }
    }

    fun resolveModality(
        sidecarModality: String?,
        fileModality: String?,
        hasProjector: Boolean
    ): String {
        sidecarModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        fileModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        if (hasProjector) return Modality.VISION
        return Modality.UNCLASSIFIED
    }
}
