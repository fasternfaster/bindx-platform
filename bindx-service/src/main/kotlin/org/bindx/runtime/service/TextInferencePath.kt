package org.bindx.runtime.service

import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AuditReplayRow
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.ModelFormat
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.engine.SessionCache
import org.bindx.runtime.engine.WorkerTurnListener
import org.bindx.runtime.engine.worker.WorkerLoadSpec
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.storage.LiteRtModelCache
import org.bindx.runtime.storage.LiteRtPeakCache
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
import org.bindx.runtime.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.ui.statuschrome.ParkingModality
import org.json.JSONObject

/**
 * TEXT_LLM broker. The worker loads llama.cpp, LiteRT-LM, and QNN, writes Lane 2, and maps Lane 3.
 * This process keeps routing, status relay, and the Room audit row.
 */
internal class TextInferencePath(
    private val context: android.content.Context,
    private val app: BindXApplication,
    private val memory: InferenceMemoryStaging,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val ttsWarm: TtsWarmState,
    private val openWorker: (suspend () -> IInferenceWorker)? = null,
    private val tuningPrefs: (() -> SharedPreferences)? = null,
    private val insertAudit: (suspend (InferenceAuditLog) -> Unit)? = null,
    private val recordAppTokens: (suspend (String, String, Long) -> Unit)? = null,
    private val replayRows: (suspend (String) -> List<AuditReplayRow>)? = null,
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
        if (selectedModel == null) {
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_NOT_FOUND, "No installed text model is selected.")
            closeQuietly(request.frameMemory)
            return
        }
        if (tokenWriteEnd == null) {
            callback.onError(BindXError.ERROR_INTERNAL, "Token pipe was not created for this turn.")
            closeQuietly(request.frameMemory)
            return
        }
        val prefs = tuningPrefs?.invoke() ?: ModelTuningPrefs.prefs(context)
        val cachedAttachmentUri = request.frameMemory?.let {
            org.bindx.runtime.privacy.AuditRetention.getOrPersistAttachedFrame(context, request.requestId, it)
        }
        val accelPref = ModelTuningPrefs.resolveAccelerationPreference(prefs, selectedModel.modelId)
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId
        val isModelCurrent = app.lifecycleManager.loadedModelId == selectedModel.modelId &&
            app.lifecycleManager.loadedAccelerationPreference == accelPref &&
            app.lifecycleManager.isModelLoaded.get()
        val modelName = selectedModel.displayName
        val turnModality = if (request.modality.equals("VISION", ignoreCase = true)) {
            "VISION"
        } else {
            selectedModel.modality.ifBlank { request.modality }
        }
        val format = modelFormat(selectedModel.fileUriString)
        val backend = when (format) {
            ModelFormat.LITERT_BUNDLE -> when (accelPref) {
                org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY -> "CPU"
                org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU -> "Qualcomm Hexagon NPU"
                else -> "Qualcomm Adreno GPU"
            }

            ModelFormat.QNN_SERIALIZED_BIN -> "QNN HTP NPU"

            else -> "CPU"
        }
        val route = try {
            val report = HardwareAssetMatrix.evaluate(
                modelUriOrPath = selectedModel.fileUriString,
                hasSidecar = selectedModel.hasSidecar,
                isQnnActive = if (format == ModelFormat.QNN_SERIALIZED_BIN) true else null,
                modality = selectedModel.modality,
                activeBackend = backend,
                preference = accelPref,
            )
            routeLabel(modelName, report.badge)
        } catch (e: Exception) {
            Log.w(tag, "route label fallback: ${e.message}")
            modelName
        }
        callback.onRoutingDecided(route)

        val modelId = selectedModel.modelId
        val askedText = request.textParams
        val resolvedMax = ModelTuningPrefs.resolveMaxTokens(prefs, modelId, askedText?.maxTokens)
        val resolvedTemp = ModelTuningPrefs.resolveTemperature(prefs, modelId, askedText?.temperature)
        val maxTokens = resolvedMax.value
        val temperature = resolvedTemp.value
        val applyChatTemplate = askedText?.applyChatTemplate ?: true
        val topK = ModelTuningPrefs.resolveTopK(prefs, modelId)
        val topP = ModelTuningPrefs.resolveTopP(prefs, modelId)
        val askedThought = request.maxThoughtTokens ?: askedText?.maxThoughtTokens
        val resolvedThought = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, modelId, askedThought, maxTokens)
        val maxThoughtTokens = resolvedThought.value
        val resolvedSampling = org.bindx.core.ResolvedSamplingParams(
            maxTokens = maxTokens,
            temperature = temperature,
            topK = topK,
            topP = topP,
            maxThoughtTokens = maxThoughtTokens,
            applyChatTemplate = applyChatTemplate,
        )
        Log.i(tag, "TEXT_LLM sampling model=$modelId maxTokens=$maxTokens temp=$temperature topK=$topK topP=$topP maxThoughtTokens=$maxThoughtTokens applyChatTemplate=$applyChatTemplate")
        val askedNCtx = ModelTuningPrefs.resolveNCtx(prefs, modelId)
        val isLiteRt = format == ModelFormat.LITERT_BUNDLE
        var nCtx = askedNCtx
        var contextCause = ""
        // LiteRT reloads the engine on every turn, so the peak plan runs even when the same model is resident.
        val peakInput = org.bindx.runtime.engine.PeakResourceInput(
            weightBytes = selectedModel.sizeBytes,
            accelerator = loadAccelerator(format, accelPref),
            nCtx = nCtx,
            hasProjector = format == ModelFormat.GGUF && selectedModel.pairedProjectorUriString != null,
            cachedBinaryBytes = if (isLiteRt) {
                val cache = when (loadAccelerator(format, accelPref)) {
                    org.bindx.runtime.engine.LoadAccelerator.CPU -> LiteRtPeakCache.CPU
                    org.bindx.runtime.engine.LoadAccelerator.NPU -> LiteRtPeakCache.NPU
                    org.bindx.runtime.engine.LoadAccelerator.GPU -> LiteRtPeakCache.GPU
                }
                runCatching { LiteRtModelCache.sizeBytes(context, selectedModel, cache) }.getOrDefault(0L)
            } else {
                0L
            },
        )
        if (!isModelCurrent || isLiteRt) {
            val fit = memory.planTextLoad(peakInput, ttsWarm.modelId)
            val plan = fit.plan
            if (plan is org.bindx.runtime.engine.LoadPlan.Stage && plan.evict.any { it.kind == "TTS" }) {
                ttsWarm.modelId = null
            }
            if (plan is org.bindx.runtime.engine.LoadPlan.Refuse) {
                failBeforeHandoff(
                    callback,
                    tokenWriteEnd,
                    BindXError.ERROR_OOM,
                    "Not enough memory to load ${selectedModel.displayName}: ${plan.reason}",
                )
                closeQuietly(request.frameMemory)
                return
            }
            if (fit.nCtx < nCtx) {
                contextCause = "device memory after unloading other models (${plan.reason})"
                nCtx = fit.nCtx
            }
        }
        val contextResolution = ContextResolution(asked = askedNCtx, provided = nCtx, cause = contextCause)
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = callback,
            request = request,
            selectedModelId = modelId,
            selectedModelTier = selectedModel.tier,
            textResolutions = listOf(
                resolvedMax to "maxTokens",
                resolvedTemp to "temperature",
                resolvedThought to "maxThoughtTokens",
            ),
            imageResolutions = emptyList(),
            providedText = TextGenerationParams(
                temperature = temperature,
                maxTokens = maxTokens,
                applyChatTemplate = applyChatTemplate,
                maxThoughtTokens = maxThoughtTokens,
            ),
            providedImage = null,
            context = contextResolution,
        )

        val expectShaders = try {
            InferenceStatusNotifier.shouldCompileShaders(
                fileUri = selectedModel.fileUriString,
                acceleration = accelPref,
                hasProgramCache = LiteRtModelCache.hasProgramCache(context, selectedModel),
            )
        } catch (_: Exception) {
            false
        }
        val (swapFrom, swapTo) = InferenceStatusNotifier.swapFields(
            previousModality = swapFromModality,
            previousModelId = swapFromModelId,
            nextModality = turnModality,
            nextModelId = selectedModel.modelId,
        )
        if (killsWorkerOnModelSwap(swapFromModelId, modelId)) {
            Log.i(tag, "Model swap $swapFromModelId -> $modelId: killing :inference_worker so the kernel releases its memory")
            try {
                app.workerProcessManager.recycleWorker(forceKill = true)
            } catch (e: Exception) {
                Log.w(tag, "worker kill on model swap failed: ${e.message}")
            }
            try {
                app.lifecycleManager.evictModel()
            } catch (_: Exception) {
            }
            ttsWarm.modelId = null
            try {
                app.workerResidency.clearKind("ALL")
            } catch (_: Exception) {
            }
        }
        val spec = WorkerLoadSpec(
            modelUri = selectedModel.fileUriString,
            sizeBytes = selectedModel.sizeBytes,
            format = format.name,
            nCtx = nCtx,
            nThreads = ModelTuningPrefs.resolveThreads(prefs, modelId),
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxTokens = maxTokens,
            projectorUri = if (format == ModelFormat.GGUF) selectedModel.pairedProjectorUriString else null,
            acceleration = accelPref.name,
            applyChatTemplate = applyChatTemplate,
            expectShaderCompile = expectShaders,
            modelId = modelId,
            modality = turnModality,
            displayName = selectedModel.displayName,
            swapFrom = swapFrom,
            swapTo = swapTo,
            maxThoughtTokens = maxThoughtTokens,
        )
        // Room stores the client turn. The worker receives the replayed transcript.
        val workerPrompt = promptForWorker(request)
        val auditSystem = request.systemPrompt
        val promptLarge = TextPipeHelper.shouldUsePipe(workerPrompt)
        val systemLarge = auditSystem != null && TextPipeHelper.shouldUsePipe(auditSystem)
        if (promptLarge && workerPrompt.toByteArray(Charsets.UTF_8).size > LargePromptFrame.MAX_BYTES) {
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_INTERNAL, "Prompt is too large for the worker pipe.")
            closeQuietly(request.frameMemory)
            return
        }
        val workerRequest = request.copy(
            prompt = if (promptLarge) "" else workerPrompt,
            systemPrompt = if (systemLarge) null else auditSystem,
            promptPipe = null,
        )
        var handedOff = false
        var supervisor: KernelPipeSupervisor? = null
        val slot = TurnEndSlot()
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                val detail = detailMessage.orEmpty()
                callback.status?.forward(statusCode, detail, elapsedMillis)
                    ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
                relayChrome(statusCode, selectedModel, turnModality)
            }

            override fun onPartialTranscript(requestId: String?, text: String?) {}

            // TEXT_TO_IMAGE-only typed events; never sent on this path.
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}

            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}

            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}

            override fun onContextTokens(contextTokens: Int) {
                callback.onContextTokens(contextTokens)
            }

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {
                callback.onPrefill(promptTokens, prefillMs)
            }

            override fun onError(errorCode: Int, errorMessage: String?) {
                slot.done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: "Inference worker failed"))
            }

            override fun onExecutionFinished(
                chunksWritten: Int,
                promptTokens: Int,
                durationMs: Long,
                auditJson: String?,
            ) {
                slot.done.complete(
                    WorkerTurnEnd.Finished(chunksWritten, promptTokens, durationMs, auditJson),
                )
            }
        }
        val crash = crashListener(slot) { callback.status?.onTerminal() }
        try {
            app.workerProcessManager.addTurnListener(crash)
        } catch (_: Exception) {
        }
        var largeRead: ParcelFileDescriptor? = null
        try {
            var end: WorkerTurnEnd? = null
            var lmkdRejected: Int? = null
            while (true) {
                slot.done = CompletableDeferred()
                try {
                    app.workerProcessManager.addTurnListener(crash)
                } catch (_: Exception) {
                }
                closeQuietly(largeRead)
                largeRead = if (promptLarge || systemLarge) {
                    val promptBytes = if (promptLarge) workerPrompt.toByteArray(Charsets.UTF_8) else ByteArray(0)
                    val systemBytes = if (systemLarge) auditSystem?.toByteArray(Charsets.UTF_8) else null
                    LargePromptFrame.openReadEnd(promptBytes, systemBytes)
                } else {
                    null
                }
                try {
                    val worker = openWorker?.invoke() ?: app.workerProcessManager.awaitWorker(context)
                    callback.workerOwnsPipe = true
                    val pipeSupervisor = KernelPipeSupervisor.create(tokenWriteEnd)
                    supervisor = pipeSupervisor
                    if (org.bindx.runtime.engine.ContextFitPlanner.contextAfterLmkdDeath(nCtx) != null) {
                        pipeSupervisor.holdClientForLoadRetry()
                    }
                    val supervisorScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())
                    pipeSupervisor.start(supervisorScope)
                    app.workerProcessManager.attachTurnPipe(pipeSupervisor.asDaemonWriteEnd())
                    worker.executeInference(
                        workerRequest,
                        pipeSupervisor.workerWriteEnd,
                        largeRead,
                        workerCallback,
                        spec.copy(nCtx = nCtx).toJson(),
                    )
                    handedOff = true
                } catch (e: CancellationException) {
                    callback.workerOwnsPipe = false
                    supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                    supervisor?.close()
                    closeQuietly(tokenWriteEnd)
                    throw e
                } catch (e: Exception) {
                    callback.workerOwnsPipe = false
                    supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                    supervisor?.close()
                    closeQuietly(tokenWriteEnd)
                    val message = e.message ?: "Inference worker dispatch failed"
                    Log.e(tag, "worker dispatch failed: $message", e)
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        prompt = request.prompt,
                        system = auditSystem,
                        response = "[ERROR] $message",
                        promptTokens = (workerPrompt.length / 4).coerceAtLeast(1),
                        completionTokens = 0,
                        route = route,
                        durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L),
                        appliedParamsJson = null,
                        attachmentUri = cachedAttachmentUri,
                    )
                    failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_INTERNAL, message)
                    return
                }
                val turnEnd = try {
                    slot.done.await()
                } catch (e: CancellationException) {
                    try {
                        openWorker?.invoke()?.cancel(request.requestId)
                            ?: app.workerProcessManager.getWorker()?.cancel(request.requestId)
                    } catch (_: Exception) {
                    }
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        prompt = request.prompt,
                        system = auditSystem,
                        response = "[ABORTED: user cancelled]\n\n[ABORTED: user cancelled before the worker finished]",
                        promptTokens = (workerPrompt.length / 4).coerceAtLeast(1),
                        completionTokens = 0,
                        route = "$route [ABORTED: user stop]",
                        durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L),
                        appliedParamsJson = null,
                        attachmentUri = cachedAttachmentUri,
                    )
                    callback.onError(BindXError.ERROR_CANCELLED, "Generation stopped by user")
                    return
                }
                end = turnEnd
                val retryCtx = if (
                    turnEnd is WorkerTurnEnd.Failed &&
                    turnEnd.code == BindXError.ERROR_WORKER_CRASHED
                ) {
                    loadDeathRetryContext(nCtx, supervisor?.bytesTransferred ?: 0L)
                } else {
                    null
                }
                if (retryCtx == null) break
                if (lmkdRejected == null) {
                    val key = ModelTuningPrefs.ctxKey(modelId)
                    lmkdRejected = if (prefs.contains(key)) prefs.getInt(key, nCtx) else nCtx
                }
                val fromCtx = nCtx
                nCtx = retryCtx
                contextCause = "worker died during load at $fromCtx tokens"
                Log.i(tag, "Load died at nCtx=$fromCtx with no tokens; retrying at $nCtx")
                InferenceAckSupport.emitInferenceAckIfNeeded(
                    callback = callback,
                    request = request,
                    selectedModelId = modelId,
                    selectedModelTier = selectedModel.tier,
                    textResolutions = emptyList(),
                    imageResolutions = emptyList(),
                    providedText = TextGenerationParams(
                        temperature = temperature,
                        maxTokens = maxTokens,
                        applyChatTemplate = applyChatTemplate,
                    ),
                    providedImage = null,
                    context = ContextResolution(asked = askedNCtx, provided = nCtx, cause = contextCause),
                )
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.close()
                try {
                    kotlinx.coroutines.withTimeoutOrNull(500) { supervisor?.awaitCompletion() }
                } catch (_: Exception) {
                }
                supervisor = null
                val alive = try {
                    val state = app.workerProcessManager.state()
                    state == org.bindx.runtime.engine.WorkerConnectionState.READY ||
                        state == org.bindx.runtime.engine.WorkerConnectionState.CONNECTING
                } catch (_: Exception) {
                    false
                }
                if (alive) {
                    try {
                        app.workerProcessManager.recycleWorker(forceKill = true)
                    } catch (e: Exception) {
                        Log.w(tag, "worker recycle before context retry failed: ${e.message}")
                    }
                }
            }
            when (val outcome = end) {
                is WorkerTurnEnd.Failed -> {
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        prompt = request.prompt,
                        system = auditSystem,
                        response = "[ERROR] ${outcome.message}",
                        promptTokens = (workerPrompt.length / 4).coerceAtLeast(1),
                        completionTokens = 0,
                        route = route,
                        durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L),
                        appliedParamsJson = null,
                        attachmentUri = cachedAttachmentUri,
                    )
                    callback.onError(outcome.code, outcome.message)
                    app.recycleOnHardwareFault(outcome.code, outcome.message)
                }

                is WorkerTurnEnd.Finished -> {
                    lmkdRejected?.let { rejected ->
                        ModelTuningPrefs.recordLmkdBackoff(prefs, modelId, loaded = nCtx, rejected = rejected)
                    }
                    val bridgeResult = supervisor?.finish() ?: KernelPipeSupervisor.BridgeResult(0L, isCleanEof = true)
                    val audit = outcome.auditJson?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val response = audit?.optString("responseText").orEmpty()
                    val responseBytes = response.toByteArray(Charsets.UTF_8).size.toLong()
                    if (bridgeResult.totalBytes > 0 && responseBytes > 0 && bridgeResult.totalBytes != responseBytes) {
                        Log.w(tag, "Pipe verification: spliced=${bridgeResult.totalBytes} reported=$responseBytes")
                    }
                    val completionTokens = audit?.optInt("completionTokens", outcome.chunksWritten) ?: outcome.chunksWritten
                    val contextTokens = audit?.optInt("contextTokens") ?: 0
                    val prefillMs = audit?.optLong("prefillMs") ?: 0L
                    val loadDurationMs = audit?.optLong("loadDurationMs") ?: 0L
                    val ttftMs = audit?.optLong("ttftMs") ?: 0L
                    val coldLoad = audit?.optBoolean("coldLoad") ?: !isModelCurrent
                    writeAudit(
                        request = request,
                        appInfo = appInfo,
                        prompt = request.prompt,
                        system = auditSystem,
                        response = InferenceAckSupport.formatAuditResponseText(response),
                        promptTokens = outcome.promptTokens,
                        completionTokens = completionTokens,
                        route = route,
                        durationMs = outcome.durationMs,
                        appliedParamsJson = ModelPerfLog.appliedParamsJson(
                            loadDurationMs = loadDurationMs,
                            ttftMs = ttftMs,
                            genDurationMs = outcome.durationMs,
                            coldLoad = coldLoad,
                            splicedBytes = bridgeResult.totalBytes,
                        ),
                        attachmentUri = cachedAttachmentUri,
                    )
                    try {
                        val tokens = (outcome.promptTokens + completionTokens).toLong()
                        if (recordAppTokens != null) {
                            recordAppTokens.invoke(appInfo.packageName, appInfo.certHash, tokens)
                        } else {
                            app.database.authorizedAppDao().recordTokens(appInfo.packageName, appInfo.certHash, tokens)
                        }
                    } catch (e: Exception) {
                        Log.e(tag, "token counter update failed: ${e.message}")
                    }
                    app.lifecycleManager.setModelLoaded(
                        selectedModel.modelId,
                        selectedModel.modality,
                        selectedModel.tier,
                        accelPref,
                        sizeBytes = selectedModel.sizeBytes,
                    )
                    activeJobs.remove(request.requestId)
                    callback.onComplete(
                        finishReason = "STOP",
                        promptTokens = outcome.promptTokens,
                        completionTokens = completionTokens,
                        durationMs = outcome.durationMs,
                        loadMs = loadDurationMs,
                        ttftMs = ttftMs,
                        isColdLoad = coldLoad,
                        contextTokens = contextTokens,
                        prefillMs = prefillMs,
                    )
                }

                null -> Unit
            }
        } finally {
            closeQuietly(largeRead)
            closeQuietly(request.frameMemory)
            try {
                app.workerProcessManager.removeTurnListener(crash)
            } catch (_: Exception) {
            }
            if (handedOff) {
                supervisor?.let { app.workerProcessManager.detachTurnPipe(it.asDaemonWriteEnd()) }
                supervisor?.releaseClientHold()
                supervisor?.close()
                closeQuietly(tokenWriteEnd)
            }
        }
    }

    private suspend fun promptForWorker(request: InferenceRequest): String {
        val sessionId = request.sessionId.orEmpty()
        val replay = request.modality.equals("TEXT_LLM", ignoreCase = true) &&
            request.frameMemory == null &&
            !SessionCache.isOneShot(sessionId)
        if (!replay) return request.prompt
        val rows = replayRows?.invoke(sessionId) ?: loadReplayRows(sessionId)
        val built = SessionCache.promptForWorker(request.prompt, rows)
        if (built != request.prompt) Log.i(tag, "TEST_RT_04_6_REPLAY chars=${built.length}")
        return built
    }

    private suspend fun loadReplayRows(sessionId: String): List<AuditReplayRow> = try {
        app.database.inferenceAuditDao().textTurnsForSession(sessionId).map { row ->
            AuditReplayRow(promptText = row.promptText, responseText = row.responseText)
        }
    } catch (e: Exception) {
        Log.w(tag, "session replay skipped: ${e.message}")
        emptyList()
    }

    private suspend fun writeAudit(
        request: InferenceRequest,
        appInfo: AuthorizedApp,
        prompt: String,
        system: String?,
        response: String,
        promptTokens: Int,
        completionTokens: Int,
        route: String,
        durationMs: Long,
        appliedParamsJson: String?,
        attachmentUri: String? = null,
    ) {
        if (request.silent) return
        val finalPrompt = if (attachmentUri != null && !prompt.contains("![")) {
            if (prompt.isBlank()) "![Attached Image]($attachmentUri)" else "![Attached Image]($attachmentUri)\n\n$prompt"
        } else {
            prompt
        }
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
            promptText = finalPrompt,
            responseText = response,
            systemPrompt = system,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            routeUsed = route,
            durationMs = durationMs,
            appliedParamsJson = appliedParamsJson,
            attachmentUri = attachmentUri,
            parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
            branchId = CanonicalSessionId.storedBranch(request.branchId),
        )
        if (insertAudit != null) {
            insertAudit.invoke(row)
        } else {
            app.database.inferenceAuditDao().insertLog(row)
        }
    }

    private fun failBeforeHandoff(
        callback: PipedCallback,
        tokenWriteEnd: ParcelFileDescriptor?,
        code: Int,
        message: String,
    ) {
        callback.workerOwnsPipe = false
        callback.onError(code, message)
        if (tokenWriteEnd != null) {
            try {
                tokenWriteEnd.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }

    private fun relayChrome(code: Int, model: LocalModelEntity, turnModality: String) {
        val status = when (code) {
            1, 2 -> ModelChromeStatus.LOADING_WEIGHTS
            4 -> ModelChromeStatus.GENERATING
            else -> return
        }
        val parking = ParkingModality.fromHubCode(turnModality) ?: ParkingModality.TEXT
        HubModelChromeBus.emitStatus(
            modality = parking,
            status = status,
            progress = if (code == 4) 0.5f else 0.15f,
            modelId = model.modelId,
            modelName = model.displayName,
        )
    }

    private fun loadAccelerator(
        format: ModelFormat,
        pref: org.bindx.runtime.engine.AccelerationPreference,
    ): org.bindx.runtime.engine.LoadAccelerator = org.bindx.runtime.engine.textLoadAccelerator(format, pref)

    private fun modelFormat(uri: String): ModelFormat = when {
        uri.endsWith(".litertlm", ignoreCase = true) || uri.endsWith(".tflite", ignoreCase = true) ->
            ModelFormat.LITERT_BUNDLE

        uri.endsWith(".bin", ignoreCase = true) || uri.endsWith(".serialized.bin", ignoreCase = true) ->
            ModelFormat.QNN_SERIALIZED_BIN

        else -> ModelFormat.GGUF
    }
}

/** Route heading is the model that ran. Modality stays on the parking icon. */
internal fun routeLabel(modelName: String, badge: String): String = "$modelName ($badge)"

/**
 * A different resident model means the worker still holds that model's GPU and native
 * allocations. Closing the engine in-process does not give those pages back. Killing the
 * process does. The same model keeps the worker.
 */
internal fun killsWorkerOnModelSwap(residentModelId: String?, nextModelId: String): Boolean = !residentModelId.isNullOrBlank() && residentModelId != nextModelId

internal class TurnEndSlot {
    var done: CompletableDeferred<WorkerTurnEnd> = CompletableDeferred()
}

/** Null when any token byte already moved, or when the context is already at the 512 floor. */
internal fun loadDeathRetryContext(nCtx: Int, splicedBytes: Long): Int? {
    if (splicedBytes > 0L) return null
    return org.bindx.runtime.engine.ContextFitPlanner.contextAfterLmkdDeath(nCtx)
}

internal fun crashListener(
    done: CompletableDeferred<WorkerTurnEnd>,
    onIdle: () -> Unit = {},
): WorkerTurnListener {
    val slot = TurnEndSlot()
    slot.done = done
    return crashListener(slot, onIdle)
}

internal fun crashListener(
    slot: TurnEndSlot,
    onIdle: () -> Unit = {},
): WorkerTurnListener = object : WorkerTurnListener {
    override fun onWorkerCrashed(errorCode: Int, message: String) {
        slot.done.complete(WorkerTurnEnd.Failed(errorCode, message))
    }

    override fun onStatusIdle() {
        try {
            onIdle()
        } catch (_: Exception) {
        }
    }
}

internal sealed class WorkerTurnEnd {
    data class Finished(
        val chunksWritten: Int,
        val promptTokens: Int,
        val durationMs: Long,
        val auditJson: String?,
    ) : WorkerTurnEnd()

    data class Failed(val code: Int, val message: String) : WorkerTurnEnd()
}
