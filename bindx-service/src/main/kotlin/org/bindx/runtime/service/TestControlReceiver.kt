package org.bindx.runtime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention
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
        const val ACTION_REVOKE_APP = "org.bindx.runtime.ACTION_REVOKE_APP"
        const val ACTION_CLEAR_ALL_AUTH = "org.bindx.runtime.ACTION_CLEAR_ALL_AUTH"
        const val ACTION_RESCAN_MODELS = "org.bindx.runtime.ACTION_RESCAN_MODELS"
        const val ACTION_CONFIGURE_FOLDER = "org.bindx.runtime.ACTION_CONFIGURE_FOLDER"
        const val ACTION_CLEAR_MODELS = "org.bindx.runtime.ACTION_CLEAR_MODELS"
        const val ACTION_FAST_WIPE_MODELS = "org.bindx.runtime.ACTION_FAST_WIPE_MODELS"
        const val ACTION_RESTORE_MODELS = "org.bindx.runtime.ACTION_RESTORE_MODELS"
        const val ACTION_ACTUAL_WIPE_MODELS = "org.bindx.runtime.ACTION_ACTUAL_WIPE_MODELS"
        const val ACTION_GRANT_APP = "org.bindx.runtime.ACTION_GRANT_APP"
        const val ACTION_TEST_TTS = "org.bindx.runtime.ACTION_TEST_TTS"
        const val ACTION_TEST_STT = "org.bindx.runtime.ACTION_TEST_STT"
        const val ACTION_TEST_INFERENCE = "org.bindx.runtime.ACTION_TEST_INFERENCE"
        const val ACTION_CLEAR_AUDIT_LOGS = "org.bindx.runtime.ACTION_CLEAR_AUDIT_LOGS"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_FOLDER_URI = "folder_uri"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? BindXApplication ?: return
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
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "org.bindx.chat"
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
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "org.bindx.chat"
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
                val text = intent.getStringExtra("text") ?: "BindX on device speech synthesis is operational."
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
                val text = intent.getStringExtra("text") ?: "Hello from BindX."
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
                        val pcm = org.bindx.runtime.audio.WavPcm.decodePrompt(uri)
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
                        val promptTokens = (pcm.samples.size / org.bindx.runtime.audio.WavPcm.WHISPER_RATE).coerceAtLeast(1)
                        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
                        app.database.inferenceAuditDao().insertLog(
                            InferenceAuditLog(
                                requestId = requestId,
                                sessionId = sessionId,
                                packageName = "org.bindx.chat",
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
            ACTION_TEST_INFERENCE -> {
                val modelId = intent.getStringExtra("modelId")
                val prompt = intent.getStringExtra("prompt") ?: "hi"
                val systemPrompt = intent.getStringExtra("systemPrompt")
                val maxTokens = intent.getIntExtra("maxTokens", 128)
                val modality = intent.getStringExtra("modality") ?: Modality.TEXT_LLM
                val accelExtra = intent.getStringExtra("accel")
                if (!accelExtra.isNullOrBlank() && !modelId.isNullOrBlank()) {
                    org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context)
                        .edit()
                        .putString(org.bindx.runtime.ui.models.ModelTuningPrefs.accelKey(modelId), accelExtra.trim().uppercase())
                        .apply()
                }
                Log.i(TAG, "ACTION_TEST_INFERENCE: modelId=$modelId, prompt='$prompt', modality=$modality, accel=$accelExtra")
                scope.launch {
                    try {
                        val appInfo = AuthorizedApp(
                            packageName = "org.bindx.chat",
                            certHash = "TEST_HARNESS",
                            appName = "Automated Test Harness",
                            allowedModalities = "TEXT_LLM,TTS,STT",
                            expiresAt = 0L
                        )
                        val request = org.bindx.core.InferenceRequest(
                            requestId = "test-infer-${System.currentTimeMillis()}",
                            sessionId = "automated-test-session",
                            prompt = prompt,
                            systemPrompt = systemPrompt,
                            modality = modality,
                            preferredModelId = modelId,
                            allowCloudFallback = false,
                            maxTokens = maxTokens
                        )
                        val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                            override fun onRoutingDecided(route: String?) {
                                Log.i(TAG, "TEST_INFERENCE_ROUTING: route='$route'")
                            }
                            override fun onToken(token: String?) {
                                Log.i(TAG, "TEST_INFERENCE_TOKEN: '$token'")
                            }
                            override fun onComplete(reason: String?, promptTokens: Int, completionTokens: Int) {
                                Log.i(TAG, "TEST_INFERENCE_COMPLETE: reason='$reason' promptTokens=$promptTokens completionTokens=$completionTokens")
                            }
                            override fun onError(errorCode: Int, errorMessage: String?) {
                                Log.e(TAG, "TEST_INFERENCE_ERROR: code=$errorCode message='$errorMessage'")
                            }
                            override fun onConsentRequired(consentIntent: Intent?) {
                                Log.w(TAG, "TEST_INFERENCE_CONSENT_REQUIRED: intent='$consentIntent'")
                            }
                        }
                        val pipeline = InferencePipeline(context, ConsentNotificationManager(context))
                        pipeline.executeApprovedInference(
                            appInfo = appInfo,
                            request = request,
                            callback = callback,
                            scope = scope,
                            onInferenceStarted = { Log.i(TAG, "TEST_INFERENCE_STARTED") },
                            onInferenceFinished = { Log.i(TAG, "TEST_INFERENCE_FINISHED") }
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "ACTION_TEST_INFERENCE exception: ${e.message}", e)
                    }
                }
            }
        }
    }
}
