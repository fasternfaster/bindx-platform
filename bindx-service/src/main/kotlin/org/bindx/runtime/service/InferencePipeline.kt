package org.bindx.runtime.service

import android.app.ActivityManager
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.IBinder
import android.util.Base64
import android.util.Log
import org.bindx.core.BindXError
import org.bindx.core.ExecutionMode
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceAckReason
import org.bindx.core.ImageGenerationParams
import org.bindx.core.TextGenerationParams
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.engine.DiffusionProgressListener
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.ui.inspector.splitThinkingTrace
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.data.db.LocalModelEntity
import kotlinx.coroutines.*
import kotlin.coroutines.coroutineContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.os.ParcelFileDescriptor
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter

class InferencePipeline(
    private val context: Context,
    private val consentManager: ConsentNotificationManager
) {
    private val TAG = "InferencePipeline"
    private val app by lazy { context.applicationContext as BindXApplication }
    private val activeJobs = ConcurrentHashMap<String, Job>()
    /** Single-flight TTS: duplicate prompts were synthesizing twice -> memory thrash / gibberish. */
    private val ttsJobs = ConcurrentHashMap<String, Job>()
    @Volatile private var activeTtsRequestId: String? = null
    /** Last voice whose OrtSession we are keeping warm (same-voice multi-chunk speak). */
    @Volatile private var warmTtsModelId: String? = null

    fun cancelInference(requestId: String) {
        activeJobs.remove(requestId)?.cancel()
        ttsJobs.remove(requestId)?.cancel()
        if (activeTtsRequestId == requestId) activeTtsRequestId = null
    }

    /** Cancel any in-flight TTS jobs so only one Piper synth runs at a time. */
    private fun cancelOtherTtsJobs(exceptRequestId: String) {
        for ((id, job) in ttsJobs.entries.toList()) {
            if (id != exceptRequestId) {
                Log.i(TAG, "Cancelling duplicate TTS job $id (single-flight; keeping $exceptRequestId)")
                job.cancel()
                ttsJobs.remove(id)
                activeJobs.remove(id)?.cancel()
            }
        }
    }

class PipedCallback(
    val callback: IInferenceCallback,
    val tokenPipe: ParcelFileDescriptor?
) {
    val writer: TokenPipeWriter? = tokenPipe?.let {
        TokenPipeWriter(TokenPipeHelper.openOutputStream(it))
    }

    fun onRoutingDecided(route: String) {
        try { callback.onRoutingDecided(route) } catch (_: Exception) {}
    }

    fun onToken(token: String) {
        try {
            writer?.writeChunk(token)
        } catch (e: Exception) {
            Log.w("InferencePipeline", "Pipe writeChunk error: ${e.message}")
        }
    }

    fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int, durationMs: Long = 0L) {
        try {
            writer?.writeComplete(promptTokens, completionTokens, durationMs, finishReason)
        } catch (_: Exception) {}
        try {
            writer?.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onComplete(finishReason, promptTokens, completionTokens)
        } catch (_: Exception) {}
    }

    fun onError(errorCode: Int, errorMessage: String) {
        try {
            writer?.writeError(errorCode, errorMessage)
        } catch (_: Exception) {}
        try {
            writer?.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onError(errorCode, errorMessage)
        } catch (_: Exception) {}
    }

    fun onParamsAcknowledged(ack: InferenceAck) {
        try {
            callback.onParamsAcknowledged(ack)
        } catch (_: Exception) {}
    }
}

    suspend fun executeApprovedInference(
        appInfo: AuthorizedApp,
        request: InferenceRequest,
        callback: IInferenceCallback,
        scope: CoroutineScope,
        onInferenceStarted: () -> Unit,
        onInferenceFinished: () -> Unit,
        frame: FrameMemoryHelper.MappedFrame? = null,
        tokenPipe: ParcelFileDescriptor? = null
    ) {
        val piped = PipedCallback(callback, tokenPipe)
        // 1. Check Modality Kill-Switch
        if (!app.lifecycleManager.checkModalityAllowed(request.modality)) {
            frame?.close()
            piped.onError(
                BindXError.ERROR_MODALITY_DISABLED,
                "Modality ${request.modality} is disabled by user policy."
            )
            return
        }

        // 2. Check App Allowed Modality
        if (!appInfo.allowsModality(request.modality)) {
            frame?.close()
            piped.onError(
                BindXError.ERROR_FORBIDDEN,
                "Application is not authorized for modality: ${request.modality}"
            )
            return
        }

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
            }
            return
        }

        // 3. Check if any compatible local models are available
        val allIndexed = app.syncIndexedModels().filter { it.isAvailable && Modality.isUsable(it.modality) }
        val targetModality = request.modality.trim().uppercase()
        var availableModels = allIndexed.filter { m ->
            m.modality.equals(request.modality, ignoreCase = true) ||
                (targetModality in listOf("TEXT_LLM", "TEXT") && m.modality.contains("TEXT", ignoreCase = true)) ||
                m.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.contains(targetModality)
        }
        if (availableModels.isEmpty() && request.modality.contains("TEXT", ignoreCase = true)) {
            availableModels = allIndexed.filter { it.modality.contains("TEXT", ignoreCase = true) }
        }

        if (availableModels.isEmpty() && !request.allowCloudFallback && request.modality != Modality.TTS && request.modality != Modality.TEXT_TO_IMAGE) {
            frame?.close()
            onInferenceFinished()
            consentManager.postNoModelsNotification(request.modality)
            piped.onError(
                BindXError.ERROR_NOT_FOUND,
                "No installed model found for modality '${request.modality}'. Please open BindX to configure or import a model."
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
        // Pipe should already be resolved in BindXService.handleInference
        // If still present (direct pipeline call), resolve with hard failure
        val effectiveRequest = if (request.promptPipe != null) {
            try {
                TextPipeHelper.resolveRequest(request)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Pipe resolve failed in pipeline for ${request.requestId}: ${e.message}", e)
                frame?.close()
                onInferenceFinished()
                piped.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed to read large prompt from pipe: ${e.message}"
                )
                return
            }
        } else {
            request
        }

        var completedNormally = false
        val job = scope.launch {
            try {
                val request = effectiveRequest
                app.lifecycleManager.onInferenceStarted()

                val selectedModel = if (request.modality == Modality.TTS) {
                    // Prefer exact preferredModelId; never silently bind another voice's ONNX+map.
                    val preferred = request.preferredModelId?.takeIf { it.isNotBlank() }
                        ?.let { id -> availableModels.find { it.modelId == id } }
                    preferred
                        ?: availableModels.find { it.modelId.contains("ryan", ignoreCase = true) }
                        ?: availableModels.find { it.modelId.contains("amy", ignoreCase = true) }
                        ?: availableModels.find { it.modelId.contains("medium", ignoreCase = true) }
                        ?: availableModels.firstOrNull()
                } else if (request.modality == Modality.TEXT_TO_IMAGE) {
                    val preferred = request.preferredModelId?.takeIf { it.isNotBlank() }
                        ?.let { id -> availableModels.find { it.modelId == id && it.modality == Modality.TEXT_TO_IMAGE } }
                    preferred
                        ?: availableModels.find { it.modality == Modality.TEXT_TO_IMAGE && (it.modelId.contains("qnn", ignoreCase = true) || it.modelId == "stable_diffusion_v1_5" || it.fileUriString.contains("qnn", ignoreCase = true) || it.fileUriString.endsWith(".bin", ignoreCase = true)) }
                        ?: availableModels.find { it.modality == Modality.TEXT_TO_IMAGE }
                } else if (!request.preferredModelId.isNullOrBlank()) {
                    availableModels.find { it.modelId == request.preferredModelId } ?: availableModels.firstOrNull()
                } else {
                    availableModels.firstOrNull()
                }

                if (request.modality == Modality.TEXT_TO_IMAGE) {
                    executeImageGeneration(request, selectedModel, appInfo, piped, startTime)
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.TTS) {
                    executeTtsInference(request, selectedModel, appInfo, piped, startTime)
                    completedNormally = true
                    return@launch
                }

                if (request.modality == Modality.STT) {
                    executeSttInference(request, selectedModel, appInfo, piped, startTime)
                    completedNormally = true
                    return@launch
                }

                executeTextInference(request, selectedModel, appInfo, piped, startTime, frame)
                completedNormally = true
            } catch (e: CancellationException) {
                if (!completedNormally) {
                    // Top-level abort logging safety net - ensures Inspector sees aborted prompt + partial tokens
                    Log.i(TAG, "Inference job cancelled requestId=${request.requestId} session=${request.sessionId} - logging with NonCancellable")
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            app.database.inferenceAuditDao().insertLog(
                                InferenceAuditLog(
                                    requestId = request.requestId,
                                    sessionId = request.sessionId ?: "",
                                    packageName = appInfo.packageName,
                                    appName = appInfo.appName,
                                    modality = request.modality,
                                    promptText = request.prompt,
                                    responseText = "[ABORTED: user cancelled - job terminated before execute* could log partial]\n\nRequestId: ${request.requestId}",
                                    systemPrompt = request.systemPrompt,
                                    promptTokens = (request.prompt.length / 4).coerceAtLeast(1),
                                    completionTokens = 0,
                                    routeUsed = "ABORTED [user stop]",
                                    durationMs = System.currentTimeMillis() - startTime
                                )
                            )
                        }
                    } catch (_: Exception) {
                        Log.e(TAG, "Failed to log outer abort")
                    }
                    try {
                        piped.onError(BindXError.ERROR_CANCELLED, "Inference cancelled by user")
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                piped.onError(BindXError.ERROR_INTERNAL, e.message ?: "Unknown error during inference")
            } finally {
                frame?.close()
                deathRecipient?.let {
                    try {
                        callback.asBinder().unlinkToDeath(it, 0)
                    } catch (_: Exception) {}
                }
                activeJobs.remove(request.requestId)
                onInferenceFinished()
                app.lifecycleManager.onInferenceFinished()
            }
        }

        activeJobs[request.requestId] = job
    }

    private suspend fun executeTextInference(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        frame: FrameMemoryHelper.MappedFrame? = null
    ) {
        val tuningPrefs = ModelTuningPrefs.prefs(context)
        val accelPref = ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, selectedModel?.modelId)

        // Residency: keep last-used LLM + Piper warm when possible.
        // Evict ONNX only when we must load a *new* GGUF or different acceleration target (headroom / LMKD). If the LLM is
        // already resident, Piper stays warm for post-reply or overlapping sentence TTS.
        val llamaEngine = (app.nativeEngine as? org.bindx.runtime.engine.CompositeInferenceEngine)?.llamaEngine
        val projectorUri = selectedModel?.pairedProjectorUriString
        val projectorCurrent = if (projectorUri.isNullOrBlank()) {
            llamaEngine?.isMmprojResident() != true
        } else {
            llamaEngine?.isMmprojResident() == true && llamaEngine.loadedProjectorUri() == projectorUri
        }
        val isModelCurrent = selectedModel != null &&
            app.lifecycleManager.loadedModelId == selectedModel.modelId &&
            app.lifecycleManager.loadedAccelerationPreference == accelPref &&
            app.nativeEngine.isReady() &&
            projectorCurrent
        if (!isModelCurrent) {
            try {
                Log.i(TAG, "Evicting ONNX before new LLM load (pressure / headroom)")
                app.onnxEngine.unloadAll()
                warmTtsModelId = null
            } catch (e: Exception) {
                Log.w(TAG, "ONNX unload before LLM skipped: ${e.message}")
            }
        } else {
            Log.i(TAG, "LLM already resident (${selectedModel?.modelId}, accel=$accelPref); keeping warm Piper if any")
        }

        if (selectedModel != null) {
            if (!isModelCurrent) {
                try {
                    Log.i(TAG, "Loading model: ${selectedModel.displayName} (${selectedModel.modelId}, accel=$accelPref)")
                    val uri = Uri.parse(selectedModel.fileUriString)
                    val fd = app.safModelLoader.openNativeFd(uri)
                    val nCtx = ModelTuningPrefs.resolveNCtx(tuningPrefs, selectedModel.modelId)
                    val nThreads = ModelTuningPrefs.resolveThreads(tuningPrefs, selectedModel.modelId)
                    val topK = ModelTuningPrefs.resolveTopK(tuningPrefs, selectedModel.modelId)
                    val topP = ModelTuningPrefs.resolveTopP(tuningPrefs, selectedModel.modelId)
                    val temperature = ModelTuningPrefs.resolveTemperature(
                        tuningPrefs,
                        selectedModel.modelId,
                        request.textParams?.temperature
                    ).value
                    val format = when {
                        selectedModel.fileUriString.endsWith(".litertlm", ignoreCase = true) ||
                        selectedModel.fileUriString.endsWith(".tflite", ignoreCase = true) ->
                            org.bindx.runtime.engine.ModelFormat.LITERT_BUNDLE
                        selectedModel.fileUriString.endsWith(".bin", ignoreCase = true) ||
                        selectedModel.fileUriString.endsWith(".serialized.bin", ignoreCase = true) ->
                            org.bindx.runtime.engine.ModelFormat.QNN_SERIALIZED_BIN
                        else -> org.bindx.runtime.engine.ModelFormat.GGUF
                    }
                    val config = org.bindx.runtime.engine.EngineConfig(
                        contextLength = nCtx,
                        threadCount = nThreads,
                        temperature = temperature,
                        topP = topP,
                        topK = topK,
                        modelFormat = format,
                        modelUri = selectedModel.fileUriString,
                        accelerationPreference = accelPref,
                        projectorUri = if (format == org.bindx.runtime.engine.ModelFormat.GGUF) {
                            selectedModel.pairedProjectorUriString
                        } else {
                            null
                        }
                    )
                    Log.i(TAG, "Attempting loadModel (fd=$fd, size=${selectedModel.sizeBytes}, format=$format, accel=$accelPref, nCtx=$nCtx, nThreads=$nThreads, topK=$topK, temp=$temperature, mmproj=${config.projectorUri != null})")
                    val loaded = app.nativeEngine.loadModel(fd, selectedModel.sizeBytes, config)
                    if (loaded) {
                        app.lifecycleManager.setModelLoaded(selectedModel.modelId, selectedModel.modality, selectedModel.tier, accelPref)
                    } else {
                        Log.e(TAG, "Native loadModel returned false for: ${selectedModel.modelId}")
                        callback.onError(BindXError.ERROR_INTERNAL, "Failed to load model '${selectedModel.displayName}' into native engine.")
                        return
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error loading model via JNI: ${e.message}", e)
                    callback.onError(BindXError.ERROR_INTERNAL, "Error loading model '${selectedModel.displayName}': ${e.message}")
                    return
                }
            }
        }

        // Decide route label using HardwareAssetMatrix
        val modelName = selectedModel?.displayName ?: "On-Device Neural Engine"
        val activeEngineName = (app.nativeEngine as? org.bindx.runtime.engine.CompositeInferenceEngine)?.activeEngineName
        val isNpuActive = activeEngineName?.contains("NPU", ignoreCase = true) == true
        val optReport = org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
            modelUriOrPath = selectedModel?.fileUriString ?: "",
            hasSidecar = selectedModel?.hasSidecar ?: false,
            isQnnActive = isNpuActive,
            modality = selectedModel?.modality ?: request.modality,
            activeBackend = activeEngineName
        )
        val route = optReport.formatRouteLabel(modelName)
        callback.onRoutingDecided(route)

        val responseBuilder = StringBuilder()
        var completionTokens = 0
        val prompt = request.prompt

        // Hub Model Tuning prefs (per modelId) — App->Hub + Important! (ENG-05.2.3)
        val modelId = selectedModel?.modelId
        val askedText = request.textParams
        val resolvedMax = ModelTuningPrefs.resolveMaxTokens(tuningPrefs, modelId, askedText?.maxTokens)
        val resolvedTemp = ModelTuningPrefs.resolveTemperature(tuningPrefs, modelId, askedText?.temperature)
        val maxTokens = resolvedMax.value
        val temperature = resolvedTemp.value
        val applyChatTemplate = askedText?.applyChatTemplate ?: true
        val topK = ModelTuningPrefs.resolveTopK(tuningPrefs, modelId)
        val topP = ModelTuningPrefs.resolveTopP(tuningPrefs, modelId)
        Log.i(TAG, "TEXT_LLM sampling model=$modelId maxTokens=$maxTokens temp=$temperature topK=$topK topP=$topP applyChatTemplate=$applyChatTemplate")
        emitInferenceAckIfNeeded(
            callback = callback,
            request = request,
            selectedModelId = modelId,
            selectedModelTier = selectedModel?.tier,
            textResolutions = listOf(resolvedMax to "maxTokens", resolvedTemp to "temperature"),
            imageResolutions = emptyList(),
            providedText = TextGenerationParams(
                temperature = temperature,
                maxTokens = maxTokens,
                applyChatTemplate = applyChatTemplate
            ),
            providedImage = null
        )

        val batcher = AdaptiveTokenMicroBatcher { chunk ->
            try {
                callback.onToken(chunk)
                true
            } catch (_: Exception) {
                false
            }
        }

        if (!app.nativeEngine.isReady()) {
            callback.onError(BindXError.ERROR_INTERNAL, "Inference engine is not ready or resident.")
            return
        }

        val composite = app.nativeEngine as? org.bindx.runtime.engine.CompositeInferenceEngine
        val active = composite?.activeEngine ?: app.nativeEngine
        val activeLlama = active as? org.bindx.runtime.engine.LlamaEngine
        val activeLiteRt = active as? org.bindx.runtime.engine.LiteRtLlmEngine
        val liteRtCanSee = frame != null && activeLiteRt != null
        val llamaCanSee = frame != null && activeLlama != null && activeLlama.isMmprojResident()
        if (frame != null && !liteRtCanSee && !llamaCanSee) {
            Log.e(TAG, "TEST_ENG_12_3_NO_PROJECTOR")
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "Attached image needs a LiteRT model or a loaded llama.cpp projector."
            )
            return
        }
        if (frame != null) {
            Log.i(TAG, "TEST_ENG_12_3_FRAME ${frame.width}x${frame.height}")
        }
        if (applyChatTemplate && activeLlama != null && activeLlama.getChatTemplate() == null) {
            Log.e(TAG, "Model lacks embedded chat template and standard control tokens in vocabulary")
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "Model '${selectedModel?.displayName ?: selectedModel?.modelId}' does not embed a chat template in its GGUF metadata and lacks recognized chat delimiter tokens."
            )
            return
        }

        // Real on-device neural generation via active engine (QNN or Llama)
        // Log aborted turns so Inspector shows prompt/response even when user stops
        var abortedByUser = false
        val success = try {
            withContext(Dispatchers.IO) {
                var generatedAny = false
                try {
                    if (liteRtCanSee) {
                        activeLiteRt!!.streamWithImage(
                            prompt = prompt,
                            rgba = frame!!.pixels,
                            width = frame.width,
                            height = frame.height
                        ) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            batcher.offer(token)
                        }
                    } else if (activeLlama != null) {
                        activeLlama.generate(
                            prompt = prompt,
                            maxTokens = maxTokens,
                            temperature = temperature,
                            topK = topK,
                            topP = topP,
                            frame = frame?.pixels,
                            frameWidth = frame?.width ?: 0,
                            frameHeight = frame?.height ?: 0,
                            applyChatTemplate = applyChatTemplate
                        ) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            batcher.offer(token)
                        }
                    } else {
                        app.nativeEngine.streamInference(prompt) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            batcher.offer(token)
                        }
                        generatedAny
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Generation failed: ${e.message}", e)
                    false
                }
            }
        } catch (e: CancellationException) {
            abortedByUser = true
            Log.i(TAG, "TEXT_LLM aborted by user session=${request.sessionId} request=${request.requestId} partialChars=${responseBuilder.length}")
            try { batcher.flush() } catch (_: Exception) {}
            false
        }

        if (abortedByUser) {
            // Ensure Inspector logs the aborted turn with partial AIDL tokens + [ABORTED: reason]
            // Use NonCancellable so DB insert survives the cancelled job
            val partialResponse = responseBuilder.toString()
            val duration = System.currentTimeMillis() - startTime
            val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
            val compTokens = (responseBuilder.length / 4).coerceAtLeast(1)
            val auditText = when {
                partialResponse.isBlank() -> "[Generation stopped by user]\n\n[ABORTED: user cancelled before first token]"
                else -> formatAuditResponseText(partialResponse) + "\n\n[ABORTED: user cancelled after ${responseBuilder.length} chars / ${completionTokens} tokens]"
            }
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    app.database.inferenceAuditDao().insertLog(
                        InferenceAuditLog(
                            requestId = request.requestId,
                            sessionId = request.sessionId ?: "",
                            packageName = appInfo.packageName,
                            appName = appInfo.appName,
                            modality = request.modality,
                            promptText = request.prompt, // <-- ALWAYS log prompt even on abort
                            responseText = auditText, // <-- tokens sent over AIDL/IPC before cancel + marker
                            systemPrompt = request.systemPrompt,
                            promptTokens = promptTokens,
                            completionTokens = compTokens,
                            routeUsed = "$route [ABORTED: user stop]",
                            durationMs = duration
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to audit aborted turn: ${e.message}")
            }
            try {
                callback.onError(BindXError.ERROR_CANCELLED, "Generation stopped by user")
            } catch (_: Exception) {}
            return
        }

                // Guarantee any remaining buffered tokens are flushed on completion
        batcher.flush()

        val rawResponse = responseBuilder.toString()
        val outcome = TextInferenceOutcome.fromGenerate(success, rawResponse)
        val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
        val duration = System.currentTimeMillis() - startTime

        if (!outcome.isSuccess) {
            // Never silent-fail: audit the error turn, then always notify the client.
            Log.e(TAG, "TEXT_LLM empty/failed generate session=${request.sessionId} request=${request.requestId}")
            val failureMessage = if (frame != null && liteRtCanSee) {
                "Could not read the attached image with the LiteRT vision encoder."
            } else if (frame != null) {
                "Could not read the attached image with the loaded vision projector."
            } else {
                outcome.errorMessage ?: TextInferenceOutcome.EMPTY_TOKENS_MESSAGE
            }
            app.database.inferenceAuditDao().insertLog(
                InferenceAuditLog(
                    requestId = request.requestId,
                    sessionId = request.sessionId ?: "",
                    packageName = appInfo.packageName,
                    appName = appInfo.appName,
                    modality = request.modality,
                    promptText = request.prompt,
                    responseText = "[ERROR] $failureMessage",
                    systemPrompt = request.systemPrompt,
                    promptTokens = promptTokens,
                    completionTokens = 0,
                    routeUsed = route,
                    durationMs = duration
                )
            )
            callback.onError(
                BindXError.ERROR_INTERNAL,
                failureMessage
            )
            return
        }

        // Audit logging - store salvaged visible answer so Inspector is not blank
        // when the whole reply landed inside an unclosed think block.
        val auditResponseText = formatAuditResponseText(rawResponse)
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = request.prompt,
                responseText = auditResponseText,
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = route,
                durationMs = duration
            )
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong()
        )

        activeJobs.remove(request.requestId)

        callback.onComplete("STOP", promptTokens, completionTokens, duration)
    }

    private suspend fun executeImageGeneration(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long
    ) {
        if (selectedModel == null) {
            activeJobs.remove(request.requestId)
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "No text-to-image model found on device."
            )
            return
        }

        val modelName = selectedModel.displayName
        val route = modelName
        callback.onRoutingDecided(route)

        // Sequential memory staging: Only evict resident LLM if mobile RAM is under pressure
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val isUnderPressure = memInfo.lowMemory || (memInfo.availMem < 1_500_000_000L)
        if (isUnderPressure) {
            Log.i(TAG, "Sequential memory staging: Memory under pressure (availMem=${memInfo.availMem / (1024 * 1024)}MB, lowMemory=${memInfo.lowMemory}). Evicting resident LLM.")
            try {
                app.nativeEngine.unload()
                app.lifecycleManager.evictModel()
            } catch (e: Exception) {
                Log.w(TAG, "Error evicting LLM: ${e.message}")
            }
        } else {
            Log.i(TAG, "Sequential memory staging: Sufficient RAM (availMem=${memInfo.availMem / (1024 * 1024)}MB). Keeping resident LLM warm.")
        }

        var fdToClose: ParcelFileDescriptor? = null
        val uri = Uri.parse(selectedModel.fileUriString)
        val resolvedPath = if (uri.scheme == "content") {
            try {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    fdToClose = pfd
                    "/proc/self/fd/${pfd.fd}"
                } else null
            } catch (e: Exception) {
                Log.w(TAG, "Failed opening fd for content URI: ${e.message}")
                null
            }
        } else if (uri.scheme == "file") {
            uri.path
        } else {
            selectedModel.fileUriString
        }

        if (resolvedPath == null || (!resolvedPath.startsWith("/proc/self/fd/") && !File(resolvedPath).canRead())) {
            activeJobs.remove(request.requestId)
            try { fdToClose?.close() } catch (_: Exception) {}
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "Could not open model file for '${selectedModel.displayName}': ${selectedModel.fileUriString}"
            )
            return
        }

        val tuningPrefs = ModelTuningPrefs.prefs(context)
        val askedImage = request.imageParams
        val resolvedSteps = ModelTuningPrefs.resolveDiffusionStepsDetailed(
            tuningPrefs, selectedModel.modelId, askedImage?.steps ?: 0
        )
        val resolvedCfg = ModelTuningPrefs.resolveDiffusionCfgDetailed(
            tuningPrefs, selectedModel.modelId, askedImage?.cfgScale ?: 0f
        )
        val resolvedNeg = ModelTuningPrefs.resolveNegativePromptDetailed(
            tuningPrefs, selectedModel.modelId, askedImage?.negativePrompt
        )
        val resolvedSeed = ModelTuningPrefs.resolveDiffusionSeedDetailed(
            tuningPrefs, selectedModel.modelId, askedImage?.seed ?: 0L
        )
        val steps = resolvedSteps.value
        val cfgScale = resolvedCfg.value
        val negativePrompt = resolvedNeg.value
        val seed = resolvedSeed.value
        val inspectAllSteps = ModelTuningPrefs.resolveInspectAllSteps(
            tuningPrefs, selectedModel.modelId, askedImage?.inspectAllSteps == true
        )
        emitInferenceAckIfNeeded(
            callback = callback,
            request = request,
            selectedModelId = selectedModel.modelId,
            selectedModelTier = selectedModel.tier,
            textResolutions = emptyList(),
            imageResolutions = listOf(
                resolvedSteps to "steps",
                resolvedCfg to "cfgScale",
                resolvedSeed to "seed",
                resolvedNeg to "negativePrompt"
            ),
            providedText = null,
            providedImage = ImageGenerationParams(
                steps = steps,
                cfgScale = cfgScale,
                seed = seed,
                negativePrompt = negativePrompt,
                inspectAllSteps = inspectAllSteps
            )
        )

        val isQnn = selectedModel.fileUriString.endsWith(".bin", ignoreCase = true) ||
            selectedModel.fileUriString.contains("qnn", ignoreCase = true) ||
            selectedModel.modelId.contains("qnn", ignoreCase = true) ||
            selectedModel.displayName.contains("qnn", ignoreCase = true) ||
            (resolvedPath != null && (File(resolvedPath).isDirectory || File(resolvedPath).name == "text_encoder.bin"))

        val bitmap = if (isQnn) {
            val modelDir = if (resolvedPath != null && File(resolvedPath).isDirectory) {
                resolvedPath
            } else if (resolvedPath != null) {
                File(resolvedPath).parent ?: resolvedPath
            } else {
                "/sdcard/Documents/LLM Models/sd15-qnn"
            }
            Log.i(TAG, "Routing image diffusion to Qualcomm QNN HTP NPU: modelDir=$modelDir (steps=$steps, cfg=$cfgScale, seed=$seed)")
            val loaded = try {
                app.qnnEngine.loadDiffusionModel(modelDir)
            } catch (e: Exception) {
                Log.e(TAG, "Failed loading QNN diffusion model: ${e.message}", e)
                false
            } finally {
                try { fdToClose?.close() } catch (_: Exception) {}
            }
            if (!loaded) {
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed initializing QNN Stable Diffusion context for $modelDir"
                )
                return
            }
            try {
                val progressListener = DiffusionProgressListener { step, totalSteps, previewRgba ->
                    val done = step + 1
                    val pct = ((done * 100) / totalSteps.coerceAtLeast(1)).coerceIn(0, 100)
                    // ENG-05.2.1 wire over existing token pipe (control markers + markdown)
                    callback.onToken(
                        "<!--bindx:diff-progress step=$done total=$totalSteps pct=$pct-->\n" +
                            "*Generating… $pct% (step $done/$totalSteps)*\n"
                    )
                    if (previewRgba != null && previewRgba.size == 512 * 512 * 4) {
                        try {
                            val bmp = android.graphics.Bitmap.createBitmap(
                                512, 512, android.graphics.Bitmap.Config.ARGB_8888
                            )
                            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(previewRgba))
                            val baos = ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 55, baos)
                            bmp.recycle()
                            val b64 = android.util.Base64.encodeToString(
                                baos.toByteArray(), android.util.Base64.NO_WRAP
                            )
                            callback.onToken(
                                "<!--bindx:diff-preview step=$done-->\n" +
                                    "![preview](data:image/jpeg;base64,$b64)\n"
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "ENG-05.2.1 preview encode failed: ${e.message}")
                        }
                    }
                    true
                }
                Log.i(
                    TAG,
                    "ENG-05.2.1 progressive previews inspectAllSteps=$inspectAllSteps steps=$steps"
                )
                app.qnnEngine.generateImage(
                    prompt = request.prompt,
                    steps = steps,
                    seed = seed,
                    cfgScale = cfgScale,
                    negativePrompt = negativePrompt,
                    inspectAllSteps = inspectAllSteps,
                    progressListener = progressListener
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error generating image via QNN NPU: ${e.message}", e)
                null
            }
        } else {
            if (!org.bindx.runtime.engine.StableDiffusionEngine.isNativeAvailable) {
                try { fdToClose?.close() } catch (_: Exception) {}
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Vulkan Stable Diffusion native is paused (bindx.buildSd=false). Use a QNN image model, or set bindx.buildSd=true and rebuild."
                )
                return
            }

            val nThreads = ModelTuningPrefs.resolveThreads(
                tuningPrefs,
                selectedModel.modelId,
                fallback = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            )

            val loaded = try {
                app.sdEngine.load(resolvedPath, nThreads)
            } catch (e: Exception) {
                Log.e(TAG, "Failed loading Stable Diffusion model: ${e.message}", e)
                false
            } finally {
                try { fdToClose?.close() } catch (_: Exception) {}
            }

            if (!loaded) {
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed initializing Stable Diffusion context for $resolvedPath"
                )
                return
            }

            try {
                // Native 512x512 resolution for proper UNet spatial self-attention
                app.sdEngine.txt2img(
                    prompt = request.prompt,
                    negativePrompt = negativePrompt,
                    steps = steps,
                    width = 512,
                    height = 512,
                    seed = seed
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error generating image: ${e.message}", e)
                null
            }
        }

        if (bitmap == null) {
            activeJobs.remove(request.requestId)
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "Stable Diffusion inference failed to sample image."
            )
            return
        }

        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 90, baos)
        val imageBytes = baos.toByteArray()

        // Create on-device image asset directory
        val imagesDir = File(context.getExternalFilesDir(null), "generated_images")
        if (!imagesDir.exists()) imagesDir.mkdirs()
        val imageFile = File(imagesDir, "img_${System.currentTimeMillis()}.png")

        try {
            FileOutputStream(imageFile).use { out ->
                out.write(imageBytes)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing image to external files dir: ${e.message}")
        }
        bitmap.recycle()

        val base64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        val imageMarkdown = "![${request.prompt}](data:image/png;base64,$base64)\n\n"
        callback.onToken(imageMarkdown)

        val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
        val completionTokens = 4
        val duration = System.currentTimeMillis() - startTime
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = request.prompt,
                responseText = imageMarkdown,
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = route,
                durationMs = duration
            )
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong()
        )

        activeJobs.remove(request.requestId)

        callback.onComplete("STOP", promptTokens, completionTokens, duration)
    }

    private suspend fun executeTtsInference(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long
    ) {
        val modelName = selectedModel?.displayName ?: "Piper Neural TTS (ONNX)"
        val route = "$modelName (ONNX/VITS)"
        callback.onRoutingDecided(route)

        val modelUri = selectedModel?.fileUriString?.let { Uri.parse(it) }
        val modelId = selectedModel?.modelId ?: "piper_tts"

        // Single-flight: kill duplicate concurrent Piper synths (same prompt appeared twice in logcat).
        cancelOtherTtsJobs(request.requestId)
        activeTtsRequestId = request.requestId
        ttsJobs[request.requestId] = coroutineContext[Job]!!

        // Drop work if the spoke already cancelled this request (single-flight / barge-in).
        coroutineContext.ensureActive()

        Log.i(
            TAG,
            "TTS start requestId=${request.requestId} modelId=$modelId uri=$modelUri " +
                "promptChars=${request.prompt.length} preferred=${request.preferredModelId}"
        )

        // Keep OrtSession warm across sentence chunks of the same voice.
        // Unload only: new LLM loadModel, idle timeout, cancel, voice change, or invalidate-on-failure.
        if (warmTtsModelId != null && warmTtsModelId != modelId) {
            Log.i(TAG, "TTS voice change $warmTtsModelId -> $modelId; unloading previous session")
            try { app.onnxEngine.unload(warmTtsModelId!!) } catch (_: Exception) {}
            warmTtsModelId = null
        }

        val audioFile = try {
            // Defense in depth: sanitize again on hub (spoke also sanitizes display≠synth).
            val file = app.piperTtsEngine.synthesizeToFile(request.prompt, modelUri, modelId)
            warmTtsModelId = modelId
            if (app.onnxEngine.isResident(modelId)) {
                Log.i(TAG, "TTS keep-warm modelId=$modelId (no per-chunk unload)")
            }
            file
        } catch (e: CancellationException) {
            // Log aborted TTS turn - prompt + [ABORTED] marker, survives cancellation via NonCancellable
            Log.i(TAG, "TTS aborted by user requestId=${request.requestId}")
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    app.database.inferenceAuditDao().insertLog(
                        InferenceAuditLog(
                            requestId = request.requestId,
                            sessionId = request.sessionId ?: "",
                            packageName = appInfo.packageName,
                            appName = appInfo.appName,
                            modality = request.modality,
                            promptText = request.prompt,
                            responseText = "[TTS stopped by user]\n\n[ABORTED: user cancelled]",
                            systemPrompt = request.systemPrompt,
                            promptTokens = (request.prompt.length / 4).coerceAtLeast(1),
                            completionTokens = 1,
                            routeUsed = "$route (ABORTED)",
                            durationMs = System.currentTimeMillis() - startTime
                        )
                    )
                }
            } catch (_: Exception) {}
            throw e
        } catch (e: org.bindx.runtime.engine.PiperTtsEngine.MissingConfigException) {
            Log.e(TAG, "Piper TTS config missing for '$modelId': ${e.message}")
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                e.message
                    ?: "Piper voice JSON sidecar missing phoneme_id_map. Place .json next to the .onnx (same folder)."
            )
            return
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Piper TTS failed for '$modelId': ${e.message}", e)
            app.onnxEngine.invalidate(modelId, e.message ?: "IllegalStateException")
            warmTtsModelId = null
            callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Piper TTS failed")
            return
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM during TTS for '$modelId' — fail loud", e)
            app.onnxEngine.invalidate(modelId, "OOM")
            warmTtsModelId = null
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "Piper TTS OOM for '$modelId'. On-device LLM+TTS parallel is unsafe under memory pressure."
            )
            return
        } finally {
            ttsJobs.remove(request.requestId)
            if (activeTtsRequestId == request.requestId) activeTtsRequestId = null
        }

        coroutineContext.ensureActive()

        val audioBytes = audioFile.readBytes()
        val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)

        // Stream synthesized audio in 32KB chunks to safely avoid Android Binder TransactionTooLargeException
        val header = "data:audio/wav;base64,"
        val chunkSize = 32768
        callback.onToken(header)
        var offset = 0
        while (offset < base64Audio.length) {
            coroutineContext.ensureActive()
            val end = (offset + chunkSize).coerceAtMost(base64Audio.length)
            callback.onToken(base64Audio.substring(offset, end))
            offset = end
        }

        val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
        val completionTokens = (audioBytes.size / 1024).coerceAtLeast(1)
        val duration = System.currentTimeMillis() - startTime
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = request.prompt,
                responseText = "[WAV Audio: ${audioBytes.size} bytes, file: ${audioFile.absolutePath}]",
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = route,
                durationMs = duration
            )
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong()
        )

        activeJobs.remove(request.requestId)

        callback.onComplete("STOP", promptTokens, completionTokens)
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
        timestampMs: Long
    ) {
        val modality = request.modality.ifBlank { "STT" }
        val auditPrompt = if (modality.trim().equals(Modality.STT, ignoreCase = true)) {
            if (request.prompt.isBlank()) {
                ""
            } else {
                AuditRetention.retainSttAudioForAudit(app, request.prompt, request.requestId)
            }
        } else {
            request.prompt
        }
        val ts = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId.ifBlank { "client_${System.currentTimeMillis()}" },
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = modality,
                promptText = auditPrompt,
                responseText = responseText,
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = routeUsed?.takeIf { it.isNotBlank() } ?: "Client audit",
                durationMs = durationMs,
                timestamp = ts
            )
        )
        Log.i(TAG, "recordClientAudit ${appInfo.packageName} $modality session=${request.sessionId} dur=${durationMs}ms")
    }

    private suspend fun executeSttInference(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long
    ) {
        val modelName = selectedModel?.displayName ?: "Whisper Tiny"
        val route = "$modelName (whisper.cpp)"
        callback.onRoutingDecided(route)

        if (selectedModel == null) {
            callback.onError(BindXError.ERROR_NOT_FOUND, "No Whisper STT model is installed.")
            return
        }

        val pcm = WavPcm.decodePrompt(request.prompt)
        if (pcm == null || pcm.samples.isEmpty()) {
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "STT prompt must be a data:audio/wav;base64, payload."
            )
            return
        }

        val uri = Uri.parse(selectedModel.fileUriString)
        val rawFile = if (uri.scheme == "file") File(uri.path ?: "") else null
        val filePath = if (rawFile != null && rawFile.exists() && rawFile.canRead()) rawFile.absolutePath else null
        var fd = -1
        if (filePath == null) {
            fd = try {
                app.safModelLoader.openNativeFd(uri)
            } catch (e: Exception) {
                Log.e(TAG, "STT openNativeFd failed: ${e.message}")
                -1
            }
        }
        val loaded = app.whisperEngine.load(filePath, fd, selectedModel.modelId)
        if (fd >= 0) {
            try {
                android.os.ParcelFileDescriptor.adoptFd(fd).close()
            } catch (_: Exception) {}
        }
        if (!loaded) {
            callback.onError(BindXError.ERROR_INTERNAL, "Failed to load Whisper model ${selectedModel.modelId}.")
            return
        }

        val nThreads = ModelTuningPrefs.resolveThreads(
            ModelTuningPrefs.prefs(context),
            selectedModel.modelId
        )
        val transcript = app.whisperEngine.transcribe(pcm.samples, nThreads)
        if (transcript.isNullOrBlank()) {
            callback.onError(BindXError.ERROR_INTERNAL, "Whisper produced an empty transcript.")
            return
        }

        callback.onToken(transcript)

        val promptTokens = (pcm.samples.size / WavPcm.WHISPER_RATE).coerceAtLeast(1)
        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
        val duration = System.currentTimeMillis() - startTime
        val auditPrompt = AuditRetention.retainSttAudioForAudit(app, request.prompt, request.requestId)
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = auditPrompt,
                responseText = transcript,
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = route,
                durationMs = duration
            )
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong()
        )

        activeJobs.remove(request.requestId)

        callback.onComplete("STOP", promptTokens, completionTokens, duration)
    }

    /**
     * Ensure Inspector can show a spoken/visible answer even when models bury it
     * inside think tags. Reconstructs think+answer when salvage finds a visible part.
     */
    private fun formatAuditResponseText(raw: String): String {
        if (raw.isBlank()) return raw
        val (thinking, answer) = splitThinkingTrace(raw)
        if (answer.isNotBlank()) {
            return if (!thinking.isNullOrBlank()) {
                "<think>\n$thinking\n</think>\n$answer"
            } else {
                answer
            }
        }
        return raw
    }

    /**
     * Emit [IInferenceCallback.onParamsAcknowledged] when asked!=provided for params or model/tier.
     * Safe no-op when nothing differs. ENG-05.2.3.
     */
    private fun emitInferenceAckIfNeeded(
        callback: PipedCallback,
        request: InferenceRequest,
        selectedModelId: String?,
        selectedModelTier: String?,
        textResolutions: List<Pair<ModelTuningPrefs.ResolvedScalar<*>, String>>,
        imageResolutions: List<Pair<ModelTuningPrefs.ResolvedScalar<*>, String>>,
        providedText: TextGenerationParams?,
        providedImage: ImageGenerationParams?
    ) {
        val reasons = linkedSetOf<String>()
        val details = mutableListOf<String>()

        val askedModel = request.preferredModelId?.takeIf { it.isNotBlank() }
        if (askedModel != null && selectedModelId != null && askedModel != selectedModelId) {
            reasons += InferenceAckReason.MODEL_SUBSTITUTION
            details += "model $askedModel -> $selectedModelId"
        }
        val askedTier = request.minTier.takeIf { it.isNotBlank() && it != ModelTier.NANO }
        // Soft note when hub could not honor a higher tier request (substitution path already covers model id)
        if (askedTier != null && selectedModelTier != null &&
            !ModelTier.satisfies(selectedModelTier, askedTier) &&
            InferenceAckReason.MODEL_SUBSTITUTION !in reasons
        ) {
            reasons += InferenceAckReason.MODEL_SUBSTITUTION
            details += "tier $askedTier -> $selectedModelTier"
        }

        fun consider(res: ModelTuningPrefs.ResolvedScalar<*>, label: String) {
            if (res.importantOverride) {
                reasons += InferenceAckReason.IMPORTANT_OVERRIDE
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "$label Important! Hub lock (asked=${res.asked} -> ${res.value})"
            } else if (res.clamped) {
                reasons += InferenceAckReason.CLAMPED
                details += "$label clamped (asked=${res.asked} -> ${res.value})"
            } else if (res.differsFromAsked) {
                reasons += InferenceAckReason.HUB_FINAL_SAY
                details += "$label Hub value used (asked=${res.asked} -> ${res.value})"
            }
        }
        textResolutions.forEach { (r, n) -> consider(r, n) }
        imageResolutions.forEach { (r, n) -> consider(r, n) }

        if (reasons.isEmpty()) return

        val ack = InferenceAck(
            requestId = request.requestId,
            reasons = reasons.joinToString(","),
            message = details.joinToString("; ").ifBlank { "Hub adjusted inference parameters" },
            askedModelId = askedModel,
            providedModelId = selectedModelId,
            askedMinTier = request.minTier,
            providedModelTier = selectedModelTier,
            askedTextParams = request.textParams,
            providedTextParams = providedText,
            askedImageParams = request.imageParams,
            providedImageParams = providedImage
        )
        try {
            callback.onParamsAcknowledged(ack)
            Log.i(TAG, "PARAMS_ACK requestId=${ack.requestId} reasons=${ack.reasons} msg=${ack.message}")
        } catch (e: Exception) {
            Log.w(TAG, "onParamsAcknowledged failed: ${e.message}")
        }
    }
}

/**
 * Adaptive token micro-batcher for Binder `onToken` calls (`IPC-02.2`).
 * A token that arrives at least [maxFlushDelayMs] after the previous flush is sent alone.
 * Tokens that arrive inside that window accumulate and flush at the deadline,
 * or sooner at [maxBatchTokens] or a sentence boundary.
 */
class AdaptiveTokenMicroBatcher(
    private val maxBatchTokens: Int = 4,
    private val maxFlushDelayMs: Long = 25L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val schedule: (Long, () -> Unit) -> (() -> Unit) = ::defaultSchedule,
    private val onFlush: (String) -> Boolean
) {
    private val buffer = StringBuilder()
    private var tokenCount = 0
    private var lastFlushTime = clock()
    private var cancelPending: (() -> Unit)? = null

    private fun isBoundary(token: String): Boolean {
        return token.contains('\n') ||
                token.contains('.') ||
                token.contains('!') ||
                token.contains('?') ||
                token.contains('`') ||
                token.contains(':') ||
                token.contains(';') ||
                token.contains('，') ||
                token.contains('。') ||
                token.contains('！') ||
                token.contains('？')
    }

    @Synchronized
    fun offer(token: String): Boolean {
        buffer.append(token)
        tokenCount++
        if (tokenCount >= maxBatchTokens || isBoundary(token)) {
            return flushLocked()
        }
        if (tokenCount == 1) {
            val since = (clock() - lastFlushTime).coerceAtLeast(0L)
            if (since >= maxFlushDelayMs) {
                return flushLocked()
            }
            armTimer(maxFlushDelayMs - since)
        }
        return true
    }

    @Synchronized
    fun flush(): Boolean = flushLocked()

    private fun armTimer(delayMs: Long) {
        cancelPending?.invoke()
        val task = {
            synchronized(this) {
                cancelPending = null
                flushLocked()
            }
            Unit
        }
        cancelPending = schedule(delayMs, task)
    }

    private fun flushLocked(): Boolean {
        val cancel = cancelPending
        cancelPending = null
        cancel?.invoke()
        if (buffer.isEmpty()) return true
        val text = buffer.toString()
        buffer.clear()
        tokenCount = 0
        lastFlushTime = clock()
        return try {
            onFlush(text)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val deadlineExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "bindx-token-batch").apply { isDaemon = true }
        }

        private fun defaultSchedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val future = deadlineExecutor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
            return {
                future.cancel(false)
                Unit
            }
        }
    }


}