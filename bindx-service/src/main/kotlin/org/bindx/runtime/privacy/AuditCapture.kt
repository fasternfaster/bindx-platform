package org.bindx.runtime.privacy

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.InferenceAuditLog

/**
 * Per-app Inspector capture (INSP-01.4).
 *
 * Missing means off. The first run of this build copies packages that are already
 * authorized or already present in the audit log into the monitored set.
 */
object AuditCapture {
    private const val TAG = "AuditCapture"
    private const val PREFS = "bindx_audit_capture"
    private const val KEY_SEEDED = "seeded"
    private const val KEY_ENABLED = "enabled"
    private val lock = Any()
    private val ready = CompletableDeferred<Unit>()
    private val seedStarted = AtomicBoolean(false)

    fun isSeeded(context: Context): Boolean = synchronized(lock) {
        prefs(context).getBoolean(KEY_SEEDED, false)
    }

    fun enabledPackages(context: Context): Set<String> = synchronized(lock) {
        readEnabled(prefs(context))
    }

    suspend fun awaitReady() {
        if (!ready.isCompleted) {
            withTimeoutOrNull(5_000) { ready.await() }
        }
    }

    /**
     * One-time seed. [knownPackages] is the union of currently authorized packages
     * and packages that already have audit rows.
     */
    fun seed(context: Context, knownPackages: Set<String>) {
        try {
            synchronized(lock) {
                val prefs = prefs(context)
                val seeded = prefs.getBoolean(KEY_SEEDED, false)
                val stored = readEnabled(prefs)
                val resolved = resolveEnabled(seeded, stored, knownPackages)
                if (!seeded) {
                    write(prefs, resolved, seeded = true)
                }
            }
        } finally {
            if (!ready.isCompleted) ready.complete(Unit)
        }
    }

    fun unblock() {
        if (!ready.isCompleted) ready.complete(Unit)
    }

    fun setEnabled(context: Context, packageName: String, enabled: Boolean) {
        synchronized(lock) {
            val prefs = prefs(context)
            val now = readEnabled(prefs).toMutableSet()
            if (enabled) now += packageName else now -= packageName
            write(prefs, now, seeded = true)
        }
    }

    fun setAll(context: Context, packageNames: Collection<String>, enabled: Boolean) {
        synchronized(lock) {
            val prefs = prefs(context)
            val now = readEnabled(prefs).toMutableSet()
            if (enabled) now += packageNames else now -= packageNames.toSet()
            write(prefs, now, seeded = true)
        }
    }

    suspend fun allows(context: Context, packageName: String): Boolean {
        if (!ready.isCompleted && seedStarted.get()) {
            awaitReady()
        }
        return packageName in enabledPackages(context)
    }

    fun markSeedStarted() {
        seedStarted.set(true)
    }

    /**
     * Writes the row when capture is on. A test [testInsert] hook records the row
     * without reading capture prefs. When capture is off, Inspector-only copies of
     * this turn (attachment cache, retained mic, TTS wav) are removed.
     */
    suspend fun commit(
        app: BindXApplication,
        row: InferenceAuditLog,
        testInsert: (suspend (InferenceAuditLog) -> Unit)?,
    ) {
        if (testInsert != null) {
            testInsert.invoke(row)
            return
        }
        if (!allows(app, row.packageName)) {
            Log.i(TAG, "skip package=${row.packageName} modality=${row.modality} requestId=${row.requestId}")
            discardUnrecorded(app, row.requestId, row.audioUri, row.attachmentUri, row.imageUri)
            return
        }
        app.database.inferenceAuditDao().insertLog(row)
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readEnabled(prefs: SharedPreferences): Set<String> {
        if (!prefs.getBoolean(KEY_SEEDED, false)) return emptySet()
        return prefs.getStringSet(KEY_ENABLED, emptySet()).orEmpty().toSet()
    }

    private fun write(prefs: SharedPreferences, enabled: Set<String>, seeded: Boolean) {
        prefs.edit()
            .putStringSet(KEY_ENABLED, HashSet(enabled))
            .putBoolean(KEY_SEEDED, seeded)
            .commit()
    }
}

/** First run monitors [knownPackages]. Later runs keep the stored set, including an empty one. */
internal fun resolveEnabled(
    seeded: Boolean,
    stored: Set<String>,
    knownPackages: Set<String>,
): Set<String> = if (seeded) stored else knownPackages

internal fun discardUnrecorded(
    context: Context,
    requestId: String,
    audioUri: String?,
    attachmentUri: String?,
    imageUri: String? = null,
) {
    discardOwnedFile(context, audioUri)
    discardOwnedFile(context, attachmentUri)
    discardOwnedFile(context, imageUri)
    val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    if (safeId.isBlank()) return
    val dir = File(context.cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR)
    val matches = dir.listFiles()?.filter { file ->
        file.name == "req_$safeId.jpg" || file.name.startsWith("req_${safeId}_")
    }.orEmpty()
    for (file in matches) {
        if (isInspectorOwnedFile(inspectorRoots(context), file)) file.delete()
    }
}

internal fun isInspectorOwnedFile(roots: List<File>, file: File): Boolean {
    val candidate = try {
        file.canonicalFile
    } catch (_: Exception) {
        return false
    }
    if (!candidate.isFile) return false
    return roots.any { root ->
        val base = try {
            root.canonicalFile
        } catch (_: Exception) {
            return@any false
        }
        val path = candidate.path
        val rootPath = base.path
        path == rootPath || path.startsWith(rootPath + File.separator)
    }
}

private fun discardOwnedFile(context: Context, uri: String?) {
    if (uri.isNullOrBlank() || !uri.startsWith("file://")) return
    val file = File(uri.removePrefix("file://"))
    if (isInspectorOwnedFile(inspectorRoots(context), file)) file.delete()
}

private fun inspectorRoots(context: Context): List<File> = listOf(
    File(context.cacheDir, AuditRetention.TTS_AUDIO_DIR),
    File(context.cacheDir, AuditRetention.STT_AUDIO_DIR),
    File(context.filesDir, AuditRetention.STT_AUDIO_DIR),
    File(context.cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR),
)
