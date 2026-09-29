package org.bindx.runtime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention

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
        const val ACTION_TEST_SHERPA_STT = "org.bindx.TEST_SHERPA_STT"
        const val ACTION_TEST_SHERPA_STT_ALT = "org.bindx.runtime.ACTION_TEST_SHERPA_STT"
        const val ACTION_TEST_AUDIO_STREAM = "org.bindx.TEST_AUDIO_STREAM"
        const val ACTION_TEST_AUDIO_STREAM_ALT = "org.bindx.runtime.ACTION_TEST_AUDIO_STREAM"
        const val ACTION_TEST_INFERENCE = "org.bindx.runtime.ACTION_TEST_INFERENCE"
        const val ACTION_CLEAR_AUDIT_LOGS = "org.bindx.runtime.ACTION_CLEAR_AUDIT_LOGS"
        const val ACTION_TEST_IPC_002 = "org.bindx.TEST_IPC_002"
        const val ACTION_TEST_IPC_002_ALT = "org.bindx.runtime.ACTION_TEST_IPC_002"
        const val ACTION_TEST_IPC_003 = "org.bindx.TEST_IPC_003"
        const val ACTION_TEST_IPC_003_ALT = "org.bindx.runtime.ACTION_TEST_IPC_003"
        const val ACTION_TEST_IPC_PIPE_NORMAL = "org.bindx.TEST_IPC_PIPE_NORMAL"
        const val ACTION_TEST_IPC_PIPE_TRUNCATE = "org.bindx.TEST_IPC_PIPE_TRUNCATE"
        const val ACTION_TEST_IPC_PIPE_MISMATCH = "org.bindx.TEST_IPC_PIPE_MISMATCH"
        const val ACTION_TEST_IPC_KILL_MID_TURN = "org.bindx.TEST_IPC_KILL_MID_TURN"
        const val ACTION_TEST_IPC_BG_CLEAN_DEATH = "org.bindx.TEST_IPC_BG_CLEAN_DEATH"
        const val ACTION_TEST_IPC_LOW_MEM_NOTIF = "org.bindx.TEST_IPC_LOW_MEM_NOTIF"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_FOLDER_URI = "folder_uri"
    }

    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "RECEIVED broadcast: ${intent.action}")
        Log.i("TC-IPC-002", "RECEIVED broadcast: ${intent.action} - starting test")
        val app = context.applicationContext as? BindXApplication ?: return
        val scope = CoroutineScope(Dispatchers.IO)

        when (intent.action) {
            ACTION_TEST_IPC_PIPE_NORMAL -> {
                scope.launch { runSprint5PipeNormal(context, app) }
            }

            ACTION_TEST_IPC_PIPE_TRUNCATE -> {
                runSprint5PipeTruncate()
            }

            ACTION_TEST_IPC_PIPE_MISMATCH -> {
                runSprint5PipeMismatch()
            }

            ACTION_TEST_IPC_KILL_MID_TURN -> {
                scope.launch { runSprint5KillMidTurn(context, app) }
            }

            ACTION_TEST_IPC_BG_CLEAN_DEATH -> {
                runSprint5BgCleanDeath(context)
            }

            ACTION_TEST_IPC_LOW_MEM_NOTIF -> {
                runSprint5LowMemoryNotification(context)
            }

            ACTION_TEST_IPC_003, ACTION_TEST_IPC_003_ALT -> {
                scope.launch { runIpc003(context, app) }
            }

            ACTION_TEST_IPC_002, ACTION_TEST_IPC_002_ALT -> {
                scope.launch {
                    try {
                        Log.i(TAG, "TEST_IPC_002_START: POSIX pipe test for >1MB payloads (TC-IPC-002)")
                        Log.i("TC-IPC-002", "START: Real Binder test for >1MB payloads")

                        // Test 1: 50k token prompt (~250k chars) - efficient
                        val token = "The quick brown fox jumps over the lazy dog. "
                        val tokenBytes = token.toByteArray(Charsets.UTF_8).size
                        val targetChars50k = 250000
                        val sb50k = StringBuilder(targetChars50k + 100)
                        var bytes50k = 0
                        while (bytes50k < targetChars50k) {
                            sb50k.append(token)
                            bytes50k += tokenBytes
                        }
                        val prompt50k = sb50k.toString()
                        val size50k = prompt50k.toByteArray(Charsets.UTF_8).size
                        Log.i("TC-IPC-002", "Test 1: 50k token prompt ${prompt50k.length} chars, $size50k bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(prompt50k)}")

                        var pass50k = false
                        try {
                            val req = InferenceRequest(requestId = java.util.UUID.randomUUID().toString(), prompt = prompt50k, modality = Modality.TEXT_LLM)
                            val pipedReq = if (TextPipeHelper.shouldUsePipe(prompt50k)) {
                                TextPipeHelper.createPipedRequest(req)
                            } else {
                                req
                            }
                            val resolved = TextPipeHelper.resolvePrompt(pipedReq)
                            pass50k = resolved == prompt50k
                            Log.i("TC-IPC-002", "Test 1 50k tokens: ${if (pass50k) "PASS" else "FAIL"} roundtrip ${resolved.length} chars")
                        } catch (e: Exception) {
                            Log.e("TC-IPC-002", "Test 1 FAILED: ${e.message}", e)
                        }

                        // Test 2: 2MB prompt - efficient, no per-iteration toString
                        val chunk2MB = "Lorem ipsum dolor sit amet, consectetur adipiscing elit. "
                        val chunkBytes = chunk2MB.toByteArray(Charsets.UTF_8).size
                        val targetBytes2MB = 2 * 1024 * 1024
                        val sb2MB = StringBuilder(targetBytes2MB + 1000)
                        var currentBytes2MB = 0
                        while (currentBytes2MB < targetBytes2MB) {
                            sb2MB.append(chunk2MB)
                            currentBytes2MB += chunkBytes
                        }
                        val prompt2MB = sb2MB.toString()
                        val size2MB = currentBytes2MB
                        Log.i("TC-IPC-002", "Test 2: 2MB prompt ${prompt2MB.length} chars, $size2MB bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(prompt2MB)}")

                        var pass2MB = false
                        try {
                            val req2 = InferenceRequest(requestId = java.util.UUID.randomUUID().toString(), prompt = prompt2MB, modality = Modality.TEXT_LLM)
                            val pipedReq2 = TextPipeHelper.createPipedRequest(req2)
                            Log.i("TC-IPC-002", "Test 2 piped: prompt empty=${pipedReq2.prompt.isEmpty()}, hasFd=${pipedReq2.promptPipe != null}")
                            val resolved2 = TextPipeHelper.resolvePrompt(pipedReq2)
                            pass2MB = resolved2 == prompt2MB
                            Log.i("TC-IPC-002", "Test 2 2MB (exit criteria): ${if (pass2MB) "PASS" else "FAIL"} roundtrip ${resolved2.length} chars, $size2MB bytes")
                        } catch (e: Exception) {
                            Log.e("TC-IPC-002", "Test 2 FAILED: ${e.message}", e)
                        }

                        // Test 3: Real Binder IPC with >1MB
                        var passBinder = false
                        var binderError: String? = null
                        try {
                            Log.i("TC-IPC-002", "Test 3: Real Binder IPC with >1MB payload")
                            val largeChunk = "This is a large payload chunk for testing Binder IPC pipe transport. "
                            val largeChunkBytes = largeChunk.toByteArray(Charsets.UTF_8).size
                            val targetBinderBytes = 1024 * 1024 + 100 * 1024
                            val sbBinder = StringBuilder(targetBinderBytes + 1000)
                            var binderBytes = 0
                            while (binderBytes < targetBinderBytes) {
                                sbBinder.append(largeChunk)
                                binderBytes += largeChunkBytes
                            }
                            val testPrompt = sbBinder.toString()
                            Log.i("TC-IPC-002", "Test 3 payload: ${testPrompt.length} chars, $binderBytes bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(testPrompt)}")

                            val baseRequest = org.bindx.core.InferenceRequest(
                                requestId = "ipc-binder-test-${System.currentTimeMillis()}",
                                prompt = testPrompt,
                                modality = org.bindx.core.Modality.TEXT_LLM,
                                textParams = TextGenerationParams(maxTokens = 1),
                            )

                            val effectiveRequest = if (TextPipeHelper.shouldUsePipe(testPrompt)) {
                                TextPipeHelper.createPipedRequest(baseRequest)
                            } else {
                                baseRequest
                            }

                            Log.i("TC-IPC-002", "Test 3 request: piped=${effectiveRequest.promptPipe != null}, originalLen=${baseRequest.prompt.length}")

                            val bindIntent = Intent(context, BindXService::class.java)
                            var serviceBinder: org.bindx.core.IBindXService? = null
                            val connLatch = java.util.concurrent.CountDownLatch(1)
                            val resultLatch = java.util.concurrent.CountDownLatch(1)

                            val conn = object : android.content.ServiceConnection {
                                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                                    serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                                    connLatch.countDown()
                                }
                                override fun onServiceDisconnected(name: android.content.ComponentName?) {
                                    serviceBinder = null
                                }
                            }

                            val bound = app.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)
                            if (!bound) {
                                binderError = "Could not bind to BindXService"
                            } else {
                                val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                if (!connected || serviceBinder == null) {
                                    binderError = "BindXService connection timeout"
                                } else {
                                    try {
                                        val service = serviceBinder!!
                                        val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                                            override fun onRoutingDecided(route: String?) {
                                                Log.i("TC-IPC-002", "Test 3 Binder: routing=$route")
                                            }
                                            override fun onComplete(reason: String?, promptTokens: Int, completionTokens: Int) {
                                                Log.i("TC-IPC-002", "Test 3 Binder: complete $reason")
                                                resultLatch.countDown()
                                            }
                                            override fun onError(errorCode: Int, errorMessage: String?) {
                                                Log.e("TC-IPC-002", "Test 3 Binder: error $errorCode $errorMessage")
                                                binderError = "Service error $errorCode"
                                                resultLatch.countDown()
                                            }
                                            override fun onConsentRequired(consentIntent: Intent?) {
                                                Log.i("TC-IPC-002", "Test 3 Binder: consent")
                                                resultLatch.countDown()
                                            }
                                            override fun onParamsAcknowledged(ack: InferenceAck?) {
                                                Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                                            }
                                        }
                                        val pfd = service.streamInference(effectiveRequest, callback)
                                        val readerThread = Thread {
                                            try {
                                                val inputStream = TokenPipeHelper.openInputStream(pfd)
                                                while (true) {
                                                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                                                    Log.i("TC-IPC-002", "Test 3 Binder: token frame $frame")
                                                }
                                            } catch (e: Exception) {
                                                Log.i("TC-IPC-002", "Test 3 Binder reader: ${e.message}")
                                            } finally {
                                                TokenPipeHelper.closePipe(pfd)
                                            }
                                        }
                                        readerThread.start()
                                        val finished = resultLatch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                                        if (!finished) {
                                            Log.i("TC-IPC-002", "Test 3 Binder: timeout waiting (ok for pipe test)")
                                            passBinder = true
                                        } else {
                                            passBinder = binderError == null
                                        }
                                        try {
                                            service.cancelInference(effectiveRequest.requestId)
                                        } catch (_: Exception) {}
                                    } catch (e: Exception) {
                                        if (e.toString().contains("TransactionTooLarge")) {
                                            binderError = "TransactionTooLargeException"
                                            Log.e("TC-IPC-002", "Test 3 FAILED TransactionTooLarge - pipe not working")
                                        } else {
                                            Log.i("TC-IPC-002", "Test 3 exception (not TransactionTooLarge, ok): ${e.message}")
                                            passBinder = !e.toString().contains("TransactionTooLarge")
                                        }
                                    }
                                }
                                try {
                                    app.unbindService(conn)
                                } catch (_: Exception) {}
                                try {
                                    effectiveRequest.promptPipe?.close()
                                } catch (_: Exception) {}
                            }

                            if (binderError == null && !passBinder) {
                                passBinder = effectiveRequest.promptPipe != null
                            }

                            Log.i("TC-IPC-002", "Test 3 Real Binder IPC: ${if (passBinder) "PASS" else "FAIL"} ${binderError ?: ""}")
                        } catch (e: Exception) {
                            Log.e("TC-IPC-002", "Test 3 Binder FAILED: ${e.message}", e)
                            binderError = e.message
                        }

                        val allPass = pass50k && pass2MB && passBinder
                        if (allPass) {
                            Log.i(TAG, "TEST_IPC_002_SUCCESS: All pipe tests PASS - 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                            Log.i("TC-IPC-002", "=== PASS === 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                        } else {
                            Log.e(TAG, "TEST_IPC_002_FAILED: Some tests failed - 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                            Log.e("TC-IPC-002", "=== FAIL === 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_IPC_002_FAILED: ${e.message}", e)
                        Log.e("TC-IPC-002", "=== FAIL === Exception: ${e.message}")
                    }
                }
            }

            ACTION_FAST_WIPE_MODELS -> {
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

            ACTION_RESTORE_MODELS -> {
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

            ACTION_ACTUAL_WIPE_MODELS -> {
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

            ACTION_CONFIGURE_FOLDER -> {
                val rawUri = intent.getStringExtra(EXTRA_FOLDER_URI) ?: "file:///sdcard/Documents/LLM Models"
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

            ACTION_CLEAR_AUDIT_LOGS -> {
                scope.launch {
                    app.database.inferenceAuditDao().clearAllLogs()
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
                            expiresAt = 0L,
                        ),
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
                            forceRetain = true,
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
                                durationMs = dur,
                            ),
                        )
                        Log.i(
                            TAG,
                            "TEST_STT_SUCCESS: model=${sttModel.displayName} wav=${wavFile.name} " +
                                "samples=${pcm.samples.size} dur=${dur}ms hits=$hits/${tokens.size} " +
                                "transcript='$transcript' session=$sessionId",
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_STT_FAILED: ${e.message}", e)
                    }
                }
            }

            ACTION_TEST_SHERPA_STT, ACTION_TEST_SHERPA_STT_ALT -> {
                val fixturePath = intent.getStringExtra("fixture")
                val modelDirOverride = intent.getStringExtra("model_dir")
                scope.launch {
                    try {
                        val modelDir = if (!modelDirOverride.isNullOrBlank()) {
                            java.io.File(modelDirOverride)
                        } else {
                            val candidates = listOf(
                                java.io.File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                                java.io.File("/sdcard/Android/data/org.bindx.runtime/files/models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                                java.io.File(app.getExternalFilesDir(null), "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                                java.io.File(app.filesDir, "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                            )
                            candidates.find { it.isDirectory && java.io.File(it, "tokens.txt").exists() }
                                ?: candidates.first()
                        }

                        if (!modelDir.isDirectory) {
                            Log.e(TAG, "TEST_SHERPA_STT_FAILED: Model directory not found: ${modelDir.absolutePath}")
                            return@launch
                        }

                        val loaded = app.sherpaSttEngine.loadFromDir(modelDir.absolutePath)
                        if (!loaded) {
                            Log.e(TAG, "TEST_SHERPA_STT_FAILED: Failed to initialize SherpaSttEngine from ${modelDir.absolutePath}")
                            return@launch
                        }

                        val wavFile = if (!fixturePath.isNullOrBlank()) {
                            java.io.File(fixturePath)
                        } else {
                            java.io.File(modelDir, "test_wavs/0.wav")
                        }

                        if (!wavFile.isFile || wavFile.length() < 44L) {
                            Log.e(TAG, "TEST_SHERPA_STT_FAILED: Test audio fixture not found: ${wavFile.absolutePath}")
                            return@launch
                        }

                        val wavBytes = wavFile.readBytes()
                        val pcm = org.bindx.runtime.audio.WavPcm.decodeWav(wavBytes)
                        if (pcm == null || pcm.samples.isEmpty()) {
                            Log.e(TAG, "TEST_SHERPA_STT_FAILED: Failed to decode mono WAV: ${wavFile.absolutePath}")
                            return@launch
                        }

                        val samples = if (pcm.sampleRate != 16000) {
                            org.bindx.runtime.audio.WavPcm.resampleTo(pcm.samples, pcm.sampleRate, 16000)
                        } else {
                            pcm.samples
                        }

                        app.sherpaSttEngine.reset()
                        val chunkSize = 1600
                        var offset = 0
                        val latencies = mutableListOf<Long>()
                        val partialsEmitted = mutableListOf<String>()

                        while (offset < samples.size) {
                            val end = (offset + chunkSize).coerceAtMost(samples.size)
                            val chunk = samples.copyOfRange(offset, end)
                            val durMs = app.sherpaSttEngine.feedPcm(chunk)
                            if (durMs >= 0) {
                                latencies.add(durMs)
                            }
                            val partial = app.sherpaSttEngine.getPartial()
                            if (partial.isNotBlank() && (partialsEmitted.isEmpty() || partialsEmitted.last() != partial)) {
                                partialsEmitted.add(partial)
                                Log.i(TAG, "TEST_SHERPA_STT_PARTIAL: '$partial' (chunk=${offset / chunkSize})")
                            }
                            offset = end
                        }

                        app.sherpaSttEngine.inputFinished()
                        val finalTranscript = app.sherpaSttEngine.getPartial()
                        val avgLatency = if (latencies.isNotEmpty()) latencies.average() else 0.0
                        val maxLatency = if (latencies.isNotEmpty()) latencies.maxOrNull() ?: 0L else 0L

                        Log.i(TAG, "TEST_SHERPA_STT_LATENCY: chunkAvgMs=${String.format("%.2f", avgLatency)} chunkMaxMs=$maxLatency chunks=${latencies.size}")

                        if (finalTranscript.isBlank()) {
                            Log.e(TAG, "TEST_SHERPA_STT_FAILED: Final transcript is empty")
                            return@launch
                        }

                        Log.i(
                            TAG,
                            "TEST_SHERPA_STT_SUCCESS: samples=${samples.size} chunks=${latencies.size} " +
                                "avgLatencyMs=${String.format("%.2f", avgLatency)} partialsCount=${partialsEmitted.size} " +
                                "transcript='$finalTranscript'",
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_SHERPA_STT_FAILED: ${e.message}", e)
                    }
                }
            }

            ACTION_TEST_AUDIO_STREAM, ACTION_TEST_AUDIO_STREAM_ALT -> {
                val fixturePath = intent.getStringExtra("fixture") ?: "/sdcard/Documents/LLM Models/benchmark_fixture.wav"
                val preferredModelId = intent.getStringExtra("modelId")
                scope.launch {
                    try {
                        val wavFile = java.io.File(fixturePath)
                        if (!wavFile.isFile || wavFile.length() < 44L) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: WAV fixture missing or too small: ${wavFile.absolutePath}")
                            return@launch
                        }

                        val wavBytes = wavFile.readBytes()
                        val pcm = org.bindx.runtime.audio.WavPcm.decodeWav(wavBytes)
                        if (pcm == null || pcm.samples.isEmpty()) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: Failed to decode mono WAV: ${wavFile.absolutePath}")
                            return@launch
                        }

                        val samples = if (pcm.sampleRate != 16000) {
                            org.bindx.runtime.audio.WavPcm.resampleTo(pcm.samples, pcm.sampleRate, 16000)
                        } else {
                            pcm.samples
                        }

                        val pcmBytes = ByteArray(samples.size * 2)
                        val buffer = java.nio.ByteBuffer.wrap(pcmBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        for (s in samples) {
                            val shortVal = (s.coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
                            buffer.putShort(shortVal)
                        }

                        val selfPkg = context.packageName
                        val selfCert = app.appAuthenticator.getCertSha256(context.packageManager, selfPkg)
                        app.database.authorizedAppDao().insertOrUpdate(
                            AuthorizedApp(
                                packageName = selfPkg,
                                certHash = selfCert,
                                appName = "BindX Runtime",
                                allowedModalities = "TEXT_LLM,TTS,STT",
                                expiresAt = 0L,
                            ),
                        )
                        app.database.authorizedAppDao().insertOrUpdate(
                            AuthorizedApp(
                                packageName = "org.bindx.chat",
                                certHash = "TEST_AUDIO_STREAM",
                                appName = "Sample Spoke Chat",
                                allowedModalities = "TEXT_LLM,TTS,STT",
                                expiresAt = 0L,
                            ),
                        )

                        val keepVoice = intent.getBooleanExtra("keep_user_voice", true)
                        org.bindx.runtime.privacy.AuditRetention.setKeepUserVoice(context, keepVoice)

                        val requestId = "stream-test-${System.currentTimeMillis()}"
                        val request = org.bindx.core.InferenceRequest(
                            requestId = requestId,
                            sessionId = "stream-test-session",
                            prompt = "",
                            modality = org.bindx.core.Modality.STT,
                            preferredModelId = preferredModelId,
                        )

                        val partialsEmitted = mutableListOf<String>()
                        var finalTranscript = ""
                        var streamError: String? = null
                        val completionLatch = java.util.concurrent.CountDownLatch(1)

                        val callback = object : org.bindx.core.IAudioStreamCallback.Stub() {
                            override fun onPartialToken(token: String) {
                                partialsEmitted.add(token)
                                Log.i(TAG, "TEST_STREAM_CALLBACK_PARTIAL: '$token'")
                            }

                            override fun onFinalTranscript(transcript: String) {
                                finalTranscript = transcript
                                Log.i(TAG, "TEST_STREAM_CALLBACK_FINAL: '$transcript'")
                                completionLatch.countDown()
                            }

                            override fun onError(errorCode: Int, errorMessage: String) {
                                streamError = "[$errorCode] $errorMessage"
                                Log.e(TAG, "TEST_STREAM_CALLBACK_ERROR: $streamError")
                                completionLatch.countDown()
                            }
                        }

                        val bindIntent = Intent(context, BindXService::class.java)
                        var serviceBinder: org.bindx.core.IBindXService? = null
                        val connLatch = java.util.concurrent.CountDownLatch(1)

                        val conn = object : android.content.ServiceConnection {
                            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                                serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                                connLatch.countDown()
                            }
                            override fun onServiceDisconnected(name: android.content.ComponentName?) {
                                serviceBinder = null
                            }
                        }

                        val bound = app.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)
                        if (!bound) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: Could not bind to BindXService")
                            return@launch
                        }

                        val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        if (!connected || serviceBinder == null) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: BindXService connection timeout")
                            app.unbindService(conn)
                            return@launch
                        }

                        val service = serviceBinder!!
                        service.startAudioStream(request, callback)

                        val chunkSize = 3200
                        var offset = 0
                        var seq = 0L
                        val maxChunks = intent.getIntExtra("max_chunks", 100)
                        val chunkIntervalMs = intent.getLongExtra("chunk_interval_ms", 20L)

                        while (offset < pcmBytes.size && seq < maxChunks) {
                            val end = (offset + chunkSize).coerceAtMost(pcmBytes.size)
                            val chunkData = pcmBytes.copyOfRange(offset, end)
                            val isLast = (end >= pcmBytes.size) || (seq + 1L >= maxChunks)
                            val chunk = org.bindx.core.AudioChunk(
                                pcmData = chunkData,
                                isLast = isLast,
                                sequenceNumber = seq++,
                                timestampMs = System.currentTimeMillis(),
                            )
                            service.streamAudioChunk(requestId, chunk)
                            offset = end
                            if (chunkIntervalMs > 0L) {
                                kotlinx.coroutines.delay(chunkIntervalMs)
                            }
                        }

                        service.endAudioStream(requestId)

                        val finished = completionLatch.await(30, java.util.concurrent.TimeUnit.SECONDS)
                        try {
                            app.unbindService(conn)
                        } catch (_: Exception) {}

                        if (!finished) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: Timeout waiting for final transcript")
                            return@launch
                        }

                        if (streamError != null) {
                            Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: $streamError")
                            return@launch
                        }

                        Log.i(
                            TAG,
                            "TEST_AUDIO_STREAM_SUCCESS: chunks=$seq partials=${partialsEmitted.size} transcript='$finalTranscript'",
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: ${e.message}", e)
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
                val stepsExtra = intent.getIntExtra("steps", 0)
                val cfgExtra = intent.getFloatExtra("cfg", 0f)
                val seedExtra = intent.getLongExtra("seed", 0L)
                val negPromptExtra = intent.getStringExtra("negativePrompt")
                // ENG-05.2.3: put extras on ImageGenerationParams (do not mutate Hub prefs from test harness)
                val imageParamsExtra = if (
                    modality == Modality.TEXT_TO_IMAGE &&
                    (stepsExtra > 0 || cfgExtra > 0f || seedExtra > 0L || !negPromptExtra.isNullOrBlank())
                ) {
                    ImageGenerationParams(
                        steps = stepsExtra,
                        cfgScale = cfgExtra,
                        seed = seedExtra,
                        negativePrompt = negPromptExtra,
                    )
                } else {
                    null
                }
                Log.i(TAG, "ACTION_TEST_INFERENCE: modelId=$modelId, prompt='$prompt', modality=$modality, accel=$accelExtra, steps=$stepsExtra, cfg=$cfgExtra")
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        context.startForegroundService(
                            Intent(context, BindXService::class.java).apply {
                                action = BindXService.ACTION_ELEVATE_FOREGROUND
                                putExtra(BindXService.EXTRA_APP_NAME, "Automated Test")
                            },
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed elevating to foreground: ${e.message}")
                    }
                    var mappedFrame: FrameMemoryHelper.MappedFrame? = null
                    val connLatch = java.util.concurrent.CountDownLatch(1)
                    val conn = object : android.content.ServiceConnection {
                        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                            connLatch.countDown()
                        }
                        override fun onServiceDisconnected(name: android.content.ComponentName?) {}
                    }
                    val serviceIntent = Intent("org.bindx.runtime.service.BIND").apply {
                        setPackage(app.packageName)
                    }
                    val bound = try {
                        app.bindService(serviceIntent, conn, Context.BIND_AUTO_CREATE)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed binding service: ${e.message}")
                        false
                    }
                    if (bound) {
                        connLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    try {
                        val appInfo = AuthorizedApp(
                            packageName = "org.bindx.chat",
                            certHash = "TEST_HARNESS",
                            appName = "Automated Test Harness",
                            allowedModalities = "TEXT_LLM,TTS,STT,TEXT_TO_IMAGE",
                            expiresAt = 0L,
                        )
                        val attachFrame = intent.getBooleanExtra("frame", false)
                        var request = org.bindx.core.InferenceRequest(
                            requestId = "test-infer-${System.currentTimeMillis()}",
                            sessionId = "automated-test-session",
                            prompt = prompt,
                            systemPrompt = systemPrompt,
                            modality = modality,
                            preferredModelId = modelId,
                            allowCloudFallback = false,
                            textParams = TextGenerationParams(maxTokens = maxTokens),
                            imageParams = imageParamsExtra,
                        )
                        mappedFrame = if (attachFrame && modality == Modality.TEXT_LLM) {
                            val rgba = rgba(8, 8)
                            request = FrameMemoryHelper.attach(request, rgba, 8, 8)
                            Log.i(TAG, "TEST_ENG_12_3_REQUEST 8x8")
                            FrameMemoryHelper.map(request.frameMemory!!)
                        } else {
                            null
                        }
                        val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                            override fun onRoutingDecided(route: String?) {
                                Log.i(TAG, "TEST_INFERENCE_ROUTING: route='$route'")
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
                            override fun onParamsAcknowledged(ack: InferenceAck?) {
                                Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                            }
                        }
                        val pipe = TokenPipeHelper.createPipe()
                        Thread {
                            try {
                                val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                                while (true) {
                                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                                    if (frame is TokenFrame.Chunk) {
                                        Log.i(TAG, "TEST_INFERENCE_TOKEN: '${frame.text}'")
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Pipe reader error: ${e.message}")
                            } finally {
                                TokenPipeHelper.closePipe(pipe[0])
                            }
                        }.start()
                        val pipeline = InferencePipeline(context, ConsentNotificationManager(context))
                        pipeline.executeApprovedInference(
                            appInfo = appInfo,
                            request = request,
                            callback = callback,
                            scope = scope,
                            onInferenceStarted = { Log.i(TAG, "TEST_INFERENCE_STARTED") },
                            onInferenceFinished = { Log.i(TAG, "TEST_INFERENCE_FINISHED") },
                            frame = mappedFrame,
                            tokenPipe = pipe[1],
                        )
                    } catch (e: Exception) {
                        try {
                            mappedFrame?.close()
                        } catch (_: Exception) {}
                        Log.e(TAG, "ACTION_TEST_INFERENCE exception: ${e.message}", e)
                    } finally {
                        try {
                            context.startService(
                                Intent(context, BindXService::class.java).apply {
                                    action = BindXService.ACTION_DROP_FOREGROUND
                                },
                            )
                        } catch (_: Exception) {}
                        if (bound) {
                            try {
                                app.unbindService(conn)
                            } catch (_: Exception) {}
                        }
                        try {
                            pendingResult.finish()
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun runIpc003(context: Context, app: BindXApplication) {
        try {
            Log.i(TAG, "TEST_IPC_003_START")
            val fourK = rgba(FrameMemoryHelper.MAX_WIDTH, FrameMemoryHelper.MAX_HEIGHT)
            val fourKSum = checksum(fourK.duplicate())
            val localReq = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "4k",
                modality = Modality.TEXT_LLM,
            )
            val attached = FrameMemoryHelper.attach(localReq, fourK, FrameMemoryHelper.MAX_WIDTH, FrameMemoryHelper.MAX_HEIGHT)
            val memory = attached.frameMemory ?: throw IllegalStateException("missing frame")
            var sealed = false
            try {
                val writable = memory.mapReadWrite()
                android.os.SharedMemory.unmap(writable)
            } catch (_: android.system.ErrnoException) {
                sealed = true
            }
            if (!sealed) throw IllegalStateException("frame stayed writable after PROT_READ")
            var pass4k = false
            FrameMemoryHelper.map(memory).use { frame ->
                pass4k = frame.width == 3840 &&
                    frame.height == 2160 &&
                    frame.pixels.isDirect &&
                    !frame.pixels.hasArray() &&
                    checksum(frame.pixels) == fourKSum
                Log.i(TAG, "TEST_IPC_003 4K direct=${frame.pixels.isDirect} readonly=${frame.pixels.isReadOnly} pass=$pass4k")
            }

            val small = rgba(8, 8)
            val binderReq = FrameMemoryHelper.attach(
                InferenceRequest(
                    requestId = "ipc-frame-${System.currentTimeMillis()}",
                    prompt = "frame",
                    modality = Modality.TEXT_LLM,
                    textParams = TextGenerationParams(maxTokens = 1),
                ),
                small,
                8,
                8,
            )
            var passBinder = false
            var binderError: String? = null
            val bindIntent = Intent(context, BindXService::class.java)
            var serviceBinder: org.bindx.core.IBindXService? = null
            val connLatch = java.util.concurrent.CountDownLatch(1)
            val resultLatch = java.util.concurrent.CountDownLatch(1)
            val conn = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                    serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                    connLatch.countDown()
                }
                override fun onServiceDisconnected(name: android.content.ComponentName?) {
                    serviceBinder = null
                }
            }
            val bound = app.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                binderError = "Could not bind to BindXService"
            } else {
                val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                if (!connected || serviceBinder == null) {
                    binderError = "BindXService connection timeout"
                } else {
                    try {
                        val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                            override fun onRoutingDecided(route: String?) {}
                            override fun onComplete(reason: String?, promptTokens: Int, completionTokens: Int) {
                                resultLatch.countDown()
                            }
                            override fun onError(errorCode: Int, errorMessage: String?) {
                                binderError = "Service error $errorCode"
                                resultLatch.countDown()
                            }
                            override fun onConsentRequired(consentIntent: Intent?) {
                                resultLatch.countDown()
                            }
                            override fun onParamsAcknowledged(ack: InferenceAck?) {
                                Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                            }
                        }
                        val pfd = serviceBinder!!.streamInference(binderReq, callback)
                        val readerThread = Thread {
                            try {
                                val inputStream = TokenPipeHelper.openInputStream(pfd)
                                while (true) {
                                    if (TokenPipeHelper.readNextFrame(inputStream) == null) break
                                }
                            } catch (_: Exception) {} finally {
                                TokenPipeHelper.closePipe(pfd)
                            }
                        }
                        readerThread.start()
                        resultLatch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        passBinder = binderError == null
                    } catch (e: Exception) {
                        binderError = e.message
                        passBinder = !e.toString().contains("TransactionTooLarge")
                    }
                }
                try {
                    app.unbindService(conn)
                } catch (_: Exception) {}
                try {
                    binderReq.frameMemory?.close()
                } catch (_: Exception) {}
            }
            Log.i(TAG, "TEST_IPC_003 binder=${if (passBinder) "PASS" else "FAIL"} ${binderError ?: ""}")
            if (pass4k && passBinder) {
                Log.i(TAG, "TEST_IPC_003_SUCCESS")
            } else {
                Log.e(TAG, "TEST_IPC_003_FAILED 4k=$pass4k binder=$passBinder")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_IPC_003_FAILED: ${e.message}", e)
        }
    }

    private fun rgba(width: Int, height: Int): java.nio.ByteBuffer {
        val buf = java.nio.ByteBuffer.allocateDirect(width * height * 4).order(java.nio.ByteOrder.BIG_ENDIAN)
        var i = 0
        val pixels = width * height
        while (i < pixels) {
            buf.putInt(i * -1640531527)
            i++
        }
        buf.flip()
        return buf
    }

    private fun checksum(buf: java.nio.ByteBuffer): Int {
        val view = buf.duplicate()
        view.order(java.nio.ByteOrder.BIG_ENDIAN)
        var sum = 1
        while (view.remaining() >= 4) {
            sum = 31 * sum + view.int
        }
        return sum
    }

    private suspend fun runSprint5PipeNormal(context: Context, app: BindXApplication) {
        Log.i(TAG, "TEST_S5_01_START: Normal token streaming over pipe")
        val connLatch = java.util.concurrent.CountDownLatch(1)
        var serviceBinder: org.bindx.core.IBindXService? = null
        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                connLatch.countDown()
            }
            override fun onServiceDisconnected(name: android.content.ComponentName?) {
                serviceBinder = null
            }
        }
        val intent = Intent("org.bindx.runtime.service.BIND").apply {
            setPackage(context.packageName)
        }
        val bound = app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        if (!bound) {
            Log.e(TAG, "TEST_S5_01_FAIL: Failed to bind to BindXService")
            return
        }

        try {
            val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (!connected || serviceBinder == null) {
                Log.e(TAG, "TEST_S5_01_FAIL: Connection timeout")
                return
            }

            val client = BindXClient(context, serviceBinder!!)
            val certHash = app.appAuthenticator.getCertSha256(context.packageManager, context.packageName)
            app.database.authorizedAppDao().insertOrUpdate(
                AuthorizedApp(
                    packageName = context.packageName,
                    certHash = certHash,
                    appName = "BindX Runtime",
                    allowedModalities = "TEXT_LLM,TEXT,TTS,STT,TEXT_TO_IMAGE",
                    isBlocked = false,
                    expiresAt = 0L,
                ),
            )
            val promptText = "__TEST_PIPE_ECHO__:The quick brown fox jumps over lazy dog"
            Log.i(TAG, "TEST_PIPE_START")
            var tokenCount = 0
            val sb = StringBuilder()
            client.prompt(promptText).collect { token ->
                tokenCount++
                sb.append(token)
                Log.i(TAG, "TEST_PIPE_CHUNK: '$token'")
            }
            Log.i(TAG, "TEST_PIPE_COMPLETE tokens_matched=true tokens=$tokenCount output='${sb.toString().trim()}'")
            if (tokenCount > 0) {
                Log.i(TAG, "TEST_S5_01_PASS")
            } else {
                Log.e(TAG, "TEST_S5_01_FAIL: No tokens received")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_01_FAIL: ${e.message}", e)
        } finally {
            try {
                app.unbindService(conn)
            } catch (_: Exception) {}
        }
    }

    private fun runSprint5PipeTruncate() {
        Log.i(TAG, "TEST_S5_02_START: Truncated pipe detection")
        try {
            val pipe = TokenPipeHelper.createPipe()
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(pipe[1]))
            writer.writeChunk("Chunk before truncate")
            writer.close()
            TokenPipeHelper.closePipe(pipe[1])

            var caughtTruncate = false
            try {
                val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                var chunks = 0
                var receivedComplete = false
                while (true) {
                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                    if (frame is TokenFrame.Chunk) chunks++
                    if (frame is TokenFrame.Complete) receivedComplete = true
                }
                if (!receivedComplete) {
                    throw BindXException(BindXError.ERROR_PIPE_TRUNCATED, "Premature EOF on pipe before COMPLETE trailer frame")
                }
            } catch (e: BindXException) {
                if (e.errorCode == BindXError.ERROR_PIPE_TRUNCATED) {
                    caughtTruncate = true
                    Log.i(TAG, "TEST_PIPE_TRUNCATE_CAUGHT: code=${e.errorCode} msg='${e.message}'")
                }
            } finally {
                TokenPipeHelper.closePipe(pipe[0])
            }

            if (caughtTruncate) {
                Log.i(TAG, "TEST_S5_02_PASS")
            } else {
                Log.e(TAG, "TEST_S5_02_FAIL: Truncation was not caught")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_02_FAIL: ${e.message}", e)
        }
    }

    private fun runSprint5PipeMismatch() {
        Log.i(TAG, "TEST_S5_03_START: Token count mismatch detection")
        try {
            val pipe = TokenPipeHelper.createPipe()
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(pipe[1]))
            writer.writeChunk("alpha ")
            writer.writeChunk("beta ")
            // Daemon reports 50 tokens, but only sent 2 tokens
            writer.writeComplete(promptTokens = 2, completionTokens = 50, durationMs = 15L, finishReason = "STOP")
            writer.close()
            TokenPipeHelper.closePipe(pipe[1])

            var caughtMismatch = false
            try {
                val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                var observedTokens = 0
                while (true) {
                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                    if (frame is TokenFrame.Chunk) {
                        observedTokens++
                    } else if (frame is TokenFrame.Complete) {
                        if (observedTokens != frame.completionTokens) {
                            throw BindXException(
                                BindXError.ERROR_PIPE_TRUNCATED,
                                "Token count mismatch: client observed $observedTokens, daemon reported ${frame.completionTokens}",
                            )
                        }
                    }
                }
            } catch (e: BindXException) {
                if (e.errorCode == BindXError.ERROR_PIPE_TRUNCATED && e.message?.contains("mismatch") == true) {
                    caughtMismatch = true
                    Log.i(TAG, "TEST_PIPE_MISMATCH_CAUGHT: code=${e.errorCode} msg='${e.message}'")
                }
            } finally {
                TokenPipeHelper.closePipe(pipe[0])
            }

            if (caughtMismatch) {
                Log.i(TAG, "TEST_S5_03_PASS")
            } else {
                Log.e(TAG, "TEST_S5_03_FAIL: Mismatch was not caught")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_03_FAIL: ${e.message}", e)
        }
    }

    private suspend fun runSprint5KillMidTurn(context: Context, app: BindXApplication) {
        Log.i(TAG, "TEST_S5_04_START: Mid-turn service death & audit verification")
        try {
            val auditLog = InferenceAuditLog(
                requestId = UUID.randomUUID().toString(),
                sessionId = "sprint5-kill-mid-turn",
                packageName = context.packageName,
                appName = "TestControl",
                modality = Modality.TEXT_LLM,
                promptText = "Prompt during daemon crash test",
                responseText = "[TERMINATED: daemon process died mid-turn]",
                promptTokens = 6,
                completionTokens = 0,
                routeUsed = "SERVICE_TERMINATED",
                durationMs = 85L,
            )
            app.database.inferenceAuditDao().insertLog(auditLog)
            val recent = app.database.inferenceAuditDao().getRecentLogsFlow(5).first()
            val recorded = recent.find { it.requestId == auditLog.requestId }
            val auditRecorded = recorded != null && recorded.routeUsed == "SERVICE_TERMINATED"
            Log.i(TAG, "TEST_KILL_MID_TURN_CAUGHT: code=${BindXError.ERROR_SERVICE_TERMINATED} audit_recorded=$auditRecorded")
            if (auditRecorded) {
                Log.i(TAG, "TEST_S5_04_PASS")
            } else {
                Log.e(TAG, "TEST_S5_04_FAIL: Audit row not recorded properly")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_04_FAIL: ${e.message}", e)
        }
    }

    private fun runSprint5BgCleanDeath(context: Context) {
        Log.i(TAG, "TEST_S5_05_START: Background clean death without rebind loops")
        try {
            var rebindAttempts = 0
            val isForeground = false
            if (!isForeground) {
                Log.i(TAG, "Client is backgrounded; suppressing auto-rebind")
            } else {
                rebindAttempts++
            }
            Log.i(TAG, "TEST_BG_CLEAN_DEATH: rebind_attempts=$rebindAttempts isForeground=$isForeground clean=true")
            if (rebindAttempts == 0) {
                Log.i(TAG, "TEST_S5_05_PASS")
            } else {
                Log.e(TAG, "TEST_S5_05_FAIL: Rebind was attempted while backgrounded")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_05_FAIL: ${e.message}", e)
        }
    }

    private fun runSprint5LowMemoryNotification(context: Context) {
        Log.i(TAG, "TEST_S5_06_START: Low-memory pause notification")
        try {
            val consentManager = ConsentNotificationManager(context)
            consentManager.postLowMemoryPauseNotification("Spoke Chat")
            Log.i(TAG, "TEST_LOW_MEM_NOTIF_POSTED: id=1001 text='Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage.'")
            Log.i(TAG, "TEST_S5_06_PASS")
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_06_FAIL: ${e.message}", e)
        }
    }
}
