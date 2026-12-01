package org.bindx.runtime.engine.worker

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.data.db.AppliedImageGenSettings
import org.bindx.runtime.engine.DiffusionPackPath
import org.bindx.runtime.engine.DiffusionProgressListener
import org.bindx.runtime.engine.EpContextInpaintPipeline
import org.bindx.runtime.engine.EpContextUNetResidency
import org.bindx.runtime.engine.HardwareDelegateFault
import org.bindx.runtime.engine.InpaintConditioning
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.engine.QnnEngine
import org.bindx.runtime.engine.RawImageDecoder
import org.bindx.runtime.engine.StageTimer
import org.json.JSONObject

/**
 * TEXT_TO_IMAGE inside `:inference_worker`.
 *
 * Lane 2 carries no bytes for image turns (open, then POSIX EOF).
 * Step progress, preview JPEGs, and the final PNG file path go out as typed
 * [WorkerTurnEvents] (`IInferenceWorkerCallback`), which the daemon relays to the client
 * `IInferenceCallback`. No wire tags, no Base64.
 */
internal class WorkerImageTurn(
    private val context: Context,
    private val qnn: () -> QnnEngine,
) {
    private val tag = "InferenceWorker"

    fun run(
        request: InferenceRequest,
        outboundTokenPipe: ParcelFileDescriptor?,
        spec: WorkerLoadSpec,
        events: WorkerTurnEvents,
    ) {
        val started = System.currentTimeMillis()
        val stages = StageTimer("worker image ${request.requestId}")
        var writer: TokenPipeWriter? = null
        var heldFd: ParcelFileDescriptor? = null
        var lastCode = Int.MIN_VALUE
        try {
            if (outboundTokenPipe == null) {
                events.onError(BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
                return
            }
            writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(outboundTokenPipe))
            val opened = openModel(spec.modelUri)
            heldFd = opened.second
            val resolvedPath = opened.first
            stages.mark("model_open")
            // A folder content URI does not open as a file. The pack on shared storage is enough,
            // including a catalog row whose URI was cut off at `/document`.
            val packDir = DiffusionPackPath.resolve(spec.modelUri, spec.modelId, spec.displayName)
            val pack = packDir?.let { File(it) }?.takeIf { it.isDirectory }
            val isSafQnn = spec.modelUri.isNotBlank() && DiffusionPackPath.isDiffusionPack(context, spec.modelUri)
            val isSafInpaint = spec.modelUri.isNotBlank() && DiffusionPackPath.isInpaintPack(context, spec.modelUri)
            val openedOk = resolvedPath != null &&
                (resolvedPath.startsWith("/proc/self/fd/") || File(resolvedPath).canRead())
            if (pack == null && !openedOk && !isSafQnn && !isSafInpaint) {
                fail(writer, events, BindXError.ERROR_NOT_FOUND, "Could not open image model '${spec.displayName}'.")
                writer = null
                return
            }
            val steps = spec.steps.coerceAtLeast(1)
            val cfgScale = spec.cfgScale
            val wasRandomSeed = spec.seed <= 0L
            val seed = if (wasRandomSeed) {
                kotlin.random.Random.nextLong(1L, Long.MAX_VALUE)
            } else {
                spec.seed
            }
            val negativePrompt = spec.negativePrompt.orEmpty()
            val inspectAllSteps = spec.inspectAllSteps
            val imageGenStartedAt = System.currentTimeMillis()
            var imageLoadDurationMs = 0L
            var imageTtftMs = -1L
            var sawOutput = false
            val inpaintDir = when {
                pack != null && DiffusionPackPath.isInpaintPack(pack) -> pack
                resolvedPath != null -> File(resolvedPath).takeIf { DiffusionPackPath.isInpaintPack(it) }
                isSafInpaint -> org.bindx.runtime.storage.ManifestPackGrouper.stageInpaintPack(context, Uri.parse(spec.modelUri))
                else -> null
            }
            val isQnn = inpaintDir == null && (
                isSafQnn ||
                    (pack != null && DiffusionPackPath.isDiffusionPack(pack)) ||
                    (resolvedPath != null && DiffusionPackPath.isDiffusionPack(File(resolvedPath).let { if (it.isDirectory) it else it.parentFile ?: it }))
                )
            val strength = request.imageParams?.strength?.takeIf { it > 0f }?.coerceAtMost(1f) ?: 1f
            // Inpaint/img2img inputs as the pipeline saw them (512x512), kept for the Inspector.
            var editSource: IntArray? = null
            var editMask: IntArray? = null
            if (request.frameMemories.size > 1) {
                fail(
                    writer,
                    events,
                    BindXError.ERROR_BAD_REQUEST,
                    "${spec.displayName} takes one source image, but the request carried ${request.frameMemories.size}.",
                )
                writer = null
                return
            }
            val sourceMemory = request.frameMemories.singleOrNull()
            val bitmap = if (inpaintDir != null) {
                val source = sourceMemory?.let { readFrame512(it) }
                if (source == null) {
                    fail(writer, events, BindXError.ERROR_NOT_FOUND, "${spec.displayName} needs a source image on frameMemories.")
                    writer = null
                    return
                }
                val mask = request.maskMemory?.let { readFrame512(it) }
                editSource = source
                editMask = mask
                stages.mark("frame_decode")
                lastCode = emit(events, InferenceStatus.WARMING_UP, spec, "", "", started, lastCode)
                EpContextUNetResidency.install(context)
                val pipeline = EpContextInpaintPipeline(inpaintDir, context)
                val onStep = { done: Int, total: Int ->
                    if (!sawOutput) {
                        sawOutput = true
                        imageTtftMs = System.currentTimeMillis() - imageGenStartedAt
                        lastCode = emit(events, InferenceStatus.GENERATING, spec, "", "", started, lastCode)
                    }
                    events.onDiffusionProgress(
                        DiffusionProgress(
                            step = done,
                            totalSteps = total,
                            percent = ((done * 100) / total.coerceAtLeast(1)).coerceIn(0, 100),
                            elapsedMillis = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                        ),
                    )
                }
                val result = if (mask != null) {
                    pipeline.generate(request.prompt, negativePrompt, source, mask, steps, cfgScale, seed, strength, onStep)
                } else {
                    pipeline.imageToImage(request.prompt, negativePrompt, source, strength, steps, cfgScale, seed, onStep)
                }
                Log.i(tag, "INPAINT_TURN mask=${mask != null} strength=$strength timings=${result.timingsMs}")
                result.timingsMs.forEach { (name, ms) -> stages.record(name, ms) }
                stages.mark("pipeline")
                Bitmap.createBitmap(result.argb, InpaintConditioning.SIZE, InpaintConditioning.SIZE, Bitmap.Config.ARGB_8888)
            } else if (isQnn) {
                // The opened path is /proc/self/fd/N for a content URI; the QNN pack lives beside it
                // and is described by canonical bindx.json.
                val modelDir = pack?.takeIf { DiffusionPackPath.isDiffusionPack(it) }?.path
                    ?: DiffusionPackPath.directory(spec.modelUri)
                val readableDir = modelDir?.takeIf { dir ->
                    val f = File(dir)
                    f.isDirectory && DiffusionPackPath.isDiffusionPack(f)
                }
                val modelUri = runCatching { Uri.parse(spec.modelUri) }.getOrNull()
                if (readableDir == null && (modelUri == null || spec.modelUri.isBlank())) {
                    fail(
                        writer,
                        events,
                        BindXError.ERROR_NOT_FOUND,
                        "Could not find the image model folder for '${spec.displayName}'.",
                    )
                    writer = null
                    return
                }
                Log.i(tag, "diffusion dir=${readableDir ?: spec.modelUri}")
                val engine = qnn()
                val alreadyWarm = try {
                    engine.isDiffusionResident()
                } catch (_: Exception) {
                    false
                }
                Log.i(tag, "diffusion alreadyWarm=$alreadyWarm")
                if (!alreadyWarm) {
                    lastCode = emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started, lastCode)
                }
                val loadStartedAt = System.currentTimeMillis()
                val loaded = try {
                    if (readableDir != null) {
                        engine.loadDiffusionModel(readableDir)
                    } else {
                        engine.loadDiffusionModelFromUri(modelUri!!, context)
                    }
                } catch (e: HardwareDelegateFault) {
                    throw e
                } catch (e: Exception) {
                    Log.e(tag, "Failed loading QNN diffusion model: ${e.message}", e)
                    false
                }
                if (loaded && !alreadyWarm) imageLoadDurationMs = System.currentTimeMillis() - loadStartedAt
                if (!loaded) {
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Failed initializing QNN Stable Diffusion context for ${readableDir ?: spec.modelUri}")
                    writer = null
                    return
                }
                lastCode = emit(events, InferenceStatus.WARMING_UP, spec, "", "", started, lastCode)
                val progress = DiffusionProgressListener { step, totalSteps, previewRgba ->
                    val done = step + 1
                    val total = totalSteps.coerceAtLeast(1)
                    val pct = ((done * 100) / total).coerceIn(0, 100)
                    if (!sawOutput) {
                        sawOutput = true
                        imageTtftMs = System.currentTimeMillis() - imageGenStartedAt
                        lastCode = emit(events, InferenceStatus.GENERATING, spec, "", "", started, lastCode)
                    }
                    // Typed Lane 1 event, nothing on Lane 2.
                    events.onDiffusionProgress(
                        DiffusionProgress(
                            step = done,
                            totalSteps = total,
                            percent = pct,
                            elapsedMillis = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                        ),
                    )
                    if (previewRgba != null && previewRgba.size == PREVIEW_EDGE * PREVIEW_EDGE * 4) {
                        try {
                            val bmp = Bitmap.createBitmap(PREVIEW_EDGE, PREVIEW_EDGE, Bitmap.Config.ARGB_8888)
                            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(previewRgba))
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, PREVIEW_JPEG_QUALITY, baos)
                            bmp.recycle()
                            val jpeg = baos.toByteArray()
                            if (jpeg.size <= DiffusionPreview.MAX_BYTES) {
                                events.onDiffusionPreview(
                                    DiffusionPreview(
                                        step = done,
                                        totalSteps = total,
                                        width = PREVIEW_EDGE,
                                        height = PREVIEW_EDGE,
                                        mimeType = DiffusionPreview.MIME_JPEG,
                                        bytes = jpeg,
                                    ),
                                )
                            } else {
                                Log.w(tag, "IMG-01.2.1 preview dropped: ${jpeg.size} B > ${DiffusionPreview.MAX_BYTES} B")
                            }
                        } catch (e: Exception) {
                            Log.w(tag, "IMG-01.2.1 preview encode failed: ${e.message}")
                        }
                    }
                    true
                }
                val generated = try {
                    engine.generateImage(
                        prompt = request.prompt,
                        steps = steps,
                        seed = seed,
                        cfgScale = cfgScale,
                        negativePrompt = negativePrompt,
                        inspectAllSteps = inspectAllSteps,
                        progressListener = progress,
                    )
                } catch (e: HardwareDelegateFault) {
                    throw e
                } catch (e: Exception) {
                    Log.e(tag, "Error generating image via QNN NPU: ${e.message}", e)
                    null
                }
                generated
            } else {
                // Image turns run on the canonical bindx.json QNN context-binary engine or EPContext inpaint pipeline only.
                fail(
                    writer,
                    events,
                    BindXError.ERROR_INTERNAL,
                    "This image model needs a canonical bindx.json QNN context-binary or EPContext pack.",
                )
                writer = null
                return
            }
            val image = bitmap
            if (image == null) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "Stable Diffusion inference failed to sample image.")
                writer = null
                return
            }
            val baos = ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.PNG, 90, baos)
            val imageBytes = baos.toByteArray()
            stages.mark("png_encode")
            val imagesDir = File(context.getExternalFilesDir(null), "generated_images")
            if (!imagesDir.exists()) imagesDir.mkdirs()
            val imageFile = File(imagesDir, "img_${System.currentTimeMillis()}.png")
            val imageWidth = image.width
            val imageHeight = image.height
            image.recycle()
            // The file is the delivery channel, so a failed write fails the turn.
            try {
                FileOutputStream(imageFile).use { it.write(imageBytes) }
            } catch (e: Exception) {
                Log.e(tag, "Failed writing image to external files dir: ${e.message}", e)
                fail(writer, events, BindXError.ERROR_INTERNAL, "Could not save the generated image: ${e.message}")
                writer = null
                return
            }
            stages.mark("png_write")
            // Inspector companions: same stem as the output, so audit retention prunes them together.
            val stem = imageFile.nameWithoutExtension
            val sourceFile = editSource?.let { writeArgbPng(it, File(imagesDir, "${stem}_source.png")) }
            val maskFile = editMask?.let { writeArgbPng(it, File(imagesDir, "${stem}_mask.png")) }
            stages.mark("companion_pngs")
            if (!sawOutput) {
                imageTtftMs = System.currentTimeMillis() - imageGenStartedAt
                lastCode = emit(events, InferenceStatus.GENERATING, spec, "", "", started, lastCode)
            }
            val duration = (System.currentTimeMillis() - imageGenStartedAt).coerceAtLeast(1L)
            val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
            val coldLoad = imageLoadDurationMs > 0L
            val applied = AppliedImageGenSettings(
                steps = steps,
                cfgScale = cfgScale,
                seed = seed,
                negativePrompt = negativePrompt,
                inspectAllSteps = inspectAllSteps,
                width = imageWidth,
                height = imageHeight,
                seedRandom = wasRandomSeed,
                strength = if (inpaintDir != null) strength else 0f,
                sourceFile = sourceFile,
                maskFile = maskFile,
            )
            val appliedJson = JSONObject(applied.toJson())
                .put("loadDurationMs", imageLoadDurationMs)
                .put("ttftMs", imageTtftMs.coerceAtLeast(0L))
                .put("genDurationMs", duration)
                .put("coldLoad", coldLoad)
                .toString()
            // Typed final image (file path + applied params); Lane 2 carries nothing for image turns.
            events.onImageGenerated(
                GeneratedImage(
                    filePath = imageFile.absolutePath,
                    mimeType = GeneratedImage.MIME_PNG,
                    width = imageWidth,
                    height = imageHeight,
                    byteSize = imageBytes.size.toLong(),
                    appliedParams = ImageGenerationParams(
                        steps = steps,
                        cfgScale = cfgScale,
                        seed = seed,
                        negativePrompt = negativePrompt.ifBlank { null },
                        inspectAllSteps = inspectAllSteps,
                        seedRandom = wasRandomSeed,
                        strength = if (inpaintDir != null && sourceMemory != null) strength else 0f,
                    ),
                ),
            )
            emit(events, InferenceStatus.IDLE, spec, "", "", started, lastCode)
            writer.close()
            writer = null
            try {
                TokenPipeHelper.closePipe(outboundTokenPipe)
            } catch (_: Exception) {
            }
            val audit = JSONObject()
                .put("imageFile", imageFile.absolutePath)
                .put("imageBytes", imageBytes.size)
                .put("promptTokens", promptTokens)
                .put("completionTokens", 4)
                .put("loadDurationMs", imageLoadDurationMs)
                .put("ttftMs", imageTtftMs.coerceAtLeast(0L))
                .put("genDurationMs", duration)
                .put("coldLoad", coldLoad)
                .put("route", spec.displayName)
                .put("appliedParamsJson", appliedJson)
                .toString()
            // Lane 2 carried zero chunks; everything went out on typed events.
            events.onFinished(0, 0, duration, audit)
            stages.mark("events")
            stages.log()
            ModelPerfLog.logSample(
                ModelPerfLog.Sample(
                    modelId = spec.modelId,
                    modality = spec.modality,
                    coldLoad = coldLoad,
                    loadDurationMs = imageLoadDurationMs,
                    ttftMs = imageTtftMs.coerceAtLeast(0L),
                    genDurationMs = duration,
                    requestId = request.requestId,
                ),
            )
        } catch (e: HardwareDelegateFault) {
            Log.e(tag, "HARDWARE_DELEGATE_FAULT tier=${e.tier} ${e.message}", e)
            val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, "", "")
            reportHardwareDelegateFailure(
                writer,
                events,
                e,
                detail,
                (System.currentTimeMillis() - started).coerceAtLeast(0L),
            )
            writer = null
        } catch (e: Exception) {
            Log.e(tag, "image turn failed: ${e.message}", e)
            fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "Image worker failed")
        } finally {
            try {
                heldFd?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeArgbPng(argb: IntArray, file: File): String? = try {
        val bmp = Bitmap.createBitmap(argb, InpaintConditioning.SIZE, InpaintConditioning.SIZE, Bitmap.Config.ARGB_8888)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        bmp.recycle()
        file.absolutePath
    } catch (e: Exception) {
        Log.w(tag, "inspector companion ${file.name} not saved: ${e.message}")
        null
    }

    private companion object {
        /** QNN SD1.5 VAE preview edge (RGBA 512x512). */
        const val PREVIEW_EDGE = 512
        const val PREVIEW_JPEG_QUALITY = 55
    }

    /** Maps a Lane 3 region, decodes it with the stored pixel values, and resizes to 512x512. */
    private fun readFrame512(memory: android.os.SharedMemory): IntArray = FrameMemoryHelper.map(memory).use { frame ->
        RawImageDecoder.resize(RawImageDecoder.decode(frame), InpaintConditioning.SIZE, InpaintConditioning.SIZE).argb
    }

    private fun openModel(uriString: String): Pair<String?, ParcelFileDescriptor?> {
        val uri = Uri.parse(uriString)
        return when (uri.scheme) {
            "content" -> {
                try {
                    val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    if (pfd != null) "/proc/self/fd/${pfd.fd}" to pfd else null to null
                } catch (e: Exception) {
                    Log.w(tag, "Failed opening fd for content URI: ${e.message}")
                    null to null
                }
            }

            "file" -> uri.path to null

            else -> uriString to null
        }
    }

    private fun emit(
        events: WorkerTurnEvents,
        code: Int,
        spec: WorkerLoadSpec,
        swapFrom: String,
        swapTo: String,
        started: Long,
        lastCode: Int,
    ): Int {
        if (lastCode == code) return lastCode
        val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, swapFrom, swapTo)
        events.onStatus(code, detail, (System.currentTimeMillis() - started).coerceAtLeast(0L))
        return code
    }

    private fun fail(
        writer: TokenPipeWriter?,
        events: WorkerTurnEvents,
        code: Int,
        message: String,
    ) {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        events.onError(code, message)
    }
}
