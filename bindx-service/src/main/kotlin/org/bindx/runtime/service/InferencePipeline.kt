package org.bindx.runtime.service

import android.content.Context
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import org.bindx.core.BindXError
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.privacy.AuditRetention

class InferencePipeline(
    private val context: Context,
    private val consentManager: ConsentNotificationManager,
) {
    private val TAG = "InferencePipeline"
    private val app by lazy { context.applicationContext as BindXApplication }
    private val activeJobs = ConcurrentHashMap<String, Job>()

    /** Single-flight TTS: duplicate prompts were synthesizing twice -> memory thrash / gibberish. */
    private val ttsJobs = ConcurrentHashMap<String, Job>()

    private val ttsWarm = TtsWarmState()

    private val memory by lazy { InferenceMemoryStaging(context, app) }
    private val textPath by lazy {
        TextInferencePath(context, app, memory, activeJobs, ttsWarm)
    }
    private val imagePath by lazy {
        ImageInferencePath(context, app, memory, activeJobs)
    }
    private val ttsPath by lazy {
        TtsInferencePath(app, activeJobs, ttsJobs, ttsWarm, memory = memory)
    }
    private val sttPath by lazy {
        SttInferencePath(context, app, activeJobs)
    }

    fun cancelInference(requestId: String) {
        activeJobs.remove(requestId)?.cancel()
        ttsPath.onCancelRequest(requestId)
        try {
            app.workerProcessManager.getWorker()?.cancel(requestId)
        } catch (_: Exception) {
        }
        try {
            app.cloudGatewayBridge.cancelInference(requestId)
        } catch (_: Exception) {
        }
    }

    suspend fun executeApprovedInference(
        appInfo: AuthorizedApp,
        request: InferenceRequest,
        callback: IInferenceCallback,
        scope: CoroutineScope,
        onInferenceStarted: () -> Unit = {},
        onInferenceFinished: () -> Unit = {},
        frames: FrameMemoryHelper.MappedFrames? = null,
        tokenPipe: ParcelFileDescriptor? = null,
    ) {
        val piped = PipedCallback(callback, tokenPipe)
        // 1. Check Modality Kill-Switch
        if (!app.lifecycleManager.checkModalityAllowed(request.modality)) {
            frames?.close()
            piped.onError(
                BindXError.ERROR_MODALITY_DISABLED,
                "Modality ${request.modality} is disabled by user policy.",
            )
            return
        }

        // 2. Check App Allowed Modality
        if (!appInfo.allowsModality(request.modality)) {
            frames?.close()
            piped.onError(
                BindXError.ERROR_FORBIDDEN,
                "Application is not authorized for modality: ${request.modality}",
            )
            return
        }

        val canonicalSessionId = CanonicalSessionId.canonicalize(
            callingUid = android.os.Binder.getCallingUid(),
            packageName = appInfo.packageName,
            clientSessionId = request.sessionId,
        )
        val canonicalRequest = if (request.sessionId == canonicalSessionId) request else request.copy(sessionId = canonicalSessionId)

        TurnHeartbeat.turnStarted(
            TurnHeartbeat.CallingApp(
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                isPreload = request.executionMode == org.bindx.core.ExecutionMode.PRELOAD,
            ),
        )
        onInferenceStarted()

        if (request.prompt.startsWith("__TEST_PIPE_ECHO__:")) {
            val echoText = request.prompt.removePrefix("__TEST_PIPE_ECHO__:")
            scope.launch {
                piped.onRoutingDecided("TEST_PIPE_ECHO")
                val words = if (echoText.isBlank()) listOf("test", "echo") else echoText.trim().split(Regex("\\s+"))
                for (word in words) {
                    piped.onToken("$word ")
                    kotlinx.coroutines.delay(10)
                }
                piped.onComplete("STOP", (request.prompt.length / 4).coerceAtLeast(1), words.size)
                onInferenceFinished()
                TurnHeartbeat.turnFinished()
            }
            return
        }

        // 3. Check if any compatible local models are available
        val indexedModels = app.syncIndexedModels()
        // A different text model, including a Web API model that is about to fail classification,
        // waits until the previous worker is dead. Speech preload does not take this path.
        val nextModelId = canonicalRequest.preferredModelId?.takeIf { it.isNotBlank() }
        if (nextModelId != null) {
            val nextEntity = indexedModels.firstOrNull { it.modelId == nextModelId }
            val nextIsWebApi = nextEntity != null &&
                (nextEntity.isCloud || nextEntity.fileUriString.startsWith("webapi://"))
            releaseLocalTextWorkerIfNeeded(
                app = app,
                modality = canonicalRequest.modality,
                executionMode = canonicalRequest.executionMode,
                nextModelId = nextModelId,
                nextIsWebApi = nextIsWebApi,
                thisTurnCounted = false,
                clearTtsWarm = { ttsWarm.modelId = null },
            )
        }
        // A model the scan could not classify (e.g. two mmproj files in its folder) fails by name, never by fallback.
        val misclassified =
            canonicalRequest.preferredModelId
                ?.takeIf { it.isNotBlank() }
                ?.let { id -> indexedModels.firstOrNull { it.modelId == id && it.classificationError != null } }
        if (misclassified != null) {
            android.util.Log.e(TAG, "MODEL_CLASSIFICATION_ERROR refused ${misclassified.modelId}: ${misclassified.classificationError}")
            frames?.close()
            onInferenceFinished()
            TurnHeartbeat.turnFinished()
            piped.onError(
                BindXError.ERROR_NOT_FOUND,
                "Model '${misclassified.displayName}' cannot load: ${misclassified.classificationError}",
            )
            return
        }
        val isWebApi = { m: org.bindx.runtime.data.db.LocalModelEntity -> m.isCloud || m.fileUriString.startsWith("webapi://") }
        if (!appInfo.allowWebApi) {
            val requestedWebApi = canonicalRequest.preferredModelId
                ?.takeIf { it.isNotBlank() }
                ?.let { id -> indexedModels.firstOrNull { it.modelId == id && isWebApi(it) } }
            if (requestedWebApi != null) {
                frames?.close()
                onInferenceFinished()
                TurnHeartbeat.turnFinished()
                piped.onError(BindXError.ERROR_FORBIDDEN, "Web API Access is disabled for this application.")
                return
            }
        }
        val allIndexed = indexedModels.filter { it.isAvailable && Modality.isUsable(it.modality) && (appInfo.allowWebApi || !isWebApi(it)) }
        val targetModality = request.modality.trim().uppercase()
        var availableModels = allIndexed.filter { m ->
            val isTextRequest = targetModality in listOf(Modality.TEXT_LLM, "TEXT")
            val hasTextCapability = m.modality.contains("TEXT", ignoreCase = true) ||
                m.modalitiesCsv.split(',', ';', '|').any { tag ->
                    val clean = tag.trim().removeSuffix("?")
                    clean.equals(Modality.TEXT_LLM, ignoreCase = true) || clean.equals("TEXT", ignoreCase = true)
                }
            m.modality.equals(request.modality, ignoreCase = true) ||
                (isTextRequest && hasTextCapability) ||
                m.modalitiesCsv.split(',', ';', '|').map { it.trim().removeSuffix("?").uppercase() }.contains(targetModality)
        }
        if (availableModels.isEmpty() && (request.modality.contains("TEXT", ignoreCase = true) || request.modality.equals(Modality.TEXT_LLM, ignoreCase = true))) {
            availableModels = allIndexed.filter { m ->
                m.modality.contains("TEXT", ignoreCase = true) ||
                    m.modalitiesCsv.split(',', ';', '|').any { tag ->
                        val clean = tag.trim()
                        clean.equals(Modality.TEXT_LLM, ignoreCase = true) || clean.equals("TEXT", ignoreCase = true)
                    }
            }
        }

        if (availableModels.isEmpty() && !request.allowWebApi && request.modality != Modality.TTS && request.modality != Modality.TEXT_TO_IMAGE) {
            frames?.close()
            onInferenceFinished()
            TurnHeartbeat.turnFinished()
            consentManager.postNoModelsNotification(request.modality)
            piped.onError(
                BindXError.ERROR_NOT_FOUND,
                "No installed model found for modality '${request.modality}'. Please open BindX to configure or import a model.",
            )
            return
        }

        if (canonicalRequest.preferredModelId?.startsWith("platform:", ignoreCase = true) == true) {
            frames?.close()
            onInferenceFinished()
            TurnHeartbeat.turnFinished()
            piped.onError(
                BindXError.ERROR_NOT_FOUND,
                "Platform engine '${canonicalRequest.preferredModelId}' is handled by the client application, not BindX.",
            )
            return
        }

        // 4. Link to Death for interactive requests
        var deathRecipient: IBinder.DeathRecipient? = null
        if (request.executionMode == ExecutionMode.INTERACTIVE) {
            deathRecipient = IBinder.DeathRecipient {
                cancelInference(request.requestId)
            }
            try {
                callback.asBinder().linkToDeath(deathRecipient, 0)
            } catch (_: Exception) {}
        }

        val startTime = System.currentTimeMillis()
        piped.status = InferenceStatusNotifier(startTime) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }
        // Pipe should already be resolved in BindXService.handleInference
        // If still present (direct pipeline call), resolve with hard failure
        val effectiveRequest = if (canonicalRequest.promptPipe != null) {
            try {
                TextPipeHelper.resolveRequest(canonicalRequest)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Pipe resolve failed in pipeline for ${canonicalRequest.requestId}: ${e.message}", e)
                frames?.close()
                onInferenceFinished()
                TurnHeartbeat.turnFinished()
                piped.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed to read large prompt from pipe: ${e.message}",
                )
                return
            }
        } else {
            canonicalRequest
        }

        var completedNormally = false
        val job = scope.launch {
            try {
                val request = effectiveRequest
                app.lifecycleManager.onInferenceStarted()

                val imageRequest = Modality.isImageRequest(request.modality)
                val constraint = request.modelConstraint
                val assignmentResult = if (
                    !imageRequest &&
                    request.modality != Modality.TTS &&
                    request.modality != Modality.STT &&
                    request.preferredModelId.isNullOrBlank() &&
                    constraint != null
                ) {
                    val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(app)
                    val favoriteBook = org.bindx.runtime.ui.models.ModalityFavoriteStore.read(tuningPrefs)
                    val orderedModels = org.bindx.runtime.common.ModalityFavorites.orderFavoritesFirst(
                        rows = availableModels,
                        modality = constraint.modality,
                        favorites = favoriteBook,
                        id = { it.modelId },
                        source = { m ->
                            val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                            org.bindx.runtime.common.ModalityFavorites.sourceKey(m.modelId, m.fileUriString, isCloud)
                        },
                        providerName = { it.providerName },
                        available = { m ->
                            val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                            org.bindx.runtime.common.ModalityFavorites.pickable(isCloud, m.isAvailable, m.classificationError)
                        },
                    )
                    ModelAssignmentResolver.resolve(orderedModels, constraint) { m ->
                        val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                        val catalogCtx = if (isCloud || m.hasSidecar) {
                            m.contextWindow.takeIf { it > 0 } ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                        } else {
                            org.bindx.runtime.ui.models.ModelTuningPrefs.modelDefaultNCtx(m.contextWindow, hasSidecar = false)
                        }
                        if (isCloud) catalogCtx else org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, m.modelId, catalogCtx)
                    }
                } else {
                    null
                }
                val textSelection = if (!imageRequest && request.modality != Modality.TTS && request.modality != Modality.STT) {
                    if (assignmentResult != null) {
                        TextModelSelection.Result(assignmentResult.entity, assignmentResult.error)
                    } else {
                        TextModelSelection.select(availableModels, request.preferredModelId)
                    }
                } else {
                    null
                }
                val imageSelection = if (imageRequest) {
                    val namedEdit = request.preferredModelId?.takeIf { it.isNotBlank() }?.let { id ->
                        allIndexed.find { it.modelId == id && it.modality == Modality.IMAGE_EDIT }
                    }
                    val pool = if (namedEdit != null && availableModels.none { it.modelId == namedEdit.modelId }) {
                        availableModels + namedEdit
                    } else {
                        availableModels
                    }
                    ImageModelSelection.select(pool, request.preferredModelId)
                } else {
                    null
                }
                // Speech-out / speech-in: a named voice or model that is not installed is refused, never swapped.
                val speechSelection = when (request.modality) {
                    Modality.TTS -> SpeechModelSelection.tts(availableModels, request.preferredModelId)

                    // All indexed models: a named text model that cannot hear gets 'not a speech-in model', not 'not installed'.
                    Modality.STT -> {
                        val sttFavoriteId = runCatching {
                            val prefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context)
                            org.bindx.runtime.ui.models.ModalityFavoriteStore.read(prefs)
                                .modelId(Modality.STT, org.bindx.runtime.common.ModalityFavorites.LOCAL_SOURCE)
                        }.getOrNull()
                        SpeechModelSelection.stt(
                            models = allIndexed,
                            preferredModelId = request.preferredModelId,
                            isBatchStt = { m -> SttEngineResolver.detect(m, context)?.sttMode == "batch" },
                            favoriteModelId = sttFavoriteId,
                        )
                    }

                    else -> null
                }
                val selectedModel = if (speechSelection != null) {
                    speechSelection.model
                } else if (imageSelection != null) {
                    imageSelection.model
                } else {
                    textSelection?.model
                }

                speechSelection?.error?.let { problem ->
                    android.util.Log.e(TAG, "SPEECH_MODEL_NOT_INSTALLED requestId=${request.requestId} modality=${request.modality} $problem")
                    org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                    org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                    piped.onError(BindXError.ERROR_NOT_FOUND, problem)
                    completedNormally = true
                    return@launch
                }

                // Acceleration profiles apply to text models only (LFM3 speech-out included): refuse, never ignore.
                if (imageRequest || request.modality == Modality.TTS || request.modality == Modality.STT) {
                    val accelProblem = org.bindx.runtime.engine.AccelerationProfile.nonTextProblem(request.acceleration, request.modality)
                    if (accelProblem != null) {
                        android.util.Log.e(TAG, "ACCEL_PROFILE_REJECT requestId=${request.requestId} $accelProblem")
                        org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                        org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                        piped.onError(BindXError.ERROR_BAD_REQUEST, accelProblem)
                        completedNormally = true
                        return@launch
                    }
                }

                if (imageRequest) {
                    if (selectedModel != null && isWebApi(selectedModel)) {
                        textPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                    } else {
                        imagePath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe, imageSelection?.error)
                    }
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.TTS) {
                    val speechOutProblem = SpeechOutGate.modelProblem(selectedModel)
                    if (speechOutProblem != null) {
                        android.util.Log.e(TAG, "TTS refused ${selectedModel?.modelId}: $speechOutProblem")
                        piped.onError(BindXError.ERROR_NOT_FOUND, speechOutProblem)
                        completedNormally = true
                        return@launch
                    }
                    if (selectedModel != null && (SpeechOutGate.speaksThroughLlama(selectedModel) || SpeechOutGate.speaksThroughWebApi(selectedModel))) {
                        SpeechOutGate.switchFrom(
                            selectedModel,
                            app.lifecycleManager.loadedModelId,
                            app.lifecycleManager.isModelLoaded.get(),
                        )?.let { resident ->
                            android.util.Log.i(TAG, "TEST_LFM3_TTS_SWITCH from=$resident to=${selectedModel.modelId}")
                        }
                        android.util.Log.i(TAG, "TEST_LFM3_TTS_ROUTE model=${selectedModel.modelId} voice=${request.systemPrompt ?: "default"}")
                        textPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                        completedNormally = true
                        return@launch
                    }
                    ttsPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.STT &&
                    request.executionMode == ExecutionMode.PRELOAD &&
                    speechSelection?.llmAsr == true &&
                    selectedModel != null
                ) {
                    // Load the text weights if needed, then build the audio encoder. No clip, no transcript.
                    Log.i(TAG, "TEST_PRELOAD_STT model=${selectedModel.modelId}")
                    textPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.STT && speechSelection?.llmAsr == true && selectedModel != null) {
                    // A text model that hears: STT runs as the shared speech-in transcription on that model.
                    val asr = try {
                        LlmAsrRoute.request(request, selectedModel.modelId)
                    } catch (e: IllegalArgumentException) {
                        android.util.Log.e(TAG, "TEST_LLM_ASR_REFUSED requestId=${request.requestId} model=${selectedModel.modelId} ${e.message}")
                        piped.onError(BindXError.ERROR_BAD_REQUEST, e.message ?: "Speech-in audio could not be read.")
                        completedNormally = true
                        return@launch
                    }
                    android.util.Log.i(TAG, "TEST_LLM_ASR_ROUTE requestId=${request.requestId} model=${selectedModel.modelId} clips=${asr.audioMemories.size}")
                    textPath.execute(asr, selectedModel, appInfo, piped, startTime, tokenPipe)
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.STT) {
                    sttPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                    completedNormally = true
                    return@launch
                }

                // A named model that is not installed is refused, never swapped for another model.
                textSelection?.error?.let { problem ->
                    android.util.Log.e(TAG, "TEXT_MODEL_NOT_INSTALLED requestId=${request.requestId} $problem")
                    org.bindx.core.FrameMemoryHelper.closeAll(request.frameMemories)
                    org.bindx.core.AudioMemoryHelper.closeAll(request.audioMemories)
                    piped.onError(BindXError.ERROR_NOT_FOUND, problem)
                    completedNormally = true
                    return@launch
                }
                if (assignmentResult?.assigned != null) {
                    piped.onModelAssigned(assignmentResult.assigned)
                    if (assignmentResult.assigned.match == org.bindx.core.ModelMatch.FALLBACK) {
                        piped.onParamsAcknowledged(
                            org.bindx.core.InferenceAck(
                                requestId = request.requestId,
                                reasons = org.bindx.core.InferenceAckReason.MODEL_SUBSTITUTION,
                                message = "Fallback to ${assignmentResult.assigned.displayName} (${assignmentResult.assigned.modelId})",
                                askedMinTier = constraint?.minTier,
                                providedModelId = assignmentResult.assigned.modelId,
                                providedModelTier = assignmentResult.assigned.tier,
                            ),
                        )
                    }
                } else if (selectedModel != null) {
                    piped.onModelAssigned(
                        org.bindx.core.ModelAssigned(
                            match = if (!request.preferredModelId.isNullOrBlank()) org.bindx.core.ModelMatch.EXACT else org.bindx.core.ModelMatch.FILTER,
                            modelId = selectedModel.modelId,
                            displayName = selectedModel.displayName,
                            family = selectedModel.family,
                            tier = selectedModel.tier,
                            contextWindow = selectedModel.contextWindow,
                        ),
                    )
                }
                textPath.execute(request, selectedModel, appInfo, piped, startTime, tokenPipe)
                completedNormally = true
            } catch (e: CancellationException) {
                if (!completedNormally) {
                    releaseCancelledTextPreload(
                        app = app,
                        modality = request.modality,
                        executionMode = request.executionMode,
                        cancelledModelId = request.preferredModelId,
                        clearTtsWarm = { ttsWarm.modelId = null },
                    )
                    // Top-level abort logging safety net - ensures Inspector sees aborted prompt + partial tokens
                    Log.i(TAG, "Inference job cancelled requestId=${request.requestId} session=${request.sessionId} - logging with NonCancellable")
                    if (request.writesInspectorRow()) {
                        try {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                if (!AuditCapture.allows(app, appInfo.packageName)) {
                                    return@withContext
                                }
                                val cachedAttachments = org.bindx.runtime.privacy.AuditRetention.persistAttachedFrames(
                                    app,
                                    request.requestId,
                                    request.frameMemories,
                                )
                                val cachedAttachment = cachedAttachments.firstOrNull()
                                val finalPrompt = org.bindx.runtime.privacy.AuditRetention.promptWithAttachments(
                                    request.prompt,
                                    cachedAttachments,
                                )
                                AuditCapture.commit(
                                    app,
                                    InferenceAuditLog(
                                        requestId = request.requestId,
                                        sessionId = request.sessionId ?: "",
                                        packageName = appInfo.packageName,
                                        appName = appInfo.appName,
                                        modality = request.modality,
                                        promptText = finalPrompt,
                                        responseText = "[ABORTED: user cancelled - job terminated before execute* could log partial]\n\nRequestId: ${request.requestId}",
                                        systemPrompt = request.systemPrompt,
                                        promptTokens = (request.prompt.length / 4).coerceAtLeast(1),
                                        completionTokens = 0,
                                        routeUsed = "ABORTED [user stop]",
                                        durationMs = System.currentTimeMillis() - startTime,
                                        attachmentUri = cachedAttachment,
                                        parentSessionId = CanonicalSessionId.storedParent(request.parentSessionId),
                                        branchId = CanonicalSessionId.storedBranch(request.branchId),
                                    ),
                                    null,
                                )
                            }
                        } catch (_: Exception) {
                            Log.e(TAG, "Failed to log outer abort")
                        }
                    }
                    try {
                        piped.onError(BindXError.ERROR_CANCELLED, "Inference cancelled by user")
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                piped.onError(BindXError.ERROR_INTERNAL, e.message ?: "Unknown error during inference")
            } finally {
                frames?.close()
                deathRecipient?.let {
                    try {
                        callback.asBinder().unlinkToDeath(it, 0)
                    } catch (_: Exception) {}
                }
                activeJobs.remove(request.requestId)
                onInferenceFinished()
                TurnHeartbeat.turnFinished()
                app.lifecycleManager.onInferenceFinished()
            }
        }

        activeJobs[request.requestId] = job
    }

    /**
     * Store a spoke-supplied audit row (platform STT, future client hooks).
     * STT audio payloads go through [AuditRetention.retainSttAudioForAudit].
     */
    suspend fun recordClientAudit(
        appInfo: AuthorizedApp,
        request: InferenceRequest,
        responseText: String?,
        routeUsed: String?,
        durationMs: Long,
        promptTokens: Int,
        completionTokens: Int,
        timestampMs: Long,
    ) {
        if (!request.writesInspectorRow()) return
        if (!AuditCapture.allows(app, appInfo.packageName)) {
            Log.i(TAG, "recordClientAudit skipped ${appInfo.packageName}: audit capture off")
            return
        }
        val canonicalSessionId = CanonicalSessionId.canonicalize(
            callingUid = android.os.Binder.getCallingUid(),
            packageName = appInfo.packageName,
            clientSessionId = request.sessionId,
        )
        val canonicalRequest = if (request.sessionId == canonicalSessionId) request else request.copy(sessionId = canonicalSessionId)
        val modality = canonicalRequest.modality.ifBlank { "STT" }
        val isStt = modality.trim().equals(Modality.STT, ignoreCase = true)
        val sttInput = if (isStt && canonicalRequest.prompt.isNotBlank()) {
            AuditRetention.retainSttAudioForAudit(app, canonicalRequest.prompt, canonicalRequest.requestId)
        } else {
            null
        }
        val auditPrompt = if (isStt) sttInput?.promptText.orEmpty() else canonicalRequest.prompt
        val ts = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
        val cachedAttachments = AuditRetention.persistAttachedFrames(
            app,
            canonicalRequest.requestId,
            canonicalRequest.frameMemories,
        )
        val cachedAttachment = cachedAttachments.firstOrNull()
        val finalAuditPrompt = AuditRetention.promptWithAttachments(auditPrompt, cachedAttachments)
        AuditCapture.commit(
            app,
            InferenceAuditLog(
                requestId = canonicalRequest.requestId.ifBlank { "client_${System.currentTimeMillis()}" },
                sessionId = canonicalSessionId,
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = modality,
                promptText = finalAuditPrompt,
                responseText = responseText,
                systemPrompt = canonicalRequest.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = routeUsed?.takeIf { it.isNotBlank() } ?: "Client audit",
                durationMs = durationMs,
                timestamp = ts,
                attachmentUri = cachedAttachment,
                audioUri = sttInput?.audio?.uri,
                audioBytes = sttInput?.audio?.bytes,
                parentSessionId = CanonicalSessionId.storedParent(canonicalRequest.parentSessionId),
                branchId = CanonicalSessionId.storedBranch(canonicalRequest.branchId),
            ),
            null,
        )
        Log.i(TAG, "recordClientAudit ${appInfo.packageName} $modality session=$canonicalSessionId dur=${durationMs}ms")
    }
}
