package org.bindx.runtime.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONArray
import org.json.JSONObject

data class DuplicateModelGroup(
    val modelId: String,
    val displayName: String,
    val copies: List<LocalModelEntity>,
)

/**
 * SAF and filesystem model discovery. Shard grouping, sidecars, Sherpa packs,
 * folder URI collapse, and LiteRT cache sizing live in storage collaborators.
 * Behavior unchanged.
 */
class SafModelLoader(
    private val context: Context,
) {
    /** Total discovered byte footprint of the most recent scan (weights, shards, manifests, sidecars). */
    var lastScannedTotalBytes: Long = 0L
        private set

    /** Models sharing the same [LocalModelEntity.modelId] across distinct paths in the most recent scan. */
    var lastDetectedDuplicates: List<DuplicateModelGroup> = emptyList()
        private set

    fun persistUriPermission(treeUri: Uri) {
        val resolver = context.contentResolver
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(treeUri, readWrite)
        } catch (_: Exception) {
            try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                // Might already be persisted or not granted
            }
        }
    }

    fun scanFolder(treeUri: Uri): List<LocalModelEntity> {
        if (treeUri.scheme == "file" || treeUri.scheme == null) {
            val raw = treeUri.path ?: treeUri.toString().removePrefix("file://")
            val clean = decodeUri(raw)
            return scanDirectory(java.io.File(clean))
        }

        android.util.Log.i("SafModelLoader", ">>> scanFolder() called with: $treeUri")
        val root =
            DocumentFile.fromTreeUri(context, treeUri) ?: run {
                android.util.Log.w("SafModelLoader", "DocumentFile.fromTreeUri returned null for $treeUri")
                return emptyList()
            }
        val scannedFiles = mutableListOf<ScannedFile>()

        fun collectFilesRecursively(
            dir: DocumentFile,
            depth: Int = 0,
        ) {
            if (depth > 4) return
            dir.listFiles().forEach { f ->
                if (f.isDirectory) {
                    collectFilesRecursively(f, depth + 1)
                } else {
                    val n = f.name ?: ""
                    if (!n.endsWith(".ignore") && !n.endsWith(".tmp")) {
                        val uriStr = f.uri.toString()
                        scannedFiles.add(
                            ScannedFile(
                                name = n,
                                length = f.length(),
                                uriString = uriStr,
                                parentDirName = extractParentDirName(uriStr),
                                dirKey = extractDirKey(uriStr),
                                openStream = { context.contentResolver.openInputStream(f.uri) },
                            ),
                        )
                    }
                }
            }
        }
        try {
            collectFilesRecursively(root)
        } catch (e: Exception) {
            android.util.Log.w("SafModelLoader", "Failed listing files in $treeUri: ${e.message}")
        }

        return processScannedFiles(scannedFiles)
    }

    /**
     * Scans a local filesystem directory recursively (for file:// URIs and test automation).
     */
    fun scanDirectory(dir: java.io.File): List<LocalModelEntity> {
        android.util.Log.i("SafModelLoader", ">>> scanDirectory() called with: ${dir.absolutePath}")
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val scannedFiles = mutableListOf<ScannedFile>()

        fun collectFilesRecursively(
            f: java.io.File,
            depth: Int = 0,
        ) {
            if (depth > 4) return
            val children = f.listFiles() ?: return
            for (c in children) {
                if (c.isDirectory) {
                    collectFilesRecursively(c, depth + 1)
                } else {
                    if (!c.name.endsWith(".ignore") && !c.name.endsWith(".tmp")) {
                        scannedFiles.add(
                            ScannedFile(
                                name = c.name,
                                length = c.length(),
                                uriString = fileToUriString(c),
                                parentDirName = c.parentFile?.name,
                                dirKey = c.parentFile?.absolutePath ?: "",
                                openStream = { c.inputStream() },
                            ),
                        )
                    }
                }
            }
        }
        collectFilesRecursively(dir)

        return processScannedFiles(scannedFiles)
    }

    fun processScannedFiles(scannedFiles: List<ScannedFile>): List<LocalModelEntity> {
        lastScannedTotalBytes = ScannedModelAssembler.totalDiscoveredFootprintBytes(scannedFiles)
        val models = ScannedModelAssembler.assemble(scannedFiles)
        lastDetectedDuplicates = findDuplicateModelGroups(models)
        return models.map { model ->
            if (model.classificationError != null || !model.isAvailable) {
                model
            } else if (model.fileUriString.endsWith(".gguf", ignoreCase = true)) {
                val probeErr = probeMmap(model.fileUriString)
                if (probeErr != null) {
                    model.copy(isAvailable = false, classificationError = probeErr)
                } else {
                    model
                }
            } else {
                model
            }
        }
    }

    /**
     * Pre-flight probe testing mmap on the first 4 KB header page of a file descriptor (AST-01.6).
     * Returns error diagnostic message if mmap fails with ENODEV, EACCES, or EINVAL, or null if OK.
     */
    fun probeMmap(uriString: String): String? {
        var toClose: java.io.Closeable? = null
        val fd = try {
            if (uriString.startsWith("file:") || !uriString.contains("://")) {
                val raw = java.net.URI.create(uriString).path ?: uriString.removePrefix("file://").removePrefix("file:")
                var cleanPath = decodeUri(raw)
                if (cleanPath.startsWith("/") && cleanPath.length > 2 && cleanPath[2] == ':') {
                    cleanPath = cleanPath.substring(1)
                }
                val file = java.io.File(cleanPath)
                if (!file.exists() || !file.isFile) return null
                val pfd = try {
                    android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                } catch (_: Throwable) {
                    null
                }
                if (pfd != null) {
                    toClose = pfd
                    pfd.fileDescriptor
                } else {
                    val fis = java.io.FileInputStream(file)
                    toClose = fis
                    fis.fd
                }
            } else {
                val parsed = try {
                    Uri.parse(uriString)
                } catch (_: Throwable) {
                    null
                } ?: return null
                val pfd = context.contentResolver.openFileDescriptor(parsed, "r") ?: return null
                toClose = pfd
                pfd.fileDescriptor
            }
        } catch (_: Exception) {
            return null
        } ?: return null

        return try {
            mmapProbeOp(fd)
        } finally {
            try {
                toClose?.close()
            } catch (_: Exception) {}
        }
    }

    fun probeMmap(uri: Uri): String? = probeMmap(uri.toString())

    internal var mmapProbeOp: (java.io.FileDescriptor) -> String? = { fd ->
        try {
            val addr = android.system.Os.mmap(
                0L,
                4096L,
                android.system.OsConstants.PROT_READ,
                android.system.OsConstants.MAP_PRIVATE,
                fd,
                0L,
            )
            try {
                android.system.Os.munmap(addr, 4096L)
            } catch (_: Exception) {}
            null
        } catch (e: android.system.ErrnoException) {
            if (e.errno == android.system.OsConstants.ENODEV ||
                e.errno == android.system.OsConstants.EACCES ||
                e.errno == android.system.OsConstants.EINVAL
            ) {
                MMAP_UNSUPPORTED_ERROR
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun applyUserOverrides(models: List<LocalModelEntity>): List<LocalModelEntity> {
        val namePrefs = context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE)
        val hubNames = context.getSharedPreferences("ai_hub_model_display_names", Context.MODE_PRIVATE)
        val classPrefs = context.getSharedPreferences(PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE)
        val disabledPrefs = context.getSharedPreferences(PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
        return models.map { model ->
            val customName = namePrefs.getString("name_${model.modelId}", null)?.takeIf { it.isNotBlank() }
                ?: hubNames.getString("name_${model.modelId}", null)
            val customMod =
                classPrefs
                    .getString("modality_${model.modelId}", null)
                    ?.takeIf { Modality.isUsable(it) }
            var out = model
            if (!customName.isNullOrBlank()) out = out.copy(displayName = customName)
            if (customMod != null) out = out.copy(modality = customMod, isAvailable = true)
            if (disabledPrefs.contains(model.modelId)) {
                val isDisabled = disabledPrefs.getBoolean(model.modelId, false)
                out = out.copy(isAvailable = !isDisabled)
            }
            // A classification error is not a user choice; no override makes the model loadable.
            if (out.classificationError != null) out = out.copy(isAvailable = false)
            out
        }
    }

    /**
     * Names and lengths under each configured model folder, one directory deep.
     * A new download changes this without reading weight bytes.
     */
    fun modelFolderStamp(): Long {
        var stamp = 17L
        for (uriString in getConfiguredFolderUris().sorted()) {
            stamp = stamp * 31 + uriString.hashCode()
            val children = runCatching { stampChildren(uriString) }.getOrDefault(emptyList())
            stamp = stamp * 31 + folderListingStamp(children)
        }
        return stamp
    }

    private fun stampChildren(uriString: String): List<StampNode> {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file" || uri.scheme == null) {
            val raw = uri.path ?: uriString.removePrefix("file://")
            val dir = java.io.File(decodeUri(raw))
            if (!dir.isDirectory) return emptyList()
            return dir.listFiles()?.map { stampFileTree(it, 0) }.orEmpty()
        }
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return emptyList()
        return queryDocumentStampChildren(uri, treeDocId, depth = 0)
    }

    private fun queryDocumentStampChildren(treeUri: Uri, parentDocId: String, depth: Int): List<StampNode> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val nodes = mutableListOf<StampNode>()
        try {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null) ?: ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (!isDirectory && sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val children = if (docId != null && stampIncludesChildren(name, isDirectory, depth)) {
                        runCatching { queryDocumentStampChildren(treeUri, docId, depth + 1) }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    nodes.add(StampNode(name, size, children))
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return nodes
    }

    fun getConfiguredFolderUris(): Set<String> {
        val prefs = context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val singleFolderUri = prefs.getString("selected_folder_uri", null)
        val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
        val combined =
            if (!singleFolderUri.isNullOrBlank() && !savedSet.contains(singleFolderUri)) {
                savedSet + singleFolderUri
            } else {
                savedSet
            }
        val deduped = ModelFolderUris.dedupeFolderUris(combined)
        // Persist collapse when size shrinks or any URI was replaced by a preferred alias.
        val needsPersist =
            combined.isNotEmpty() && (
                deduped.size < combined.size ||
                    deduped != combined ||
                    ModelFolderUris.folderDisplayKeys(combined) != ModelFolderUris.folderDisplayKeys(deduped)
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
        val hasDirectStorageAccess =
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R ||
                android.os.Environment.isExternalStorageManager()
        return if (hasDirectStorageAccess && defaultDocDir.exists() && defaultDocDir.canRead()) {
            setOf(Uri.fromFile(defaultDocDir).toString())
        } else {
            emptySet()
        }
    }

    /**
     * Collapse file:// / content:// (and alternate tree IDs) that share the same
     * display/canonical path. Prefers content:// so persisted SAF grants win.
     */
    fun dedupeFolderUris(uris: Set<String>): Set<String> = ModelFolderUris.dedupeFolderUris(uris)

    fun dedupeFolderUris(uris: Collection<String>): Set<String> = ModelFolderUris.dedupeFolderUris(uris)

    /** Remove [targetUri] and every alias that shares its display/canonical path. */
    fun removeFolderAliases(
        uris: Set<String>,
        targetUri: String,
    ): Set<String> = ModelFolderUris.removeFolderAliases(uris, targetUri)

    /** UI-facing collapse by display label; prefers content:// over file://. */
    fun dedupeByDisplayLabel(uris: Collection<String>): List<String> = ModelFolderUris.dedupeByDisplayLabel(uris)

    /**
     * Unified discovery: Scans user-configured SAF tree directories or direct storage paths.
     * Automatically falls back to all configured directories if treeUris is empty.
     */
    fun scanAllAvailableModels(treeUris: Collection<Uri> = emptyList()): List<LocalModelEntity> {
        val urisToScan = if (treeUris.isNotEmpty()) {
            ModelFolderUris.dedupeFolderUris(treeUris.map { it.toString() }).map { Uri.parse(it) }
        } else {
            getConfiguredFolderUris().map { Uri.parse(it) }
        }
        var totalFootprint = 0L
        val results =
            urisToScan
                .flatMap { uri ->
                    try {
                        val scanned = scanFolder(uri)
                        totalFootprint += lastScannedTotalBytes
                        scanned
                    } catch (e: Exception) {
                        android.util.Log.w("SafModelLoader", "Failed scanning folder $uri: ${e.message}")
                        emptyList()
                    }
                }.also { allDiscovered ->
                    lastDetectedDuplicates = findDuplicateModelGroups(allDiscovered)
                }.distinctBy { it.modelId }
        lastScannedTotalBytes = totalFootprint
        runCatching {
            context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
                ?.edit()
                ?.putLong(PREF_SCANNED_FOLDER_TOTAL_BYTES, totalFootprint)
                ?.putString(PREF_DETECTED_DUPLICATES_JSON, encodeDuplicateGroups(lastDetectedDuplicates))
                ?.apply()
        }
        return results
    }

    fun scanAllAvailableModels(treeUri: Uri?): List<LocalModelEntity> = scanAllAvailableModels(if (treeUri != null) listOf(treeUri) else emptyList())

    /**
     * Resolves a file or SAF content URI into a detached POSIX file descriptor integer
     * that can be passed directly into JNI mmap().
     */
    fun openNativeFd(fileUri: Uri): Int = try {
        if (fileUri.scheme == "file") {
            val file = java.io.File(fileUri.path ?: "")
            val pfd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            pfd.detachFd()
        } else {
            val pfd =
                context.contentResolver.openFileDescriptor(fileUri, "r")
                    ?: throw IllegalArgumentException("Cannot open ParcelFileDescriptor for URI: $fileUri")
            pfd.detachFd()
        }
    } catch (e: Exception) {
        android.util.Log.e("SafModelLoader", "Failed to open native FD for URI $fileUri: ${e.message}")
        throw e
    }

    /**
     * Detached read-only FDs for [shardUris], in the given order.
     * A failure closes the FDs already opened. The caller owns the returned FDs.
     */
    fun openSiblingShardFds(shardUris: List<String>): IntArray {
        if (shardUris.isEmpty()) return IntArray(0)
        val fds = IntArray(shardUris.size)
        var opened = 0
        try {
            for (raw in shardUris) {
                val uri = Uri.parse(raw)
                if (uri.scheme == "file" || uri.scheme == null) {
                    val path = uri.path ?: throw IllegalArgumentException("Split shard URI has no path: $raw")
                    val file = java.io.File(path)
                    if (!file.isFile) {
                        throw IllegalArgumentException("Split shard not found: ${file.absolutePath}")
                    }
                }
                fds[opened] = openNativeFd(uri)
                android.util.Log.i("SafModelLoader", "Opened split shard fd=${fds[opened]} uri=$raw")
                opened++
            }
            return fds
        } catch (e: Exception) {
            for (i in 0 until opened) {
                try {
                    android.os.ParcelFileDescriptor.adoptFd(fds[i]).close()
                } catch (_: Exception) {
                }
            }
            throw e
        }
    }

    private fun fileToUriString(file: java.io.File): String = Uri.fromFile(file)?.toString() ?: file.toURI().toString()

    companion object {
        const val MMAP_UNSUPPORTED_ERROR =
            "Storage location does not support direct memory mapping; please move model file to internal device storage."

        const val PREFS_MODEL_CLASSIFICATIONS = "bindx_model_classifications"
        const val PREFS_DISABLED_MODELS = "bindx_disabled_models"
        const val PREF_SCANNED_FOLDER_TOTAL_BYTES = "scanned_folder_total_bytes"
        const val PREF_DETECTED_DUPLICATES_JSON = "detected_duplicate_models_json"

        internal fun canonicalFileKey(uriString: String): String {
            val decoded = decodeUri(uriString.trim())
            val lower = decoded.lowercase()
            val docIdx = lower.indexOf("/document/")
            if (lower.startsWith("content://") && docIdx >= 0) {
                val docPart = decoded.substring(docIdx + "/document/".length)
                val withoutVolume = if (docPart.startsWith("primary:", ignoreCase = true)) {
                    docPart.substring("primary:".length)
                } else {
                    docPart
                }
                return withoutVolume.trim('/').lowercase()
            }
            if (lower.startsWith("file://")) {
                var path = decoded.substring("file://".length)
                for (prefix in listOf("/sdcard/", "/storage/emulated/0/", "/mnt/sdcard/")) {
                    if (path.startsWith(prefix, ignoreCase = true)) {
                        path = path.substring(prefix.length)
                        break
                    }
                }
                return path.trim('/').lowercase()
            }
            return lower
        }

        fun findDuplicateModelGroups(discovered: List<LocalModelEntity>): List<DuplicateModelGroup> = discovered
            .sortedBy { if (it.fileUriString.startsWith("content://", ignoreCase = true)) 0 else 1 }
            .distinctBy { canonicalFileKey(it.fileUriString) }
            .groupBy { it.modelId }
            .filter { (_, list) -> list.size > 1 }
            .map { (modelId, list) ->
                DuplicateModelGroup(
                    modelId = modelId,
                    displayName = list.first().displayName,
                    copies = list,
                )
            }

        fun getDetectedDuplicates(context: Context): List<DuplicateModelGroup> = runCatching {
            val raw = context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
                .getString(PREF_DETECTED_DUPLICATES_JSON, null)
            decodeDuplicateGroups(raw)
        }.getOrDefault(emptyList())

        internal fun encodeDuplicateGroups(groups: List<DuplicateModelGroup>): String {
            val arr = JSONArray()
            for (g in groups) {
                val copiesArr = JSONArray()
                for (c in g.copies) {
                    copiesArr.put(
                        JSONObject().apply {
                            put("modelId", c.modelId)
                            put("displayName", c.displayName)
                            put("modality", c.modality)
                            put("tier", c.tier)
                            put("contextWindow", c.contextWindow)
                            put("fileUriString", c.fileUriString)
                            put("sizeBytes", c.sizeBytes)
                            put("isAvailable", c.isAvailable)
                            put("pairedProjectorUriString", c.pairedProjectorUriString ?: "")
                            put("pairedDraftModelUriString", c.pairedDraftModelUriString ?: "")
                            put("hasSidecar", c.hasSidecar)
                            put("modalitiesCsv", c.modalitiesCsv)
                            put("classificationError", c.classificationError ?: "")
                        },
                    )
                }
                arr.put(
                    JSONObject().apply {
                        put("modelId", g.modelId)
                        put("displayName", g.displayName)
                        put("copies", copiesArr)
                    },
                )
            }
            return arr.toString()
        }

        internal fun decodeDuplicateGroups(json: String?): List<DuplicateModelGroup> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = JSONArray(json)
            val out = mutableListOf<DuplicateModelGroup>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val modelId = obj.optString("modelId")
                val displayName = obj.optString("displayName", modelId)
                val copiesArr = obj.optJSONArray("copies") ?: continue
                val copies = mutableListOf<LocalModelEntity>()
                for (j in 0 until copiesArr.length()) {
                    val c = copiesArr.optJSONObject(j) ?: continue
                    copies.add(
                        LocalModelEntity(
                            modelId = c.optString("modelId", modelId),
                            displayName = c.optString("displayName", displayName),
                            modality = c.optString("modality"),
                            tier = c.optString("tier"),
                            contextWindow = c.optInt("contextWindow", 0),
                            fileUriString = c.optString("fileUriString"),
                            sizeBytes = c.optLong("sizeBytes", 0L),
                            isAvailable = c.optBoolean("isAvailable", false),
                            pairedProjectorUriString = c.optString("pairedProjectorUriString").takeIf { it.isNotBlank() },
                            pairedDraftModelUriString = c.optString("pairedDraftModelUriString").takeIf { it.isNotBlank() },
                            hasSidecar = c.optBoolean("hasSidecar", false),
                            modalitiesCsv = c.optString("modalitiesCsv"),
                            classificationError = c.optString("classificationError").takeIf { it.isNotBlank() },
                        ),
                    )
                }
                val dedupedCopies = copies
                    .sortedBy { if (it.fileUriString.startsWith("content://", ignoreCase = true)) 0 else 1 }
                    .distinctBy { canonicalFileKey(it.fileUriString) }
                if (dedupedCopies.size > 1) {
                    out.add(DuplicateModelGroup(modelId = modelId, displayName = displayName, copies = dedupedCopies))
                }
            }
            return out
        }

        fun getScannedFolderTotalBytes(context: Context): Long = runCatching {
            context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
                .getLong(PREF_SCANNED_FOLDER_TOTAL_BYTES, 0L)
        }.getOrDefault(0L)

        fun getModelCacheSizeBytes(
            context: Context,
            model: LocalModelEntity,
        ): Long = LiteRtModelCache.sizeBytes(context, model) + SafTensorFoldBridge.q2PackSizeBytes(context, model.modelId)

        /** JVM-safe decode (android.net.Uri.decode is null in plain unit tests). */
        fun decodeUri(s: String): String = ModelFolderUris.decodeUri(s)

        fun dedupeFolderUris(uris: Collection<String>): Set<String> = ModelFolderUris.dedupeFolderUris(uris)

        fun removeFolderAliases(
            uris: Set<String>,
            targetUri: String,
        ): Set<String> = ModelFolderUris.removeFolderAliases(uris, targetUri)

        /**
         * UI-facing collapse by [formatDisplayPath] so twins never render even if
         * prefs briefly still hold aliases. Prefers content:// over file://.
         */
        fun dedupeByDisplayLabel(uris: Collection<String>): List<String> = ModelFolderUris.dedupeByDisplayLabel(uris)

        fun folderDisplayKeys(uris: Collection<String>): Set<String> = ModelFolderUris.folderDisplayKeys(uris)

        fun preferContentUri(
            candidate: String,
            incumbent: String,
        ): Boolean = ModelFolderUris.preferContentUri(candidate, incumbent)

        /** Key by canonical/display path for ALL schemes so file:// + content:// twins collapse. */
        fun normalizeFolderUriKey(uriStr: String): String = ModelFolderUris.normalizeFolderUriKey(uriStr)

        fun formatDisplayPath(uriString: String): String = ModelFolderUris.formatDisplayPath(uriString)

        fun getCanonicalPath(uriStr: String): String = ModelFolderUris.getCanonicalPath(uriStr)

        fun isModelInFolder(
            modelFileUri: String,
            folderUri: String,
        ): Boolean = ModelFolderUris.isModelInFolder(modelFileUri, folderUri)

        fun extractParentDirName(uriOrPath: String): String? = ModelFolderUris.extractParentDirName(uriOrPath)

        fun extractDirKey(uriOrPath: String): String = ModelFolderUris.extractDirKey(uriOrPath)
    }
}
