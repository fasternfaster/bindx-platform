package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry

// Image request and preview (split from ImagePlaygroundHarness.kt, Sprint 26).

internal fun ImagePlaygroundState.generateImage() {
    val selectedModel = selectedModel
    val bindxClient = bindxClient
    val onTelemetryUpdate = onTelemetryUpdate
    val cleanPrompt = promptText.trim()
    if (cleanPrompt.isBlank() || isGenerating) return

    if (bindxClient == null) {
        errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
        return
    }

    errorMessage = null
    ackBannerMessage = null
    diffusionProgress = null
    appliedParams = null
    isGenerating = true
    isIntermediatePreview = false
    statusHint = "Submitting diffusion request…"

    val reqParams = ImagePlaygroundDefaults.buildRequestParams(
        steps = steps.toInt(),
        cfgScale = cfgScale,
        seed = seed,
        negativePrompt = negativePrompt,
    )

    activeJob = coroutineScope.launch {
        val startTime = System.currentTimeMillis()
        var firstStepTime = 0L
        var completedSteps = 0

        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = cleanPrompt,
            modality = Modality.TEXT_TO_IMAGE,
            preferredModelId = selectedModel.id,
            executionMode = ExecutionMode.INTERACTIVE,
            allowWebApi = false,
            imageParams = reqParams,
        )

        onTelemetryUpdate(
            PlaygroundTelemetry(
                peakRssMb = sessionPeakRss,
                isRunning = true,
            ),
        )

        try {
            bindxClient.streamEvents(request)
                .catch { e ->
                    errorMessage = "Image generation failed: ${e.message}"
                    statusHint = "Failed"
                    isGenerating = false
                    onTelemetryUpdate(PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = false))
                }
                .collect { event ->
                    when (event) {
                        is InferenceEvent.StatusUpdate -> {
                            val readable = when (event.statusCode) {
                                InferenceStatus.LOADING_WEIGHTS -> "Loading diffusion weights…"
                                InferenceStatus.COMPILING_SHADERS -> "Compiling NPU/GPU graph…"
                                InferenceStatus.WARMING_UP -> "Warming up pipeline…"
                                InferenceStatus.GENERATING -> "Denoising latents…"
                                InferenceStatus.WORKER_ALIVE -> "Denoising latents…"
                                else -> "Processing…"
                            }
                            statusHint = readable
                        }

                        is InferenceEvent.ParamsAcknowledged -> {
                            val msg = event.ack.message.takeIf { it.isNotBlank() }
                            if (msg != null) {
                                ackBannerMessage = msg
                            }
                        }

                        is InferenceEvent.DiffusionStep -> {
                            val now = System.currentTimeMillis()
                            if (firstStepTime == 0L) {
                                firstStepTime = now
                            }
                            val prog = event.progress
                            completedSteps = prog.step
                            diffusionProgress = prog
                            statusHint = "Denoising… ${prog.percent}% (step ${prog.step}/${prog.totalSteps})"

                            val elapsed = (now - startTime).coerceAtLeast(1L)
                            val ttft = (firstStepTime - startTime).coerceAtLeast(1L)
                            val stepsPerSec = (prog.step * 1000.0) / elapsed
                            val currentRss = getProcessRssMb(context)
                            if (currentRss > sessionPeakRss) {
                                sessionPeakRss = currentRss
                            }

                            onTelemetryUpdate(
                                PlaygroundTelemetry(
                                    ttftMs = ttft,
                                    tokPerSec = stepsPerSec,
                                    totalTokens = prog.step,
                                    durationMs = elapsed,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = true,
                                ),
                            )
                        }

                        is InferenceEvent.PreviewFrame -> {
                            val preview = event.preview
                            val decoded = withContext(Dispatchers.Default) {
                                BitmapFactory.decodeByteArray(preview.bytes, 0, preview.bytes.size)
                            }
                            if (decoded != null) {
                                previewBitmap = decoded
                                isIntermediatePreview = true
                                finalImageWidth = preview.width.takeIf { it > 0 } ?: decoded.width
                                finalImageHeight = preview.height.takeIf { it > 0 } ?: decoded.height
                                finalImageByteSize = preview.bytes.size.toLong()
                                finalMimeType = preview.mimeType
                            }
                        }

                        is InferenceEvent.ImageReady -> {
                            val image = event.image
                            val now = System.currentTimeMillis()
                            val elapsed = (now - startTime).coerceAtLeast(1L)
                            val loaded = withContext(Dispatchers.IO) {
                                val bytes = ImagePlaygroundDefaults.importGeneratedImageBytes(image)
                                if (bytes != null) {
                                    val dir = File(context.filesDir, "generated_images").apply { mkdirs() }
                                    val savedFile = File(dir, "playground_${System.currentTimeMillis()}.png")
                                    runCatching { savedFile.writeBytes(bytes) }
                                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    Triple(bmp, bytes.size.toLong(), image.mimeType)
                                } else {
                                    null
                                }
                            }

                            if (loaded?.first != null) {
                                previewBitmap = loaded.first
                                isIntermediatePreview = false
                                finalImageWidth = image.width.takeIf { it > 0 } ?: loaded.first!!.width
                                finalImageHeight = image.height.takeIf { it > 0 } ?: loaded.first!!.height
                                finalImageByteSize = image.byteSize.takeIf { it > 0L } ?: loaded.second
                                finalDurationMs = elapsed
                                finalMimeType = loaded.third
                                appliedParams = image.appliedParams
                                statusHint = "Image generated ($finalImageWidth×$finalImageHeight)"
                            } else {
                                errorMessage = "Generated image payload could not be decoded."
                            }
                        }

                        is InferenceEvent.Complete -> {
                            val now = System.currentTimeMillis()
                            val stats = event.stats
                            val finalElapsed = if (stats != null && stats.durationMs > 0L) {
                                stats.durationMs
                            } else if (event.durationMs > 0L) {
                                event.durationMs
                            } else {
                                (now - startTime).coerceAtLeast(1L)
                            }
                            val finalTtft = if (stats != null && stats.ttftMs > 0L) {
                                stats.ttftMs
                            } else if (firstStepTime > 0L) {
                                firstStepTime - startTime
                            } else {
                                finalElapsed
                            }
                            val totalStepsDone = appliedParams?.steps?.takeIf { it > 0 }
                                ?: diffusionProgress?.totalSteps?.takeIf { it > 0 }
                                ?: completedSteps.takeIf { it > 0 }
                                ?: steps.toInt()
                            val stepsPerSec = if (finalElapsed > 0L) {
                                (totalStepsDone * 1000.0) / finalElapsed
                            } else {
                                0.0
                            }

                            val currentRss = getProcessRssMb(context)
                            if (currentRss > sessionPeakRss) {
                                sessionPeakRss = currentRss
                            }

                            finalDurationMs = finalElapsed
                            isGenerating = false
                            diffusionProgress = null
                            if (errorMessage == null) {
                                statusHint = "Complete (${String.format(Locale.US, "%.1fs", finalElapsed / 1000.0)})"
                            }

                            onTelemetryUpdate(
                                PlaygroundTelemetry(
                                    ttftMs = finalTtft,
                                    tokPerSec = stepsPerSec,
                                    totalTokens = totalStepsDone,
                                    durationMs = finalElapsed,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = false,
                                ),
                            )
                        }

                        is InferenceEvent.Error -> {
                            errorMessage = "Diffusion error (${event.code}): ${event.message}"
                            statusHint = "Error"
                            isGenerating = false
                            diffusionProgress = null
                            onTelemetryUpdate(PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = false))
                        }

                        else -> Unit
                    }
                }
        } finally {
            isGenerating = false
        }
    }
}
