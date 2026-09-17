package com.aihub.daemon.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.bindx.core.Modality
import com.aihub.daemon.AiHubApplication
import com.aihub.daemon.data.db.AuthorizedApp
import com.aihub.daemon.data.db.InferenceAuditLog
import com.aihub.daemon.privacy.AuditRetention
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver for automated ADB-driven integration tests.
 * Enables tests to reset or revoke authorizations deterministically without manual database tampering.
 * Protected by android.permission.DUMP so only ADB shell (UID 2000) or privileged/system processes can dispatch to it.
 */
class TestControlReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "TestControlReceiver"
        const val ACTION_REVOKE_APP = "com.aihub.daemon.ACTION_REVOKE_APP"
        const val ACTION_CLEAR_ALL_AUTH = "com.aihub.daemon.ACTION_CLEAR_ALL_AUTH"
        const val ACTION_RESCAN_MODELS = "com.aihub.daemon.ACTION_RESCAN_MODELS"
        const val ACTION_CONFIGURE_FOLDER = "com.aihub.daemon.ACTION_CONFIGURE_FOLDER"
        const val ACTION_CLEAR_MODELS = "com.aihub.daemon.ACTION_CLEAR_MODELS"
        const val ACTION_FAST_WIPE_MODELS = "com.aihub.daemon.ACTION_FAST_WIPE_MODELS"
        const val ACTION_RESTORE_MODELS = "com.aihub.daemon.ACTION_RESTORE_MODELS"
        const val ACTION_ACTUAL_WIPE_MODELS = "com.aihub.daemon.ACTION_ACTUAL_WIPE_MODELS"
        const val ACTION_GRANT_APP = "com.aihub.daemon.ACTION_GRANT_APP"
        const val ACTION_TEST_TTS = "com.aihub.daemon.ACTION_TEST_TTS"
        const val ACTION_TEST_STT = "com.aihub.daemon.ACTION_TEST_STT"
        const val ACTION_CLEAR_AUDIT_LOGS = "com.aihub.daemon.ACTION_CLEAR_AUDIT_LOGS"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_FOLDER_URI = "folder_uri"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? AiHubApplication ?: return
        val scope = CoroutineScope(Dispatchers.IO)

        when (intent.action) {
            ACTION_FAST_WIPE_MODELS -> {
                scope.launch {
                    val prefs = app.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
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
                        } else null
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
            ACTION_RESTORE_MODELS -> {
                scope.launch {
                    val prefs = app.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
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
                        } else null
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
            ACTION_ACTUAL_WIPE_MODELS -> {
                scope.launch {
                    val prefs = app.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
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
                        } else null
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
            ACTION_CONFIGURE_FOLDER -> {
                val rawUri = intent.getStringExtra(EXTRA_FOLDER_URI) ?: "file:///sdcard/Documents/LLM Models"
                val uriStr = if (!rawUri.contains("://")) "file://$rawUri" else rawUri
                scope.launch {
                    val prefs = app.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
                    val existing = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
                    val updated = existing + uriStr
                    prefs.edit()
                        .putString("selected_folder_uri", uriStr)
                        .putStringSet("configured_folder_uris", updated)
                        .apply()
                    Log.i(TAG, "Configured folder URI: $uriStr (total configured: ${updated.size})")

                    // Rescan immediately with configured folders
                    val urisToScan = updated.map { android.net.Uri.parse(it) }
                    val discovered = app.safModelLoader.scanAllAvailableModels(urisToScan)
                    val finalized = app.commitIndexedModels(discovered)
                    Log.i(TAG, "CONFIGURE_COMPLETE: ${finalized.size} models indexed from $uriStr")
                }
            }
            ACTION_CLEAR_AUDIT_LOGS -> {
                scope.launch {
                    app.database.inferenceAuditDao().clearAllLogs()
                    // Also drop cached Piper WAVs used by Inspector playback
                    val ttsDir = java.io.File(app.cacheDir, "tts_audio")
                    var deleted = 0
                    if (ttsDir.isDirectory) {
                        ttsDir.listFiles()?.forEach { f ->
                            if (f.isFile && f.delete()) deleted++
                        }
                    }
                    Log.i(TAG, "CLEARED_AUDIT_LOGS: inference_audit_logs emptied; deleted $deleted tts_audio files")
                }
            }
            ACTION_CLEAR_MODELS -> {
                scope.launch {
                    app.database.localModelDao().clearAll()
                    Log.i(TAG, "CLEARED_MODELS: All model entries removed from database")
                }
            }
            ACTION_REVOKE_APP -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "io.aihub.sample.chat"
                scope.launch {
                    app.database.authorizedAppDao().revokeApp(pkg)
                    Log.i(TAG, "Revoked authorization for app: $pkg")
                }
            }
            ACTION_CLEAR_ALL_AUTH -> {
                scope.launch {
                    app.database.authorizedAppDao().clearAll()
                    Log.i(TAG, "Cleared all authorized apps")
                }
            }
            ACTION_RESCAN_MODELS -> {
                scope.launch {
                    val prefs = app.getSharedPreferences("ai_hub_prefs", Context.MODE_PRIVATE)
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
                        // Check default test folder if exists
                        val defaultDocDir = java.io.File("/sdcard/Documents/LLM Models")
                        if (defaultDocDir.exists()) listOf(android.net.Uri.fromFile(defaultDocDir)) else emptyList()
                    }
                    val discovered = app.safModelLoader.scanAllAvailableModels(urisToScan)
                    val finalized = app.commitIndexedModels(discovered)
                    Log.i(TAG, "RESCAN_COMPLETE: ${finalized.size} models indexed. Discovered: ${finalized.map { "${it.displayName}(${it.modality})" }}")
                }
            }
            ACTION_GRANT_APP -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "io.aihub.sample.chat"
                val modalities = intent.getStringExtra("modalities") ?: "TEXT_LLM,TTS"
                scope.launch {
                    val cert = app.appAuthenticator.getCertSha256(app.packageManager, pkg)
                    app.database.authorizedAppDao().insertOrUpdate(
                        AuthorizedApp(
                            packageName = pkg,
                            certHash = cert,
                            appName = "Sample Spoke Chat",
                            allowedModalities = modalities,
                            expiresAt = 0L // Permanent
                        )
                    )
                    Log.i(TAG, "GRANT_COMPLETE: Granted modalities '$modalities' to $pkg")
                }
            }
            ACTION_TEST_TTS -> {
                val text = intent.getStringExtra("text") ?: "AI Hub on device speech synthesis is operational."
                scope.launch {
                    try {
                        val requestedVoice = intent.getStringExtra("voice") ?: intent.getStringExtra("modelId")
                        val ttsModels = app.database.localModelDao().getModelsByModality(Modality.TTS)
                        val model = if (!requestedVoice.isNullOrBlank()) {
                            ttsModels.find { it.modelId.contains(requestedVoice, ignoreCase = true) } ?: ttsModels.firstOrNull()
                        } else {
                            ttsModels.find { it.modelId.contains("ryan", ignoreCase = true) }
                                ?: ttsModels.find { it.modelId.contains("amy", ignoreCase = true) }
                                ?: ttsModels.find { it.modelId.contains("medium", ignoreCase = true) }
                                ?: ttsModels.firstOrNull()
                        }
                        val uri = model?.fileUriString?.let { android.net.Uri.parse(it) }
                        val id = model?.modelId ?: "piper_tts"
                        val file = app.piperTtsEngine.synthesizeToFile(text, uri, id)
                        Log.i(TAG, "TEST_TTS_SUCCESS: Synthesized ${file.length()} bytes to ${file.absolutePath} for model ${model?.displayName}")
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_TTS_FAILED: ${e.message}", e)
                    }
                }
            }
            ACTION_TEST_STT -> {
                val text = intent.getStringExtra("text") ?: "Hello from AI Hub."
                val wavPath = intent.getStringExtra("wav_path")
                scope.launch {
                    try {
                        val sttModels = app.database.localModelDao().getModelsByModality(Modality.STT)
                        val sttModel = sttModels.firstOrNull()
                        if (sttModel == null) {
                            Log.e(TAG, "TEST_STT_FAILED: No STT model indexed")
                            return@launch
                        }
                        val wavFile = if (!wavPath.isNullOrBlank()) {
                            java.io.File(wavPath)
                        } else {
                            val ttsModels = app.database.localModelDao().getModelsByModality(Modality.TTS)
                            val ttsModel = ttsModels.find { it.modelId.contains("ryan", ignoreCase = true) }
                                ?: ttsModels.find { it.modelId.contains("amy", ignoreCase = true) }
                                ?: ttsModels.find { it.modelId.contains("lessac", ignoreCase = true) }
                                ?: ttsModels.firstOrNull()
                            if (ttsModel == null) {
                                Log.e(TAG, "TEST_STT_FAILED: No TTS model to generate fixture WAV")
                                return@launch
                            }
                            val uri = ttsModel.fileUriString?.let { android.net.Uri.parse(it) }
                            app.piperTtsEngine.synthesizeToFile(text, uri, ttsModel.modelId)
                        }
                        if (!wavFile.isFile || wavFile.length() < 44L) {
                            Log.e(TAG, "TEST_STT_FAILED: WAV missing or too small: ${wavFile.absolutePath}")
                            return@launch
                        }
                        val wavBytes = wavFile.readBytes()
                        val uri = "data:audio/wav;base64," +
                            android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
                        val pcm = com.aihub.daemon.audio.WavPcm.decodePrompt(uri)
                        if (pcm == null || pcm.samples.isEmpty()) {
                            Log.e(TAG, "TEST_STT_FAILED: Could not decode mono WAV (${wavBytes.size} bytes)")
                            return@launch
                        }
                        val modelUri = android.net.Uri.parse(sttModel.fileUriString)
                        val rawFile = if (modelUri.scheme == "file") java.io.File(modelUri.path ?: "") else null
                        val filePath = if (rawFile != null && rawFile.exists()) rawFile.absolutePath else null
                        var fd = -1
                        if (filePath == null) {
                            fd = try {
                                app.safModelLoader.openNativeFd(modelUri)
                            } catch (e: Exception) {
                                Log.e(TAG, "TEST_STT_FAILED: openNativeFd ${e.message}")
                                -1
                            }
                        }
                        val t0 = System.currentTimeMillis()
                        val loaded = app.whisperEngine.load(filePath, fd, sttModel.modelId)
                        if (fd >= 0) {
                            try {
                                android.os.ParcelFileDescriptor.adoptFd(fd).close()
                            } catch (_: Exception) {}
                        }
                        if (!loaded) {
                            Log.e(TAG, "TEST_STT_FAILED: whisper_init failed for ${sttModel.modelId}")
                            return@launch
                        }
                        val transcript = app.whisperEngine.transcribe(pcm.samples)
                        val dur = System.currentTimeMillis() - t0
                        if (transcript.isNullOrBlank()) {
                            Log.e(TAG, "TEST_STT_FAILED: empty transcript after ${dur}ms")
                            return@launch
                        }
                        val expected = text.lowercase()
                        val got = transcript.lowercase()
                        val tokens = expected.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
                        val hits = tokens.count { got.contains(it) }
                        val requestId = "stt-test-${System.currentTimeMillis()}"
                        val sessionId = "whisper-test"
                        val promptUri = uri
                        val auditPrompt = AuditRetention.retainSttAudioForAudit(
                            app,
                            promptUri,
                            requestId,
                            forceRetain = true
                        )
                        val promptTokens = (pcm.samples.size / com.aihub.daemon.audio.WavPcm.WHISPER_RATE).coerceAtLeast(1)
                        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
                        app.database.inferenceAuditDao().insertLog(
                            InferenceAuditLog(
                                requestId = requestId,
                                sessionId = sessionId,
                                packageName = "io.aihub.sample.chat",
                                appName = "Sample Spoke Chat",
                                modality = Modality.STT,
                                promptText = auditPrompt,
                                responseText = transcript,
                                promptTokens = promptTokens,
                                completionTokens = completionTokens,
                                routeUsed = "${sttModel.displayName} (whisper.cpp)",
                                durationMs = dur
                            )
                        )
                        Log.i(
                            TAG,
                            "TEST_STT_SUCCESS: model=${sttModel.displayName} wav=${wavFile.name} " +
                                "samples=${pcm.samples.size} dur=${dur}ms hits=$hits/${tokens.size} " +
                                "transcript='$transcript' session=$sessionId"
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_STT_FAILED: ${e.message}", e)
                    }
                }
            }
        }
    }
}
