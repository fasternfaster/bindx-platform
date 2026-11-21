package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/**
 * Utility for generating sidecar metadata JSON files for unclassified or missing-metadata models.
 * Writes to SAF DocumentFile if under a tree URI or standard Java File on filesystem.
 */
object SidecarGenerator {

    data class GenerationResult(
        val success: Boolean,
        val targetPathOrUri: String?,
        val error: String? = null,
    )

    /**
     * Builds and writes a sidecar JSON for the given model file.
     * When [fileName] is null, defaults to `${modelStem}.json` (or `bindx.json` if in a dedicated directory).
     */
    fun generateSidecar(
        context: Context,
        fileUriString: String,
        modality: String,
        contextWindow: Int,
        tier: String = "SMALL",
        fileName: String? = null,
    ): GenerationResult {
        val isContentUri = fileUriString.startsWith("content://", ignoreCase = true)
        val isDirectoryTarget = if (isContentUri) {
            fileName == null && run {
                val uri = runCatching { Uri.parse(fileUriString) }.getOrNull()
                val doc = uri?.let { DocumentFile.fromSingleUri(context, it) ?: DocumentFile.fromTreeUri(context, it) }
                doc?.isDirectory == true
            }
        } else {
            fileName == null && ModelStorageDeleter.uriToFile(fileUriString).isDirectory
        }
        val json = JSONObject().apply {
            if (isDirectoryTarget) {
                put("manifest_version", 1)
            }
            put("modality", modality)
            if (contextWindow > 0) {
                put("context_window", contextWindow)
                put("context_length", contextWindow)
            }
            if (tier.isNotBlank()) {
                put("tier", tier)
            }
        }
        val content = json.toString(2)

        return if (fileUriString.startsWith("content://", ignoreCase = true)) {
            writeSafSidecar(context, fileUriString, content, fileName)
        } else {
            writeFileSidecar(fileUriString, content, fileName)
        }
    }

    private fun writeFileSidecar(
        fileUriString: String,
        content: String,
        fileName: String?,
    ): GenerationResult {
        val targetFile = ModelStorageDeleter.uriToFile(fileUriString)
        val parentDir = if (targetFile.isDirectory) {
            targetFile
        } else {
            targetFile.parentFile
                ?: return GenerationResult(false, null, "Parent directory could not be resolved")
        }

        val targetName = fileName ?: if (targetFile.isDirectory) {
            ManifestPackGrouper.MANIFEST_FILE
        } else {
            "${targetFile.nameWithoutExtension}.json"
        }

        val destFile = File(parentDir, targetName)
        return try {
            destFile.writeText(content, Charsets.UTF_8)
            GenerationResult(true, destFile.absolutePath)
        } catch (e: Exception) {
            GenerationResult(false, null, e.message ?: "Failed writing sidecar file")
        }
    }

    private fun writeSafSidecar(
        context: Context,
        fileUriString: String,
        content: String,
        fileName: String?,
    ): GenerationResult {
        val uri = runCatching { Uri.parse(fileUriString) }.getOrNull()
            ?: return GenerationResult(false, null, "Invalid URI: $fileUriString")

        val doc = DocumentFile.fromSingleUri(context, uri)
            ?: DocumentFile.fromTreeUri(context, uri)
            ?: return GenerationResult(false, null, "DocumentFile could not be resolved from URI")

        val targetParent = if (doc.isDirectory) {
            doc
        } else {
            doc.parentFile
                ?: return GenerationResult(false, null, "Parent SAF folder not found")
        }

        val name = fileName ?: if (doc.isDirectory) {
            ManifestPackGrouper.MANIFEST_FILE
        } else {
            val docName = doc.name ?: "model"
            if (docName.contains('.')) "${docName.substringBeforeLast('.')}.json" else "$docName.json"
        }

        return try {
            // Check if file already exists in directory
            val existing = targetParent.findFile(name)
            val outDoc = existing ?: targetParent.createFile("application/json", name)
                ?: return GenerationResult(false, null, "Could not create SAF sidecar file $name")

            context.contentResolver.openOutputStream(outDoc.uri, "wt")?.use { os ->
                os.write(content.toByteArray(Charsets.UTF_8))
                os.flush()
            } ?: return GenerationResult(false, null, "Could not open output stream for SAF sidecar")

            GenerationResult(true, outDoc.uri.toString())
        } catch (e: Exception) {
            GenerationResult(false, null, e.message ?: "Failed writing SAF sidecar")
        }
    }
}
