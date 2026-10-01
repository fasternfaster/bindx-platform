package org.bindx.runtime.service

import android.net.Uri
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.storage.LiteRtModelCache
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
import org.bindx.runtime.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.ui.statuschrome.ParkingModality

/**
 * TEXT_LLM path: model load/residency, generate, audit, perf markers.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class TextInferencePath(
    private val context: android.content.Context,
    private val app: BindXApplication,
    private val memory: InferenceMemoryStaging,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val ttsWarm: TtsWarmState,
) {
    private val TAG = "InferencePipeline"

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
        frame: FrameMemoryHelper.MappedFrame? = null,
    ) {
        val tuningPrefs = ModelTuningPrefs.prefs(context)
        var loadDurationMs = 0L
        var ttftMs = -1L
        val accelPref = ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, selectedModel?.modelId)
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId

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
        // ENG-07.2: unload diffusion only when free RAM cannot fit this TEXT_LLM (warm or cold).
        val bytesNeededForLlm = if (isModelCurrent) {
            0L
        } else {
            (selectedModel?.sizeBytes ?: 0L).coerceAtLeast(0L)
        }
        memory.releaseDiffusionMemoryIfNeeded("before TEXT_LLM", bytesToLoad = bytesNeededForLlm)

        if (!isModelCurrent) {
            try {
                Log.i(TAG, "Evicting ONNX before new LLM load (pressure / headroom)")
                app.onnxEngine.unloadAll()
                ttsWarm.modelId = null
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
                    val parkingMod = ParkingModality.fromHubCode(selectedModel.modality) ?: ParkingModality.TEXT
                    HubModelChromeBus.emitStatus(
                        modality = parkingMod,
                        status = ModelChromeStatus.LOADING_WEIGHTS,
                        progress = 0.15f,
                        modelId = selectedModel.modelId,
                        modelName = selectedModel.displayName,
                    )
                    HubModelChromeBus.setPrimaryModelName(selectedModel.displayName)
                    callback.status?.onColdLoad(
                        modality = selectedModel.modality,
                        modelId = selectedModel.modelId,
                        previousModality = swapFromModality,
                        previousModelId = swapFromModelId,
                        expectShaderCompile = InferenceStatusNotifier.shouldCompileShaders(
                            fileUri = selectedModel.fileUriString,
                            acceleration = accelPref,
                            hasProgramCache = LiteRtModelCache.hasProgramCache(context, selectedModel),
                        ),
                    )
                    val loadStartedAt = System.currentTimeMillis()
                    val uri = Uri.parse(selectedModel.fileUriString)
                    val fd = app.safModelLoader.openNativeFd(uri)
                    var nCtx = ModelTuningPrefs.resolveNCtx(tuningPrefs, selectedModel.modelId)
                    // Large LiteRT bundles + huge nCtx (e.g. E4B @ 32k) LMKD-kill during GPU init
                    // before CPU fallback. Cap context for on-device LiteRT to a safe KV footprint.
                    val isLiteRtUri = selectedModel.fileUriString.endsWith(".litertlm", ignoreCase = true) ||
                        selectedModel.fileUriString.endsWith(".tflite", ignoreCase = true)
                    if (isLiteRtUri) {
                        val liteRtCap = when {
                            selectedModel.sizeBytes >= 2L * 1024 * 1024 * 1024 -> 4096
                            selectedModel.sizeBytes >= 1200L * 1024 * 1024 -> 8192
                            else -> 16384
                        }
                        if (nCtx > liteRtCap) {
                            Log.w(
                                TAG,
                                "Capping LiteRT nCtx $nCtx -> $liteRtCap for ${selectedModel.modelId} " +
                                    "(size=${selectedModel.sizeBytes}) to avoid LMKD mid-load",
                            )
                            nCtx = liteRtCap
                        }
                    }
                    val nThreads = ModelTuningPrefs.resolveThreads(tuningPrefs, selectedModel.modelId)
                    val topK = ModelTuningPrefs.resolveTopK(tuningPrefs, selectedModel.modelId)
                    val topP = ModelTuningPrefs.resolveTopP(tuningPrefs, selectedModel.modelId)
                    val temperature = ModelTuningPrefs.resolveTemperature(
                        tuningPrefs,
                        selectedModel.modelId,
                        request.textParams?.temperature,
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
                        },
                    )
                    Log.i(TAG, "Attempting loadModel (fd=$fd, size=${selectedModel.sizeBytes}, format=$format, accel=$accelPref, nCtx=$nCtx, nThreads=$nThreads, topK=$topK, temp=$temperature, mmproj=${config.projectorUri != null})")
                    val loaded = app.nativeEngine.loadModel(fd, selectedModel.sizeBytes, config)
                    loadDurationMs = System.currentTimeMillis() - loadStartedAt
                    if (loaded) {
                        ModelPerfLog.logLoad(
                            modelId = selectedModel.modelId,
                            modality = request.modality,
                            loadDurationMs = loadDurationMs,
                            coldLoad = true,
                            requestId = request.requestId,
                        )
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
            activeBackend = activeEngineName,
        )
        val route = optReport.formatRouteLabel(modelName)
        callback.onRoutingDecided(route)

        val responseBuilder = StringBuilder()
        var completionTokens = 0
        val coldLoadThisTurn = !isModelCurrent
        val genStartedAt = System.currentTimeMillis()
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
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = callback,
            request = request,
            selectedModelId = modelId,
            selectedModelTier = selectedModel?.tier,
            textResolutions = listOf(resolvedMax to "maxTokens", resolvedTemp to "temperature"),
            imageResolutions = emptyList(),
            providedText = TextGenerationParams(
                temperature = temperature,
                maxTokens = maxTokens,
                applyChatTemplate = applyChatTemplate,
            ),
            providedImage = null,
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
                "Attached image needs a LiteRT model or a loaded llama.cpp projector.",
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
                "Model '${selectedModel?.displayName ?: selectedModel?.modelId}' does not embed a chat template in its GGUF metadata and lacks recognized chat delimiter tokens.",
            )
            return
        }

        // Real on-device neural generation via active engine (QNN or Llama)
        // Log aborted turns so Inspector shows prompt/response even when user stops
        callback.status?.onWarmup(request.modality, selectedModel?.modelId)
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
                            height = frame.height,
                        ) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            if (ttftMs < 0L) {
                                ttftMs = System.currentTimeMillis() - genStartedAt
                                callback.status?.onFirstOutput(request.modality, selectedModel?.modelId)
                                ModelPerfLog.logTtft(
                                    modelId = selectedModel?.modelId ?: "unknown",
                                    modality = request.modality,
                                    ttftMs = ttftMs,
                                    loadDurationMs = loadDurationMs,
                                    coldLoad = coldLoadThisTurn,
                                    requestId = request.requestId,
                                )
                            }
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
                            applyChatTemplate = applyChatTemplate,
                        ) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            if (ttftMs < 0L) {
                                ttftMs = System.currentTimeMillis() - genStartedAt
                                callback.status?.onFirstOutput(request.modality, selectedModel?.modelId)
                                ModelPerfLog.logTtft(
                                    modelId = selectedModel?.modelId ?: "unknown",
                                    modality = request.modality,
                                    ttftMs = ttftMs,
                                    loadDurationMs = loadDurationMs,
                                    coldLoad = coldLoadThisTurn,
                                    requestId = request.requestId,
                                )
                            }
                            batcher.offer(token)
                        }
                    } else {
                        app.nativeEngine.streamInference(prompt) { token ->
                            generatedAny = true
                            responseBuilder.append(token)
                            completionTokens++
                            if (ttftMs < 0L) {
                                ttftMs = System.currentTimeMillis() - genStartedAt
                                callback.status?.onFirstOutput(request.modality, selectedModel?.modelId)
                                ModelPerfLog.logTtft(
                                    modelId = selectedModel?.modelId ?: "unknown",
                                    modality = request.modality,
                                    ttftMs = ttftMs,
                                    loadDurationMs = loadDurationMs,
                                    coldLoad = coldLoadThisTurn,
                                    requestId = request.requestId,
                                )
                            }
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
            try {
                batcher.flush()
            } catch (_: Exception) {}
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
                else -> InferenceAckSupport.formatAuditResponseText(partialResponse) + "\n\n[ABORTED: user cancelled after ${responseBuilder.length} chars / $completionTokens tokens]"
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
                            durationMs = duration,
                        ),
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
        // Wall includes load; COMPLETE/audit durationMs and tok/s use generation-only.
        val wallDuration = System.currentTimeMillis() - startTime
        val duration = (System.currentTimeMillis() - genStartedAt).coerceAtLeast(1L)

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
                    durationMs = duration,
                ),
            )
            callback.onError(
                BindXError.ERROR_INTERNAL,
                failureMessage,
            )
            return
        }

        // Audit logging - store salvaged visible answer so Inspector is not blank
        // when the whole reply landed inside an unclosed think block.
        val auditResponseText = InferenceAckSupport.formatAuditResponseText(rawResponse)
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
                durationMs = duration,
                appliedParamsJson = ModelPerfLog.appliedParamsJson(
                    loadDurationMs = loadDurationMs,
                    ttftMs = ttftMs.coerceAtLeast(0L),
                    genDurationMs = duration,
                    coldLoad = coldLoadThisTurn,
                ),
            ),
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong(),
        )

        ModelPerfLog.logSample(
            ModelPerfLog.Sample(
                modelId = selectedModel?.modelId ?: "unknown",
                modality = request.modality,
                coldLoad = coldLoadThisTurn,
                loadDurationMs = loadDurationMs,
                ttftMs = ttftMs.coerceAtLeast(0L),
                genDurationMs = duration,
                requestId = request.requestId,
            ),
        )
        // Spoke strips this marker; conveys load vs gen split for UI tok/s.
        callback.onToken(
            ModelPerfLog.pipeMarker(
                loadDurationMs = loadDurationMs,
                ttftMs = ttftMs.coerceAtLeast(0L),
                genDurationMs = duration,
                coldLoad = coldLoadThisTurn,
            ),
        )
        activeJobs.remove(request.requestId)

        Log.i(TAG, "TEXT_LLM perf wall_ms=$wallDuration gen_ms=$duration load_ms=$loadDurationMs ttft_ms=${ttftMs.coerceAtLeast(0L)} cold=$coldLoadThisTurn")
        callback.onComplete("STOP", promptTokens, completionTokens, duration)
    }
}
