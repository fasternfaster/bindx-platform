package org.bindx.runtime.service

import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.ModalityEvictAction
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.worker.WorkerLoadSpec
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONObject

/**
 * TEXT_TO_IMAGE broker. The worker runs QNN diffusion and sd.cpp.
 * Lane 2 is empty for image turns; the worker's typed progress, preview,
 * and final-image callbacks are relayed 1:1 to the client [IInferenceCallback][org.bindx.core.IInferenceCallback].
 */
internal class ImageInferencePath(
    private val context: Context,
    private val app: BindXApplication,
    private val memory: InferenceMemoryStaging,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val tuningPrefs: (() -> SharedPreferences)? = null,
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
        selectionError: String? = null,
    ) {
        if (selectedModel == null) {
            closeImageFrames(request)
            closeQuietly(tokenWriteEnd)
            activeJobs.remove(request.requestId)
            val message = selectionError ?: "No text-to-image model found on device."
            android.util.Log.w(tag, "TEXT_TO_IMAGE rejected: $message")
            callback.onError(BindXError.ERROR_NOT_FOUND, message)
            return
        }
        if (tokenWriteEnd == null) {
            closeImageFrames(request)
            activeJobs.remove(request.requestId)
            callback.onError(BindXError.ERROR_INTERNAL, "Token pipe was not created for this turn.")
            return
        }
        var writeClosed = false
        var handedOff = false
        fun closeWrite() {
            if (writeClosed) return
            writeClosed = true
            if (handedOff) app.workerProcessManager.detachTurnPipe(tokenWriteEnd)
            closeQuietly(tokenWriteEnd)
        }
        val stages = org.bindx.runtime.engine.StageTimer("daemon image ${request.requestId}")
        val route = selectedModel.displayName
        callback.onRoutingDecided(route)
        stages.mark("select_route")
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId
        val candidateDiffusionBytes = selectedModel.sizeBytes.takeIf { it > 0 } ?: ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
        // ENG-07.3: STT/TTS go before text; text only when the image still does not fit.
        val evictAction = memory.stageForImage(
            "before TEXT_TO_IMAGE",
            bytesToLoad = candidateDiffusionBytes,
        )
        stages.mark("memory_release")
        val prefs = tuningPrefs?.invoke() ?: ModelTuningPrefs.prefs(context)
        val askedImage = request.imageParams
        val resolvedSteps = ModelTuningPrefs.resolveDiffusionStepsDetailed(
            prefs,
            selectedModel.modelId,
            askedImage?.steps ?: 0,
        )
        val resolvedCfg = ModelTuningPrefs.resolveDiffusionCfgDetailed(
            prefs,
            selectedModel.modelId,
            askedImage?.cfgScale ?: 0f,
        )
        val resolvedNeg = ModelTuningPrefs.resolveNegativePromptDetailed(
            prefs,
            selectedModel.modelId,
            askedImage?.negativePrompt,
        )
        val resolvedSeed = ModelTuningPrefs.resolveDiffusionSeedDetailed(
            prefs,
            selectedModel.modelId,
            if (askedImage?.seedRandom == true) -1L else (askedImage?.seed ?: 0L),
        )
        val steps = resolvedSteps.value
        val cfgScale = resolvedCfg.value
        val negativePrompt = resolvedNeg.value
        val seed = resolvedSeed.value
        val inspectAllSteps = ModelTuningPrefs.resolveInspectAllSteps(
            prefs,
            selectedModel.modelId,
            askedImage?.inspectAllSteps == true,
        )
        val resolvedImage = ImageGenerationParams(
            steps = steps,
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
            inspectAllSteps = inspectAllSteps,
            strength = askedImage?.strength ?: 0f,
        )
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = callback,
            request = request,
            selectedModelId = selectedModel.modelId,
            selectedModelTier = selectedModel.tier,
            textResolutions = emptyList(),
            imageResolutions = listOf(
                resolvedSteps to "steps",
                resolvedCfg to "cfgScale",
                resolvedSeed to "seed",
                resolvedNeg to "negativePrompt",
            ),
            providedText = null,
            providedImage = resolvedImage,
        )
        val turnModality = request.modality.ifBlank { Modality.TEXT_TO_IMAGE }
        // Text kept beside the image (ENG-07.3) is not a swap; only an evicted text model animates out.
        val (swapFrom, swapTo) = InferenceStatusNotifier.swapFields(
            previousModality = swapFromModality.takeIf { evictAction == ModalityEvictAction.EVICT },
            previousModelId = swapFromModelId,
            nextModality = turnModality,
            nextModelId = selectedModel.modelId,
        )
        val spec = WorkerLoadSpec(
            modelUri = selectedModel.fileUriString,
            sizeBytes = selectedModel.sizeBytes,
            format = "DIFFUSION",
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
            modality = turnModality,
            displayName = selectedModel.displayName,
            swapFrom = swapFrom,
            swapTo = swapTo,
            steps = steps,
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
            inspectAllSteps = inspectAllSteps,
        )
        val workerRequest = request.copy(imageParams = resolvedImage, promptPipe = null)
        val done = CompletableDeferred<WorkerTurnEnd>()
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                val detail = detailMessage.orEmpty()
                callback.status?.forward(statusCode, detail, elapsedMillis)
                    ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
                if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
                    app.workerResidency.markImage(selectedModel.modelId)
                }
            }

            override fun onPartialTranscript(requestId: String?, text: String?) {}

            // Worker callbacks are serialized per binder, so the relayed
            // image event always reaches the client before onComplete (sent after onExecutionFinished).
            override fun onDiffusionProgress(progress: DiffusionProgress?) {
                if (progress != null) callback.onDiffusionProgress(progress)
            }

            override fun onDiffusionPreview(preview: DiffusionPreview?) {
                if (preview != null) callback.onDiffusionPreview(preview)
            }

            override fun onImageGenerated(image: GeneratedImage?) {
                if (image != null) callback.onImageGenerated(image)
            }

            override fun onContextTokens(contextTokens: Int) {}

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}

            override fun onError(errorCode: Int, errorMessage: String?) {
                done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: "Image worker failed"))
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
                stages.mark("params_ack")
                val worker = openWorker?.invoke() ?: app.workerProcessManager.awaitWorker(context)
                stages.mark("worker_await")
                app.workerResidency.markImage(selectedModel.modelId)
                if (evictAction == ModalityEvictAction.EVICT) {
                    worker.unloadResident("TEXT")
                    stages.mark("worker_unload_text")
                }
                callback.workerOwnsPipe = true
                val pipeSupervisor = KernelPipeSupervisor.create(tokenWriteEnd)
                supervisor = pipeSupervisor
                val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())
                pipeSupervisor.start(scope)
                app.workerProcessManager.attachTurnPipe(pipeSupervisor.asDaemonWriteEnd())
                worker.executeInference(workerRequest, pipeSupervisor.workerWriteEnd, null, workerCallback, spec.toJson())
                handedOff = true
                stages.mark("dispatch")
            } catch (e: CancellationException) {
                callback.workerOwnsPipe = false
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.close()
                app.workerResidency.clearKind("IMAGE")
                throw e
            } catch (e: Exception) {
                callback.workerOwnsPipe = false
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.close()
                app.workerResidency.clearKind("IMAGE")
                val message = e.message ?: "Inference worker dispatch failed"
                Log.e(tag, "image dispatch failed: $message", e)
                callback.onError(BindXError.ERROR_INTERNAL, message)
            } finally {
                if (!handedOff) closeWrite()
            }
            if (!handedOff) return
            val end = try {
                done.await()
            } catch (e: CancellationException) {
                throw e
            }
            stages.mark("worker_turn")
            when (end) {
                is WorkerTurnEnd.Failed -> {
                    app.workerResidency.clearKind("IMAGE")
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        response = "[ERROR] ${end.message}",
                        promptTokens = (request.prompt.length / 4).coerceAtLeast(1),
                        route = route,
                        durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L),
                        appliedParamsJson = null,
                    )
                    callback.onError(end.code, end.message)
                    app.recycleOnHardwareFault(end.code, end.message)
                }

                is WorkerTurnEnd.Finished -> {
                    val audit = end.auditJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val promptTokens = audit?.optInt("promptTokens")
                        ?: (request.prompt.length / 4).coerceAtLeast(1)
                    val loadDurationMs = audit?.optLong("loadDurationMs") ?: 0L
                    val ttftMs = audit?.optLong("ttftMs") ?: 0L
                    val coldLoad = audit?.optBoolean("coldLoad") ?: false
                    val response = imageMarkdown(request.prompt, audit?.optString("imageFile").orEmpty())
                    val applied = audit?.optString("appliedParamsJson").orEmpty().ifBlank { null }
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        response = response,
                        promptTokens = promptTokens,
                        route = route,
                        durationMs = end.durationMs,
                        appliedParamsJson = applied,
                    )
                    try {
                        val tokens = (promptTokens + ROOM_COMPLETION_TOKENS).toLong()
                        if (recordAppTokens != null) {
                            recordAppTokens.invoke(appInfo.packageName, appInfo.certHash, tokens)
                        } else {
                            app.database.authorizedAppDao().recordTokens(appInfo.packageName, appInfo.certHash, tokens)
                        }
                    } catch (e: Exception) {
                        Log.e(tag, "token counter update failed: ${e.message}")
                    }
                    stages.mark("audit_write")
                    activeJobs.remove(request.requestId)
                    callback.onComplete(
                        finishReason = "STOP",
                        promptTokens = promptTokens,
                        completionTokens = ROOM_COMPLETION_TOKENS,
                        durationMs = end.durationMs,
                        loadMs = loadDurationMs,
                        ttftMs = ttftMs,
                        isColdLoad = coldLoad,
                        peakRssKb = audit?.optLong(org.bindx.runtime.engine.worker.WorkerPeakRss.AUDIT_KEY) ?: 0L,
                    )
                    stages.mark("complete_callback")
                    stages.log()
                }
            }
        } finally {
            try {
                app.workerProcessManager.removeTurnListener(crash)
            } catch (_: Exception) {
            }
            supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
            supervisor?.close()
            closeWrite()
            // The oneway call already handed the worker its own descriptors.
            closeImageFrames(request)
        }
    }

    private fun closeImageFrames(request: InferenceRequest) {
        org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
        org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
        closeQuietly(request.maskMemory)
    }

    /**
     * Audit markdown for a generated image. References the worker's PNG by `file://` URI instead
     * of inlining Base64: a ~0.7 MB data URI in `responseText` froze the Inspector Raw view
     * (Inspector ANR).
     */
    private fun imageMarkdown(prompt: String, path: String): String {
        val file = File(path)
        if (path.isBlank() || !file.isFile) {
            Log.w(tag, "image audit file missing: $path")
            return "[image file missing]"
        }
        val alt = prompt.replace('[', '(').replace(']', ')').replace('\n', ' ').trim()
        return "![$alt](file://${file.absolutePath})\n\n"
    }

    private suspend fun writeAudit(
        request: InferenceRequest,
        appInfo: AuthorizedApp,
        response: String,
        promptTokens: Int,
        route: String,
        durationMs: Long,
        appliedParamsJson: String?,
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
            completionTokens = ROOM_COMPLETION_TOKENS,
            routeUsed = route,
            durationMs = durationMs,
            appliedParamsJson = appliedParamsJson,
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

    private companion object {
        const val ROOM_COMPLETION_TOKENS = 4
    }
}
