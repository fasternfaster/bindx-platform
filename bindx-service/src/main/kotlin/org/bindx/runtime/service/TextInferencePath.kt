package org.bindx.runtime.service

import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.ExecutionMode
import org.bindx.core.GeneratedImage
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.cloud.CloudGatewayBridge
import org.bindx.runtime.common.ContextGrowthDecision
import org.bindx.runtime.common.ContextGrowthPlan
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AuditReplayRow
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.ModelFormat
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.engine.SessionCache
import org.bindx.runtime.engine.WorkerTurnListener
import org.bindx.runtime.engine.worker.WorkerAlivePulse
import org.bindx.runtime.engine.worker.WorkerLoadSpec
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.storage.LiteRtModelCache
import org.bindx.runtime.storage.LiteRtPeakCache
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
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
    private val cloudBridge: CloudGatewayBridge? = null,
    private val waitBeatIntervalMs: Long = WorkerAlivePulse.INTERVAL_MS,
) {
    private val tag = "InferencePipeline"
    private val executionMutex = Mutex()

    /** One coupled speech-out at a time. The text turn does not hold this, so speech can run beside it. */
    private val speechLane = Mutex()
    private val overlapGate = Mutex()
    private var speechOverlaps = 0
    private val overlapWaiters = ArrayList<CompletableDeferred<Unit>>()

    /** Model the worker is already serving. One reference so a speech turn sees both fields together. */
    @Volatile private var overlapResident: OverlapResident? = null

    /** Speech turns waiting for a cold text load to publish [overlapResident], or for the mutex to free. */
    private val openingLock = Any()
    private val speechOpening = ArrayList<CompletableDeferred<Unit>>()

    private data class OverlapResident(val modelId: String, val accelName: String, val nCtx: Int = 0)

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        val isWebApi = selectedModel != null && (selectedModel.isCloud || selectedModel.fileUriString.startsWith("webapi://"))
        if (isWebApi) {
            // The Web API call itself does not stage RAM. The local worker for this text modality
            // is released first, including when the caller did not come through InferencePipeline.
            releaseLocalTextWorkerIfNeeded(
                app = app,
                modality = request.modality,
                executionMode = request.executionMode,
                nextModelId = selectedModel!!.modelId,
                nextIsWebApi = true,
                thisTurnCounted = true,
                clearTtsWarm = { ttsWarm.modelId = null },
            )
            executeWebApi(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
            return
        }
        val trackInflight = selectedModel != null &&
            !usesSpeechLane(request, selectedModel) &&
            isTextModality(request.modality)
        if (trackInflight) {
            try {
                app.lifecycleManager.inflightTextModelId = selectedModel!!.modelId
            } catch (_: Exception) {
            }
        }
        try {
            executeLocal(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
        } finally {
            // A cancel leaves the id so the pipeline can release this load's worker.
            // The release clears it. A finished load drops it here.
            if (trackInflight && coroutineContext.isActive) {
                try {
                    if (app.lifecycleManager.inflightTextModelId == selectedModel!!.modelId) {
                        app.lifecycleManager.inflightTextModelId = null
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private suspend fun executeLocal(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        // The text turn holds [executionMutex] until the worker returns. A llama TTS request
        // that takes that lock waits out the whole reply. Resident speech skips it. A cold
        // load publishes the model on the first token; until then speech waits and retries
        // instead of blocking on the mutex.
        try {
            app.workerResidency.clearWebApi()
        } catch (_: Exception) {}
        if (usesSpeechLane(request, selectedModel)) {
            runCoupledSpeech(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
            return
        }
        runExclusive(callback, request, selectedModel, startTime) {
            executeInternal(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
        }
    }

    private suspend fun executeWebApi(
        request: InferenceRequest,
        selectedModel: LocalModelEntity,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        val modelId = selectedModel.modelId
        val modality = request.modality.ifBlank { Modality.TEXT_LLM }
        val provider = selectedModel.providerName.ifBlank { "API" }
        val route = "☁️ $provider (${selectedModel.displayName})"

        // The Web API call is a no-op. A resident local text worker was released before this.
        if (request.executionMode == ExecutionMode.PRELOAD) {
            Log.i(tag, "WEB_API_PRELOAD requestId=${request.requestId} model=$modelId modality=$modality")
            try {
                app.workerResidency.markWebApi(modelId, modality)
            } catch (_: Exception) {}
            if (
                selectedModel.canThink == null &&
                (selectedModel.apiProtocol.equals("OPENAI_CHAT", ignoreCase = true) ||
                    selectedModel.apiProtocol.equals("OPENAI_RESPONSES", ignoreCase = true))
            ) {
                val bridge = cloudBridge ?: app.cloudGatewayBridge
                runCatching {
                    app.appScope.launch(Dispatchers.IO) {
                        val noopCallback = object : IInferenceCallback.Stub() {
                            override fun onRoutingDecided(r: String?) {}
                            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
                            override fun onPrefill(promptTokens: Int, elapsedMs: Long) {}
                            override fun onComplete(stats: InferenceStats) {}
                            override fun onError(errorCode: Int, errorMessage: String?) {}
                            override fun onConsentRequired(consentIntent: android.content.Intent) {}
                            override fun onParamsAcknowledged(ack: InferenceAck?) {}
                            override fun onDiffusionProgress(progress: DiffusionProgress?) {}
                            override fun onDiffusionPreview(preview: DiffusionPreview?) {}
                            override fun onImageGenerated(image: GeneratedImage?) {}
                            override fun onContextTokens(count: Int) {}
                            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
                            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
                        }
                        runCatching { bridge.loadModel(request.requestId, modelId, modality, null, noopCallback)?.close() }
                    }
                }
            }
            val detail = InferenceStatusDetail.encode(
                modality = modality,
                modelId = modelId,
                swapFrom = "",
                swapTo = "",
            )
            callback.status?.onTerminal() ?: callback.onStatusUpdate(InferenceStatus.IDLE, detail, 0L)
            callback.onComplete("STOP", 0, 0, 0L)
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }

        try {
            app.workerResidency.markWebApi(modelId, modality)
        } catch (_: Exception) {}

        // Modality capability validation (AST-05.10.2: honest default, fail-fast on unverified modality)
        if (request.frameMemories.isNotEmpty()) {
            val supportsVision = selectedModel.modality.equals("VISION", ignoreCase = true) ||
                selectedModel.modalitiesCsv.split(',', ';', '|').any {
                    val tag = it.trim().removeSuffix("?").uppercase(java.util.Locale.US)
                    tag == "IMAGE" || tag == "VISION"
                }
            if (!supportsVision) {
                val errorMsg = "Model \"${selectedModel.displayName}\" does not support vision/image input."
                callback.onError(BindXError.ERROR_BAD_REQUEST, errorMsg)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                return
            }
        }
        if (request.audioMemories.isNotEmpty()) {
            val supportsAudio = selectedModel.modality.equals(Modality.STT, ignoreCase = true) ||
                SpeechInGate.hears(selectedModel.modalitiesCsv)
            if (!supportsAudio) {
                val errorMsg = "Model \"${selectedModel.displayName}\" does not support audio input."
                callback.onError(BindXError.ERROR_BAD_REQUEST, errorMsg)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                return
            }
        }

        val prefs = tuningPrefs?.invoke() ?: ModelTuningPrefs.prefs(context)
        val resolvedPrompt = ConfigResolver.resolveForRequest(
            request = request,
            model = selectedModel,
            prefs = prefs,
            skipOverride = request.silent && request.audioMemories.isNotEmpty(),
            context = context,
        )
        val effectiveReq = resolvedPrompt.request

        // Structured multi-turn replay from Room audit history (SEC-04.9)
        val effectivePrompt = if (
            effectiveReq.chatMessagesJson != InferenceRequest.CHAT_MESSAGES_IN_PROMPT &&
            !effectiveReq.historyInPrompt &&
            !SessionCache.isOneShot(effectiveReq.sessionId.orEmpty())
        ) {
            val rows = replayRows?.invoke(effectiveReq.sessionId.orEmpty()) ?: loadReplayRows(effectiveReq.sessionId.orEmpty())
            SessionCache.promptForWorker(effectiveReq.prompt, rows)
        } else {
            effectiveReq.prompt
        }

        val askedText = request.textParams
        val resolvedMax = ModelTuningPrefs.resolveMaxTokens(prefs, modelId, askedText?.maxTokens)
        val resolvedTemp = ModelTuningPrefs.resolveTemperature(prefs, modelId, askedText?.temperature, selectedModel.defaultTemperature)
        val maxTokens = resolvedMax.value
        val temperature = resolvedTemp.value
        val applyChatTemplate = askedText?.applyChatTemplate ?: true
        val topK = ModelTuningPrefs.resolveTopK(prefs, modelId, selectedModel.defaultTopK, askedText?.topK)
        val topP = ModelTuningPrefs.resolveTopP(prefs, modelId, askedText?.topP)
        val askedThought = request.maxThoughtTokens ?: askedText?.maxThoughtTokens
        val modelDefaultNCtx = if (selectedModel.contextWindow >= 512) selectedModel.contextWindow else ModelTuningPrefs.DEFAULT_N_CTX
        val nCtx = ModelTuningPrefs.resolveNCtx(prefs, modelId, modelDefaultNCtx)
        val canThink = org.bindx.runtime.storage.localModelCanThink(context, selectedModel)
        val askedThoughtTier = request.textParams?.thoughtTier?.lowercase()
        val rawResolvedThought = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, modelId, askedThought, nCtx, requestThoughtTier = askedThoughtTier)
        val resolvedThought = if (canThink == false) {
            rawResolvedThought.copy(value = 0, important = false)
        } else {
            rawResolvedThought
        }
        val isThoughtAppOverride = canThink != false && !resolvedThought.important && (askedThoughtTier != null || askedThought != null)
        val appliedThoughtTier = if (canThink == false) {
            "off"
        } else if (askedThoughtTier != null && !resolvedThought.important) {
            askedThoughtTier
        } else {
            ModelTuningPrefs.loadThinkingChoice(prefs, modelId).tier.stored()
        }
        val maxThoughtTokens = if (canThink == false) {
            0
        } else {
            SpeechInGate.transcriptionThoughtTokens(
                silent = request.silent,
                clipCount = request.audioMemories.size,
                resolved = resolvedThought.value,
            )
        }
        val effectiveThoughtTier = if (maxThoughtTokens == 0) "off" else appliedThoughtTier

        val resolvedTextParams = TextGenerationParams(
            temperature = temperature,
            maxTokens = maxTokens,
            applyChatTemplate = applyChatTemplate,
            maxThoughtTokens = maxThoughtTokens,
            thoughtTier = effectiveThoughtTier,
            topK = topK,
            topP = topP,
            mixedAudio = askedText?.mixedAudio,
            mixedVoice = askedText?.mixedVoice,
        )

        val contextResolution = ContextResolution(asked = nCtx, provided = nCtx, cause = "")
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
            providedText = resolvedTextParams,
            providedImage = null,
            context = contextResolution,
            systemPrompt = resolvedPrompt.resolution,
        )

        val webApiRequest = effectiveReq.copy(
            preferredModelId = org.bindx.runtime.common.WebApiModelIds.providerModelId(modelId),
            prompt = effectivePrompt,
            textParams = resolvedTextParams,
            maxThoughtTokens = maxThoughtTokens,
        )

        callback.onRoutingDecided(route)

        // Web API status sequence: Skip LOADING_WEIGHTS (1) and COMPILING_SHADERS (2).
        // Emit WARMING_UP (3) while waiting for HTTP TTFT.
        val statusDetail = InferenceStatusDetail.encode(
            modality = modality,
            modelId = modelId,
            swapFrom = "",
            swapTo = "",
        )
        callback.status?.onWarmup(modality, modelId)
            ?: callback.onStatusUpdate(InferenceStatus.WARMING_UP, statusDetail, 0L)

        // Prompt eval can sit with no token for longer than Spoke's 35s silence window.
        // Code 5 is the beat that window already treats as alive, including while this call is open.
        val alive = waitAlivePulse(callback, request, selectedModel, startTime)
        try {
            val bridge = cloudBridge ?: app.cloudGatewayBridge
            var receivedFirstToken = false
            var promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
            var streamedTokens = 0
            var completionTokensFromStats = 0
            var contextTokens = 0
            var ttftMs = 0L
            var finishReason = "STOP"
            val responseBuilder = StringBuilder()
            val bridgeCompletionSlot = CompletableDeferred<InferenceStats?>()

            val bridgeCallback = object : IInferenceCallback.Stub() {
                override fun onRoutingDecided(r: String?) {}

                override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                    val detail = detailMessage ?: statusDetail
                    callback.status?.forward(statusCode, detail, elapsedMillis)
                        ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
                }

                override fun onPrefill(prefillPromptTokens: Int, prefillElapsedMs: Long) {
                    if (prefillPromptTokens > 0) promptTokens = prefillPromptTokens
                    ttftMs = prefillElapsedMs
                    callback.onPrefill(promptTokens, prefillElapsedMs)
                }

                override fun onComplete(stats: InferenceStats) {
                    finishReason = stats.finishReason
                    if (stats.promptTokens > 0) promptTokens = stats.promptTokens
                    if (stats.completionTokens > 0) completionTokensFromStats = stats.completionTokens
                    if (stats.contextTokens > 0) contextTokens = stats.contextTokens
                    if (stats.ttftMs > 0L) ttftMs = stats.ttftMs
                    bridgeCompletionSlot.complete(stats)
                }

                override fun onError(errorCode: Int, errorMessage: String?) {
                    bridgeCompletionSlot.complete(null)
                    callback.onError(errorCode, errorMessage ?: "Cloud inference error")
                    app.appScope.launch(Dispatchers.IO) {
                        app.invalidateModelIndex()
                        app.syncIndexedModels(force = true)
                    }
                }

                override fun onConsentRequired(consentIntent: android.content.Intent) {}
                override fun onParamsAcknowledged(ack: InferenceAck?) {}
                override fun onDiffusionProgress(progress: DiffusionProgress?) {
                    if (progress != null) callback.onDiffusionProgress(progress)
                }
                override fun onDiffusionPreview(preview: DiffusionPreview?) {
                    if (preview != null) callback.onDiffusionPreview(preview)
                }
                override fun onImageGenerated(image: GeneratedImage?) {
                    if (image != null) callback.onImageGenerated(image)
                }
                override fun onContextTokens(count: Int) {
                    if (count > 0) contextTokens = count
                    callback.onContextTokens(count)
                }
                override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {
                    callback.onAudioChunk(pcm, sampleRate)
                }

                override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
            }

            val readPipe = try {
                bridge.streamInference(webApiRequest, bridgeCallback)
            } catch (e: Exception) {
                Log.e(tag, "Failed to streamInference across cloud bridge: ${e.message}", e)
                null
            }

            if (readPipe == null) {
                callback.onError(BindXError.ERROR_INTERNAL, "Cloud gateway service unavailable.")
                app.appScope.launch(Dispatchers.IO) {
                    if (app.applyCloudFetchResult(bridge.fetchCloudModelsResult())) {
                        app.invalidateModelIndex()
                        app.notifySpokesCloudModelsChanged()
                    }
                }
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                return
            }

            var attachmentUris: List<String> = emptyList()
            try {
                if (request.writesInspectorRow() && request.frameMemories.isNotEmpty()) {
                    try {
                        attachmentUris = org.bindx.runtime.privacy.AuditRetention.persistAttachedFrames(context, request.requestId, request.frameMemories)
                    } catch (e: Exception) {
                        Log.w(tag, "Failed to persist attached frames for Web API audit: ${e.message}")
                    }
                }
                withContext(Dispatchers.IO) {
                    val input = TokenPipeHelper.openInputStream(readPipe)
                    val bis = if (input is java.io.BufferedInputStream) input else java.io.BufferedInputStream(input)
                    bis.mark(5)
                    val b0 = bis.read()
                    var isFramed = false
                    if (b0 != -1) {
                        val b1 = bis.read()
                        bis.read()
                        bis.read()
                        val tag = bis.read()
                        bis.reset()
                        if (b0 == 0 && b1 == 0 && tag in 1..4) {
                            isFramed = true
                        }
                    }

                    if (isFramed) {
                        while (isActive) {
                            val frame = try {
                                TokenPipeHelper.readNextFrame(bis)
                            } catch (_: Exception) {
                                break
                            } ?: break

                            when (frame) {
                                is TokenFrame.Chunk -> {
                                    if (!receivedFirstToken) {
                                        receivedFirstToken = true
                                        if (ttftMs == 0L) {
                                            ttftMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                        }
                                        callback.onPrefill(promptTokens, ttftMs)
                                        callback.status?.onFirstOutput(modality, modelId)
                                            ?: callback.onStatusUpdate(
                                                InferenceStatus.GENERATING,
                                                statusDetail,
                                                ttftMs,
                                            )
                                    }
                                    streamedTokens++
                                    responseBuilder.append(frame.text)
                                    callback.onToken(frame.text)
                                }

                                is TokenFrame.Complete -> {
                                    if (frame.promptTokens > 0) promptTokens = frame.promptTokens
                                    if (frame.completionTokens > 0) completionTokensFromStats = frame.completionTokens
                                    finishReason = frame.finishReason
                                }

                                is TokenFrame.Error -> {
                                    if (frame.errorCode == 400) {
                                        val supported = org.bindx.runtime.common.ReasoningEffortSupport
                                            .parseSupportedLevelsFromError(frame.errorMessage)
                                        if (!supported.isNullOrEmpty()) {
                                            org.bindx.runtime.cloud.CloudGatewayBridge.recordSupportedReasoningEfforts(modelId, supported)
                                            ModelTuningPrefs.reconcileSupportedReasoningEfforts(prefs, modelId, supported)
                                        }
                                    }
                                    callback.onError(frame.errorCode, frame.errorMessage)
                                    return@withContext
                                }

                                is TokenFrame.Flush -> {}
                            }
                        }
                    } else {
                        val reader = java.io.InputStreamReader(bis, Charsets.UTF_8)
                        val buf = CharArray(4096)
                        while (isActive) {
                            val read = reader.read(buf)
                            if (read == -1) break
                            val text = String(buf, 0, read)
                            if (!receivedFirstToken) {
                                receivedFirstToken = true
                                if (ttftMs == 0L) {
                                    ttftMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                }
                                callback.onPrefill(promptTokens, ttftMs)
                                callback.status?.onFirstOutput(modality, modelId)
                                    ?: callback.onStatusUpdate(
                                        InferenceStatus.GENERATING,
                                        statusDetail,
                                        ttftMs,
                                    )
                            }
                            streamedTokens++
                            responseBuilder.append(text)
                            callback.onToken(text)
                        }
                    }
                }
            } finally {
                TokenPipeHelper.closePipe(readPipe)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            }

            val bridgeStats = try {
                kotlinx.coroutines.withTimeoutOrNull(2000) {
                    bridgeCompletionSlot.await()
                }
            } catch (_: Exception) {
                null
            }

            val totalTokens = if (completionTokensFromStats > 0) completionTokensFromStats else streamedTokens
            val durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
            val reported = webApiReportedTurn(
                bridge = bridgeStats,
                promptTokens = promptTokens,
                completionTokens = totalTokens,
                daemonDurationMs = durationMs,
                daemonTtftMs = ttftMs,
            )
            val generationMs = reported.generationMs
            val reportedContext = bridgeStats?.contextTokens?.takeIf { it > 0 } ?: contextTokens
            val toolCallsJson = bridgeStats?.toolCallsJson.orEmpty()
            val reportedFinish = if (toolCallsJson.isNotBlank()) {
                org.bindx.runtime.engine.EngineTurnCounts.FINISH_TOOL_CALL
            } else {
                finishReason
            }
            Log.i(
                tag,
                "CONTEXT_TURN_DAEMON source=webapi contextTokens=$reportedContext nCtx=$nCtx " +
                    "promptTokens=${reported.promptTokens} completionTokens=${reported.completionTokens} " +
                    "prefillMs=${reported.prefillMs} generationMs=$generationMs loadMs=${reported.loadMs} " +
                    "apiTimings=${reported.apiTimings} modality=$modality model=$modelId " +
                    "requestId=${request.requestId}",
            )
            callback.status?.onTerminal()
            callback.onComplete(
                finishReason = reportedFinish,
                promptTokens = reported.promptTokens,
                completionTokens = reported.completionTokens,
                durationMs = durationMs,
                loadMs = reported.loadMs,
                ttftMs = ttftMs,
                prefillMs = reported.prefillMs,
                generationMs = generationMs,
                contextTokens = reportedContext,
                toolCallsJson = toolCallsJson,
                apiTimings = reported.apiTimings,
                loadedContextTokens = nCtx,
                contextGrew = false,
            )

            // Hub Room audit logging parity (SEC-04.9, SEC-04.10)
            if (org.bindx.runtime.cloud.CloudGatewayBridge.supportedReasoningEffortsFor(modelId).isEmpty()) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    runCatching { bridge.fetchCloudModels() }
                }
            }
            if (request.writesInspectorRow()) {
                try {
                    val finalPrompt = org.bindx.runtime.privacy.AuditRetention.promptWithAttachments(request.prompt, attachmentUris)
                    val canonicalSessionId = CanonicalSessionId.canonicalize(
                        callingUid = android.os.Binder.getCallingUid(),
                        packageName = appInfo.packageName,
                        clientSessionId = request.sessionId,
                    )
                    val appliedParams = ModelPerfLog.appliedParamsJson(
                        loadDurationMs = reported.loadMs,
                        ttftMs = ttftMs,
                        genDurationMs = generationMs,
                        coldLoad = false,
                        finishReason = finishReason,
                        thoughtTier = effectiveThoughtTier,
                        thoughtBudget = maxThoughtTokens,
                        thoughtAppOverride = isThoughtAppOverride,
                        apiTimings = reported.apiTimings,
                        prefillMs = reported.prefillMs,
                        decodeMs = generationMs,
                        contextTokens = reportedContext,
                        contextCapacity = nCtx,
                    )
                    val auditLog = InferenceAuditLog(
                        requestId = request.requestId,
                        sessionId = canonicalSessionId,
                        packageName = appInfo.packageName,
                        appName = appInfo.appName,
                        modality = modality,
                        promptText = finalPrompt,
                        responseText = responseBuilder.toString(),
                        systemPrompt = effectiveReq.systemPrompt,
                        promptTokens = reported.promptTokens,
                        completionTokens = reported.completionTokens,
                        routeUsed = route,
                        durationMs = reported.auditDurationMs,
                        timestamp = startTime,
                        appliedParamsJson = appliedParams,
                        attachmentUri = attachmentUris.firstOrNull(),
                        parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
                        branchId = CanonicalSessionId.storedBranch(request.branchId),
                        toolsJson = effectiveReq.toolsJson?.takeIf { it.isNotBlank() },
                    )
                    AuditCapture.commit(app, auditLog, insertAudit)
                    recordAppTokens?.invoke(appInfo.packageName, modality, reported.completionTokens.toLong())
                } catch (e: Exception) {
                    Log.w(tag, "Failed to write audit log for Web API turn: ${e.message}")
                }
            }
        } finally {
            alive.close()
        }
    }

    private suspend fun runCoupledSpeech(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        var loggedWait = false
        while (true) {
            when (coupledSpeechAdmit(residentSpeechOverlap(request, selectedModel), executionMutex.isLocked)) {
                CoupledSpeechAdmit.OVERLAP -> if (runSpeechOverlap(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)) return

                CoupledSpeechAdmit.EXCLUSIVE -> {
                    // tryLock, not lock: a cold text turn can take the mutex between the check and
                    // the acquire, and a blocking lock would then wait until that reply returns.
                    if (executionMutex.tryLock()) {
                        try {
                            awaitNoSpeechOverlap()
                            speechLane.withLock {
                                executeInternal(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
                            }
                        } finally {
                            executionMutex.unlock()
                            signalSpeechOpening()
                        }
                        return
                    }
                    awaitSpeechOpening(request, selectedModel)
                }

                CoupledSpeechAdmit.WAIT -> {
                    if (!loggedWait) {
                        loggedWait = true
                        Log.i(
                            tag,
                            "LFM3_TURN daemon speech waits for resident text model=${selectedModel?.modelId} requestId=${request.requestId}",
                        )
                    }
                    awaitSpeechOpening(request, selectedModel)
                }
            }
        }
    }

    private suspend fun runSpeechOverlap(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ): Boolean {
        if (!beginSpeechOverlap(request, selectedModel)) return false
        var ran = false
        try {
            Log.i(
                tag,
                "LFM3_TURN daemon speech overlaps resident text model=${selectedModel?.modelId} requestId=${request.requestId}",
            )
            speechLane.withLock {
                if (residentSpeechOverlap(request, selectedModel)) {
                    executeInternal(request, selectedModel, appInfo, callback, startTime, tokenWriteEnd)
                    ran = true
                }
            }
        } finally {
            endSpeechOverlap()
        }
        return ran
    }

    /**
     * Text turns take the mutex and hold it. Releasing it wakes a speech turn that was waiting.
     * A cold load holds the mutex for longer than Spoke's 35s silence window. Code 5 on this
     * turn keeps that window from cancelling a request that is only waiting for the engine.
     */
    private suspend fun runExclusive(
        callback: PipedCallback,
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        startTime: Long,
        block: suspend () -> Unit,
    ) {
        val pulse = waitAlivePulse(callback, request, selectedModel, startTime)
        var held = false
        try {
            executionMutex.lock()
            held = true
            awaitNoSpeechOverlap()
            pulse.close()
            block()
        } finally {
            pulse.close()
            if (held) {
                executionMutex.unlock()
                signalSpeechOpening()
            }
        }
    }

    private fun waitAlivePulse(
        callback: PipedCallback,
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        startTime: Long,
    ): WorkerAlivePulse {
        val detail = InferenceStatusDetail.encode(
            modality = request.modality.ifBlank { Modality.TEXT_LLM },
            modelId = selectedModel?.modelId.orEmpty(),
            swapFrom = "",
            swapTo = "",
        )
        return WorkerAlivePulse(
            startedAtMs = startTime,
            intervalMs = waitBeatIntervalMs,
            onBeat = { elapsed ->
                callback.status?.forward(InferenceStatus.WORKER_ALIVE, detail, elapsed)
                    ?: callback.onStatusUpdate(InferenceStatus.WORKER_ALIVE, detail, elapsed)
            },
        ).also { it.start() }
    }

    private fun signalSpeechOpening() {
        val waiters = synchronized(openingLock) {
            val copy = speechOpening.toList()
            speechOpening.clear()
            copy
        }
        waiters.forEach { it.complete(Unit) }
    }

    private suspend fun awaitSpeechOpening(request: InferenceRequest, selectedModel: LocalModelEntity?) {
        while (true) {
            val waiter = synchronized(openingLock) {
                val admit = coupledSpeechAdmit(residentSpeechOverlap(request, selectedModel), executionMutex.isLocked)
                if (admit != CoupledSpeechAdmit.WAIT) {
                    null
                } else {
                    CompletableDeferred<Unit>().also { speechOpening.add(it) }
                }
            } ?: return
            waiter.await()
        }
    }

    private suspend fun beginSpeechOverlap(request: InferenceRequest, selectedModel: LocalModelEntity?): Boolean = overlapGate.withLock {
        if (!residentSpeechOverlap(request, selectedModel) || !executionMutex.isLocked) {
            false
        } else {
            speechOverlaps++
            true
        }
    }

    private suspend fun endSpeechOverlap() {
        val waiters = overlapGate.withLock {
            speechOverlaps = (speechOverlaps - 1).coerceAtLeast(0)
            if (speechOverlaps == 0) {
                val copy = overlapWaiters.toList()
                overlapWaiters.clear()
                copy
            } else {
                emptyList()
            }
        }
        waiters.forEach { it.complete(Unit) }
    }

    /** A new exclusive turn must not call the worker while coupled speech is still inside it. */
    private suspend fun awaitNoSpeechOverlap() {
        while (true) {
            val waiter = overlapGate.withLock {
                if (speechOverlaps == 0) {
                    null
                } else {
                    CompletableDeferred<Unit>().also { overlapWaiters.add(it) }
                }
            } ?: return
            waiter.await()
        }
    }

    private fun residentSpeechOverlap(request: InferenceRequest, selectedModel: LocalModelEntity?): Boolean {
        val resident = overlapResident ?: return false
        if (selectedModel == null) return false
        return overlapsResidentLlamaSpeech(
            requestModality = request.modality,
            speaksThroughLlama = SpeechOutGate.speaksThroughLlama(selectedModel),
            modelId = selectedModel.modelId,
            accelName = accelerationName(request, selectedModel),
            residentModelId = resident.modelId,
            residentAccelName = resident.accelName,
        )
    }

    private fun usesSpeechLane(request: InferenceRequest, selectedModel: LocalModelEntity?): Boolean = selectedModel != null &&
        request.modality.equals(org.bindx.core.Modality.TTS, ignoreCase = true) &&
        SpeechOutGate.speaksThroughLlama(selectedModel)

    /** Same accel the text turn stores, so speech overlaps only when it would not reload. */
    private fun accelerationName(request: InferenceRequest, selectedModel: LocalModelEntity): String {
        val format = org.bindx.runtime.ui.models.detectModelFormat(selectedModel.fileUriString, selectedModel.modality)
        val ggufGpu = format.equals("GGUF", ignoreCase = true) && org.bindx.runtime.engine.LlamaGpuSupport.isAvailable()
        val prefs = tuningPrefs?.invoke() ?: ModelTuningPrefs.prefs(context)
        val accel = request.acceleration?.let { org.bindx.runtime.engine.AccelerationProfile.preferenceOf(it) }
            ?: ModelTuningPrefs.resolveAccelerationPreference(prefs, selectedModel.modelId, format, ggufGpu)
        return accel.name
    }

    /**
     * Paired Gemma 4 MTP draft, or null when this GGUF has no draft or the tuning switch leaves it off.
     * An unset switch is off for GPU and on for CPU or Auto.
     */
    private fun pairedDraftUri(
        prefs: SharedPreferences,
        selectedModel: LocalModelEntity,
        format: ModelFormat,
        accelPref: org.bindx.runtime.engine.AccelerationPreference,
    ): String? {
        if (format != ModelFormat.GGUF) return null
        val paired = selectedModel.pairedDraftModelUriString?.takeIf { it.isNotBlank() } ?: return null
        if (ModelTuningPrefs.resolveMtpDraft(prefs, selectedModel.modelId, accelPref, paired)) return paired
        Log.i(tag, "TEST_ENG_01_6_DRAFT skipped model=${selectedModel.modelId} accel=${accelPref.name}")
        return null
    }

    private suspend fun executeInternal(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        tokenWriteEnd: ParcelFileDescriptor?,
    ) {
        if (selectedModel == null) {
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_NOT_FOUND, "No installed text model is selected.")
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }
        if (tokenWriteEnd == null) {
            callback.onError(BindXError.ERROR_INTERNAL, "Token pipe was not created for this turn.")
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }
        SpeechInGate.modelProblem(
            clipCount = request.audioMemories.size,
            modelName = selectedModel.displayName,
            modelModality = selectedModel.modality,
            modalitiesCsv = selectedModel.modalitiesCsv,
        )?.let { problem ->
            Log.w(tag, "TEST_GEMMA_SPEECH_IN_REJECT requestId=${request.requestId} model=${selectedModel.modelId} $problem")
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_BAD_REQUEST, problem)
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }
        VideoInGate.modelProblem(
            framesAreVideo = request.framesAreVideo,
            frameCount = request.frameMemories.size,
            silent = request.silent,
            modelName = selectedModel.displayName,
            modalitiesCsv = selectedModel.modalitiesCsv,
        )?.let { problem ->
            Log.w(tag, "TEST_LFM3_VIDEO_REJECT requestId=${request.requestId} model=${selectedModel.modelId} $problem")
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_BAD_REQUEST, problem)
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }
        val modelFormat = org.bindx.runtime.ui.models.detectModelFormat(selectedModel.fileUriString, selectedModel.modality)
        val ggufGpu = modelFormat.equals("GGUF", ignoreCase = true) && org.bindx.runtime.engine.LlamaGpuSupport.isAvailable()
        val requestedAccel = request.acceleration
        if (requestedAccel != null) {
            org.bindx.runtime.engine.AccelerationProfile.problem(
                profile = requestedAccel,
                modelName = selectedModel.displayName,
                format = modelFormat,
                qnnBin = modelFormat(selectedModel.fileUriString) == ModelFormat.QNN_SERIALIZED_BIN,
                ggufGpuAvailable = ggufGpu,
            )?.let { problem ->
                Log.w(tag, "ACCEL_PROFILE_REJECT requestId=${request.requestId} model=${selectedModel.modelId} $problem")
                failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_BAD_REQUEST, problem)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                return
            }
        }
        val prefs = tuningPrefs?.invoke() ?: ModelTuningPrefs.prefs(context)
        // Test hooks record every row. Production skips Inspector copies when this app is not monitored.
        val captureForInspector = insertAudit != null || AuditCapture.allows(context, appInfo.packageName)
        val cachedAttachmentUris = if (captureForInspector) {
            org.bindx.runtime.privacy.AuditRetention.persistAttachedFrames(
                context,
                request.requestId,
                request.frameMemories,
            )
        } else {
            emptyList()
        }
        // A silent turn writes no audit row, so its clips are not retained (the app records the STT transcription).
        val speechInAudit = if (request.silent || !captureForInspector) {
            null
        } else {
            org.bindx.runtime.privacy.AuditRetention.retainSpeechInForAudit(
                context,
                request.requestId,
                request.audioMemories,
            )
        }
        if (request.audioMemories.isNotEmpty()) {
            Log.i(
                tag,
                "TEST_GEMMA_SPEECH_IN_DAEMON requestId=${request.requestId} clips=${request.audioMemories.size} " +
                    "model=${selectedModel.modelId} retained=${speechInAudit?.audio != null}",
            )
        }
        // A request profile overrides the Hub setting for this turn only (checked above, never clamped).
        val accelPref = requestedAccel?.let { org.bindx.runtime.engine.AccelerationProfile.preferenceOf(it) }
            ?: ModelTuningPrefs.resolveAccelerationPreference(prefs, selectedModel.modelId, modelFormat, ggufGpu)
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId
        val modelId = selectedModel.modelId
        val format = modelFormat(selectedModel)
        val isCoupledSpeech = usesSpeechLane(request, selectedModel)
        val skipSystemOverride = isCoupledSpeech ||
            request.executionMode == ExecutionMode.PRELOAD ||
            (request.silent && request.audioMemories.isNotEmpty())
        val resolvedPrompt = ConfigResolver.resolveForRequest(
            request = request,
            model = selectedModel,
            prefs = prefs,
            skipOverride = skipSystemOverride,
            context = context,
        )
        val effectiveReq = resolvedPrompt.request
        val askedText = request.textParams
        val resolvedMax = ModelTuningPrefs.resolveMaxTokens(prefs, modelId, askedText?.maxTokens)
        val resolvedTemp = ModelTuningPrefs.resolveTemperature(prefs, modelId, askedText?.temperature, selectedModel.defaultTemperature)
        val maxTokens = resolvedMax.value
        val temperature = resolvedTemp.value
        val applyChatTemplate = askedText?.applyChatTemplate ?: true
        val topK = ModelTuningPrefs.resolveTopK(prefs, modelId, selectedModel.defaultTopK, askedText?.topK)
        val topP = ModelTuningPrefs.resolveTopP(prefs, modelId, askedText?.topP)
        val askedThought = request.maxThoughtTokens ?: askedText?.maxThoughtTokens
        // Room stores the client turn. The worker receives the replayed transcript.
        val workerPrompt = promptForWorker(effectiveReq)
        val auditSystem = effectiveReq.systemPrompt
        val sameModelLoaded = app.lifecycleManager.loadedModelId == selectedModel.modelId &&
            app.lifecycleManager.loadedAccelerationPreference == accelPref &&
            app.lifecycleManager.isModelLoaded.get()
        val rawLoadedNCtx = if (sameModelLoaded) app.lifecycleManager.loadedNCtx else 0
        // Speech reads this snapshot instead of the lifecycle fields. A matching snapshot means the
        // text turn already found the model resident, so this speech turn must not plan a load.
        val snapshot = overlapResident
        val snapshotCurrent = snapshot != null &&
            snapshot.modelId == selectedModel.modelId &&
            snapshot.accelName == accelPref.name &&
            isCoupledSpeech

        val modelDefaultNCtx = ModelTuningPrefs.modelDefaultNCtx(selectedModel.contextWindow, selectedModel.hasSidecar)
        val ceilingNCtx = ModelTuningPrefs.resolveNCtx(prefs, modelId, modelDefaultNCtx)
        val growEnabled = !isCoupledSpeech && ModelTuningPrefs.resolveGrowContext(prefs, modelId)
        val growthDecision = when {
            isCoupledSpeech -> {
                val residentWindow = if (rawLoadedNCtx > 0) rawLoadedNCtx else (snapshot?.nCtx ?: 0)
                ContextGrowthDecision(
                    targetWindow = if (residentWindow > 0) residentWindow else ceilingNCtx,
                    grew = false,
                )
            }

            !growEnabled -> ContextGrowthDecision(targetWindow = ceilingNCtx, grew = false)

            request.executionMode == ExecutionMode.PRELOAD && rawLoadedNCtx > 0 ->
                ContextGrowthDecision(targetWindow = rawLoadedNCtx, grew = false)

            request.executionMode == ExecutionMode.PRELOAD ->
                ContextGrowthPlan.resolve(
                    ceiling = ceilingNCtx,
                    maxAnswerTokens = maxTokens,
                    promptTokens = 0,
                    currentLoadedWindow = 0,
                    growEnabled = true,
                )

            else -> {
                val promptTokens = measureOrEstimatePromptTokens(
                    format = format,
                    residentWindow = rawLoadedNCtx,
                    systemPrompt = auditSystem.orEmpty(),
                    prompt = workerPrompt,
                    chatMessagesJson = effectiveReq.chatMessagesJson.orEmpty(),
                    toolsJson = effectiveReq.toolsJson.orEmpty(),
                    frameCount = request.frameMemories.size,
                    audioMemories = request.audioMemories,
                )
                ContextGrowthPlan.resolve(
                    ceiling = ceilingNCtx,
                    maxAnswerTokens = maxTokens,
                    promptTokens = promptTokens,
                    currentLoadedWindow = rawLoadedNCtx,
                    growEnabled = true,
                )
            }
        }
        val askedNCtx = growthDecision.targetWindow
        val contextGrew = growthDecision.grew

        val lifecycleCurrent = sameModelLoaded &&
            (rawLoadedNCtx == askedNCtx || (!growEnabled && rawLoadedNCtx <= 0))
        val isModelCurrent = lifecycleCurrent || snapshotCurrent
        // A warm model is visible before the next token. A cold load stays unpublished until the
        // worker reports GENERATING, which is the first moment the resident URI is set.
        overlapResident = if (isModelCurrent) {
            OverlapResident(selectedModel.modelId, accelPref.name, rawLoadedNCtx.takeIf { it > 0 } ?: askedNCtx)
        } else {
            null
        }
        val modelName = selectedModel.displayName
        val turnModality = if (request.modality.equals("VISION", ignoreCase = true)) {
            "VISION"
        } else if (request.modality.equals(org.bindx.core.Modality.TTS, ignoreCase = true)) {
            org.bindx.core.Modality.TTS
        } else {
            selectedModel.modality.ifBlank { request.modality }
        }
        val backend = when (format) {
            ModelFormat.LITERT_BUNDLE -> when (accelPref) {
                org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY -> "CPU"
                org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU -> "Qualcomm Hexagon NPU"
                else -> "Qualcomm Adreno GPU"
            }

            ModelFormat.QNN_SERIALIZED_BIN -> "QNN HTP NPU"

            ModelFormat.TENSORFOLD -> "TensorFold Vulkan"

            // LlamaEngine uses GPU only for PREFER_GPU and HTP only for PREFER_NPU, and fails the load
            // when that device is missing. The native load log names the device. This label is the tier.
            ModelFormat.GGUF -> when (accelPref) {
                org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU -> "Qualcomm Adreno GPU"
                org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU -> "Qualcomm Hexagon NPU"
                else -> "CPU"
            }

            else -> "CPU"
        }
        var routeInputs = "report=none"
        val route = try {
            val report = HardwareAssetMatrix.evaluate(
                modelUriOrPath = selectedModel.fileUriString,
                hasSidecar = selectedModel.hasSidecar,
                isQnnActive = if (format == ModelFormat.QNN_SERIALIZED_BIN) true else null,
                modality = selectedModel.modality,
                activeBackend = backend,
                preference = accelPref,
            )
            routeInputs = "tier=${report.tier} badge='${report.badge}'"
            routeLabel(modelName, report.badge)
        } catch (e: Exception) {
            Log.w(tag, "route label fallback: ${e.message}")
            modelName
        }
        Log.i(
            tag,
            "ROUTE_LABEL label='$route' $routeInputs backend='$backend' accelPref=$accelPref format=$format " +
                "uri=${selectedModel.fileUriString.substringAfterLast('/')} modelModality=${selectedModel.modality} " +
                "requestModality=${request.modality} turnModality=$turnModality modelWasCurrent=$isModelCurrent " +
                "requestId=${request.requestId}",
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
        // A model that is not resident is loaded by the worker, but its process can take seconds to start and
        // send a first status. Say so before anything else, so the client's Load clock starts at Send and its
        // Read clock never runs ahead of a load. The worker's own load status repeats this and is dropped.
        if (!isModelCurrent) {
            callback.status?.onColdLoad(turnModality, selectedModel.modelId, swapFromModality, swapFromModelId, expectShaders)
        }
        callback.onRoutingDecided(route)

        Log.i(
            tag,
            "N_CTX model=$modelId asked=$askedNCtx ceiling=$ceilingNCtx loaded=$rawLoadedNCtx grow=$growEnabled " +
                "grew=$contextGrew hubSaved=${prefs.contains(ModelTuningPrefs.ctxKey(modelId))} " +
                "modelDefault=$modelDefaultNCtx declared=${selectedModel.contextWindow} sidecar=${selectedModel.hasSidecar} cap=${ModelTuningPrefs.DECLARED_N_CTX_CAP}",
        )
        val isLiteRt = format == ModelFormat.LITERT_BUNDLE
        var nCtx = askedNCtx
        var contextCause = ""
        var resourceNote: String? = null
        // The peak plan runs only for a load. A resident model (LiteRT included: the worker keeps the engine and opens a
        // new conversation per turn) must not be planned again, or the plan can evict the very model this turn uses.
        val tp = request.textParams
        val resolvedMoeCacheMib = tp?.moeCacheMib?.takeIf { it > 0 }
            ?: ModelTuningPrefs.resolveMoeCacheMib(prefs, modelId)
        val moeCacheBytes = when {
            format == ModelFormat.TENSORFOLD ->
                resolvedMoeCacheMib.toLong() * 1024L * 1024L
            format == ModelFormat.GGUF && ModelTuningPrefs.resolveMoeStreaming(
                prefs,
                modelId,
                defaultEnabled = !prefs.contains(ModelTuningPrefs.moeStreamingKey(modelId)) &&
                    org.bindx.runtime.storage.WeightFileInspector.inspectGgufUri(context, selectedModel.fileUriString)?.isMoe == true,
            ) ->
                resolvedMoeCacheMib.toLong() * 1024L * 1024L
            else -> 0L
        }
        val residentNonExpertBytes = if (format == ModelFormat.TENSORFOLD) 2_000_000_000L else 0L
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
            moeCacheBytes = moeCacheBytes,
            residentNonExpertWeightBytes = residentNonExpertBytes,
        )
        if (!isModelCurrent) {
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
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                return
            }
            if (fit.nCtx < nCtx) {
                contextCause = "device memory after unloading other models (${plan.reason})"
                nCtx = fit.nCtx
            }
            val droppedOthers = fit.droppedModalities.filter { it != org.bindx.runtime.engine.ResidencyEviction.TEXT }
            if (droppedOthers.isNotEmpty()) {
                resourceNote = "Dropped ${droppedOthers.joinToString(", ")} context(s) to fit ${nCtx}-token text context."
            } else if (fit.tightForCoResidency && nCtx >= askedNCtx && request.executionMode != ExecutionMode.PRELOAD) {
                Log.i(tag, "HIGH_CONTEXT_CORESIDENCY_TIGHT model=$modelId nCtx=$nCtx")
            }
        }
        if (isModelCurrent &&
            !admitCoupledAuxiliaryOrAbort(
                request = request,
                selectedModel = selectedModel,
                prefs = prefs,
                turnModality = turnModality,
                isCoupledSpeech = isCoupledSpeech,
                callback = callback,
                tokenWriteEnd = tokenWriteEnd,
            )
        ) {
            return
        }
        val canThink = org.bindx.runtime.storage.localModelCanThink(context, selectedModel)
        val askedThoughtTier = request.textParams?.thoughtTier?.lowercase()
        val rawResolvedThought = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, modelId, askedThought, nCtx, requestThoughtTier = askedThoughtTier)
        val resolvedThought = if (canThink == false) {
            rawResolvedThought.copy(value = 0, important = false)
        } else {
            rawResolvedThought
        }
        val isThoughtAppOverride = canThink != false && !resolvedThought.important && (askedThoughtTier != null || askedThought != null)
        val appliedThoughtTier = if (canThink == false) {
            "off"
        } else if (askedThoughtTier != null && !resolvedThought.important) {
            askedThoughtTier
        } else {
            ModelTuningPrefs.loadThinkingChoice(prefs, modelId).tier.stored()
        }
        // An STT transcription (silent + clips) always runs with thinking off, over any hub lock: it is not a chat turn.
        val maxThoughtTokens = if (canThink == false) {
            0
        } else {
            SpeechInGate.transcriptionThoughtTokens(
                silent = request.silent,
                clipCount = request.audioMemories.size,
                resolved = resolvedThought.value,
            )
        }
        val thoughtContextReserve = if (maxThoughtTokens <= 0) {
            0
        } else {
            ModelTuningPrefs.thoughtContextReserve(prefs, modelId, askedThought, nCtx, requestThoughtTier = askedThoughtTier)
        }
        if (request.silent && request.audioMemories.isNotEmpty()) {
            Log.i(
                tag,
                "TEST_STT_THROWAWAY_DAEMON requestId=${request.requestId} model=$modelId clips=${request.audioMemories.size} " +
                    "thinking=off resolvedBefore=${resolvedThought.value}",
            )
        }
        Log.i(
            tag,
            "TEXT_LLM sampling model=$modelId maxTokens=$maxTokens temp=$temperature topK=$topK topP=$topP " +
                "maxThoughtTokens=$maxThoughtTokens thoughtReserve=$thoughtContextReserve applyChatTemplate=$applyChatTemplate",
        )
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
                topK = topK,
                topP = topP,
            ),
            providedImage = null,
            context = contextResolution,
            systemPrompt = resolvedPrompt.resolution,
            resourceNote = resourceNote,
        )

        val (swapFrom, swapTo) = InferenceStatusNotifier.swapFields(
            previousModality = swapFromModality,
            previousModelId = swapFromModelId,
            nextModality = turnModality,
            nextModelId = selectedModel.modelId,
        )
        if (!snapshotCurrent && killsWorkerOnModelSwap(swapFromModelId, modelId)) {
            overlapResident = null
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
        val visionAccelPref = ModelTuningPrefs.resolveVisionAccelerationPreference(
            prefs,
            modelId,
            format.name,
            org.bindx.runtime.engine.LlamaGpuSupport.isAvailable(),
        )
        val spec = WorkerLoadSpec(
            modelUri = selectedModel.fileUriString,
            sizeBytes = selectedModel.sizeBytes,
            format = format.name,
            nCtx = tp?.contextLength?.takeIf { it > 0 }?.coerceAtMost(ModelTuningPrefs.DECLARED_N_CTX_CAP) ?: nCtx,
            nThreads = tp?.threadCount?.takeIf { it > 0 } ?: ModelTuningPrefs.resolveThreads(prefs, modelId),
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxTokens = maxTokens,
            projectorUri = if (format == ModelFormat.GGUF) selectedModel.pairedProjectorUriString else null,
            draftUri = pairedDraftUri(prefs, selectedModel, format, accelPref),
            acceleration = accelPref.name,
            visionAcceleration = visionAccelPref.name,
            applyChatTemplate = applyChatTemplate,
            expectShaderCompile = expectShaders,
            modelId = modelId,
            modality = turnModality,
            displayName = selectedModel.displayName,
            swapFrom = swapFrom,
            swapTo = swapTo,
            maxThoughtTokens = maxThoughtTokens,
            thoughtContextReserve = thoughtContextReserve,
            requiredTier = org.bindx.runtime.engine.AccelerationProfile.requiredTier(requestedAccel),
            mixedAudio = request.textParams?.mixedAudio == true,
            mixedVoice = if (request.textParams?.mixedAudio == true) {
                request.textParams?.mixedVoice
                    ?: org.bindx.runtime.common.ui.TtsOptionsPrefs.load(context, modelId).voicePrompt
            } else {
                null
            },
            moeCacheMib = if (tp?.moeCacheMib != null && tp.moeCacheMib!! > 0) {
                tp.moeCacheMib!!
            } else if (format == ModelFormat.TENSORFOLD || (format == ModelFormat.GGUF && ModelTuningPrefs.resolveMoeStreaming(
                    prefs,
                    modelId,
                    defaultEnabled = !prefs.contains(ModelTuningPrefs.moeStreamingKey(modelId)) &&
                        org.bindx.runtime.storage.WeightFileInspector.inspectGgufUri(context, selectedModel.fileUriString)?.isMoe == true,
                ))
            ) {
                ModelTuningPrefs.resolveMoeCacheMib(prefs, modelId)
            } else {
                0
            },
            tfFastMode = tp?.tfFastMode ?: ModelTuningPrefs.resolveTfFastMode(prefs, modelId),
            tfExpBits = tp?.tfExpBits?.coerceIn(2, 4) ?: ModelTuningPrefs.resolveTfExpBits(prefs, modelId),
            tfMtpEnabled = tp?.tfMtpEnabled ?: ModelTuningPrefs.resolveTfMtp(prefs, modelId),
            tfPrefillChunk = tp?.tfPrefillChunk?.coerceIn(0, 1024) ?: ModelTuningPrefs.resolveTfPrefillChunk(context, prefs, modelId),
            tfIoThreads = ModelTuningPrefs.resolveTfIoThreads(prefs, modelId),
            tfIoMode = ModelTuningPrefs.resolveTfIoMode(prefs, modelId),
            tfIoChunks = ModelTuningPrefs.resolveTfIoChunks(prefs, modelId),
            tfQ2Pack = ModelTuningPrefs.resolveTfQ2Pack(prefs, modelId),
            loopGuardMode = ModelTuningPrefs.resolveLoopGuard(prefs, modelId).name,
        )
        val promptLarge = TextPipeHelper.shouldUsePipe(workerPrompt)
        val systemLarge = auditSystem != null && TextPipeHelper.shouldUsePipe(auditSystem)
        if (promptLarge && workerPrompt.toByteArray(Charsets.UTF_8).size > LargePromptFrame.MAX_BYTES) {
            failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_INTERNAL, "Prompt is too large for the worker pipe.")
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
            return
        }
        val workerRequest = effectiveReq.copy(
            prompt = if (promptLarge) "" else workerPrompt,
            systemPrompt = if (systemLarge) null else auditSystem,
            promptPipe = null,
        )
        var handedOff = false
        var supervisor: KernelPipeSupervisor? = null
        val slot = TurnEndSlot()
        var wasAlreadyResident = app.lifecycleManager.loadedModelId == modelId && app.lifecycleManager.isModelLoaded.get()
        val sawLoadFinished = java.util.concurrent.atomic.AtomicBoolean(false)
        val workerCallback = object : IInferenceWorkerCallback.Stub() {
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                if (statusCode == org.bindx.core.InferenceStatus.WARMING_UP ||
                    statusCode == org.bindx.core.InferenceStatus.GENERATING
                ) {
                    sawLoadFinished.set(true)
                }
                // First token: the worker has already stored the resident URI. Publish before the
                // reply returns so a TTS request does not sit on [executionMutex] for the whole turn.
                if (statusCode == org.bindx.core.InferenceStatus.GENERATING) {
                    overlapResident = OverlapResident(selectedModel.modelId, accelPref.name, nCtx)
                    signalSpeechOpening()
                }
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

            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {
                if (pcm != null && pcm.isNotEmpty() && sampleRate > 0) {
                    callback.callback.onAudioChunk(pcm, sampleRate)
                }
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
                sawLoadFinished.set(false)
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
                        attachmentUris = cachedAttachmentUris,
                        speechIn = speechInAudit,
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
                        attachmentUris = cachedAttachmentUris,
                        speechIn = speechInAudit,
                    )
                    callback.onError(BindXError.ERROR_CANCELLED, "Generation stopped by user")
                    return
                }
                end = turnEnd
                val diedDuringLoad = !wasAlreadyResident && !sawLoadFinished.get()
                val retryCtx = if (
                    turnEnd is WorkerTurnEnd.Failed &&
                    turnEnd.code == BindXError.ERROR_WORKER_CRASHED
                ) {
                    loadDeathRetryContext(nCtx, supervisor?.bytesTransferred ?: 0L, diedDuringLoad = diedDuringLoad)
                } else {
                    null
                }
                if (retryCtx == null) break
                wasAlreadyResident = false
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
                        attachmentUris = cachedAttachmentUris,
                        speechIn = speechInAudit,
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
                    val imageCount = audit?.optInt("imageCount") ?: 0
                    val imageTokens = audit?.optInt("imageTokens") ?: 0
                    val imagePreprocessMs = audit?.optLong("imagePreprocessMs") ?: 0L
                    val imageEncodeMs = audit?.optLong("imageEncodeMs") ?: 0L
                    val audioCount = audit?.optInt("audioCount") ?: 0
                    val audioMs = audit?.optLong("audioMs") ?: 0L
                    val audioTokens = audit?.optInt("audioTokens") ?: 0
                    val audioEncodeMs = audit?.optLong("audioEncodeMs") ?: 0L
                    val finishReason = audit?.optString("finishReason")?.takeIf { it.isNotBlank() } ?: "STOP"
                    val toolCallsJson = audit?.optString("toolCallsJson").orEmpty()
                    val loadDurationMs = audit?.optLong("loadDurationMs") ?: 0L
                    val ttftMs = audit?.optLong("ttftMs") ?: 0L
                    val coldLoad = audit?.optBoolean("coldLoad") ?: !isModelCurrent
                    Log.i(
                        tag,
                        contextTurnLine(
                            requestId = request.requestId,
                            sessionId = request.sessionId,
                            modelId = modelId,
                            modality = turnModality,
                            auditPresent = audit != null,
                            auditHasContext = audit?.has("contextTokens") == true,
                            contextTokens = contextTokens,
                            nCtx = nCtx,
                            promptTokens = outcome.promptTokens,
                            completionTokens = completionTokens,
                            prefillMs = prefillMs,
                        ),
                    )
                    val decodeMs = when {
                        prefillMs > 0L && outcome.durationMs > prefillMs -> outcome.durationMs - prefillMs
                        ttftMs > 0L && outcome.durationMs > ttftMs -> outcome.durationMs - ttftMs
                        else -> outcome.durationMs
                    }
                    val peakRssMb = audit?.optLong("peakRssMb") ?: 0L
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
                            finishReason = finishReason,
                            thoughtTier = appliedThoughtTier,
                            thoughtBudget = maxThoughtTokens,
                            thoughtAppOverride = isThoughtAppOverride,
                            prefillMs = prefillMs,
                            decodeMs = decodeMs,
                            contextTokens = contextTokens,
                            contextCapacity = nCtx,
                            imageCount = imageCount,
                            imageTokens = imageTokens,
                            imagePreprocessMs = imagePreprocessMs,
                            imageEncodeMs = imageEncodeMs,
                            audioCount = audioCount,
                            audioMs = audioMs,
                            audioTokens = audioTokens,
                            audioEncodeMs = audioEncodeMs,
                            peakRssMb = peakRssMb,
                        ),
                        attachmentUris = cachedAttachmentUris,
                        speechIn = speechInAudit,
                        // Sprint 23: LFM3 speech-out WAV, so Inspector can play it back like Piper / Phonon.
                        speechOut = audit?.optString("audioFile")?.takeIf { it.isNotBlank() }?.let { path ->
                            org.bindx.runtime.privacy.RetainedAudio(uri = "file://$path", bytes = audit?.optLong("audioBytes") ?: 0L)
                        },
                    )
                    if (request.executionMode == org.bindx.core.ExecutionMode.PRELOAD) {
                        // The warmup phrase is not a user turn. Silent skips the audit row, so drop the file too.
                        audit?.optString("audioFile")?.takeIf { it.isNotBlank() }?.let { path ->
                            runCatching { java.io.File(path).delete() }
                        }
                    } else {
                        recordTurnTokens(app, recordAppTokens, appInfo, (outcome.promptTokens + completionTokens).toLong(), tag)
                    }
                    app.lifecycleManager.setModelLoaded(
                        selectedModel.modelId,
                        selectedModel.modality,
                        selectedModel.tier,
                        accelPref,
                        sizeBytes = selectedModel.sizeBytes,
                        nCtx = nCtx,
                    )
                    overlapResident = OverlapResident(selectedModel.modelId, accelPref.name, nCtx)
                    activeJobs.remove(request.requestId)
                    val actuallyGrew = contextGrew && nCtx > rawLoadedNCtx
                    callback.onComplete(
                        finishReason = finishReason,
                        promptTokens = outcome.promptTokens,
                        completionTokens = completionTokens,
                        durationMs = outcome.durationMs,
                        loadMs = loadDurationMs,
                        ttftMs = ttftMs,
                        isColdLoad = coldLoad,
                        contextTokens = contextTokens,
                        prefillMs = prefillMs,
                        imageCount = imageCount,
                        imageTokens = imageTokens,
                        imagePreprocessMs = imagePreprocessMs,
                        imageEncodeMs = imageEncodeMs,
                        // Worker reports the engine's actual backend; the label above is the prediction.
                        backend = audit?.optString("backend")?.takeIf { it.isNotBlank() } ?: backend,
                        audioCount = audioCount,
                        audioMs = audioMs,
                        audioTokens = audioTokens,
                        audioEncodeMs = audioEncodeMs,
                        peakRssKb = audit?.optLong(org.bindx.runtime.engine.worker.WorkerPeakRss.AUDIT_KEY) ?: 0L,
                        generationMs = audit?.optLong("generationMs") ?: 0L,
                        toolCallsJson = toolCallsJson,
                        loadedContextTokens = nCtx,
                        contextGrew = actuallyGrew,
                    )
                }

                null -> Unit
            }
        } finally {
            closeQuietly(largeRead)
            org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
            org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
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

    private suspend fun measureOrEstimatePromptTokens(
        format: ModelFormat,
        residentWindow: Int,
        systemPrompt: String,
        prompt: String,
        chatMessagesJson: String,
        toolsJson: String,
        frameCount: Int,
        audioMemories: List<android.os.SharedMemory>,
    ): Int {
        val audioDurationMs = estimateAudioDurationMs(audioMemories)
        if (format == ModelFormat.GGUF && residentWindow > 0) {
            val effectivePrompt = if (prompt == InferenceRequest.CHAT_MESSAGES_IN_PROMPT) "" else prompt
            val textBody = buildString {
                if (systemPrompt.isNotEmpty()) append(systemPrompt).append('\n')
                if (effectivePrompt.isNotEmpty()) append(effectivePrompt)
                if (chatMessagesJson.isNotEmpty()) append('\n').append(chatMessagesJson)
                if (toolsJson.isNotEmpty()) append('\n').append(toolsJson)
            }
            if (textBody.isNotEmpty() && textBody.length <= 256_000) {
                val measured = try {
                    val worker = openWorker?.invoke() ?: app.workerProcessManager.getWorker()
                    worker?.countContextSuffix(textBody) ?: -1
                } catch (_: Exception) {
                    -1
                }
                if (measured > 0) {
                    val multimodalTokens = frameCount.coerceAtLeast(0) * 512 +
                        (((audioDurationMs.coerceAtLeast(0L) + 999L) / 1000L).toInt() * 25)
                    return measured + multimodalTokens + 16
                }
            }
        }
        return ContextGrowthPlan.estimatePromptTokens(
            systemPrompt = systemPrompt,
            prompt = prompt,
            chatMessagesJson = chatMessagesJson,
            toolsJson = toolsJson,
            frameCount = frameCount,
            audioDurationMs = audioDurationMs,
        )
    }

    private fun estimateAudioDurationMs(audioMemories: List<android.os.SharedMemory>): Long {
        if (audioMemories.isEmpty()) return 0L
        return audioMemories.sumOf { mem ->
            runCatching {
                org.bindx.core.AudioMemoryHelper.map(mem, closeOnRelease = false).use { clip ->
                    (clip.sampleCount.toLong() * 1000L) / org.bindx.core.AudioMemoryHelper.SAMPLE_RATE.coerceAtLeast(1)
                }
            }.getOrElse {
                ((mem.size - org.bindx.core.AudioMemoryHelper.HEADER_BYTES).coerceAtLeast(0).toLong() * 1000L) /
                    (org.bindx.core.AudioMemoryHelper.SAMPLE_RATE * 4L)
            }
        }
    }

    /**
     * The prompt the worker prefills.
     * A client that sets [InferenceRequest.historyInPrompt] already sent the whole active conversation,
     * so it is used as sent. Spoke Chat rebuilds that history from the branch it is continuing, which is
     * the only thing that knows which turns were regenerated or left on another branch. The audit log keeps
     * every attempt, so replaying it for such a client would put discarded turns back into the prefill.
     * A client that sends only the new message gets the audit rows of its own session as history.
     */
    internal suspend fun promptForWorker(request: InferenceRequest): String {
        if (request.historyInPrompt) return request.prompt
        val sessionId = request.sessionId.orEmpty()
        val replay = request.modality.equals("TEXT_LLM", ignoreCase = true) &&
            request.frameMemories.isEmpty() &&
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
        attachmentUris: List<String> = emptyList(),
        speechIn: org.bindx.runtime.privacy.SttAuditAudio? = null,
        speechOut: org.bindx.runtime.privacy.RetainedAudio? = null,
    ) {
        if (!request.writesInspectorRow()) return
        val withAttachments = org.bindx.runtime.privacy.AuditRetention.promptWithAttachments(prompt, attachmentUris)
        val finalPrompt = if (speechIn == null) {
            withAttachments
        } else {
            "$withAttachments\n[Speech-in: ${request.audioMemories.size} clip(s)" +
                (if (speechIn.audio == null) ": ${speechIn.promptText}]" else "]")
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
            attachmentUri = attachmentUris.firstOrNull(),
            audioUri = speechIn?.audio?.uri ?: speechOut?.uri,
            audioBytes = speechIn?.audio?.bytes ?: speechOut?.bytes,
            parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
            branchId = CanonicalSessionId.storedBranch(request.branchId),
            toolsJson = request.toolsJson?.takeIf { it.isNotBlank() },
        )
        AuditCapture.commit(app, row, insertAudit)
    }

    private fun admitCoupledAuxiliaryOrAbort(
        request: InferenceRequest,
        selectedModel: LocalModelEntity,
        prefs: SharedPreferences,
        turnModality: String,
        isCoupledSpeech: Boolean,
        callback: PipedCallback,
        tokenWriteEnd: ParcelFileDescriptor?,
    ): Boolean {
        val isCoupledSttPreload = request.modality.equals(Modality.STT, ignoreCase = true) &&
            request.executionMode == ExecutionMode.PRELOAD
        if (!isCoupledSttPreload && !isCoupledSpeech) return true
        val modelId = selectedModel.modelId
        val coupledRole = if (isCoupledSttPreload) "live_asr" else "speech_out"
        val auxNCtx = if (isCoupledSttPreload) {
            org.bindx.runtime.engine.PeakResourcePredictor.LIVE_ASR_N_CTX
        } else {
            org.bindx.runtime.engine.PeakResourcePredictor.SPEECH_OUT_N_CTX
        }
        val candidateBytes = org.bindx.runtime.engine.PeakResourcePredictor.estimateContextBytes(
            weightBytes = selectedModel.sizeBytes,
            nCtx = auxNCtx,
        )
        val admission = memory.planAuxiliaryAdmission(
            modality = if (isCoupledSttPreload) Modality.STT else Modality.TTS,
            candidateBytes = candidateBytes,
            candidateThreads = ModelTuningPrefs.resolveThreads(prefs, modelId),
            isPreload = request.executionMode == ExecutionMode.PRELOAD,
            ttsResidentModelId = ttsWarm.modelId,
            coupledLlamaRole = coupledRole,
        )
        return when (admission) {
            is org.bindx.runtime.engine.StreamAdmission.SkipPreload -> {
                Log.i(tag, "PRELOAD_SKIPPED_HIGH_CONTEXT modality=${request.modality} model=$modelId ${admission.reason}")
                InferenceAckSupport.emitInferenceAckIfNeeded(
                    callback = callback,
                    request = request,
                    selectedModelId = modelId,
                    selectedModelTier = selectedModel.tier,
                    textResolutions = emptyList(),
                    imageResolutions = emptyList(),
                    providedText = null,
                    providedImage = null,
                    resourceNote = admission.reason,
                )
                callback.workerOwnsPipe = false
                callback.onStatusUpdate(
                    InferenceStatus.IDLE,
                    InferenceStatusDetail.encode(turnModality, modelId, "", ""),
                    0L,
                )
                activeJobs.remove(request.requestId)
                callback.onComplete(finishReason = "STOP", promptTokens = 0, completionTokens = 0, durationMs = 1L)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                false
            }

            is org.bindx.runtime.engine.StreamAdmission.Refuse -> {
                failBeforeHandoff(callback, tokenWriteEnd, BindXError.ERROR_OOM, admission.reason)
                org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                false
            }

            else -> true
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

    private fun modelFormat(model: LocalModelEntity): ModelFormat =
        if (org.bindx.runtime.storage.TensorFoldPackPath.isTensorFoldModel(model)) {
            ModelFormat.TENSORFOLD
        } else {
            modelFormat(model.fileUriString)
        }

    private fun modelFormat(uri: String): ModelFormat = when {
        uri.endsWith(".litertlm", ignoreCase = true) || uri.endsWith(".tflite", ignoreCase = true) ->
            ModelFormat.LITERT_BUNDLE

        uri.endsWith(".bin", ignoreCase = true) || uri.endsWith(".serialized.bin", ignoreCase = true) ->
            ModelFormat.QNN_SERIALIZED_BIN

        org.bindx.runtime.storage.TensorFoldPackPath.isTensorFoldUri(uri) ->
            ModelFormat.TENSORFOLD

        else -> ModelFormat.GGUF
    }
}

/** Route heading is the model that ran. Modality stays on the parking icon. */
internal fun routeLabel(modelName: String, badge: String): String = "$modelName ($badge)"

/**
 * One line per finished text turn. `source=engine` means the worker's audit carried a context total
 * the Spoke gauge can show. `source=none` means the daemon has nothing to publish (gauge reads 0).
 */
internal fun contextTurnLine(
    requestId: String?,
    sessionId: String?,
    modelId: String,
    modality: String,
    auditPresent: Boolean,
    auditHasContext: Boolean,
    contextTokens: Int,
    nCtx: Int,
    promptTokens: Int,
    completionTokens: Int,
    prefillMs: Long,
): String {
    val source = when {
        contextTokens > 0 -> "engine"
        !auditPresent -> "none_no_audit"
        !auditHasContext -> "none_audit_missing_key"
        else -> "none_engine_reported_0"
    }
    return "CONTEXT_TURN_DAEMON source=$source contextTokens=$contextTokens nCtx=$nCtx promptTokens=$promptTokens " +
        "completionTokens=$completionTokens prefillMs=$prefillMs modality=$modality model=$modelId " +
        "requestId=$requestId session=$sessionId"
}

/**
 * A different resident model means the worker still holds that model's GPU and native
 * allocations. Closing the engine in-process does not give those pages back. Killing the
 * process does. The same model keeps the worker.
 */
internal fun killsWorkerOnModelSwap(residentModelId: String?, nextModelId: String): Boolean = !residentModelId.isNullOrBlank() && residentModelId != nextModelId

/**
 * True when this TTS request can enter the worker beside an in-flight text turn.
 * The model and accel must already be the resident llama speech model, so the turn
 * does not plan a load or kill the worker.
 */

/** How a llama TTS request enters while a text turn may already hold [executionMutex]. */
internal enum class CoupledSpeechAdmit { OVERLAP, EXCLUSIVE, WAIT }

internal fun coupledSpeechAdmit(overlapsResident: Boolean, textHoldsMutex: Boolean): CoupledSpeechAdmit = when {
    overlapsResident && textHoldsMutex -> CoupledSpeechAdmit.OVERLAP
    textHoldsMutex -> CoupledSpeechAdmit.WAIT
    else -> CoupledSpeechAdmit.EXCLUSIVE
}

internal fun overlapsResidentLlamaSpeech(
    requestModality: String,
    speaksThroughLlama: Boolean,
    modelId: String,
    accelName: String,
    residentModelId: String?,
    residentAccelName: String?,
): Boolean = requestModality.equals(org.bindx.core.Modality.TTS, ignoreCase = true) &&
    speaksThroughLlama &&
    residentModelId != null &&
    residentModelId == modelId &&
    residentAccelName != null &&
    residentAccelName == accelName

internal class TurnEndSlot {
    var done: CompletableDeferred<WorkerTurnEnd> = CompletableDeferred()
}

/** Null when not in the load phase, when any token byte already moved, or when context is at the 512 floor. */
internal fun loadDeathRetryContext(
    nCtx: Int,
    splicedBytes: Long,
    diedDuringLoad: Boolean = true,
): Int? {
    if (!diedDuringLoad || splicedBytes > 0L) return null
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
