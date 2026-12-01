package org.bindx.runtime.service

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp

/**
 * Model-folder / auth admin ADB actions extracted from [TestControlReceiver].
 * Behavior unchanged.
 */
internal object TestControlModelAdmin {
    private const val TAG = "TestControlReceiver"

    fun runFastWipeModels(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            val prefs = app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            val savedTreeUri = prefs.getString("selected_folder_uri", null)
            val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
            val combinedUris = (savedSet + listOfNotNull(savedTreeUri)).ifEmpty {
                listOf("file:///sdcard/Documents/LLM Models")
            }
            var renamedCount = 0
            for (uriStr in combinedUris) {
                val uri = android.net.Uri.parse(uriStr)
                val dir = if (uri.scheme == "file" || uri.scheme == null) {
                    java.io.File(uri.path ?: uriStr)
                } else {
                    null
                }
                if (dir != null && dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        if (!file.name.endsWith(".ignore") && !file.isDirectory) {
                            val renamed = java.io.File(file.parentFile, "${file.name}.ignore")
                            if (file.renameTo(renamed)) renamedCount++
                        }
                    }
                }
            }
            app.database.localModelDao().clearAll()
            Log.i(TAG, "FAST_WIPE_COMPLETE: Renamed $renamedCount files to .ignore. Database cleared (0 models).")
        }
    }

    fun runRestoreModels(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            val prefs = app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            val savedTreeUri = prefs.getString("selected_folder_uri", null)
            val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
            val combinedUris = (savedSet + listOfNotNull(savedTreeUri)).ifEmpty {
                listOf("file:///sdcard/Documents/LLM Models")
            }
            var restoredCount = 0
            for (uriStr in combinedUris) {
                val uri = android.net.Uri.parse(uriStr)
                val dir = if (uri.scheme == "file" || uri.scheme == null) {
                    java.io.File(uri.path ?: uriStr)
                } else {
                    null
                }
                if (dir != null && dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        if (file.name.endsWith(".ignore") && !file.isDirectory) {
                            val originalName = file.name.removeSuffix(".ignore")
                            val restored = java.io.File(file.parentFile, originalName)
                            if (file.renameTo(restored)) restoredCount++
                        }
                    }
                }
            }
            val urisToScan = combinedUris.map { android.net.Uri.parse(it) }
            val discovered = app.safModelLoader.scanAllAvailableModels(urisToScan)
            val finalized = app.commitIndexedModels(discovered)
            Log.i(TAG, "RESTORE_COMPLETE: Restored $restoredCount files. ${finalized.size} models indexed.")
        }
    }

    fun runActualWipeModels(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            val prefs = app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            val savedTreeUri = prefs.getString("selected_folder_uri", null)
            val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
            val combinedUris = (savedSet + listOfNotNull(savedTreeUri)).ifEmpty {
                listOf("file:///sdcard/Documents/LLM Models")
            }
            var deletedCount = 0
            for (uriStr in combinedUris) {
                val uri = android.net.Uri.parse(uriStr)
                val dir = if (uri.scheme == "file" || uri.scheme == null) {
                    java.io.File(uri.path ?: uriStr)
                } else {
                    null
                }
                if (dir != null && dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        if (file.deleteRecursively()) deletedCount++
                    }
                }
            }
            app.database.localModelDao().clearAll()
            Log.i(TAG, "ACTUAL_WIPE_COMPLETE: Deleted $deletedCount items. Database cleared.")
        }
    }

    fun runConfigureFolder(context: Context, app: BindXApplication, intent: Intent, scope: CoroutineScope) {
        val rawUri = intent.getStringExtra(TestControlReceiver.EXTRA_FOLDER_URI) ?: "file:///sdcard/Documents/LLM Models"
        val uriStr = if (!rawUri.contains("://")) "file://$rawUri" else rawUri
        scope.launch {
            val prefs = app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            val existing = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
            val updated = existing + uriStr
            prefs.edit()
                .putString("selected_folder_uri", uriStr)
                .putStringSet("configured_folder_uris", updated)
                .apply()
            Log.i(TAG, "Configured folder URI: $uriStr (total configured: ${updated.size})")

            val urisToScan = updated.map { android.net.Uri.parse(it) }
            val discovered = app.safModelLoader.scanAllAvailableModels(urisToScan)
            val finalized = app.commitIndexedModels(discovered)
            Log.i(TAG, "CONFIGURE_COMPLETE: ${finalized.size} models indexed from $uriStr")
        }
    }

    fun runClearAuditLogs(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            app.database.inferenceAuditDao().clearAllLogs()
            val ttsDir = java.io.File(app.cacheDir, "tts_audio")
            var deleted = 0
            if (ttsDir.isDirectory) {
                ttsDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.delete()) deleted++
                }
            }
            val attachDir = java.io.File(app.cacheDir, org.bindx.runtime.privacy.AuditRetention.ATTACHMENT_CACHE_DIR)
            var deletedAttach = 0
            if (attachDir.isDirectory) {
                attachDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.delete()) deletedAttach++
                }
            }
            Log.i(TAG, "CLEARED_AUDIT_LOGS: inference_audit_logs emptied; deleted $deleted tts_audio files, $deletedAttach attachments")
        }
    }

    fun runClearModels(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            app.database.localModelDao().clearAll()
            Log.i(TAG, "CLEARED_MODELS: All model entries removed from database")
        }
    }

    fun runRevokeApp(app: BindXApplication, intent: Intent, scope: CoroutineScope) {
        val pkg = intent.getStringExtra(TestControlReceiver.EXTRA_PACKAGE_NAME) ?: "org.bindx.chat"
        scope.launch {
            app.database.authorizedAppDao().revokeApp(pkg)
            Log.i(TAG, "Revoked authorization for app: $pkg")
        }
    }

    fun runClearAllAuth(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            app.database.authorizedAppDao().clearAll()
            Log.i(TAG, "Cleared all authorized apps")
        }
    }

    fun runRescanModels(app: BindXApplication, scope: CoroutineScope) {
        scope.launch {
            val prefs = app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            val savedTreeUri = prefs.getString("selected_folder_uri", null)
            val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
            val combinedUris = if (savedTreeUri != null && !savedSet.contains(savedTreeUri)) {
                savedSet + savedTreeUri
            } else {
                savedSet
            }
            val urisToScan = if (combinedUris.isNotEmpty()) {
                combinedUris.map { android.net.Uri.parse(it) }
            } else {
                val defaultDocDir = java.io.File("/sdcard/Documents/LLM Models")
                if (defaultDocDir.exists()) listOf(android.net.Uri.fromFile(defaultDocDir)) else emptyList()
            }
            val discovered = app.safModelLoader.scanAllAvailableModels(urisToScan)
            val finalized = app.commitIndexedModels(discovered)
            Log.i(TAG, "RESCAN_COMPLETE: ${finalized.size} models indexed. Discovered: ${finalized.map { "${it.displayName}(${it.modality})" }}")
        }
    }

    fun runGrantApp(context: Context, app: BindXApplication, intent: Intent, scope: CoroutineScope) {
        val pkg = intent.getStringExtra(TestControlReceiver.EXTRA_PACKAGE_NAME) ?: "org.bindx.chat"
        val modalities = intent.getStringExtra("modalities") ?: "TEXT_LLM,TTS"
        val resolvedName = intent.getStringExtra("app_name") ?: runCatching {
            app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrElse { pkg }
        scope.launch {
            val cert = app.appAuthenticator.getCertSha256(app.packageManager, pkg)
            app.database.authorizedAppDao().insertOrUpdate(
                AuthorizedApp(
                    packageName = pkg,
                    certHash = cert,
                    appName = resolvedName,
                    allowedModalities = modalities,
                    expiresAt = 0L,
                ),
            )
            Log.i(TAG, "GRANT_COMPLETE: Granted modalities '$modalities' to $pkg")
        }
    }
}
