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
import org.bindx.runtime.privacy.AuditCapture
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
        val engineType = try {
            SttEngineResolver.resolve(selectedModel, context)
        } catch (e: IllegalStateException) {
            closeQuietly(tokenWriteEnd)
            callback.onError(
                BindXError.ERROR_INTERNAL,
                e.message ?: SttEngineResolver.unclassifiedMessage(selectedModel?.modelId.orEmpty()),
            )
            return
        }
        val isSherpa = engineType == SttEngineType.SHERPA
        val route = when (engineType) {
            SttEngineType.SHERPA -> "$modelName (Sherpa-ONNX)"
            SttEngineType.LLAMA_LIVE, SttEngineType.LITERT_LIVE -> "$modelName (live speech-in)"
            else -> "$modelName (whisper.cpp)"
        }
        // Everything below is a batch route: it decodes one WAV out of the request prompt. A live pack
        // recognises on the streaming lane instead, so arriving here means a caller that meant the lane - say
        // so rather than run whisper on a GGUF and report whatever comes back (SPEC STT-05.1).
        if (engineType == SttEngineType.LLAMA_LIVE || engineType == SttEngineType.LITERT_LIVE) {
            closeQuietly(tokenWriteEnd)
            callback.onError(
                BindXError.ERROR_BAD_REQUEST,
                "$modelName recognises speech while it arrives; send it on the audio stream, not as a clip.",
            )
            return
        }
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
        val captureForInspector = insertAudit != null || AuditCapture.allows(context, appInfo.packageName)
        val auditInput = if (captureForInspector) {
            AuditRetention.retainSttAudioForAudit(app, request.prompt, request.requestId)
        } else {
            SttAuditAudio(promptText = null, audio = null)
        }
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
        val workerCallback = audioWorkerCallback(app, "STT", callback, done, "Whisper worker failed")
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
                    recordTurnTokens(app, recordAppTokens, appInfo, (promptTokens + completionTokens).toLong(), tag)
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
        if (!request.writesInspectorRow()) return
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
        AuditCapture.commit(app, row, insertAudit)
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }
}
