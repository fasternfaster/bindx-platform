package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.worker.WorkerLoadSpec
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.privacy.RetainedAudio
import org.json.JSONObject

/**
 * TTS broker. The worker keeps the warm OrtSession and writes WAV chunks on Lane 2.
 * The audit row stores the synthesized WAV in the typed `audioUri` / `audioBytes` columns.
 */
internal class TtsInferencePath(
    private val app: BindXApplication,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val ttsJobs: ConcurrentHashMap<String, Job>,
    private val ttsWarm: TtsWarmState,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val insertAudit: (suspend (InferenceAuditLog) -> Unit)? = null,
    private val recordAppTokens: (suspend (String, String, Long) -> Unit)? = null,
) {
    private val tag = "InferencePipeline"

    @Volatile
    var activeTtsRequestId: String? = null

    /** Cancel any in-flight TTS jobs so only one Piper synth runs at a time. */
    fun cancelOtherTtsJobs(exceptRequestId: String) {
        for ((id, job) in ttsJobs.entries.toList()) {
            if (id != exceptRequestId) {
                Log.i(tag, "Cancelling duplicate TTS job $id (single-flight; keeping $exceptRequestId)")
                job.cancel()
                ttsJobs.remove(id)
                activeJobs.remove(id)?.cancel()
            }
        }
    }

    fun onCancelRequest(requestId: String) {
        ttsJobs.remove(requestId)?.cancel()
        if (activeTtsRequestId == requestId) activeTtsRequestId = null
    }

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        val modelName = selectedModel?.displayName ?: "Piper Neural TTS (ONNX)"
        val route = "$modelName (ONNX/VITS)"
        callback.onRoutingDecided(route)
        cancelOtherTtsJobs(request.requestId)
        activeTtsRequestId = request.requestId
        ttsJobs[request.requestId] = coroutineContext[Job]!!
        coroutineContext.ensureActive()
        val modelId = selectedModel?.modelId ?: "piper_tts"
        val effectiveRequest = if (request.systemPrompt.isNullOrBlank() && modelId.contains("phonon", ignoreCase = true)) {
            val savedVoice = runCatching { TtsOptionsPrefs.load(app, modelId).voicePrompt }.getOrNull()
            if (!savedVoice.isNullOrBlank()) request.copy(systemPrompt = savedVoice) else request
        } else {
            request
        }
        Log.i(
            tag,
            "TTS start requestId=${effectiveRequest.requestId} modelId=$modelId " +
                "promptChars=${effectiveRequest.prompt.length} preferred=${effectiveRequest.preferredModelId} voice=${effectiveRequest.systemPrompt ?: "default"}",
        )
        if (tokenWriteEnd == null) {
            callback.onError(BindXError.ERROR_INTERNAL, "Token pipe was not created for this turn.")
            ttsJobs.remove(request.requestId)
            if (activeTtsRequestId == request.requestId) activeTtsRequestId = null
            return
        }
        var writeClosed = false
        var handedOff = false
        fun closeWrite() {
            if (writeClosed) return
            writeClosed = true
            if (handedOff) app.workerProcessManager.detachTurnPipe(tokenWriteEnd)
            try {
                tokenWriteEnd.close()
            } catch (_: Exception) {
            }
        }
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId
        val (swapFrom, swapTo) = InferenceStatusNotifier.swapFields(
            previousModality = swapFromModality,
            previousModelId = swapFromModelId,
            nextModality = Modality.TTS,
            nextModelId = modelId,
        )
        val spec = WorkerLoadSpec(
            modelUri = selectedModel?.fileUriString.orEmpty(),
            sizeBytes = selectedModel?.sizeBytes ?: 0L,
            format = "ONNX",
            nCtx = 0,
            nThreads = 1,
            temperature = 0f,
            topP = 0f,
            topK = 0,
            maxTokens = 0,
            projectorUri = null,
            acceleration = "",
            applyChatTemplate = false,
            expectShaderCompile = false,
            modelId = modelId,
            modality = Modality.TTS,
            displayName = modelName,
            swapFrom = swapFrom,
            swapTo = swapTo,
        )
        val done = CompletableDeferred<WorkerTurnEnd>()
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                val detail = detailMessage.orEmpty()
                callback.status?.forward(statusCode, detail, elapsedMillis)
                    ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
                if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
                    app.workerResidency.mark("TTS")
                }
            }

            override fun onPartialTranscript(requestId: String?, text: String?) {}

            // TEXT_TO_IMAGE-only typed events; never sent on this path.
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}

            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}

            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}

            override fun onContextTokens(contextTokens: Int) {}

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}

            override fun onError(errorCode: Int, errorMessage: String?) {
                done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: "TTS worker failed"))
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
        val crash = crashListener(done) { callback.status?.onTerminal() }
        var supervisor: KernelPipeSupervisor? = null
        try {
            try {
                app.workerProcessManager.addTurnListener(crash)
            } catch (_: Exception) {
            }
            try {
                val worker = openWorker?.invoke() ?: app.workerProcessManager.awaitWorker(app)
                if (ttsWarm.modelId != null && ttsWarm.modelId != modelId) {
                    Log.i(tag, "TTS voice change ${ttsWarm.modelId} -> $modelId; unloading previous session")
                    worker.unloadResident("TTS")
                    ttsWarm.modelId = null
                    app.workerResidency.clearKind("TTS")
                }
                callback.workerOwnsPipe = true
                val pipeSupervisor = KernelPipeSupervisor.create(tokenWriteEnd)
                supervisor = pipeSupervisor
                val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())
                pipeSupervisor.start(scope)
                app.workerProcessManager.attachTurnPipe(pipeSupervisor.asDaemonWriteEnd())
                worker.executeInference(effectiveRequest, pipeSupervisor.workerWriteEnd, null, workerCallback, spec.toJson())
                handedOff = true
            } catch (e: CancellationException) {
                callback.workerOwnsPipe = false
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.close()
                throw e
            } catch (e: Exception) {
                callback.workerOwnsPipe = false
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.close()
                val message = e.message ?: "Inference worker dispatch failed"
                Log.e(tag, "tts dispatch failed: $message", e)
                callback.onError(BindXError.ERROR_INTERNAL, message)
            } finally {
                if (!handedOff) closeWrite()
            }
            if (!handedOff) return
            try {
                when (val end = done.await()) {
                    is WorkerTurnEnd.Failed -> {
                        ttsWarm.modelId = null
                        app.workerResidency.clearKind("TTS")
                        writeAudit(
                            request,
                            appInfo,
                            "[ERROR] ${end.message}",
                            null,
                            (request.prompt.length / 4).coerceAtLeast(1),
                            0,
                            route,
                            (System.currentTimeMillis() - startTime).coerceAtLeast(1L),
                        )
                        callback.onError(end.code, end.message)
                        app.recycleOnHardwareFault(end.code, end.message)
                    }

                    is WorkerTurnEnd.Finished -> {
                        val bridgeResult = supervisor?.finish()
                        val audit = end.auditJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                        val audio = audit?.let { a ->
                            a.optString("audioFile").takeIf { it.isNotBlank() }?.let { path ->
                                RetainedAudio(uri = "file://$path", bytes = a.optLong("audioBytes"))
                            }
                        }
                        val promptTokens = audit?.optInt("promptTokens", end.promptTokens) ?: end.promptTokens
                        val completionTokens = audit?.optInt("completionTokens", 1) ?: 1
                        val loadDurationMs = audit?.optLong("loadDurationMs") ?: 0L
                        val ttftMs = audit?.optLong("ttftMs") ?: 0L
                        val coldLoad = audit?.optBoolean("coldLoad") ?: false
                        ttsWarm.modelId = audit?.optString("modelId").orEmpty().ifBlank { modelId }
                        writeAudit(
                            request,
                            appInfo,
                            null,
                            audio,
                            promptTokens,
                            completionTokens,
                            route,
                            end.durationMs,
                        )
                        try {
                            val tokens = (promptTokens + completionTokens).toLong()
                            if (recordAppTokens != null) {
                                recordAppTokens.invoke(appInfo.packageName, appInfo.certHash, tokens)
                            } else {
                                app.database.authorizedAppDao().recordTokens(
                                    appInfo.packageName,
                                    appInfo.certHash,
                                    tokens,
                                )
                            }
                        } catch (e: Exception) {
                            Log.e(tag, "token counter update failed: ${e.message}")
                        }
                        activeJobs.remove(request.requestId)
                        callback.onComplete(
                            finishReason = "STOP",
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            durationMs = end.durationMs,
                            loadMs = loadDurationMs,
                            ttftMs = ttftMs,
                            isColdLoad = coldLoad,
                            peakRssKb = audit?.optLong(org.bindx.runtime.engine.worker.WorkerPeakRss.AUDIT_KEY) ?: 0L,
                            generationMs = audit?.optLong("generationMs") ?: 0L,
                        )
                    }
                }
            } catch (e: CancellationException) {
                Log.i(tag, "TTS aborted by user requestId=${request.requestId}")
                try {
                    withContext(NonCancellable) {
                        writeAudit(
                            request,
                            appInfo,
                            "[TTS stopped by user]\n\n[ABORTED: user cancelled]",
                            null,
                            (request.prompt.length / 4).coerceAtLeast(1),
                            1,
                            "$route (ABORTED)",
                            System.currentTimeMillis() - startTime,
                        )
                    }
                } catch (_: Exception) {
                }
                try {
                    (openWorker?.invoke() ?: app.workerProcessManager.getWorker())?.cancel(request.requestId)
                } catch (_: Exception) {
                }
                throw e
            }
        } finally {
            try {
                app.workerProcessManager.removeTurnListener(crash)
            } catch (_: Exception) {
            }
            supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
            supervisor?.close()
            closeWrite()
            ttsJobs.remove(request.requestId)
            if (activeTtsRequestId == request.requestId) activeTtsRequestId = null
        }
    }

    private suspend fun writeAudit(
        request: InferenceRequest,
        appInfo: AuthorizedApp,
        response: String?,
        audio: RetainedAudio?,
        promptTokens: Int,
        completionTokens: Int,
        route: String,
        durationMs: Long,
    ) {
        val canonicalSessionId = CanonicalSessionId.canonicalize(
            callingUid = android.os.Binder.getCallingUid(),
            packageName = appInfo.packageName,
            clientSessionId = request.sessionId,
        )
        val row = InferenceAuditLog(
            requestId = request.requestId,
            sessionId = canonicalSessionId,
            packageName = appInfo.packageName,
            appName = appInfo.appName,
            modality = request.modality,
            promptText = request.prompt,
            responseText = response,
            systemPrompt = request.systemPrompt,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            routeUsed = route,
            durationMs = durationMs,
            audioUri = audio?.uri,
            audioBytes = audio?.bytes,
            parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
            branchId = CanonicalSessionId.storedBranch(request.branchId),
        )
        if (insertAudit != null) {
            insertAudit.invoke(row)
        } else {
            app.database.inferenceAuditDao().insertLog(row)
        }
    }
}
