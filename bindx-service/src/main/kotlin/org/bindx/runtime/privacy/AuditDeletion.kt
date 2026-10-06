package org.bindx.runtime.privacy

import android.content.Context
import android.util.Log
import java.io.File
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.ui.inspector.extractAudioPathHints

/**
 * SPOKE-03.10: user-initiated deletion of Inspector history (single turn, session, or everything)
 * without wiping app data/cache. Deletes the Room rows first, then best-effort removes media files
 * those rows referenced, but only inside Hub-owned directories.
 */
object AuditDeletion {
    private const val TAG = "AuditDeletion"
    private const val SQLITE_IN_CHUNK = 500
    private val fileUriRegex = Regex("""file://([^)\s"'>]+)""")

    /** Hub-owned roots whose files may be deleted alongside their audit rows. */
    fun ownedMediaRoots(context: Context): List<File> = listOfNotNull(
        context.cacheDir,
        context.filesDir,
        context.getExternalFilesDir(null),
    )

    suspend fun deleteLogs(
        context: Context,
        database: AppDatabase,
        logs: List<InferenceAuditLog>,
    ) {
        if (logs.isEmpty()) return
        val ids = logs.map { it.id }.distinct()
        ids.chunked(SQLITE_IN_CHUNK).forEach { database.inferenceAuditDao().deleteLogsByIds(it) }
        val files = referencedMediaFiles(
            logs = logs,
            roots = ownedMediaRoots(context),
            attachmentDir = File(context.cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR),
        )
        val deleted = files.count { runCatching { it.delete() }.getOrDefault(false) }
        Log.i(TAG, "Deleted ${ids.size} audit rows and $deleted/${files.size} media files")
    }

    suspend fun clearAll(
        context: Context,
        database: AppDatabase,
    ) {
        database.inferenceAuditDao().clearAllLogs()
        val dirs = listOfNotNull(
            File(context.cacheDir, AuditRetention.TTS_AUDIO_DIR),
            File(context.cacheDir, AuditRetention.STT_AUDIO_DIR),
            File(context.cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR),
            context.getExternalFilesDir(null)?.let { File(it, AuditRetention.GENERATED_IMAGES_DIR) },
        )
        var deleted = 0
        for (dir in dirs) {
            dir.listFiles()?.forEach { if (it.isFile && runCatching { it.delete() }.getOrDefault(false)) deleted++ }
        }
        Log.i(TAG, "Cleared all audit rows and $deleted media files")
    }

    /**
     * Files referenced by [logs] (attachment URIs, `file://` links, audio path hints) that resolve
     * inside one of [roots]. Relative names resolve against [attachmentDir] like the Inspector does.
     */
    fun referencedMediaFiles(
        logs: List<InferenceAuditLog>,
        roots: List<File>,
        attachmentDir: File,
    ): List<File> {
        val rootPaths = roots.mapNotNull { runCatching { it.canonicalPath + File.separator }.getOrNull() }
        val candidates = linkedSetOf<String>()
        for (log in logs) {
            log.attachmentUri?.let { candidates += it }
            for (text in listOfNotNull(log.responseText, log.promptText)) {
                fileUriRegex.findAll(text).forEach { candidates += it.groupValues[1] }
            }
            extractAudioPathHints(log.responseText).forEach { if (!it.startsWith("data:")) candidates += it }
            extractAudioPathHints(log.promptText).forEach { if (!it.startsWith("data:")) candidates += it }
        }
        return candidates.mapNotNull { raw ->
            val path = raw.removePrefix("file://").trim()
            if (path.isEmpty() || path.length > 4096) return@mapNotNull null
            val file = File(path).let { if (it.isAbsolute) it else File(attachmentDir, path) }
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return@mapNotNull null
            if (rootPaths.none { canonical.startsWith(it) }) return@mapNotNull null
            File(canonical).takeIf { it.isFile }
        }.distinct()
    }
}
