package org.bindx.runtime.service

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import org.bindx.core.BindXError
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AppliedImageGenSettings
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.DiffusionProgressListener
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.ui.models.ModelTuningPrefs

/**
 * TEXT_TO_IMAGE path: QNN / sd.cpp diffusion, progressive previews, audit.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class ImageInferencePath(
    private val context: Context,
    private val app: BindXApplication,
    private val memory: InferenceMemoryStaging,
    private val activeJobs: ConcurrentHashMap<String, Job>,
) {
    private val TAG = "InferencePipeline"

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
    ) {
        if (selectedModel == null) {
            activeJobs.remove(request.requestId)
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "No text-to-image model found on device.",
            )
            return
        }

        val modelName = selectedModel.displayName
        val route = modelName
        callback.onRoutingDecided(route)
        var imageLoadDurationMs = 0L
        var imageTtftMs = -1L
        val imageGenStartedAt = System.currentTimeMillis()
        val imageColdLoad = try {
            app.qnnDiffusionPrepared = true
            !app.qnnEngine.isDiffusionResident() && !app.sdEngine.isResident()
        } catch (_: Exception) {
            true
        }
        // Snapshot before releaseLlmMemoryIfNeeded evicts the resident LLM and clears modality.
        val swapFromModality = app.lifecycleManager.loadedModelModality
        val swapFromModelId = app.lifecycleManager.loadedModelId

        // ENG-07.2: unload LLM only when free RAM cannot fit diffusion (~1.2GB) + safety.
        memory.releaseLlmMemoryIfNeeded(
            "before TEXT_TO_IMAGE",
            bytesToLoad = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
        )

        var fdToClose: ParcelFileDescriptor? = null
        val uri = Uri.parse(selectedModel.fileUriString)
        val resolvedPath = if (uri.scheme == "content") {
            try {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    fdToClose = pfd
                    "/proc/self/fd/${pfd.fd}"
                } else {
                    null
                }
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
            try {
                fdToClose?.close()
            } catch (_: Exception) {}
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "Could not open model file for '${selectedModel.displayName}': ${selectedModel.fileUriString}",
            )
            return
        }

        val tuningPrefs = ModelTuningPrefs.prefs(context)
        val askedImage = request.imageParams
        val resolvedSteps = ModelTuningPrefs.resolveDiffusionStepsDetailed(
            tuningPrefs,
            selectedModel.modelId,
            askedImage?.steps ?: 0,
        )
        val resolvedCfg = ModelTuningPrefs.resolveDiffusionCfgDetailed(
            tuningPrefs,
            selectedModel.modelId,
            askedImage?.cfgScale ?: 0f,
        )
        val resolvedNeg = ModelTuningPrefs.resolveNegativePromptDetailed(
            tuningPrefs,
            selectedModel.modelId,
            askedImage?.negativePrompt,
        )
        val resolvedSeed = ModelTuningPrefs.resolveDiffusionSeedDetailed(
            tuningPrefs,
            selectedModel.modelId,
            askedImage?.seed ?: 0L,
        )
        val steps = resolvedSteps.value
        val cfgScale = resolvedCfg.value
        val negativePrompt = resolvedNeg.value
        val seed = resolvedSeed.value
        val inspectAllSteps = ModelTuningPrefs.resolveInspectAllSteps(
            tuningPrefs,
            selectedModel.modelId,
            askedImage?.inspectAllSteps == true,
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
            providedImage = ImageGenerationParams(
                steps = steps,
                cfgScale = cfgScale,
                seed = seed,
                negativePrompt = negativePrompt,
                inspectAllSteps = inspectAllSteps,
            ),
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
            val loadStartedAt = System.currentTimeMillis()
            val alreadyWarm = try {
                app.qnnEngine.isDiffusionResident()
            } catch (_: Exception) {
                false
            }
            if (!alreadyWarm) {
                callback.status?.onColdLoad(
                    modality = request.modality.ifBlank { Modality.TEXT_TO_IMAGE },
                    modelId = selectedModel.modelId,
                    previousModality = swapFromModality,
                    previousModelId = swapFromModelId,
                    expectShaderCompile = false,
                )
            }
            val loaded = try {
                app.qnnEngine.loadDiffusionModel(modelDir)
            } catch (e: Exception) {
                Log.e(TAG, "Failed loading QNN diffusion model: ${e.message}", e)
                false
            } finally {
                try {
                    fdToClose?.close()
                } catch (_: Exception) {}
            }
            val diffusionLoadMs = System.currentTimeMillis() - loadStartedAt
            if (loaded) {
                imageLoadDurationMs = diffusionLoadMs
                ModelPerfLog.logLoad(
                    modelId = selectedModel.modelId,
                    modality = request.modality,
                    loadDurationMs = diffusionLoadMs,
                    coldLoad = !alreadyWarm,
                    requestId = request.requestId,
                )
            }
            if (!loaded) {
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed initializing QNN Stable Diffusion context for $modelDir",
                )
                return
            }
            try {
                val progressListener = DiffusionProgressListener { step, totalSteps, previewRgba ->
                    val done = step + 1
                    val pct = ((done * 100) / totalSteps.coerceAtLeast(1)).coerceIn(0, 100)
                    if (imageTtftMs < 0L) {
                        imageTtftMs = System.currentTimeMillis() - imageGenStartedAt
                        callback.status?.onFirstOutput(request.modality, selectedModel.modelId)
                        ModelPerfLog.logTtft(
                            modelId = selectedModel.modelId,
                            modality = request.modality,
                            ttftMs = imageTtftMs,
                            loadDurationMs = imageLoadDurationMs,
                            coldLoad = imageColdLoad,
                            requestId = request.requestId,
                        )
                    }
                    // ENG-05.2.1 wire over existing token pipe (control markers + markdown)
                    callback.onToken(
                        "<!--bindx:diff-progress step=$done total=$totalSteps pct=$pct-->\n" +
                            "*Generating… $pct% (step $done/$totalSteps)*\n",
                    )
                    if (previewRgba != null && previewRgba.size == 512 * 512 * 4) {
                        try {
                            val bmp = android.graphics.Bitmap.createBitmap(
                                512,
                                512,
                                android.graphics.Bitmap.Config.ARGB_8888,
                            )
                            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(previewRgba))
                            val baos = ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 55, baos)
                            bmp.recycle()
                            val b64 = android.util.Base64.encodeToString(
                                baos.toByteArray(),
                                android.util.Base64.NO_WRAP,
                            )
                            callback.onToken(
                                "<!--bindx:diff-preview step=$done-->\n" +
                                    "![preview](data:image/jpeg;base64,$b64)\n",
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "ENG-05.2.1 preview encode failed: ${e.message}")
                        }
                    }
                    true
                }
                Log.i(
                    TAG,
                    "ENG-05.2.1 progressive previews inspectAllSteps=$inspectAllSteps steps=$steps",
                )
                callback.status?.onWarmup(request.modality, selectedModel.modelId)
                app.qnnEngine.generateImage(
                    prompt = request.prompt,
                    steps = steps,
                    seed = seed,
                    cfgScale = cfgScale,
                    negativePrompt = negativePrompt,
                    inspectAllSteps = inspectAllSteps,
                    progressListener = progressListener,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error generating image via QNN NPU: ${e.message}", e)
                null
            }
        } else {
            if (!org.bindx.runtime.engine.StableDiffusionEngine.isNativeAvailable) {
                try {
                    fdToClose?.close()
                } catch (_: Exception) {}
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Vulkan Stable Diffusion native is paused (bindx.buildSd=false). Use a QNN image model, or set bindx.buildSd=true and rebuild.",
                )
                return
            }

            val nThreads = ModelTuningPrefs.resolveThreads(
                tuningPrefs,
                selectedModel.modelId,
                fallback = Runtime.getRuntime().availableProcessors().coerceIn(1, 8),
            )

            if (!app.sdEngine.isResident()) {
                callback.status?.onColdLoad(
                    modality = request.modality.ifBlank { Modality.TEXT_TO_IMAGE },
                    modelId = selectedModel.modelId,
                    previousModality = swapFromModality,
                    previousModelId = swapFromModelId,
                    expectShaderCompile = false,
                )
            }
            val loaded = try {
                app.sdEngine.load(resolvedPath, nThreads)
            } catch (e: Exception) {
                Log.e(TAG, "Failed loading Stable Diffusion model: ${e.message}", e)
                false
            } finally {
                try {
                    fdToClose?.close()
                } catch (_: Exception) {}
            }

            if (!loaded) {
                activeJobs.remove(request.requestId)
                callback.onError(
                    BindXError.ERROR_INTERNAL,
                    "Failed initializing Stable Diffusion context for $resolvedPath",
                )
                return
            }

            try {
                // Native 512x512 resolution for proper UNet spatial self-attention
                callback.status?.onWarmup(request.modality, selectedModel.modelId)
                app.sdEngine.txt2img(
                    prompt = request.prompt,
                    negativePrompt = negativePrompt,
                    steps = steps,
                    width = 512,
                    height = 512,
                    seed = seed,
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
                "Stable Diffusion inference failed to sample image.",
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
        val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
        val wallDuration = System.currentTimeMillis() - startTime
        // Generation-only (excludes model load); UI tok/s / timing use this + separate load.
        val duration = (System.currentTimeMillis() - imageGenStartedAt).coerceAtLeast(1L)
        // SPOKE-03.8: persist resolved diffusion settings for Inspector Level 3 disclosure
        val appliedImageSettings = AppliedImageGenSettings(
            steps = steps,
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
            inspectAllSteps = inspectAllSteps,
            width = 512,
            height = 512,
        )
        // SPOKE-03.9: emit settings marker so Spoke Chat image panel can show the same details
        callback.status?.onFirstOutput(request.modality, selectedModel.modelId)
        callback.onToken("<!--bindx:image-settings ${appliedImageSettings.toJson()} -->\n")
        callback.onToken(imageMarkdown)
        // Audit estimate only — pipe COMPLETE uses PipedCallback.chunksWritten (CHUNK frames).
        val completionTokens = 4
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
                durationMs = duration,
                appliedParamsJson = run {
                    val o = org.json.JSONObject(appliedImageSettings.toJson())
                    o.put("loadDurationMs", imageLoadDurationMs)
                    o.put("ttftMs", imageTtftMs.coerceAtLeast(0L))
                    o.put("genDurationMs", duration)
                    o.put("coldLoad", imageColdLoad)
                    o.toString()
                },
            ),
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong(),
        )

        activeJobs.remove(request.requestId)

        ModelPerfLog.logSample(
            ModelPerfLog.Sample(
                modelId = selectedModel.modelId,
                modality = request.modality,
                coldLoad = imageColdLoad,
                loadDurationMs = imageLoadDurationMs,
                ttftMs = imageTtftMs.coerceAtLeast(0L),
                genDurationMs = duration,
                requestId = request.requestId,
            ),
        )
        callback.onToken(
            ModelPerfLog.pipeMarker(
                loadDurationMs = imageLoadDurationMs,
                ttftMs = imageTtftMs.coerceAtLeast(0L),
                genDurationMs = duration,
                coldLoad = imageColdLoad,
            ),
        )
        Log.i(TAG, "TEXT_TO_IMAGE perf wall_ms=$wallDuration gen_ms=$duration load_ms=$imageLoadDurationMs ttft_ms=${imageTtftMs.coerceAtLeast(0L)} cold=$imageColdLoad")
        callback.onComplete("STOP", promptTokens, completionTokens, duration)
        // ENG-07.2: keep diffusion warm when RAM allows; TEXT_LLM path evicts only if needed.
        memory.releaseDiffusionMemoryIfNeeded("after TEXT_TO_IMAGE", bytesToLoad = 0L)
    }
}
