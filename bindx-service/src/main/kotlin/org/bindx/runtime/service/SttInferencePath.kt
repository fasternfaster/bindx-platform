package org.bindx.runtime.service

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.worker.WorkerLoadSpec
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.privacy.SttAuditAudio
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONObject

/**
 * Batch Whisper broker. Lane 4 streaming stays on the audio handler.
 * The worker opens the model and writes the transcript on Lane 2.
 */
internal class SttInferencePath(
    private val context: Context,
    private val app: BindXApplication,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val insertAudit: (suspend (InferenceAuditLog) -> Unit)? = null,
    private val recordAppTokens: (suspend (String, String, Long) -> Unit)? = null,
) {
    private val tag = "InferencePipeline"

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        val modelName = selectedModel?.displayName ?: "Whisper Tiny"
        val engineType = SttEngineResolver.resolve(selectedModel, context)
        val isSherpa = engineType == SttEngineType.SHERPA
        val route = if (isSherpa) "$modelName (Sherpa-ONNX)" else "$modelName (whisper.cpp)"
        callback.onRoutingDecided(route)
        if (selectedModel == null) {
            closeQuietly(tokenWriteEnd)
            callback.onError(BindXError.ERROR_NOT_FOUND, "No STT model is installed.")
            return
        }
        if (tokenWriteEnd == null) {
            callback.onError(BindXError.ERROR_INTERNAL, "Token pipe was not created for this turn.")
            return
        }
        val pcm = WavPcm.decodePrompt(request.prompt)
        if (pcm == null || pcm.samples.isEmpty()) {
            closeQuietly(tokenWriteEnd)
            callback.onError(BindXError.ERROR_INTERNAL, "STT prompt must be a data:audio/wav;base64, payload.")
            return
        }
        val auditInput = AuditRetention.retainSttAudioForAudit(app, request.prompt, request.requestId)
        var writeClosed = false
        var largeClosed = false
        var handedOff = false
        var largeRead: ParcelFileDescriptor? = null
        fun closeEnds() {
            if (!writeClosed) {
                writeClosed = true
                if (handedOff) app.workerProcessManager.detachTurnPipe(tokenWriteEnd)
                closeQuietly(tokenWriteEnd)
            }
            if (!largeClosed) {
                largeClosed = true
                closeQuietly(largeRead)
            }
        }
        val promptLarge = TextPipeHelper.shouldUsePipe(request.prompt) || request.prompt.length > 64 * 1024
        if (promptLarge && request.prompt.toByteArray(Charsets.UTF_8).size > LargePromptFrame.MAX_BYTES) {
            closeEnds()
            callback.onError(BindXError.ERROR_INTERNAL, "Prompt is too large for the worker pipe.")
            return
        }
        // WhisperEngine is a separate resident from TEXT_LLM; do not emit a cross-modality
        // swap that would unload TEXT chrome / imply eviction (SPOKE-07.1 multi-resident).
        val swapFrom = ""
        val swapTo = ""
        val prefs = ModelTuningPrefs.prefs(context)
        val spec = WorkerLoadSpec(
            modelUri = selectedModel.fileUriString,
            sizeBytes = selectedModel.sizeBytes,
            format = if (isSherpa) "SHERPA" else "WHISPER",
            nCtx = 0,
            nThreads = ModelTuningPrefs.resolveThreads(prefs, selectedModel.modelId),
            temperature = 0f,
            topP = 0f,
            topK = 0,
            maxTokens = 0,
            projectorUri = null,
            acceleration = "",
            applyChatTemplate = false,
            expectShaderCompile = false,
            modelId = selectedModel.modelId,
            modality = Modality.STT,
            displayName = modelName,
            swapFrom = swapFrom,
            swapTo = swapTo,
        )
        largeRead = if (promptLarge) {
            LargePromptFrame.openReadEnd(request.prompt.toByteArray(Charsets.UTF_8), null)
        } else {
            null
        }
        val workerRequest = request.copy(
            prompt = if (promptLarge) "" else request.prompt,
            promptPipe = null,
        )
        val done = CompletableDeferred<WorkerTurnEnd>()
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                val detail = detailMessage.orEmpty()
                callback.status?.forward(statusCode, detail, elapsedMillis)
                    ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
                if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
                    app.workerResidency.mark("STT")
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
                done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: "Whisper worker failed"))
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
                val worker = openWorker?.invoke() ?: app.workerProcessManager.awaitWorker(context)
                callback.workerOwnsPipe = true
                val pipeSupervisor = KernelPipeSupervisor.create(tokenWriteEnd)
                supervisor = pipeSupervisor
                val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())
                pipeSupervisor.start(scope)
                app.workerProcessManager.attachTurnPipe(pipeSupervisor.asDaemonWriteEnd())
                worker.executeInference(workerRequest, pipeSupervisor.workerWriteEnd, largeRead, workerCallback, spec.toJson())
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
                Log.e(tag, "stt dispatch failed: $message", e)
                callback.onError(BindXError.ERROR_INTERNAL, message)
            } finally {
                if (!largeClosed) {
                    largeClosed = true
                    closeQuietly(largeRead)
                }
                if (!handedOff) closeEnds()
            }
            if (!handedOff) return
            val end = done.await()
            when (end) {
                is WorkerTurnEnd.Failed -> {
                    app.workerResidency.clearKind("STT")
                    writeAudit(
                        request,
                        appInfo,
                        auditInput,
                        "[ERROR] ${end.message}",
                        (pcm.samples.size / WavPcm.WHISPER_RATE).coerceAtLeast(1),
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
                    val response = audit?.optString("responseText").orEmpty()
                    val promptTokens = if (end.promptTokens > 0) {
                        end.promptTokens
                    } else {
                        (pcm.samples.size / WavPcm.WHISPER_RATE).coerceAtLeast(1)
                    }
                    val completionTokens = audit?.optInt("completionTokens", (response.length / 4).coerceAtLeast(1))
                        ?: (response.length / 4).coerceAtLeast(1)
                    val loadDurationMs = audit?.optLong("loadDurationMs") ?: 0L
                    val ttftMs = audit?.optLong("ttftMs") ?: 0L
                    val coldLoad = audit?.optBoolean("coldLoad") ?: false
                    writeAudit(
                        request,
                        appInfo,
                        auditInput,
                        response,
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
                            app.database.authorizedAppDao().recordTokens(appInfo.packageName, appInfo.certHash, tokens)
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
        } finally {
            try {
                app.workerProcessManager.removeTurnListener(crash)
            } catch (_: Exception) {
            }
            supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
            supervisor?.close()
            closeEnds()
        }
    }

    private suspend fun writeAudit(
        request: InferenceRequest,
        appInfo: AuthorizedApp,
        input: SttAuditAudio,
        response: String,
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
            promptText = input.promptText,
            responseText = response,
            systemPrompt = request.systemPrompt,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            routeUsed = route,
            durationMs = durationMs,
            audioUri = input.audio?.uri,
            audioBytes = input.audio?.bytes,
            parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
            branchId = CanonicalSessionId.storedBranch(request.branchId),
        )
        if (insertAudit != null) {
            insertAudit.invoke(row)
        } else {
            app.database.inferenceAuditDao().insertLog(row)
        }
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }
}
