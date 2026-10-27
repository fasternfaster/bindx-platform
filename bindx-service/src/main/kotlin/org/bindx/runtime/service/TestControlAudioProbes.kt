package org.bindx.runtime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention
import org.json.JSONObject

/**
 * TTS / STT / Sherpa / audio-stream ADB probes extracted from [TestControlReceiver].
 * Behavior unchanged.
 */
internal object TestControlAudioProbes {
    private const val TAG = "TestControlReceiver"

    fun runTestTts(app: BindXApplication, intent: Intent, scope: CoroutineScope) {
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
                val id = model?.modelId ?: "piper_tts"
                val args = Bundle().apply {
                    putString("text", text)
                    putString("modelId", id)
                    putString("displayName", model?.displayName)
                    putString("modelUri", model?.fileUriString)
                }
                app.workerProcessManager.awaitWorker(app).runDiagnostic("PIPER_SYNTH_CHECK", args)
            } catch (e: Exception) {
                Log.e(TAG, "TEST_TTS_FAILED: ${e.message}", e)
            }
        }
    }

    fun runTestStt(app: BindXApplication, intent: Intent, scope: CoroutineScope) {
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
                val args = Bundle().apply {
                    putString("text", text)
                    putString("sttUri", sttModel.fileUriString)
                    putString("sttModelId", sttModel.modelId)
                    putString("sttDisplayName", sttModel.displayName)
                }
                if (!wavPath.isNullOrBlank()) {
                    args.putString("wavPath", wavPath)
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
                    args.putString("ttsUri", ttsModel.fileUriString)
                    args.putString("ttsModelId", ttsModel.modelId)
                }
                val raw = app.workerProcessManager.awaitWorker(app).runDiagnostic("WHISPER_BATCH_CHECK", args)
                val json = JSONObject(raw)
                if (!json.optBoolean("ok")) return@launch
                val transcript = json.optString("transcript")
                if (transcript.isBlank()) return@launch
                val dur = json.optLong("durationMs")
                val samples = json.optInt("samples")
                val requestId = "stt-test-${System.currentTimeMillis()}"
                val sessionId = "whisper-test"
                val promptUri = json.optString("promptUri")
                val auditInput = AuditRetention.retainSttAudioForAudit(
                    app,
                    promptUri,
                    requestId,
                    forceRetain = true,
                )
                val promptTokens = (samples / org.bindx.runtime.audio.WavPcm.WHISPER_RATE).coerceAtLeast(1)
                val completionTokens = (transcript.length / 4).coerceAtLeast(1)
                app.database.inferenceAuditDao().insertLog(
                    InferenceAuditLog(
                        requestId = requestId,
                        sessionId = sessionId,
                        packageName = "org.bindx.chat",
                        appName = "Sample Spoke Chat",
                        modality = Modality.STT,
                        promptText = auditInput.promptText,
                        responseText = transcript,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                        routeUsed = "${sttModel.displayName} (whisper.cpp)",
                        durationMs = dur,
                        audioUri = auditInput.audio?.uri,
                        audioBytes = auditInput.audio?.bytes,
                    ),
                )
            } catch (e: Exception) {
                Log.e(TAG, "TEST_STT_FAILED: ${e.message}", e)
            }
        }
    }

    fun runTestSherpaStt(app: BindXApplication, intent: Intent, scope: CoroutineScope) {
        val fixturePath = intent.getStringExtra("fixture")
        val modelDirOverride = intent.getStringExtra("model_dir")
        scope.launch {
            try {
                val args = Bundle().apply {
                    putString("fixture", fixturePath)
                    putString("modelDir", modelDirOverride)
                }
                app.workerProcessManager.awaitWorker(app).runDiagnostic("SHERPA_INIT_CHECK", args)
            } catch (e: Exception) {
                Log.e(TAG, "TEST_SHERPA_STT_FAILED: ${e.message}", e)
            }
        }
    }

    fun runTestAudioStream(
        context: Context,
        app: BindXApplication,
        intent: Intent,
        scope: CoroutineScope,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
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
                val readyLatch = java.util.concurrent.CountDownLatch(1)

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
                        readyLatch.countDown()
                        completionLatch.countDown()
                    }

                    override fun onReady() {
                        Log.i(TAG, "TEST_AUDIO_STREAM_READY: requestId=$requestId")
                        readyLatch.countDown()
                    }

                    override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                        Log.i(TAG, "TEST_STREAM_CALLBACK_STATUS: code=$statusCode detail=$detailMessage elapsedMs=$elapsedMillis")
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
                val memory = service.startAudioStream(request, callback)
                if (memory == null) {
                    Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: Null SharedMemory returned from startAudioStream")
                    app.unbindService(conn)
                    return@launch
                }
                val mapped = org.bindx.core.AudioRingMemoryHelper.mapReadWrite(memory)
                var seq = 0L
                try {
                    val ready = readyLatch.await(20, java.util.concurrent.TimeUnit.SECONDS)
                    if (!ready) {
                        Log.e(TAG, "TEST_AUDIO_STREAM_FAILED: Timeout waiting for STT onReady (model load)")
                        try {
                            app.unbindService(conn)
                        } catch (_: Exception) {}
                        return@launch
                    }
                    val chunkSize = 3200
                    var offset = 0
                    var bytesWritten = 0L
                    val maxChunks = intent.getIntExtra("max_chunks", 100)
                    val chunkIntervalMs = intent.getLongExtra("chunk_interval_ms", 20L)

                    while (offset < pcmBytes.size && seq < maxChunks) {
                        val end = (offset + chunkSize).coerceAtMost(pcmBytes.size)
                        val chunkData = pcmBytes.copyOfRange(offset, end)
                        bytesWritten = org.bindx.core.AudioRingMemoryHelper.writeCircular(
                            buffer = mapped.byteBuffer,
                            pcmData = chunkData,
                            writeOffset = bytesWritten,
                        )
                        service.advanceAudioWritePointer(requestId, bytesWritten)
                        seq++
                        offset = end
                        if (chunkIntervalMs > 0L) {
                            kotlinx.coroutines.delay(chunkIntervalMs)
                        }
                    }

                    service.endAudioStream(requestId)
                } finally {
                    try {
                        mapped.close()
                    } catch (_: Exception) {}
                    org.bindx.core.AudioRingMemoryHelper.discard(memory)
                }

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
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Exception) {}
            }
        }
    }
}
