package org.bindx.runtime.service

import android.content.Context
import android.os.IBinder
import android.os.SharedMemory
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
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.engine.PeakResourcePredictor
import org.bindx.runtime.engine.StreamAdmission
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.privacy.SttAuditAudio
import org.bindx.runtime.security.AppAuthenticator
import org.json.JSONObject

/**
 * Lane 4 audio ingress. Audio samples are streamed via SharedMemory circular ring buffer.
 * PCM stays in this process only for the Room/WAV audit (when voice retention is enabled).
 * Sherpa and on-device live speech-in run in `:inference_worker`. A Web API row whose
 * provider reported streaming audio is proxied to the cloud gateway, which owns the realtime socket.
 */
class AudioStreamHandler(
    private val context: Context,
    private val consentManager: ConsentNotificationManager,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val insertAudit: (suspend (InferenceAuditLog) -> Unit)? = null,
    private val keepVoice: (() -> Boolean)? = null,
    private val handlerScope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) {
    private val staging by lazy { InferenceMemoryStaging(context, app) }
    companion object {
        private const val TAG = "AudioStreamHandler"
    }

    private val app by lazy { context.applicationContext as BindXApplication }
    private val activeSessions = ConcurrentHashMap<String, ActiveAudioSession>()

    private class ActiveAudioSession(
        val requestId: String,
        var sessionId: String,
        val callingUid: Int,
        var appInfo: AuthorizedApp? = null,
        val callback: IAudioStreamCallback,
        val startTimeMs: Long,
        val audioMemory: SharedMemory,
        val mappedBuffer: AudioRingMemoryHelper.MappedBuffer,
        val pointerChannel: Channel<Long>,
        val pcmOutputStream: ByteArrayOutputStream,
        var totalBytesReceived: Long = 0L,
        var totalBytesRead: Long = 0L,
        var chunkCount: Int = 0,
        var lastPartial: String = "",
        val deathRecipient: IBinder.DeathRecipient,
        var workerJob: Job? = null,
        val bargeConfirm: Boolean = false,
        val retainVoice: Boolean = false,
        @Volatile var ready: Boolean = false,
        @Volatile var readySignaled: Boolean = false,
        @Volatile var cloud: Boolean = false,
        var parentSessionId: String? = null,
        var branchId: String? = null,
    )

    fun handleStartAudioStream(
        callingUid: Int,
        request: InferenceRequest,
        callback: IAudioStreamCallback,
    ): SharedMemory {
        val branchReason = CanonicalSessionId.branchRejectReason(request)
        if (branchReason != null) {
            try {
                callback.onError(BindXError.ERROR_FORBIDDEN, branchReason)
            } catch (_: Exception) {
            }
            return AudioRingMemoryHelper.createRegion()
        }
        val deathRecipient = IBinder.DeathRecipient {
            Log.w(TAG, "Audio stream caller died for requestId: ${request.requestId}")
            cancelAudioStream(request.requestId)
        }
        try {
            callback.asBinder().linkToDeath(deathRecipient, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to link death recipient: ${e.message}")
        }
        val audioMemory = AudioRingMemoryHelper.createRegion()
        val mapped = AudioRingMemoryHelper.mapReadWrite(audioMemory)
        val pointerChannel = Channel<Long>(capacity = Channel.UNLIMITED)
        val session = ActiveAudioSession(
            requestId = request.requestId,
            sessionId = request.sessionId ?: "",
            callingUid = callingUid,
            appInfo = null,
            callback = callback,
            startTimeMs = System.currentTimeMillis(),
            audioMemory = audioMemory,
            mappedBuffer = mapped,
            pointerChannel = pointerChannel,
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
                val pkg = appInfo.packageName
                val applied = CanonicalSessionId.apply(callingUid, pkg, request)
                session.sessionId = applied.sessionId.orEmpty()
                session.parentSessionId = applied.parentSessionId
                session.branchId = applied.branchId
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
        return audioMemory
    }

    fun handleAdvanceAudioWritePointer(requestId: String, bytesWritten: Long) {
        val session = activeSessions[requestId]
        if (session == null) {
            Log.w(TAG, "advanceAudioWritePointer received for unknown or closed session: $requestId")
            return
        }
        if (!session.ready) {
            // Drop pre-ready writes: cold-start PCM must not fill the 64KB ring during model load.
            Log.d(TAG, "Dropping pre-ready audio pointer for $requestId bytesWritten=$bytesWritten")
            return
        }
        val result = session.pointerChannel.trySend(bytesWritten)
        if (result.isFailure) {
            Log.w(TAG, "Audio pointer buffer full or closed for requestId: $requestId (dropped=${result.isClosed})")
        }
    }

    fun handleEndAudioStream(requestId: String) {
        val session = activeSessions[requestId]
        if (session == null) {
            Log.w(TAG, "endAudioStream received for unknown session: $requestId")
            return
        }
        session.pointerChannel.close()
    }

    fun cancelAudioStream(requestId: String) {
        val session = activeSessions.remove(requestId) ?: return
        try {
            session.callback.asBinder().unlinkToDeath(session.deathRecipient, 0)
        } catch (_: Exception) {
        }
        session.pointerChannel.close()
        if (session.cloud) {
            try {
                app.cloudGatewayBridge.cancelInference(requestId)
            } catch (_: Exception) {
            }
        } else {
            try {
                app.workerProcessManager.getWorker()?.cancel(requestId)
            } catch (_: Exception) {
            }
        }
        session.workerJob?.cancel()
        try {
            session.mappedBuffer.close()
        } catch (_: Exception) {
        }
        AudioRingMemoryHelper.discard(session.audioMemory)
        Log.i(TAG, "Cancelled audio stream session: $requestId")
    }

    private suspend fun processSessionAudio(session: ActiveAudioSession, request: InferenceRequest) {
        if (isCloudLiveSpeech(request)) {
            session.cloud = true
            processCloudAudio(session, request)
            return
        }
        val done = CompletableDeferred<WorkerTurnEnd>()
        val crash = crashListener(done)
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
                    app.workerResidency.mark("STT")
                }
                // Forward Hub InferenceStatus to Spoke parking (IPC-01.2) — do not invent client-side.
                try {
                    session.callback.onStatusUpdate(statusCode, detailMessage.orEmpty(), elapsedMillis)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch onStatusUpdate: ${e.message}")
                }
                // WARMING_UP (3) is emitted after Sherpa load+reset — open the mic/chunk gate.
                if ((statusCode == 3 || statusCode == 4) && !session.readySignaled) {
                    session.readySignaled = true
                    session.ready = true
                    try {
                        session.callback.onReady()
                        Log.i(TAG, "TEST_AUDIO_STREAM_READY: requestId=${session.requestId} status=$statusCode elapsedMs=$elapsedMillis")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dispatch onReady: ${e.message}")
                    }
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

            // TEXT_TO_IMAGE-only typed events; never sent on this path.
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}

            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}

            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}

            override fun onContextTokens(contextTokens: Int) {}

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}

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
            val workerRequest = resolveStreamingFavoriteRequest(request)
            if (!app.workerResidency.stt.get()) {
                val loadedTextId = app.lifecycleManager.loadedModelId
                val requestedId = workerRequest.preferredModelId.orEmpty()
                val isCoupledLive = app.lifecycleManager.isModelLoaded.get() &&
                    !loadedTextId.isNullOrBlank() &&
                    requestedId == loadedTextId
                val candidateBytes = if (isCoupledLive) {
                    PeakResourcePredictor.estimateContextBytes(
                        weightBytes = app.lifecycleManager.loadedModelSizeBytes,
                        nCtx = PeakResourcePredictor.LIVE_ASR_N_CTX,
                    )
                } else {
                    InferenceMemoryStaging.STT_RESIDENT_BYTES
                }
                val admission = staging.planAuxiliaryAdmission(
                    modality = Modality.STT,
                    candidateBytes = candidateBytes,
                    candidateThreads = 4,
                    isPreload = false,
                    coupledLlamaRole = if (isCoupledLive) "live_asr" else null,
                )
                if (admission is StreamAdmission.Refuse) {
                    Log.w(TAG, "AUX_STREAM_REFUSED modality=STT req=${session.requestId} ${admission.reason}")
                    try {
                        session.callback.onError(BindXError.ERROR_OOM, admission.reason)
                    } catch (_: Exception) {
                    }
                    return
                }
            }
            worker.startAudioSession(workerRequest, session.audioMemory, workerCallback)
            for (bytesWritten in session.pointerChannel) {
                var available = (bytesWritten - session.totalBytesRead).toInt()
                if (available <= 0) continue
                // Defense: never read more than the ring can hold (matches worker overrun skip).
                if (available > AudioRingMemoryHelper.BUFFER_SIZE) {
                    val skipped = available - AudioRingMemoryHelper.BUFFER_SIZE
                    Log.w(TAG, "Audio ring buffer overrun (service): skipping $skipped bytes")
                    session.totalBytesRead = bytesWritten - AudioRingMemoryHelper.BUFFER_SIZE
                    available = AudioRingMemoryHelper.BUFFER_SIZE
                }
                session.totalBytesReceived = bytesWritten
                session.chunkCount++
                if (session.retainVoice) {
                    val temp = ByteArray(available)
                    AudioRingMemoryHelper.readCircular(
                        buffer = session.mappedBuffer.byteBuffer,
                        dest = temp,
                        destOffset = 0,
                        length = available,
                        readOffset = session.totalBytesRead,
                    )
                    session.pcmOutputStream.write(temp)
                }
                session.totalBytesRead = bytesWritten
                worker.advanceAudioWritePointer(session.requestId, bytesWritten)
            }
            worker.endAudioSession(session.requestId)
            when (val end = done.await()) {
                is WorkerTurnEnd.Failed -> {
                    app.workerResidency.clearKind("STT")
                    withContext(NonCancellable) {
                        finalizeSessionAudit(
                            session,
                            "[ERROR] ${end.message}",
                            sessionRoute(session) + " [failed]",
                            0,
                            1,
                            (System.currentTimeMillis() - session.startTimeMs).coerceAtLeast(1L),
                        )
                    }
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
            try {
                session.mappedBuffer.close()
            } catch (_: Exception) {
            }
            AudioRingMemoryHelper.discard(session.audioMemory)
            activeSessions.remove(session.requestId)
        }
    }

    private suspend fun resolveStreamingFavoriteRequest(request: InferenceRequest): InferenceRequest {
        val requested = request.preferredModelId?.trim().orEmpty()
        if (requested.isNotBlank()) {
            val isUriOrPath = requested.startsWith("content://", ignoreCase = true) ||
                requested.startsWith("file://", ignoreCase = true) ||
                requested.startsWith("/") ||
                org.bindx.runtime.common.WebApiModelIds.isWebApiUri(requested)
            if (isUriOrPath) return request
            val matched = try {
                app.database.localModelDao().getAllModels()
                    .firstOrNull { it.modelId == requested && it.isAvailable && !it.isCloud }
            } catch (_: Exception) {
                null
            }
            if (matched != null &&
                (matched.fileUriString.startsWith("content://", ignoreCase = true) ||
                    matched.fileUriString.endsWith(".litertlm", ignoreCase = true))
            ) {
                return request.copy(preferredModelId = matched.fileUriString)
            }
            return request
        }
        val favoriteId = try {
            val prefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context)
            org.bindx.runtime.ui.models.ModalityFavoriteStore.read(prefs)
                .modelId(Modality.STT, org.bindx.runtime.common.ModalityFavorites.LOCAL_SOURCE)
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } ?: return request
        val fav = try {
            app.database.localModelDao().getAllModels()
                .firstOrNull { it.modelId == favoriteId && it.isAvailable && !it.isCloud }
        } catch (_: Exception) {
            null
        } ?: return request
        if (SttEngineResolver.detect(fav, context)?.sttMode != "streaming") return request
        return request.copy(preferredModelId = fav.fileUriString.ifBlank { fav.modelId })
    }

    private suspend fun isCloudLiveSpeech(request: InferenceRequest): Boolean {
        val id = request.preferredModelId?.takeIf { it.isNotBlank() } ?: return false
        if (!org.bindx.runtime.common.WebApiModelIds.isWebApiUri(id)) return false
        val row = try {
            app.database.localModelDao().getAllIndexedModels().firstOrNull { it.modelId == id }
        } catch (_: Exception) {
            null
        } ?: return false
        val cloud = row.isCloud || org.bindx.runtime.common.WebApiModelIds.isWebApiUri(row.fileUriString)
        return cloud && row.liveSpeechIn
    }

    private sealed class CloudAudioEnd {
        data class Final(val text: String) : CloudAudioEnd()
        data class Failed(val code: Int, val message: String) : CloudAudioEnd()
    }

    /**
     * Copy the Spoke ring into the gateway ring. The gateway reads that ring into the
     * realtime transcription socket. Partials are the full transcript so far.
     */
    private suspend fun processCloudAudio(session: ActiveAudioSession, request: InferenceRequest) {
        val bridge = app.cloudGatewayBridge
        val outcome = CompletableDeferred<CloudAudioEnd>()
        val gatewayCallback = object : IAudioStreamCallback.Stub() {
            override fun onPartialToken(token: String?) {
                val partial = token?.trim().orEmpty()
                if (partial.isEmpty() || partial == session.lastPartial) return
                session.lastPartial = partial
                try {
                    session.callback.onPartialToken(partial)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch onPartialToken: ${e.message}")
                }
            }

            override fun onFinalTranscript(transcript: String?) {
                if (!outcome.isCompleted) outcome.complete(CloudAudioEnd.Final(transcript.orEmpty()))
            }

            override fun onError(errorCode: Int, errorMessage: String?) {
                if (!outcome.isCompleted) {
                    outcome.complete(
                        CloudAudioEnd.Failed(errorCode, errorMessage ?: "Web API live speech-in failed."),
                    )
                }
                session.pointerChannel.close()
            }

            override fun onReady() {
                if (session.readySignaled) return
                session.readySignaled = true
                session.ready = true
                try {
                    session.callback.onReady()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch onReady: ${e.message}")
                }
            }

            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                try {
                    session.callback.onStatusUpdate(statusCode, detailMessage.orEmpty(), elapsedMillis)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch onStatusUpdate: ${e.message}")
                }
                if ((statusCode == 3 || statusCode == 4) && !session.readySignaled) {
                    session.readySignaled = true
                    session.ready = true
                    try {
                        session.callback.onReady()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        var remoteMemory: SharedMemory? = null
        var remoteMapped: AudioRingMemoryHelper.MappedBuffer? = null
        try {
            remoteMemory = bridge.startAudioStream(request, gatewayCallback)
            if (remoteMemory == null && !outcome.isCompleted) {
                outcome.complete(
                    CloudAudioEnd.Failed(BindXError.ERROR_INTERNAL, "Web API live speech-in did not open."),
                )
            }
            if (remoteMemory != null) {
                remoteMapped = AudioRingMemoryHelper.mapReadWrite(remoteMemory)
                var remoteWrite = 0L
                for (bytesWritten in session.pointerChannel) {
                    if (outcome.isCompleted) break
                    var available = (bytesWritten - session.totalBytesRead).toInt()
                    if (available <= 0) continue
                    if (available > AudioRingMemoryHelper.BUFFER_SIZE) {
                        val skipped = available - AudioRingMemoryHelper.BUFFER_SIZE
                        Log.w(TAG, "Audio ring buffer overrun (service): skipping $skipped bytes")
                        session.totalBytesRead = bytesWritten - AudioRingMemoryHelper.BUFFER_SIZE
                        available = AudioRingMemoryHelper.BUFFER_SIZE
                    }
                    val pcm = ByteArray(available)
                    AudioRingMemoryHelper.readCircular(
                        buffer = session.mappedBuffer.byteBuffer,
                        dest = pcm,
                        destOffset = 0,
                        length = available,
                        readOffset = session.totalBytesRead,
                    )
                    session.totalBytesReceived = bytesWritten
                    session.chunkCount++
                    if (session.retainVoice) session.pcmOutputStream.write(pcm)
                    session.totalBytesRead = bytesWritten
                    remoteWrite = AudioRingMemoryHelper.writeCircular(
                        buffer = remoteMapped.byteBuffer,
                        pcmData = pcm,
                        writeOffset = remoteWrite,
                    )
                    bridge.advanceAudioWritePointer(session.requestId, remoteWrite)
                }
                if (!outcome.isCompleted) {
                    bridge.endAudioStream(session.requestId)
                    withTimeoutOrNull(20_000) { outcome.await() }
                }
            }
            val end = if (outcome.isCompleted) {
                outcome.await()
            } else {
                CloudAudioEnd.Failed(
                    BindXError.ERROR_TIMEOUT,
                    "Web API live speech-in did not return a transcript.",
                )
            }
            when (end) {
                is CloudAudioEnd.Failed -> {
                    withContext(NonCancellable) {
                        finalizeSessionAudit(
                            session,
                            "[ERROR] ${end.message}",
                            "Web API live speech-in [failed]",
                            0,
                            1,
                            (System.currentTimeMillis() - session.startTimeMs).coerceAtLeast(1L),
                        )
                    }
                    try {
                        session.callback.onError(end.code, end.message)
                    } catch (_: Exception) {
                    }
                }

                is CloudAudioEnd.Final -> {
                    withContext(NonCancellable) {
                        finalizeSessionAudit(
                            session,
                            end.text,
                            "Web API live speech-in",
                            0,
                            0,
                            (System.currentTimeMillis() - session.startTimeMs).coerceAtLeast(1L),
                        )
                    }
                    try {
                        session.callback.onFinalTranscript(end.text)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dispatch onFinalTranscript: ${e.message}")
                    }
                }
            }
        } catch (e: CancellationException) {
            try {
                bridge.cancelInference(session.requestId)
            } catch (_: Exception) {
            }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception during cloud audio stream: ${e.message}", e)
            try {
                session.callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT streaming error")
            } catch (_: Exception) {
            }
        } finally {
            try {
                remoteMapped?.close()
            } catch (_: Exception) {
            }
            remoteMemory?.let { runCatching { AudioRingMemoryHelper.discard(it) } }
            try {
                session.callback.asBinder().unlinkToDeath(session.deathRecipient, 0)
            } catch (_: Exception) {
            }
            try {
                session.mappedBuffer.close()
            } catch (_: Exception) {
            }
            AudioRingMemoryHelper.discard(session.audioMemory)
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
        val pkgForCapture = session.appInfo?.packageName ?: "org.bindx.chat"
        val captureForInspector = insertAudit != null || AuditCapture.allows(context, pkgForCapture)
        val pcmBytes = if (captureForInspector && session.retainVoice) {
            session.pcmOutputStream.toByteArray()
        } else {
            ByteArray(0)
        }
        val auditInput = if (captureForInspector) {
            AuditRetention.retainPcmAudioForAudit(
                context = context,
                pcmBytes = pcmBytes,
                requestId = session.requestId,
                forceRetain = session.retainVoice,
            )
        } else {
            SttAuditAudio(promptText = null, audio = null)
        }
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
        val pkg = pkgForCapture
        val canonicalSessionId = CanonicalSessionId.canonicalize(session.callingUid, pkg, session.sessionId)
        val row = InferenceAuditLog(
            requestId = session.requestId,
            sessionId = canonicalSessionId,
            packageName = pkg,
            appName = session.appInfo?.appName ?: "Sample Spoke Chat",
            modality = Modality.STT,
            promptText = auditInput.promptText,
            responseText = finalTranscript,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            routeUsed = route,
            durationMs = durationMs,
            audioUri = auditInput.audio?.uri,
            audioBytes = auditInput.audio?.bytes,
            parentSessionId = session.parentSessionId,
            branchId = session.branchId,
        )
        AuditCapture.commit(app, row, insertAudit)
        Log.i(
            TAG,
            "TEST_STREAM_STT_RECEIVED_CHUNKS: count=${session.chunkCount} totalBytes=${session.totalBytesReceived} dur=${durationMs}ms",
        )
        Log.i(
            TAG,
            "TEST_STREAM_STT_CALLBACK_EMITTED: tokens=${if (finalTranscript.isNotEmpty()) 1 else 0} transcript='$finalTranscript'",
        )
        Log.i(
            TAG,
            "TEST_AUDIT_STT_AUDIO: uri=${auditInput.audio?.uri ?: "none"} bytes=${auditInput.audio?.bytes ?: 0} " +
                "prompt=${auditInput.promptText.orEmpty()}",
        )
    }

    private fun sessionRoute(session: ActiveAudioSession): String = if (session.bargeConfirm) {
        "Sherpa-ONNX Streaming STT [barge-confirm]"
    } else {
        "Sherpa-ONNX Streaming STT"
    }
}
