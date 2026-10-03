package org.bindx.runtime.service

import android.content.Context
import android.os.IBinder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.core.AudioChunk
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.security.AppAuthenticator
import org.json.JSONObject

/**
 * Lane 4 audio ingress. PCM stays in this process only for the Room/WAV audit.
 * Sherpa runs in `:inference_worker`.
 */
class AudioStreamHandler(
    private val context: Context,
    private val consentManager: ConsentNotificationManager,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val insertAudit: (suspend (InferenceAuditLog) -> Unit)? = null,
    private val keepVoice: (() -> Boolean)? = null,
    private val handlerScope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) {
    companion object {
        private const val TAG = "AudioStreamHandler"
        private const val CHUNK_QUEUE_CAPACITY = 128
    }

    private val app by lazy { context.applicationContext as BindXApplication }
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
        val retainVoice: Boolean = false,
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
            retainVoice = keepVoice?.invoke() ?: AuditRetention.keepUserVoice(context),
        )
        activeSessions[request.requestId] = session
        session.workerJob = handlerScope.launch {
            try {
                val authResult = app.appAuthenticator.authenticateCaller(callingUid, requiredModality = Modality.STT)
                val appInfo = when (authResult) {
                    is AppAuthenticator.AuthResult.Approved -> authResult.app
                    is AppAuthenticator.AuthResult.RequiresConsent -> {
                        consentManager.triggerConsentFlow(authResult, listOf(Modality.STT))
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
                if (!app.lifecycleManager.checkModalityAllowed(Modality.STT)) {
                    callback.onError(
                        BindXError.ERROR_MODALITY_DISABLED,
                        "Modality ${Modality.STT} is disabled by user policy.",
                    )
                    cancelAudioStream(request.requestId)
                    return@launch
                }
                Log.i(TAG, "Started audio stream session for pkg=${appInfo.packageName} req=${request.requestId}")
                processSessionAudio(session, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Exception during audio stream worker setup: ${e.message}", e)
                try {
                    callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT initialization error")
                } catch (_: Exception) {
                }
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
        } catch (_: Exception) {
        }
        session.chunkChannel.close()
        try {
            app.workerProcessManager.getWorker()?.cancel(requestId)
        } catch (_: Exception) {
        }
        session.workerJob?.cancel()
        Log.i(TAG, "Cancelled audio stream session: $requestId")
    }

    private suspend fun processSessionAudio(session: ActiveAudioSession, request: InferenceRequest) {
        val done = CompletableDeferred<WorkerTurnEnd>()
        val crash = crashListener(done)
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
                    app.workerResidency.mark("STT")
                }
            }

            override fun onPartialTranscript(requestId: String?, text: String?) {
                val partial = text?.trim().orEmpty()
                if (partial.isEmpty() || partial == session.lastPartial) return
                session.lastPartial = partial
                try {
                    session.callback.onPartialToken(partial)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch onPartialToken: ${e.message}")
                }
            }

            override fun onError(errorCode: Int, errorMessage: String?) {
                done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: "STT streaming error"))
            }

            override fun onExecutionFinished(
                chunksWritten: Int,
                promptTokens: Int,
                durationMs: Long,
                auditJson: String?,
            ) {
                done.complete(WorkerTurnEnd.Finished(chunksWritten, promptTokens, durationMs, auditJson))
            }
        }
        try {
            try {
                app.workerProcessManager.addTurnListener(crash)
            } catch (_: Exception) {
            }
            val worker = openWorker?.invoke() ?: app.workerProcessManager.awaitWorker(context)
            worker.startAudioSession(request, workerCallback)
            for (chunk in session.chunkChannel) {
                val pcmBytes = chunk.pcmData
                if (pcmBytes.isNotEmpty()) {
                    session.totalBytesReceived += pcmBytes.size
                    session.chunkCount++
                    if (session.retainVoice) session.pcmOutputStream.write(pcmBytes)
                }
                worker.pushAudioChunk(session.requestId, chunk)
                if (chunk.isLast) break
            }
            worker.endAudioSession(session.requestId)
            when (val end = done.await()) {
                is WorkerTurnEnd.Failed -> {
                    app.workerResidency.clearKind("STT")
                    try {
                        session.callback.onError(end.code, end.message)
                    } catch (_: Exception) {
                    }
                    app.recycleOnHardwareFault(end.code, end.message)
                }
                is WorkerTurnEnd.Finished -> {
                    val audit = end.auditJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val transcript = audit?.optString("responseText").orEmpty()
                    val route = audit?.optString("route").orEmpty().ifBlank { sessionRoute(session) }
                    withContext(NonCancellable) {
                        finalizeSessionAudit(
                            session,
                            transcript,
                            route,
                            audit?.optInt("promptTokens") ?: 0,
                            audit?.optInt("completionTokens") ?: 0,
                            end.durationMs,
                        )
                    }
                    try {
                        session.callback.onFinalTranscript(transcript)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dispatch onFinalTranscript: ${e.message}")
                    }
                }
            }
        } catch (e: CancellationException) {
            try {
                app.workerProcessManager.getWorker()?.cancel(session.requestId)
            } catch (_: Exception) {
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during audio stream processing: ${e.message}", e)
            try {
                session.callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT streaming error")
            } catch (_: Exception) {
            }
        } finally {
            try {
                app.workerProcessManager.removeTurnListener(crash)
            } catch (_: Exception) {
            }
            try {
                session.callback.asBinder().unlinkToDeath(session.deathRecipient, 0)
            } catch (_: Exception) {
            }
            activeSessions.remove(session.requestId)
        }
    }

    private suspend fun finalizeSessionAudit(
        session: ActiveAudioSession,
        finalTranscript: String,
        route: String,
        workerPromptTokens: Int,
        workerCompletionTokens: Int,
        workerDurationMs: Long,
    ) {
        val durationMs = if (workerDurationMs > 0L) workerDurationMs else System.currentTimeMillis() - session.startTimeMs
        val pcmBytes = if (session.retainVoice) session.pcmOutputStream.toByteArray() else ByteArray(0)
        val auditPromptHint = AuditRetention.retainPcmAudioForAudit(
            context = context,
            pcmBytes = pcmBytes,
            requestId = session.requestId,
            forceRetain = false,
        )
        val promptTokens = if (workerPromptTokens > 0) {
            workerPromptTokens
        } else {
            (pcmBytes.size / 32000).coerceAtLeast(1)
        }
        val completionTokens = if (workerCompletionTokens > 0) {
            workerCompletionTokens
        } else {
            (finalTranscript.length / 4).coerceAtLeast(1)
        }
        val row = InferenceAuditLog(
            requestId = session.requestId,
            sessionId = session.sessionId,
            packageName = session.appInfo?.packageName ?: "org.bindx.chat",
            appName = session.appInfo?.appName ?: "Sample Spoke Chat",
            modality = Modality.STT,
            promptText = auditPromptHint,
            responseText = finalTranscript,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            routeUsed = route,
            durationMs = durationMs,
        )
        if (insertAudit != null) {
            insertAudit.invoke(row)
        } else {
            app.database.inferenceAuditDao().insertLog(row)
        }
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

    private fun sessionRoute(session: ActiveAudioSession): String {
        return if (session.bargeConfirm) {
            "Sherpa-ONNX Streaming STT [barge-confirm]"
        } else {
            "Sherpa-ONNX Streaming STT"
        }
    }
}
