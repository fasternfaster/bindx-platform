package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import android.content.Context
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.DiffusionPreview
import org.bindx.core.ExecutionMode
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality

/**
 * Shared image-generation settings for one comparative run.
 * One seed for the whole suite, so every model draws the same prompt the same way.
 */
object BenchmarkImageRun {
    const val DEFAULT_STEPS = 4
    const val DEFAULT_CFG = 1.0f
    const val DEFAULT_SEED = 42L
    const val DEFAULT_PROMPT = "A red apple on a wooden table"

    /** Positive [configured] is used as-is. 0 or less draws one seed for every model in the suite. */
    fun suiteSeed(configured: Long): Long = if (configured > 0L) configured else Random.nextLong(1L, Long.MAX_VALUE)

    fun params(settings: BenchmarkSettings, seed: Long, modelId: String, displayName: String): ImageGenerationParams {
        val steps = if (settings.imageStepsAuto) {
            ImagePlaygroundDefaults.defaultStepsForModel(modelId, displayName)
        } else {
            settings.imageSteps
        }
        val cfg = if (settings.imageStepsAuto) {
            ImagePlaygroundDefaults.defaultCfgForModel(modelId, displayName)
        } else {
            settings.imageCfg
        }
        return ImagePlaygroundDefaults.buildRequestParams(
            steps = steps,
            cfgScale = cfg,
            seed = seed,
            negativePrompt = settings.imageNegative,
        )
    }
}

/** Image request exactly as the Image Playground sends it. No acceleration profile (the daemon refuses one). */
internal fun imageBenchmarkRequest(
    candidate: BenchmarkCandidate,
    prompt: String,
    settings: BenchmarkSettings,
    seed: Long,
) = InferenceRequest(
    requestId = UUID.randomUUID().toString(),
    prompt = prompt.trim(),
    modality = Modality.TEXT_TO_IMAGE,
    preferredModelId = candidate.model.id,
    executionMode = ExecutionMode.INTERACTIVE,
    allowWebApi = false,
    imageParams = BenchmarkImageRun.params(settings, seed, candidate.model.id, candidate.model.displayName),
)

/**
 * One image benchmark turn. Saves the PNG and measures time to the first denoising step,
 * steps per second of generation time, and peak RSS. Returns null when the run was stopped
 * before an image arrived. Throws when the model returns no image.
 */
internal suspend fun runImageBenchmarkTurn(
    context: Context,
    client: BindXClient,
    candidate: BenchmarkCandidate,
    prompt: String,
    settings: BenchmarkSettings,
    seed: Long,
    isCancelRequested: () -> Boolean,
    imageDir: File = File(context.filesDir, "benchmark_images"),
    onUpdate: (startMs: Long, firstStepMs: Long, status: String, previewPath: String?) -> Unit,
): TurnResult? {
    val text = prompt.trim()
    val start = System.currentTimeMillis()
    var firstStep = 0L
    var stepsDone = 0
    var plannedSteps = ImagePlaygroundDefaults.coerceSteps(settings.imageSteps)
    var ready: org.bindx.core.GeneratedImage? = null
    var streamError: String? = null
    var peakRssKb = 0L
    var generationMs = 0L
    var backend = ""
    var status = "Submitting diffusion request…"
    val previewDir = File(imageDir, "previews")
    val turnKey = UUID.randomUUID().toString()
    onUpdate(start, 0L, status, null)
    try {
        client.streamEvents(imageBenchmarkRequest(candidate, text, settings, seed))
            .takeWhile { !isCancelRequested() }
            .catch { e ->
                if (e is CancellationException) throw e
                streamError = e.message ?: "Stream error"
            }
            .collect { event ->
                when (event) {
                    is InferenceEvent.DiffusionStep -> {
                        val now = System.currentTimeMillis()
                        if (firstStep == 0L) firstStep = now
                        stepsDone = event.progress.step
                        if (event.progress.totalSteps > 0) plannedSteps = event.progress.totalSteps
                        status = "Denoising ${event.progress.step}/${event.progress.totalSteps}"
                        onUpdate(start, firstStep, status, null)
                    }

                    is InferenceEvent.PreviewFrame -> {
                        val path = withContext(Dispatchers.IO) {
                            writeBenchmarkPreview(previewDir, turnKey, event.preview)
                        }
                        if (path != null) onUpdate(start, firstStep, status, path)
                    }

                    is InferenceEvent.ImageReady -> ready = event.image

                    is InferenceEvent.Complete -> {
                        peakRssKb = event.stats?.peakRssKb ?: peakRssKb
                        generationMs = event.stats?.generationMs ?: generationMs
                        backend = event.stats?.backend?.takeIf { it.isNotBlank() } ?: backend
                    }

                    is InferenceEvent.Error -> streamError = event.message.ifBlank { "Image generation failed" }

                    else -> {}
                }
            }
        if (isCancelRequested() && ready == null && streamError == null) return null
        streamError?.let { throw IllegalStateException(it) }
        val image = ready ?: throw IllegalStateException("No image returned by ${candidate.displayLabel}")
        val bytes = withContext(Dispatchers.IO) { ImagePlaygroundDefaults.importGeneratedImageBytes(image) }
            ?: throw IllegalStateException("No image returned by ${candidate.displayLabel}")
        val file = withContext(Dispatchers.IO) {
            val dir = imageDir.apply { mkdirs() }
            File(dir, "img_${UUID.randomUUID()}.png").apply { writeBytes(bytes) }
        }
        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        val gen = generationMs.takeIf { it > 0L } ?: elapsed
        val steps = image.appliedParams?.steps?.takeIf { it > 0 }
            ?: stepsDone.takeIf { it > 0 }
            ?: plannedSteps
        val stepsPerSec = if (gen > 0L) steps * 1000.0 / gen else 0.0
        val width = image.width.takeIf { it > 0 } ?: 0
        val height = image.height.takeIf { it > 0 } ?: 0
        return TurnResult(
            prompt = text,
            response = ImagePlaygroundDefaults.formatSpecsLine(
                width,
                height,
                image.byteSize.takeIf { it > 0L } ?: bytes.size.toLong(),
                elapsed,
                image.mimeType,
            ),
            ttftMs = if (firstStep > 0L) firstStep - start else 0L,
            tokPerSec = stepsPerSec,
            tokens = steps,
            durationMs = elapsed,
            imagePath = file.absolutePath,
            peakRssKb = peakRssKb,
            generationMs = gen,
            backend = backend,
        )
    } finally {
        withContext(Dispatchers.IO) { deleteBenchmarkPreviews(previewDir, turnKey) }
    }
}

/** One preview file per step so the result card reloads. Older steps for this turn are removed. */
internal fun writeBenchmarkPreview(dir: File, turnKey: String, preview: DiffusionPreview): String? {
    if (preview.bytes.isEmpty()) return null
    return try {
        if (!dir.exists()) dir.mkdirs()
        val ext = if (preview.mimeType.equals("image/png", ignoreCase = true)) "png" else "jpg"
        val file = File(dir, "${turnKey}_${preview.step}.$ext")
        file.writeBytes(preview.bytes)
        val prefix = "${turnKey}_"
        dir.listFiles()?.forEach { older ->
            if (older.name.startsWith(prefix) && older.name != file.name) older.delete()
        }
        file.absolutePath
    } catch (_: Exception) {
        null
    }
}

private fun deleteBenchmarkPreviews(dir: File, turnKey: String) {
    val prefix = "${turnKey}_"
    dir.listFiles()?.forEach { file ->
        if (file.name.startsWith(prefix)) file.delete()
    }
}
