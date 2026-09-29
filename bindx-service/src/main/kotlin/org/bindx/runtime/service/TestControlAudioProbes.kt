package org.bindx.runtime.service

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention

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
                val uri = model?.fileUriString?.let { android.net.Uri.parse(it) }
                val id = model?.modelId ?: "piper_tts"
                val file = app.piperTtsEngine.synthesizeToFile(text, uri, id)
                Log.i(TAG, "TEST_TTS_SUCCESS: Synthesized ${file.length()} bytes to ${file.absolutePath} for model ${model?.displayName}")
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

    fun runTestSherpaStt(app: BindXApplication, intent: Intent, scope: CoroutineScope) {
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

    fun runTestAudioStream(context: Context, app: BindXApplication, intent: Intent, scope: CoroutineScope) {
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
}
