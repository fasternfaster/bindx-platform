package org.bindx.runtime.service

import android.content.Context
import android.os.IBinder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.bindx.core.AudioChunk
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.security.AppAuthenticator

/**
 * Handles real-time streaming audio ingestion over Binder (Lane 4: Audio Chunk Lane - IPC-04.1).
 * Ingests sliding 16 kHz 16-bit mono linear PCM chunks, feeds resident [SherpaSttEngine],
 * streams progressive partial tokens back to the caller, and records audio audit hints.
 */
class AudioStreamHandler(
    private val context: Context,
    private val consentManager: ConsentNotificationManager,
) {
    companion object {
        private const val TAG = "AudioStreamHandler"
        private const val CHUNK_QUEUE_CAPACITY = 128
    }

    private val app by lazy { context.applicationContext as BindXApplication }
    private val handlerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val activeSessions = ConcurrentHashMap<String, ActiveAudioSession>()

    private class ActiveAudioSession(
        val requestId: String,
        val sessionId: String,
        val callingUid: Int,
        var appInfo: AuthorizedApp? = null,
        val callback: IAudioStreamCallback,
        val startTimeMs: Long,
        val chunkChannel: Channel<AudioChunk>,
        val pcmOutputStream: ByteArrayOutputStream,
        var totalBytesReceived: Long = 0L,
        var chunkCount: Int = 0,
        var lastPartial: String = "",
        val deathRecipient: IBinder.DeathRecipient,
        var workerJob: Job? = null,
        val bargeConfirm: Boolean = false,
    )

    fun handleStartAudioStream(
        callingUid: Int,
        request: InferenceRequest,
        callback: IAudioStreamCallback,
    ) {
        val deathRecipient = IBinder.DeathRecipient {
            Log.w(TAG, "Audio stream caller died for requestId: ${request.requestId}")
            cancelAudioStream(request.requestId)
        }

        try {
            callback.asBinder().linkToDeath(deathRecipient, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to link death recipient: ${e.message}")
        }

        val channel = Channel<AudioChunk>(capacity = CHUNK_QUEUE_CAPACITY)
        val session = ActiveAudioSession(
            requestId = request.requestId,
            sessionId = request.sessionId ?: "",
            callingUid = callingUid,
            appInfo = null,
            callback = callback,
            startTimeMs = System.currentTimeMillis(),
            chunkChannel = channel,
            pcmOutputStream = ByteArrayOutputStream(),
            deathRecipient = deathRecipient,
            bargeConfirm = request.systemPrompt?.contains("barge_confirm", ignoreCase = true) == true ||
                request.sessionId?.contains("barge_confirm", ignoreCase = true) == true,
        )

        activeSessions[request.requestId] = session

        // Launch dedicated authentication, engine load, and chunk ingestion loop
        session.workerJob = handlerScope.launch {
            try {
                val authResult = app.appAuthenticator.authenticateCaller(callingUid, requiredModality = Modality.STT)
                val appInfo = when (authResult) {
                    is AppAuthenticator.AuthResult.Approved -> authResult.app

                    is AppAuthenticator.AuthResult.RequiresConsent -> {
                        consentManager.triggerConsentFlow(authResult, Modality.STT)
                        val approved = consentManager.awaitUserConsent(
                            packageName = authResult.packageName,
                            certHash = authResult.certHash,
                            requiredModality = Modality.STT,
                            timeoutMs = 600_000L,
                        )
                        consentManager.dismissConsentNotification(authResult.packageName)
                        if (approved == null || approved.isBlocked || approved.isExpired()) {
                            callback.onError(
                                BindXError.ERROR_UNAUTHORIZED,
                                "Authorization for ${authResult.appName} was not granted or timed out.",
                            )
                            cancelAudioStream(request.requestId)
                            return@launch
                        }
                        approved
                    }

                    is AppAuthenticator.AuthResult.Denied -> {
                        callback.onError(authResult.errorCode, authResult.reason)
                        cancelAudioStream(request.requestId)
                        return@launch
                    }
                }
                session.appInfo = appInfo

                // 1. Check Modality Kill-Switch
                if (!app.lifecycleManager.checkModalityAllowed(Modality.STT)) {
                    callback.onError(
                        BindXError.ERROR_MODALITY_DISABLED,
                        "Modality ${Modality.STT} is disabled by user policy.",
                    )
                    cancelAudioStream(request.requestId)
                    return@launch
                }

                // 2. Ensure Sherpa STT engine is loaded
                val loaded = ensureSttEngineLoaded(request.preferredModelId)
                if (!loaded) {
                    callback.onError(
                        BindXError.ERROR_NOT_FOUND,
                        "No valid Sherpa-ONNX streaming STT model found or model failed to load.",
                    )
                    cancelAudioStream(request.requestId)
                    return@launch
                }

                Log.i(TAG, "Started audio stream session for pkg=${appInfo.packageName} req=${request.requestId}")
                processSessionAudio(session)
            } catch (e: Exception) {
                Log.e(TAG, "Exception during audio stream worker setup: ${e.message}", e)
                try {
                    callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT initialization error")
                } catch (_: Exception) {}
                cancelAudioStream(request.requestId)
            }
        }
    }

    fun handleAudioChunk(requestId: String, chunk: AudioChunk) {
        val session = activeSessions[requestId]
        if (session == null) {
            Log.w(TAG, "streamAudioChunk received for unknown or closed session: $requestId")
            return
        }
        val result = session.chunkChannel.trySend(chunk)
        if (result.isFailure) {
            Log.w(TAG, "Audio chunk buffer full or closed for requestId: $requestId (dropped=${result.isClosed})")
        }
    }

    fun handleEndAudioStream(requestId: String) {
        val session = activeSessions[requestId]
        if (session == null) {
            Log.w(TAG, "endAudioStream received for unknown session: $requestId")
            return
        }
        session.chunkChannel.close()
    }

    fun cancelAudioStream(requestId: String) {
        val session = activeSessions.remove(requestId) ?: return
        try {
            session.callback.asBinder().unlinkToDeath(session.deathRecipient, 0)
        } catch (_: Exception) {}
        session.chunkChannel.close()
        session.workerJob?.cancel()
        Log.i(TAG, "Cancelled audio stream session: $requestId")
    }

    private suspend fun processSessionAudio(session: ActiveAudioSession) {
        try {
            app.sherpaSttEngine.reset()
            for (chunk in session.chunkChannel) {
                val pcmBytes = chunk.pcmData
                if (pcmBytes.isNotEmpty()) {
                    session.totalBytesReceived += pcmBytes.size
                    session.chunkCount++
                    session.pcmOutputStream.write(pcmBytes)

                    // Convert 16 kHz 16-bit signed mono linear PCM to normalized float array [-1.0, 1.0]
                    val sampleCount = pcmBytes.size / 2
                    val floatSamples = FloatArray(sampleCount)
                    val buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until sampleCount) {
                        floatSamples[i] = buffer.short / 32768.0f
                    }

                    app.sherpaSttEngine.feedPcm(floatSamples)
                    val partial = app.sherpaSttEngine.getPartial().trim()
                    if (partial.isNotEmpty() && partial != session.lastPartial) {
                        session.lastPartial = partial
                        try {
                            session.callback.onPartialToken(partial)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to dispatch onPartialToken: ${e.message}")
                        }
                    }
                }
                if (chunk.isLast) {
                    break
                }
            }

            // Drain remaining frames from Sherpa-ONNX stream
            app.sherpaSttEngine.inputFinished()
            val finalTranscript = app.sherpaSttEngine.getPartial().trim()

            // Audit BEFORE onFinalTranscript: BindXClient closes the callbackFlow on final
            // and awaitClose calls cancelInference, which cancels this workerJob. Writing
            // under NonCancellable keeps continuous-voice STT rows from being dropped.
            withContext(NonCancellable) {
                finalizeSessionAudit(session, finalTranscript)
            }
            try {
                session.callback.onFinalTranscript(finalTranscript)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to dispatch onFinalTranscript: ${e.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during audio stream processing: ${e.message}", e)
            try {
                session.callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT streaming error")
            } catch (_: Exception) {}
        } finally {
            try {
                session.callback.asBinder().unlinkToDeath(session.deathRecipient, 0)
            } catch (_: Exception) {}
            activeSessions.remove(session.requestId)
        }
    }

    private suspend fun finalizeSessionAudit(session: ActiveAudioSession, finalTranscript: String) {
        val durationMs = System.currentTimeMillis() - session.startTimeMs
        val pcmBytes = session.pcmOutputStream.toByteArray()

        val auditPromptHint = AuditRetention.retainPcmAudioForAudit(
            context = context,
            pcmBytes = pcmBytes,
            requestId = session.requestId,
            forceRetain = false,
        )

        val promptTokens = (pcmBytes.size / 32000).coerceAtLeast(1)
        val completionTokens = (finalTranscript.length / 4).coerceAtLeast(1)

        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = session.requestId,
                sessionId = session.sessionId,
                packageName = session.appInfo?.packageName ?: "org.bindx.chat",
                appName = session.appInfo?.appName ?: "Sample Spoke Chat",
                modality = Modality.STT,
                promptText = auditPromptHint,
                responseText = finalTranscript,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = if (session.bargeConfirm) {
                    "Sherpa-ONNX Streaming STT [barge-confirm]"
                } else {
                    "Sherpa-ONNX Streaming STT"
                },
                durationMs = durationMs,
            ),
        )

        Log.i(
            TAG,
            "TEST_STREAM_STT_RECEIVED_CHUNKS: count=${session.chunkCount} totalBytes=${session.totalBytesReceived} dur=${durationMs}ms",
        )
        Log.i(
            TAG,
            "TEST_STREAM_STT_CALLBACK_EMITTED: tokens=${if (finalTranscript.isNotEmpty()) 1 else 0} transcript='$finalTranscript'",
        )
        Log.i(TAG, "TEST_AUDIT_STT_HINT: path=$auditPromptHint")
    }

    private fun ensureSttEngineLoaded(preferredModelId: String?): Boolean {
        if (app.sherpaSttEngine.isResident()) {
            return true
        }

        val candidates = mutableListOf<File>()

        if (!preferredModelId.isNullOrBlank()) {
            candidates.add(File(preferredModelId))
            candidates.add(File("/sdcard/Documents/LLM Models/$preferredModelId"))
        }

        // Standard high-performance candidates ordered by accuracy & stability
        candidates.addAll(
            listOf(
                File("/sdcard/Documents/LLM Models/sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-80ms-int8"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-x-asr-160ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05"),
                File(context.filesDir, "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                File(context.getExternalFilesDir(null), "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
            ),
        )

        val resolved = candidates.firstOrNull { it.isDirectory && File(it, "tokens.txt").exists() }
        if (resolved == null) {
            Log.e(TAG, "No valid STT model directory with tokens.txt found in candidates")
            return false
        }

        Log.i(TAG, "Loading Sherpa STT model from: ${resolved.absolutePath}")
        return app.sherpaSttEngine.loadFromDir(resolved.absolutePath)
    }
}
