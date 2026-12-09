package org.bindx.chat.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

data class BackupExportResult(
    val sessionCount: Int,
    val attachmentCount: Int,
)

data class BackupRestoreResult(
    val restoredCount: Int,
    val renamedCount: Int,
    val attachmentCount: Int,
)

sealed class BackupValidationResult {
    data class Valid(
        val schemaVersion: Int,
        val sessionCount: Int,
    ) : BackupValidationResult()

    data class Invalid(val reason: String) : BackupValidationResult()
}

/**
 * Local ZIP chat backup and restore (`SPOKE-26`).
 * Exports conversation trees, branch structures, titles/pins, and local `file://` attachments
 * into a self-contained `.zip` archive with schema validation and collision-safe restore.
 */
object ChatBackupManager {
    const val SCHEMA_VERSION = 1
    const val MANIFEST_ENTRY = "manifest.json"
    const val APP_ID = "org.bindx.chat"

    fun defaultBackupFileName(date: LocalDate = LocalDate.now()): String =
        "Spoke_Chat_Backup_$date.zip"

    fun normalizeBackupFileName(
        raw: String,
        fallbackDate: LocalDate = LocalDate.now(),
    ): String {
        val cleaned = raw.trim()
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .trim()
        if (cleaned.isEmpty()) return defaultBackupFileName(fallbackDate)
        return if (cleaned.endsWith(".zip", ignoreCase = true)) cleaned else "$cleaned.zip"
    }

    fun exportToStream(
        sessions: List<Pair<SessionSummary, ConversationTree>>,
        output: OutputStream,
        nowMs: Long = System.currentTimeMillis(),
    ): BackupExportResult {
        val sessionsArr = JSONArray()
        val attachmentsArr = JSONArray()
        val seenFilesByPath = LinkedHashMap<String, String>() // canonicalPath -> archiveEntry
        val uriToArchive = LinkedHashMap<String, String>() // originalUri -> archiveEntry
        val filesToWrite = ArrayList<Pair<String, File>>()

        fun registerLocalFile(uriString: String?) {
            if (uriString.isNullOrBlank()) return
            if (uriToArchive.containsKey(uriString)) return
            val file = resolveLocalFile(uriString) ?: return
            if (!file.isFile || !file.canRead()) return
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            val existingEntry = seenFilesByPath[canonical]
            val archiveEntry = if (existingEntry != null) {
                existingEntry
            } else {
                val safeName = file.name.replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "attachment" }
                val entryPath = "attachments/${filesToWrite.size}_$safeName"
                seenFilesByPath[canonical] = entryPath
                filesToWrite.add(entryPath to file)
                entryPath
            }
            uriToArchive[uriString] = archiveEntry
        }

        for ((_, tree) in sessions) {
            for (node in tree.nodes.values) {
                registerLocalFile(node.generatedImageUri)
                for (att in node.attachments) {
                    registerLocalFile(att.uriString)
                }
            }
        }

        uriToArchive.forEach { (origUri, archivePath) ->
            attachmentsArr.put(
                JSONObject()
                    .put("originalUri", origUri)
                    .put("archivePath", archivePath),
            )
        }

        ZipOutputStream(output.buffered()).use { zip ->
            for ((summary, tree) in sessions) {
                val entryName = "chats/${summary.id}.json"
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(tree.toJson().toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                sessionsArr.put(
                    JSONObject()
                        .put("id", summary.id)
                        .put("title", summary.title)
                        .put("updatedAt", summary.updatedAt)
                        .put("treeEntry", entryName),
                )
            }

            for ((archivePath, file) in filesToWrite) {
                zip.putNextEntry(ZipEntry(archivePath))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            val manifest = JSONObject()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("app", APP_ID)
                .put("exportedAtMs", nowMs)
                .put("sessions", sessionsArr)
                .put("attachments", attachmentsArr)
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }

        return BackupExportResult(
            sessionCount = sessions.size,
            attachmentCount = filesToWrite.size,
        )
    }

    fun validateArchive(input: InputStream): BackupValidationResult {
        val entries = readZipEntries(input) ?: return BackupValidationResult.Invalid("Invalid or unsafe ZIP archive.")
        return validateEntries(entries).first
    }

    fun importFromStream(
        input: InputStream,
        existingSessionIds: Set<String>,
        attachmentsDir: File,
        onSaveTree: (SessionSummary, ConversationTree) -> Unit,
    ): BackupRestoreResult {
        val entries = readZipEntries(input)
            ?: throw IllegalArgumentException("Invalid or unsafe ZIP archive.")
        val (validation, manifest) = validateEntries(entries)
        if (validation is BackupValidationResult.Invalid) {
            throw IllegalArgumentException(validation.reason)
        }
        checkNotNull(manifest)

        if (!attachmentsDir.exists()) attachmentsDir.mkdirs()

        val uriRemap = HashMap<String, String>()
        var restoredAttachmentCount = 0
        val attachArr = manifest.optJSONArray("attachments")
        if (attachArr != null) {
            for (i in 0 until attachArr.length()) {
                val obj = attachArr.optJSONObject(i) ?: continue
                val origUri = obj.optString("originalUri")
                val archivePath = obj.optString("archivePath")
                val bytes = entries[archivePath] ?: continue
                val baseName = File(archivePath).name.replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "file_$i" }
                val dest = File(attachmentsDir, "${System.currentTimeMillis()}_${i}_$baseName")
                dest.writeBytes(bytes)
                uriRemap[origUri] = dest.toURI().toString()
                restoredAttachmentCount++
            }
        }

        val usedIds = existingSessionIds.toMutableSet()
        var restoredCount = 0
        var renamedCount = 0
        val sessionsArr = manifest.getJSONArray("sessions")
        for (i in 0 until sessionsArr.length()) {
            val sObj = sessionsArr.getJSONObject(i)
            val treeEntry = sObj.getString("treeEntry")
            val rawTree = entries[treeEntry]?.toString(Charsets.UTF_8)
                ?: throw IllegalArgumentException("Missing tree entry: $treeEntry")
            val tree = ConversationTree.fromJson(rawTree)
                ?: throw IllegalArgumentException("Corrupt conversation JSON in $treeEntry")
            val title = sObj.optString("title").ifBlank { tree.title }
            val updatedAt = sObj.optLong("updatedAt", System.currentTimeMillis())

            if (tree.sessionId in usedIds) {
                tree.sessionId = UUID.randomUUID().toString()
                renamedCount++
            }
            usedIds.add(tree.sessionId)
            tree.title = title

            if (uriRemap.isNotEmpty()) {
                rewriteAttachmentUris(tree, uriRemap)
            }

            val summary = SessionSummary(
                id = tree.sessionId,
                title = tree.title,
                updatedAt = updatedAt,
            )
            onSaveTree(summary, tree)
            restoredCount++
        }

        return BackupRestoreResult(
            restoredCount = restoredCount,
            renamedCount = renamedCount,
            attachmentCount = restoredAttachmentCount,
        )
    }

    private fun rewriteAttachmentUris(
        tree: ConversationTree,
        uriRemap: Map<String, String>,
    ) {
        for ((id, node) in tree.nodes.toMap()) {
            val newGenUri = node.generatedImageUri?.let { uriRemap[it] ?: it }
            val newAttachments = node.attachments.map { att ->
                val mapped = att.uriString?.let { uriRemap[it] }
                if (mapped != null) att.copy(uriString = mapped) else att
            }
            if (newGenUri != node.generatedImageUri || newAttachments != node.attachments) {
                tree.nodes[id] = node.copy(
                    generatedImageUri = newGenUri,
                    attachments = newAttachments,
                )
            }
        }
    }

    private fun resolveLocalFile(uriString: String): File? = when {
        uriString.startsWith("file:") -> runCatching { File(URI(uriString)) }.getOrNull()
            ?: File(uriString.removePrefix("file://").removePrefix("file:"))
        uriString.startsWith("/") -> File(uriString)
        else -> null
    }

    private fun isSafeEntryPath(name: String): Boolean {
        if (name.isBlank() || name.startsWith("/") || name.startsWith("\\")) return false
        val normalized = name.replace('\\', '/')
        return normalized.split('/').none { it == ".." }
    }

    private fun readZipEntries(input: InputStream): Map<String, ByteArray>? = runCatching {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!isSafeEntryPath(entry.name)) return null
                if (!entry.isDirectory) {
                    val buf = ByteArrayOutputStream()
                    zip.copyTo(buf)
                    result[entry.name] = buf.toByteArray()
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        result
    }.getOrNull()

    private fun validateEntries(entries: Map<String, ByteArray>): Pair<BackupValidationResult, JSONObject?> {
        val manifestBytes = entries[MANIFEST_ENTRY]
            ?: return BackupValidationResult.Invalid("Backup archive is missing $MANIFEST_ENTRY.") to null
        val manifest = runCatching { JSONObject(manifestBytes.toString(Charsets.UTF_8)) }.getOrNull()
            ?: return BackupValidationResult.Invalid("Backup manifest is not valid JSON.") to null
        val version = manifest.optInt("schemaVersion", -1)
        if (version != SCHEMA_VERSION) {
            return BackupValidationResult.Invalid("Unsupported backup schema version: $version.") to null
        }
        if (manifest.optString("app") != APP_ID) {
            return BackupValidationResult.Invalid("Archive was not created by Spoke Chat.") to null
        }
        val sessionsArr = manifest.optJSONArray("sessions")
            ?: return BackupValidationResult.Invalid("Backup manifest has no sessions list.") to null

        for (i in 0 until sessionsArr.length()) {
            val sObj = sessionsArr.optJSONObject(i)
                ?: return BackupValidationResult.Invalid("Malformed session entry at index $i.") to null
            val treeEntry = sObj.optString("treeEntry")
            val rawTree = entries[treeEntry]?.toString(Charsets.UTF_8)
                ?: return BackupValidationResult.Invalid("Missing conversation file: $treeEntry.") to null
            val parsed = runCatching { ConversationTree.fromJson(rawTree) }.getOrNull()
                ?: return BackupValidationResult.Invalid("Corrupt conversation JSON in $treeEntry.") to null
            if (parsed.sessionId.isBlank()) {
                return BackupValidationResult.Invalid("Blank session ID in $treeEntry.") to null
            }
        }

        return BackupValidationResult.Valid(version, sessionsArr.length()) to manifest
    }
}
