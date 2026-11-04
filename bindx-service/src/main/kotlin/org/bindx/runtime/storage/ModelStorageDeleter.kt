package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import org.bindx.runtime.data.db.LocalModelDao
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Storage deletion manager complying with AST-01.3.1 (Sprint 27 Task 7).
 *
 * Distinguishes dedicated model directories vs loose files in scanned roots vs shared sibling folders.
 * - Dedicated model directories (parent is not a scanned root and contains no other catalog models)
 *   are recursively deleted on file:// or via SAF DocumentFile.delete(), removing weights, shards,
 *   manifests, sidecars, and companions.
 * - Loose files in scanned roots or folders shared with other catalog models delete only the target
 *   weight file, same-stem companion files (${stem}.*), companion shards, and paired projectors/drafts,
 *   strictly preserving the scanned root and sibling model files and directories.
 * - Drops the catalog row in Room database.
 */
object ModelStorageDeleter {
    data class DeletionResult(
        val deletedDirectory: Boolean,
        val deletedFilesCount: Int,
        val success: Boolean,
    )

    /**
     * Primary entry point to safely delete a model's storage artifacts and drop its catalog row.
     */
    suspend fun deleteModel(
        context: Context,
        model: LocalModelEntity,
        localModelDao: LocalModelDao? = null,
        configuredRoots: Collection<String>? = null,
        allModels: List<LocalModelEntity>? = null,
    ): DeletionResult {
        val effectiveRoots = configuredRoots ?: runCatching {
            SafModelLoader(context).getConfiguredFolderUris()
        }.getOrDefault(emptySet())

        val effectiveCatalog = allModels ?: runCatching {
            localModelDao?.getAllIndexedModels()
        }.getOrNull() ?: emptyList()

        val uriString = model.fileUriString
        val result = if (uriString.startsWith("content://", ignoreCase = true)) {
            deleteSafModel(context, model, effectiveCatalog, effectiveRoots)
        } else {
            deleteFileModel(context, model, effectiveCatalog, effectiveRoots)
        }

        // Drop catalog row from Room database if it points to the deleted artifact
        runCatching {
            val existingWithSameId = effectiveCatalog.firstOrNull { it.modelId == model.modelId }
            if (existingWithSameId == null || existingWithSameId.fileUriString == model.fileUriString) {
                localModelDao?.deleteModel(model.modelId)
            }
        }

        if (result.success) {
            runCatching {
                val prefs = context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
                val currentTotal = prefs?.getLong(SafModelLoader.PREF_SCANNED_FOLDER_TOTAL_BYTES, 0L) ?: 0L
                if (currentTotal > 0L) {
                    val updatedTotal = (currentTotal - model.sizeBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
                    prefs?.edit()?.putLong(SafModelLoader.PREF_SCANNED_FOLDER_TOTAL_BYTES, updatedTotal)?.apply()
                }
            }
        }

        return result
    }

    /**
     * Safely deletes local filesystem (file:// or raw path) storage artifacts.
     */
    internal fun deleteFileModel(
        context: Context,
        model: LocalModelEntity,
        allModels: List<LocalModelEntity>,
        configuredRoots: Collection<String>,
    ): DeletionResult {
        val targetFile = uriToFile(model.fileUriString)
        if (!targetFile.exists()) {
            deleteExternalCompanions(context, model)
            return DeletionResult(deletedDirectory = false, deletedFilesCount = 0, success = true)
        }

        // Case 1: The model target itself is a directory (e.g. STT / Phonon manifest pack)
        if (targetFile.isDirectory) {
            val isRoot = isScannedRootDir(targetFile, configuredRoots)
            val hasOtherModels = dirContainsOtherModels(targetFile, model.modelId, allModels)
            return if (!isRoot && !hasOtherModels) {
                val ok = targetFile.deleteRecursively()
                deleteExternalCompanions(context, model)
                DeletionResult(deletedDirectory = true, deletedFilesCount = 1, success = ok)
            } else {
                // Must not delete directory if it is a scanned root or contains other models
                deleteExternalCompanions(context, model)
                DeletionResult(deletedDirectory = false, deletedFilesCount = 0, success = false)
            }
        }

        // Case 2: The model target is a file
        val parentDir = targetFile.parentFile
        if (parentDir == null) {
            val ok = targetFile.delete()
            deleteExternalCompanions(context, model)
            return DeletionResult(deletedDirectory = false, deletedFilesCount = if (ok) 1 else 0, success = ok)
        }

        val isParentScannedRoot = isScannedRootDir(parentDir, configuredRoots)
        val parentHasOtherModels = dirContainsOtherModels(parentDir, model.modelId, allModels)

        if (!isParentScannedRoot && !parentHasOtherModels) {
            // Dedicated folder: recursively delete entire parent directory
            val ok = parentDir.deleteRecursively()
            deleteExternalCompanions(context, model)
            return DeletionResult(deletedDirectory = true, deletedFilesCount = 1, success = ok)
        } else {
            // Loose file in scanned root OR shared folder containing multiple models
            var deletedCount = 0
            if (targetFile.delete()) {
                deletedCount++
            }

            val targetName = targetFile.name
            val stem = targetName.substringBeforeLast(".")
            val shardInfo = ShardClassifier.classify(targetName)
            val groupKey = if (shardInfo.isShard) shardInfo.groupKey else stem

            // Delete same-stem companion files and companion shards in parentDir
            val siblings = parentDir.listFiles() ?: emptyArray()
            for (sibling in siblings) {
                // STRICTLY preserve child directories and sibling model folders
                if (sibling.isDirectory) continue

                val sName = sibling.name
                val isSameStem = sName.startsWith("$stem.", ignoreCase = true) ||
                    (stem.isNotBlank() && sName.equals("$stem.json", ignoreCase = true)) ||
                    (shardInfo.isShard && (sName.startsWith("$groupKey.", ignoreCase = true) || sName.equals("$groupKey.json", ignoreCase = true)))

                val isCompanionShard = shardInfo.isShard && ShardClassifier.classify(sName).let {
                    it.isShard && it.groupKey.equals(shardInfo.groupKey, ignoreCase = true)
                }

                if (isSameStem || isCompanionShard) {
                    if (sibling.delete()) {
                        deletedCount++
                    }
                }
            }

            deleteExternalCompanions(context, model)
            return DeletionResult(deletedDirectory = false, deletedFilesCount = deletedCount, success = true)
        }
    }

    /**
     * Safely deletes Storage Access Framework (content://) storage artifacts.
     */
    internal fun deleteSafModel(
        context: Context,
        model: LocalModelEntity,
        allModels: List<LocalModelEntity>,
        configuredRoots: Collection<String>,
    ): DeletionResult {
        val targetUriStr = model.fileUriString
        val targetUri = Uri.parse(targetUriStr)

        var foundTarget: DocumentFile? = null
        var foundParent: DocumentFile? = null
        var foundRoot: DocumentFile? = null

        // Search configured SAF tree roots
        for (rootStr in configuredRoots) {
            if (!rootStr.startsWith("content://", ignoreCase = true)) continue
            val rootUri = runCatching { Uri.parse(rootStr) }.getOrNull() ?: continue
            val rootDoc = runCatching { DocumentFile.fromTreeUri(context, rootUri) }.getOrNull() ?: continue
            if (!rootDoc.exists()) continue

            val match = findDocumentInTree(rootDoc, targetUriStr)
            if (match != null) {
                foundTarget = match.first
                foundParent = match.second
                foundRoot = rootDoc
                break
            }
        }

        if (foundTarget != null) {
            if (foundTarget.isDirectory) {
                val isRoot = foundTarget.uri == foundRoot?.uri || isScannedRootUri(foundTarget.uri.toString(), configuredRoots)
                val hasOther = allModels.any {
                    it.modelId != model.modelId && ModelFolderUris.isModelInFolder(it.fileUriString, foundTarget.uri.toString())
                }
                return if (!isRoot && !hasOther) {
                    val ok = foundTarget.delete()
                    deleteExternalCompanions(context, model)
                    DeletionResult(deletedDirectory = true, deletedFilesCount = 1, success = ok)
                } else {
                    deleteExternalCompanions(context, model)
                    DeletionResult(deletedDirectory = false, deletedFilesCount = 0, success = false)
                }
            }

            val isParentRoot = foundParent == null ||
                foundParent.uri == foundRoot?.uri ||
                isScannedRootUri(foundParent.uri.toString(), configuredRoots)

            val parentHasOther = foundParent != null && allModels.any {
                it.modelId != model.modelId && ModelFolderUris.isModelInFolder(it.fileUriString, foundParent.uri.toString())
            }

            return if (foundParent != null && !isParentRoot && !parentHasOther) {
                // Dedicated directory in SAF: delete parent directory document
                val ok = foundParent.delete()
                deleteExternalCompanions(context, model)
                DeletionResult(deletedDirectory = true, deletedFilesCount = 1, success = ok)
            } else {
                // Loose file in tree root or shared folder
                var deletedCount = 0
                if (foundTarget.delete()) {
                    deletedCount++
                }

                val tName = foundTarget.name ?: ""
                val stem = tName.substringBeforeLast(".")
                val shardInfo = ShardClassifier.classify(tName)
                val groupKey = if (shardInfo.isShard) shardInfo.groupKey else stem

                if (foundParent != null) {
                    val siblings = runCatching { foundParent.listFiles() }.getOrDefault(emptyArray())
                    for (sibling in siblings) {
                        if (sibling.isDirectory) continue
                        val sName = sibling.name ?: ""
                        val isSameStem = sName.startsWith("$stem.", ignoreCase = true) ||
                            (stem.isNotBlank() && sName.equals("$stem.json", ignoreCase = true)) ||
                            (shardInfo.isShard && (sName.startsWith("$groupKey.", ignoreCase = true) || sName.equals("$groupKey.json", ignoreCase = true)))
                        val isCompanionShard = shardInfo.isShard && ShardClassifier.classify(sName).let {
                            it.isShard && it.groupKey.equals(shardInfo.groupKey, ignoreCase = true)
                        }
                        if (isSameStem || isCompanionShard) {
                            if (sibling.delete()) {
                                deletedCount++
                            }
                        }
                    }
                }

                deleteExternalCompanions(context, model)
                DeletionResult(deletedDirectory = false, deletedFilesCount = deletedCount, success = true)
            }
        } else {
            // Fallback for single document URI or when tree navigation cannot locate file
            val ok = runCatching {
                DocumentsContract.deleteDocument(context.contentResolver, targetUri)
            }.getOrDefault(false)
            deleteExternalCompanions(context, model)
            return DeletionResult(deletedDirectory = false, deletedFilesCount = if (ok) 1 else 0, success = ok)
        }
    }

    private fun findDocumentInTree(
        dir: DocumentFile,
        targetUriString: String,
        depth: Int = 0,
    ): Pair<DocumentFile, DocumentFile?>? {
        if (depth > 5) return null
        val files = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
        for (f in files) {
            if (f.uri.toString() == targetUriString) {
                return Pair(f, dir)
            }
            if (f.isDirectory) {
                val nested = findDocumentInTree(f, targetUriString, depth + 1)
                if (nested != null) return nested
            }
        }
        return null
    }

    private fun deleteExternalCompanions(context: Context, model: LocalModelEntity) {
        // Paired projector
        model.pairedProjectorUriString?.let { uriStr ->
            deleteSingleUriArtifact(context, uriStr)
        }
        // Paired draft model
        model.pairedDraftModelUriString?.let { uriStr ->
            deleteSingleUriArtifact(context, uriStr)
        }
    }

    private fun deleteSingleUriArtifact(context: Context, uriStr: String) {
        if (uriStr.isBlank()) return
        if (uriStr.startsWith("content://", ignoreCase = true)) {
            runCatching {
                val uri = Uri.parse(uriStr)
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            }
        } else {
            val f = uriToFile(uriStr)
            if (f.exists() && f.isFile) {
                f.delete()
            }
        }
    }

    /**
     * Checks if a directory is a configured scanned root or a protected system root.
     */
    internal fun isScannedRootDir(
        dir: File,
        configuredRoots: Collection<String>,
    ): Boolean {
        val dirAbs = dir.absoluteFile.normalize().path
        val dirCanon = runCatching { dir.canonicalFile.path }.getOrDefault(dirAbs)

        // Protect system and drive roots
        if (dir.parentFile == null || dirAbs == "/" || dirCanon == "/") return true
        if (dirCanon.equals("/storage/emulated/0", ignoreCase = true) || dirCanon.equals("/sdcard", ignoreCase = true)) {
            return true
        }

        for (rootStr in configuredRoots) {
            if (rootStr.isBlank()) continue
            if (!rootStr.startsWith("content://", ignoreCase = true)) {
                val rootFile = uriToFile(rootStr)
                val rootAbs = rootFile.absoluteFile.normalize().path
                val rootCanon = runCatching { rootFile.canonicalFile.path }.getOrDefault(rootAbs)
                if (dirAbs.equals(rootAbs, ignoreCase = true) || dirCanon.equals(rootCanon, ignoreCase = true)) {
                    return true
                }
            }

            if (ModelFolderUris.normalizeFolderUriKey(dir.absolutePath) == ModelFolderUris.normalizeFolderUriKey(rootStr)) {
                return true
            }

            val dirCanonKey = ModelFolderUris.getCanonicalPath(dir.absolutePath).trim().lowercase()
            val rootCanonKey = ModelFolderUris.getCanonicalPath(rootStr).trim().lowercase()
            if (dirCanonKey.isNotBlank() && dirCanonKey == rootCanonKey) {
                return true
            }
        }
        return false
    }

    /**
     * Checks if a SAF URI is a configured scanned root or system root.
     */
    internal fun isScannedRootUri(
        uriStr: String,
        configuredRoots: Collection<String>,
    ): Boolean {
        if (uriStr.isBlank()) return true
        val targetKey = ModelFolderUris.normalizeFolderUriKey(uriStr)
        val targetCanon = ModelFolderUris.getCanonicalPath(uriStr).trim().lowercase()

        val systemRoots = listOf("/", "/storage", "/storage/emulated/0", "/sdcard", "documents", "download", "downloads")
        if (targetCanon in systemRoots) return true

        for (root in configuredRoots) {
            if (root.isBlank()) continue
            if (ModelFolderUris.normalizeFolderUriKey(root) == targetKey) return true
            val rootCanon = ModelFolderUris.getCanonicalPath(root).trim().lowercase()
            if (rootCanon.isNotBlank() && rootCanon == targetCanon) return true
            val decDir = ModelFolderUris.decodeUri(uriStr).trimEnd('/')
            val decRoot = ModelFolderUris.decodeUri(root).trimEnd('/')
            if (decDir.equals(decRoot, ignoreCase = true)) return true
        }
        return false
    }

    /**
     * Checks if a directory contains any catalog models other than [targetModelId].
     */
    internal fun dirContainsOtherModels(
        dir: File,
        targetModelId: String,
        allModels: List<LocalModelEntity>,
    ): Boolean {
        val dirPath = dir.absoluteFile.normalize().path.trimEnd(File.separatorChar) + File.separatorChar
        val dirCanon = runCatching { dir.canonicalFile.path }.getOrDefault(dirPath).trimEnd(File.separatorChar) + File.separatorChar

        for (other in allModels) {
            if (other.modelId == targetModelId) continue
            if (!other.fileUriString.startsWith("content://", ignoreCase = true)) {
                val otherFile = uriToFile(other.fileUriString)
                val otherAbs = otherFile.absoluteFile.normalize().path
                val otherCanon = runCatching { otherFile.canonicalFile.path }.getOrDefault(otherAbs)
                if (otherAbs.startsWith(dirPath, ignoreCase = true) || otherCanon.startsWith(dirCanon, ignoreCase = true)) {
                    return true
                }
            }
            if (ModelFolderUris.isModelInFolder(other.fileUriString, dir.absolutePath)) {
                return true
            }
        }
        return false
    }

    /**
     * Converts a file URI or path string to a java.io.File, handling file:// prefix and URL decoding.
     */
    internal fun uriToFile(uriStr: String): File {
        val decoded = ModelFolderUris.decodeUri(uriStr)
        val raw = when {
            decoded.startsWith("file://", ignoreCase = true) -> decoded.substring(7)
            decoded.startsWith("file:", ignoreCase = true) -> decoded.substring(5)
            else -> decoded
        }
        val clean = if (raw.startsWith("/") && raw.length > 2 && raw[2] == ':') {
            raw.substring(1)
        } else {
            raw
        }
        return File(clean)
    }
}
