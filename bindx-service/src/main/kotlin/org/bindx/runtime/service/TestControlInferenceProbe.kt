package org.bindx.runtime.service

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.system.Os
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp

/**
 * ACTION_TEST_INFERENCE probe extracted from [TestControlReceiver].
 * Behavior unchanged.
 */
internal object TestControlInferenceProbe {
    private const val TAG = "TestControlReceiver"

    fun run(
        context: Context,
        app: BindXApplication,
        intent: Intent,
        scope: CoroutineScope,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
        val modelId = intent.getStringExtra("modelId") ?: intent.getStringExtra("model_id")
        val prompt = intent.getStringExtra("prompt") ?: "hi"
        val systemPrompt = intent.getStringExtra("systemPrompt")
        val maxTokens = intent.getIntExtra("maxTokens", 128)
        val maxThoughtTokensExtra = if (intent.hasExtra("maxThoughtTokens")) {
            intent.getIntExtra("maxThoughtTokens", -1)
        } else {
            null
        }
        val modality = intent.getStringExtra("modality") ?: Modality.TEXT_LLM
        val accelExtra = intent.getStringExtra("accel")
        if (!accelExtra.isNullOrBlank() && !modelId.isNullOrBlank()) {
            org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context)
                .edit()
                .putString(org.bindx.runtime.ui.models.ModelTuningPrefs.accelKey(modelId), accelExtra.trim().uppercase())
                .apply()
        }
        if (!modelId.isNullOrBlank()) {
            val tfEdit = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context).edit()
            var hasTfExtra = false
            if (intent.hasExtra("tfFastMode")) {
                tfEdit.putBoolean(org.bindx.runtime.ui.models.ModelTuningPrefs.tfFastModeKey(modelId), intent.getBooleanExtra("tfFastMode", true))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfExpBits")) {
                tfEdit.putInt(org.bindx.runtime.ui.models.ModelTuningPrefs.tfExpBitsKey(modelId), intent.getIntExtra("tfExpBits", 4))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfCacheMib")) {
                tfEdit.putInt(org.bindx.runtime.ui.models.ModelTuningPrefs.moeCacheMibKey(modelId), intent.getIntExtra("tfCacheMib", 2048))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfMtp")) {
                tfEdit.putBoolean(org.bindx.runtime.ui.models.ModelTuningPrefs.tfMtpKey(modelId), intent.getBooleanExtra("tfMtp", true))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfPrefillChunk")) {
                tfEdit.putInt(org.bindx.runtime.ui.models.ModelTuningPrefs.tfPrefillChunkKey(modelId), intent.getIntExtra("tfPrefillChunk", 0))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfIoThreads")) {
                tfEdit.putInt(org.bindx.runtime.ui.models.ModelTuningPrefs.tfIoThreadsKey(modelId), intent.getIntExtra("tfIoThreads", 0))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfIoMode")) {
                tfEdit.putString(org.bindx.runtime.ui.models.ModelTuningPrefs.tfIoModeKey(modelId), intent.getStringExtra("tfIoMode").orEmpty())
                hasTfExtra = true
            }
            if (intent.hasExtra("tfIoChunks")) {
                tfEdit.putInt(org.bindx.runtime.ui.models.ModelTuningPrefs.tfIoChunksKey(modelId), intent.getIntExtra("tfIoChunks", 0))
                hasTfExtra = true
            }
            if (intent.hasExtra("tfQ2Pack")) {
                tfEdit.putBoolean(org.bindx.runtime.ui.models.ModelTuningPrefs.tfQ2PackKey(modelId), intent.getBooleanExtra("tfQ2Pack", false))
                hasTfExtra = true
            }
            if (hasTfExtra) tfEdit.apply()
        }
        val stepsExtra = intent.getIntExtra("steps", 0)
        val cfgExtra = intent.getFloatExtra("cfg", 0f)
        val hasSeed = intent.hasExtra("seed")
        val seedExtra = intent.getLongExtra("seed", -1L)
        val hasNegPrompt = intent.hasExtra("negativePrompt")
        val negPromptExtra = intent.getStringExtra("negativePrompt")
        // Image source / mask PNG paths (Lane 3, FORMAT_PNG), `uncrop` border px (border mask), `strength`.
        val imagePathExtra = intent.getStringExtra("image")
        val maskPathExtra = intent.getStringExtra("mask")
        val uncropExtra = intent.getStringExtra("uncrop")?.toIntOrNull() ?: 0
        val strengthExtra = intent.getStringExtra("strength")?.toFloatOrNull() ?: 0f
        // IMG-01.2.3: put extras on ImageGenerationParams (do not mutate Hub prefs from test harness)
        val imageParamsExtra = if (
            Modality.isImageRequest(modality) &&
            (stepsExtra > 0 || cfgExtra > 0f || hasSeed || hasNegPrompt || seedExtra == -1L || strengthExtra > 0f)
        ) {
            ImageGenerationParams(
                steps = stepsExtra,
                cfgScale = cfgExtra,
                seed = seedExtra,
                negativePrompt = negPromptExtra,
                strength = strengthExtra,
            )
        } else {
            null
        }
        val readerMode = intent.getStringExtra("reader") ?: "drain"
        val packageName = intent.getStringExtra("package")?.trim()?.takeIf { it.isNotEmpty() }
            ?: intent.getStringExtra(TestControlReceiver.EXTRA_PACKAGE_NAME)?.trim()?.takeIf { it.isNotEmpty() }
            ?: "org.bindx.chat"
        val sessionId = intent.getStringExtra("sessionId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: "automated-test-session"
        val readerDone = java.util.concurrent.CountDownLatch(1)
        Log.i(
            TAG,
            "ACTION_TEST_INFERENCE: modelId=$modelId, prompt='$prompt', modality=$modality, " +
                "accel=$accelExtra, steps=$stepsExtra, cfg=$cfgExtra, reader=$readerMode, " +
                "package=$packageName, session=$sessionId",
        )
        Log.i(TAG, "TEST_RT_04_6_CALLER package=$packageName session=$sessionId")

        scope.launch {
            try {
                context.startForegroundService(
                    Intent(context, BindXService::class.java).apply {
                        action = BindXService.ACTION_ELEVATE_FOREGROUND
                        putExtra(BindXService.EXTRA_APP_NAME, "Automated Test")
                    },
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed elevating to foreground: ${e.message}")
            }
            var mappedFrames: FrameMemoryHelper.MappedFrames? = null
            val connLatch = java.util.concurrent.CountDownLatch(1)
            val conn = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                    connLatch.countDown()
                }
                override fun onServiceDisconnected(name: android.content.ComponentName?) {}
            }
            val serviceIntent = Intent("org.bindx.runtime.service.BIND").apply {
                setPackage(app.packageName)
            }
            val bound = try {
                app.bindService(serviceIntent, conn, Context.BIND_AUTO_CREATE)
            } catch (e: Exception) {
                Log.w(TAG, "Failed binding service: ${e.message}")
                false
            }
            if (bound) {
                connLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            }
            try {
                val appInfo = AuthorizedApp(
                    packageName = packageName,
                    certHash = "TEST_HARNESS",
                    appName = "Automated Test Harness",
                    allowedModalities = "TEXT_LLM,TTS,STT,TEXT_TO_IMAGE",
                    expiresAt = 0L,
                )
                val attachFrame = intent.getBooleanExtra("frame", false)
                // `--ei frames N` sends N distinct 8x8 images in one request (multi-image vision).
                val frameCount = intent.getIntExtra("frames", if (attachFrame) 1 else 0)
                // `--es modality STT --es audio_file <wav>` sends the WAV as an STT data URI (piped when large),
                // the same request the Manager Playground / Benchmark sends.
                val audioFile = intent.getStringExtra("audio_file")
                val requestPrompt = if (readerMode == "stall" || readerMode == "close") {
                    "\u0000BINDX_LANE2_FILL"
                } else if (modality == Modality.STT && audioFile != null) {
                    "data:audio/wav;base64," + java.util.Base64.getEncoder().encodeToString(java.io.File(audioFile).readBytes())
                } else {
                    prompt
                }
                var request = org.bindx.core.InferenceRequest(
                    requestId = "test-infer-${System.currentTimeMillis()}",
                    sessionId = sessionId,
                    prompt = requestPrompt,
                    systemPrompt = systemPrompt,
                    modality = modality,
                    preferredModelId = modelId,
                    allowWebApi = false,
                    textParams = TextGenerationParams(
                        maxTokens = maxTokens,
                        maxThoughtTokens = maxThoughtTokensExtra,
                    ),
                    imageParams = imageParamsExtra,
                )
                if (modality == Modality.STT && audioFile != null) {
                    if (requestPrompt.length > 64 * 1024) request = org.bindx.core.TextPipeHelper.createPipedRequest(request)
                    Log.i(TAG, "TEST_STT_PROBE_AUDIO file=$audioFile chars=${requestPrompt.length} piped=${request.promptPipe != null}")
                }
                mappedFrames = null
                if (frameCount > 0 && modality == Modality.TEXT_LLM) {
                    val inputs = List(frameCount) { FrameMemoryHelper.FrameInput(TestControlIpcHarness.rgba(8, 8), 8, 8) }
                    request = FrameMemoryHelper.attachFrames(request, inputs)
                    Log.i(TAG, "TEST_VIS_01_4_REQUEST 8x8 count=$frameCount")
                }
                // `--es image_file <jpg|png>` sends one real picture; `--es video_dir <dir>` sends the
                // dir's *.jpg files, in name order, as one video clip (frames sampled at 2 fps).
                val imageFile = intent.getStringExtra("image_file")
                val videoDir = intent.getStringExtra("video_dir")
                if (modality == Modality.TEXT_LLM && imageFile != null) {
                    request = FrameMemoryHelper.attachFrames(request, listOf(fileFrame(java.io.File(imageFile))))
                    Log.i(TAG, "TEST_LFM3_PROBE_IMAGE file=$imageFile")
                }
                if (modality == Modality.TEXT_LLM && videoDir != null) {
                    val files = java.io.File(videoDir)
                        .listFiles { f -> f.name.endsWith(".jpg", ignoreCase = true) }
                        ?.sortedBy { it.name }
                        .orEmpty()
                    request = FrameMemoryHelper.attachVideoFrames(request, files.map { fileFrame(it) })
                    Log.i(TAG, "TEST_LFM3_PROBE_VIDEO dir=$videoDir frames=${files.size}")
                }
                if (Modality.isImageRequest(modality) && imagePathExtra != null) {
                    val png = java.io.File(imagePathExtra).readBytes()
                    val size = 512
                    request = FrameMemoryHelper.attachFrames(
                        request,
                        listOf(FrameMemoryHelper.FrameInput(png, size, size, FrameMemoryHelper.FORMAT_PNG)),
                    )
                    if (maskPathExtra != null) {
                        request = FrameMemoryHelper.attachMaskCompressed(request, java.io.File(maskPathExtra).readBytes(), size, size)
                    } else if (uncropExtra > 0) {
                        val b = uncropExtra
                        request = FrameMemoryHelper.attachMask(request, FrameMemoryHelper.borderMask(size, size, b, b, b, b), size, size)
                    }
                    Log.i(TAG, "TEST_IMAGE_EDIT_REQUEST image=$imagePathExtra mask=$maskPathExtra uncrop=$uncropExtra strength=$strengthExtra")
                }
                val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                    override fun onRoutingDecided(route: String?) {
                        Log.i(TAG, "TEST_INFERENCE_ROUTING: route='$route'")
                    }
                    override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                        Log.i(TAG, "TEST_INFERENCE_COMPLETE: reason='${stats?.finishReason}' promptTokens=${stats?.promptTokens} completionTokens=${stats?.completionTokens} contextTokens=${stats?.contextTokens} audioCount=${stats?.audioCount} audioMs=${stats?.audioMs} audioEncodeMs=${stats?.audioEncodeMs} generationMs=${stats?.generationMs} durationMs=${stats?.durationMs} ttftMs=${stats?.ttftMs}")
                        logReaderOutcome(readerMode, 0, context)
                        readerDone.countDown()
                    }
                    override fun onError(errorCode: Int, errorMessage: String?) {
                        Log.e(TAG, "TEST_INFERENCE_ERROR: code=$errorCode message='$errorMessage'")
                        logReaderOutcome(readerMode, errorCode, context)
                        readerDone.countDown()
                    }
                    override fun onConsentRequired(consentIntent: Intent?) {
                        Log.w(TAG, "TEST_INFERENCE_CONSENT_REQUIRED: intent='$consentIntent'")
                    }
                    override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
                    override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
                    override fun onParamsAcknowledged(ack: InferenceAck?) {
                        Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                    }
                    override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                        val modality = org.bindx.core.InferenceStatusDetail.decode(detailMessage.orEmpty())?.modality.orEmpty()
                        Log.i(TAG, "TEST_IPC_01_2_STATUS code=$statusCode modality=$modality elapsed=$elapsedMillis")
                    }

                    // Typed TEXT_TO_IMAGE events (Lane 2 stays empty).
                    override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {
                        Log.i(TAG, "TEST_IMG_01_2_1_PROGRESS step=${progress?.step} total=${progress?.totalSteps} pct=${progress?.percent}")
                    }
                    override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {
                        Log.i(TAG, "TEST_IMG_01_2_1_PREVIEW step=${preview?.step} ${preview?.width}x${preview?.height} bytes=${preview?.bytes?.size} mime=${preview?.mimeType}")
                    }
                    override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {
                        Log.i(TAG, "TEST_IMG_01_2_IMAGE path=${image?.filePath} ${image?.width}x${image?.height} bytes=${image?.byteSize} fd=${image?.imageFd != null} steps=${image?.appliedParams?.steps} seed=${image?.appliedParams?.seed}")
                        try {
                            image?.imageFd?.close()
                        } catch (_: Exception) {}
                    }
                    override fun onContextTokens(contextTokens: Int) {
                        Log.i(TAG, "TEST_INFERENCE_CONTEXT: contextTokens=$contextTokens")
                    }
                    override fun onPrefill(promptTokens: Int, prefillMs: Long) {
                        Log.i(TAG, "TEST_INFERENCE_PREFILL: promptTokens=$promptTokens prefillMs=$prefillMs")
                    }
                }
                val pipe = TokenPipeHelper.createPipe()
                if (readerMode == "stall") {
                    shrinkPipe(pipe[0])
                    Lane2PipeTestHooks.capacityBytes = 4096
                }
                if (readerMode == "stall" || readerMode == "close") {
                    Log.i(TAG, "TEST_IPC_02_3_PIPE_BYTES=${pipeCapacity(pipe[0])} workerPid=${workerPid(context)}")
                }
                if (readerMode != "stall") {
                    Thread {
                        try {
                            val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                            while (true) {
                                val chunk = TokenPipeHelper.readRawChunk(inputStream) ?: break
                                Log.i(TAG, "TEST_INFERENCE_TOKEN: '$chunk'")
                                if (readerMode == "close") {
                                    Log.i(TAG, "TEST_IPC_02_3_READER_CLOSED")
                                    break
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Pipe reader error: ${e.message}")
                        } finally {
                            TokenPipeHelper.closePipe(pipe[0])
                        }
                    }.start()
                }
                val pipeline = InferencePipeline(context, ConsentNotificationManager(context))
                pipeline.executeApprovedInference(
                    appInfo = appInfo,
                    request = request,
                    callback = callback,
                    scope = scope,
                    onInferenceStarted = { Log.i(TAG, "TEST_INFERENCE_STARTED") },
                    onInferenceFinished = { Log.i(TAG, "TEST_INFERENCE_FINISHED") },
                    frames = mappedFrames,
                    tokenPipe = pipe[1],
                )
                if (readerMode == "stall" || readerMode == "close") {
                    val signaled = readerDone.await(20, java.util.concurrent.TimeUnit.SECONDS)
                    val pid = workerPid(context)
                    val label = if (readerMode == "stall") "STALL" else "KILL_READER"
                    Log.i(TAG, "TEST_IPC_02_3_${label}_DONE signaled=$signaled workerPid=$pid")
                    if (readerMode == "stall") TokenPipeHelper.closePipe(pipe[0])
                }
            } catch (e: Exception) {
                try {
                    mappedFrames?.close()
                } catch (_: Exception) {}
                Log.e(TAG, "ACTION_TEST_INFERENCE exception: ${e.message}", e)
            } finally {
                Lane2PipeTestHooks.capacityBytes = 0
                try {
                    context.startService(
                        Intent(context, BindXService::class.java).apply {
                            action = BindXService.ACTION_DROP_FOREGROUND
                        },
                    )
                } catch (_: Exception) {}
                if (bound) {
                    try {
                        app.unbindService(conn)
                    } catch (_: Exception) {}
                }
                try {
                    pendingResult.finish()
                } catch (_: Exception) {}
            }
        }
    }

    /** A JPEG or PNG file as one compressed frame; the size comes from the file's header. */
    private fun fileFrame(file: java.io.File): FrameMemoryHelper.FrameInput {
        val bytes = file.readBytes()
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not an image: ${file.path}" }
        val format = if (file.name.endsWith(".png", ignoreCase = true)) {
            FrameMemoryHelper.FORMAT_PNG
        } else {
            FrameMemoryHelper.FORMAT_JPEG
        }
        return FrameMemoryHelper.FrameInput(bytes, bounds.outWidth, bounds.outHeight, format)
    }

    private fun logReaderOutcome(mode: String, code: Int, context: Context) {
        if (mode != "stall" && mode != "close") return
        val tag = if (mode == "stall") "TEST_IPC_02_3_STALL" else "TEST_IPC_02_3_KILL_READER"
        Log.i(TAG, "$tag code=$code workerPid=${workerPid(context)}")
    }

    private fun workerPid(context: Context): Int {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return -1
        return manager.runningAppProcesses
            ?.firstOrNull { it.processName.endsWith(":inference_worker") }
            ?.pid
            ?: -1
    }

    /** Linux `F_SETPIPE_SZ`. A 4 KB pipe fills during a short Qwen turn. */
    private fun shrinkPipe(pfd: android.os.ParcelFileDescriptor) {
        val fd = try {
            pfd.fileDescriptor
        } catch (_: Throwable) {
            null
        } ?: return
        try {
            Os.fcntlInt(fd, F_SETPIPE_SZ, 4096)
        } catch (error: Exception) {
            Log.w(TAG, "F_SETPIPE_SZ skipped: ${error.message}")
        }
    }

    private fun pipeCapacity(pfd: android.os.ParcelFileDescriptor): Int {
        val fd = try {
            pfd.fileDescriptor
        } catch (_: Throwable) {
            null
        } ?: return -1
        return try {
            Os.fcntlInt(fd, F_GETPIPE_SZ, 0)
        } catch (_: Exception) {
            -1
        }
    }

    private const val F_GETPIPE_SZ = 1032
    private const val F_SETPIPE_SZ = 1031
}
