package org.bindx.manager.ui.components.playground

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.attachment.ImageAttachmentMeta
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.frame.RgbaFrame
import org.bindx.runtime.common.frame.RgbaImage
import org.bindx.runtime.common.stats.TokenCounts
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.ChatComposer
import org.bindx.runtime.common.ui.chat.ComposerState
import org.bindx.runtime.common.ui.chat.DraftImageAttachmentStrip
import org.bindx.runtime.common.ui.chat.UserMessageBubble
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.chat.rememberFollowStreamConnection

object VisionPlaygroundDefaults {
    const val MAX_ATTACHMENTS = ImageAttachmentHelper.MAX_ATTACHMENTS
    const val DEFAULT_VISION_PROMPT = "Describe this image in detail and transcribe any visible text."

    val SAMPLE_PROMPTS = listOf(
        "Describe everything you see in detail and transcribe any visible text.",
        "Extract and transcribe all visible text, numbers, and labels (OCR).",
        "Compare the attached images and summarize their key similarities and differences.",
        "Identify the main objects, colors, and spatial layout in the scene.",
    )

    /** The typed prompt, or a default for images alone. Audio alone stays an empty prompt. */
    fun effectivePrompt(rawPrompt: String, attachmentCount: Int, audioCount: Int = 0): String {
        val trimmed = rawPrompt.trim()
        if (trimmed.isNotEmpty()) return trimmed
        if (attachmentCount == 0 && audioCount > 0) return ""
        return if (attachmentCount > 1) {
            "Describe each attached image and compare what they show."
        } else {
            DEFAULT_VISION_PROMPT
        }
    }

    fun buildVisionTurnPrompt(
        history: List<PlaygroundChatMessage>,
        currentPrompt: String,
        attachmentCount: Int,
        audioCount: Int = 0,
    ): String {
        val resolved = effectivePrompt(currentPrompt, attachmentCount, audioCount)
        if (history.isEmpty()) return resolved
        val sb = StringBuilder()
        for (msg in history) {
            when (msg.role) {
                ChatRole.USER -> {
                    val attNote = when {
                        msg.attachments.isNotEmpty() -> "[Attached ${msg.attachments.size} image(s)] "
                        msg.videoLabel != null -> "[Attached a video clip] "
                        else -> ""
                    }
                    sb.append("User: ").append(attNote).append(PlaygroundAudio.historyNote(msg.audioClips))
                        .append(msg.text.trim()).append("\n")
                }

                ChatRole.ASSISTANT -> sb.append("Assistant: ").append(msg.text.trim()).append("\n")

                ChatRole.SYSTEM -> sb.append("System: ").append(msg.text.trim()).append("\n\n")
            }
        }
        sb.append("User: ").append(resolved)
        return sb.toString()
    }

    /**
     * Client-side guard, run before any request. Returns why these frames cannot travel in one request
     * (more than [FrameMemoryHelper.MAX_FRAMES], or over [FrameMemoryHelper.MAX_TOTAL_BYTES]), or null.
     */
    fun frameBudgetProblem(frames: List<RgbaImage>): String? = try {
        FrameMemoryHelper.requireInputsWithinBudget(frames.map { it.toFrameInput() })
        null
    } catch (e: IllegalArgumentException) {
        e.message ?: "The attached images are too large."
    }

    /**
     * Generates a synthetic test card image in the app's attachments directory so users
     * can test Vision / OCR immediately with 1 tap even if the device gallery is empty.
     */
    fun createSyntheticTestAttachment(context: Context, index: Int = 1): ImageAttachmentMeta {
        val width = 640
        val height = 400
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(if (index % 2 == 1) android.graphics.Color.rgb(22, 33, 62) else android.graphics.Color.rgb(28, 49, 44))

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(38, 56, 89)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(32f, 32f, width - 32f, height - 32f), 24f, 24f, cardPaint)

        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (index % 2 == 1) android.graphics.Color.rgb(139, 92, 246) else android.graphics.Color.rgb(0, 230, 118)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(110f, 120f, 36f, accentPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 34f
            isFakeBoldText = true
        }
        canvas.drawText("BindX Vision Test Card #$index", 170f, 120f, titlePaint)

        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(200, 214, 229)
            textSize = 24f
        }
        canvas.drawText("Modality: VISION (Multimodal)", 64f, 210f, bodyPaint)
        canvas.drawText("Resolution: 640x400 JPEG", 64f, 255f, bodyPaint)
        canvas.drawText("Sample Code: BX-VIS-${100 + index}", 64f, 300f, bodyPaint)

        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
        val fileName = "vision_sample_card_$index.jpg"
        val file = File(dir, fileName)
        file.outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bmp.recycle()
        return ImageAttachmentMeta(
            name = fileName,
            mimeType = "image/jpeg",
            uriString = "file://${file.absolutePath}",
            sizeBytes = file.length(),
            sourceKind = "sample",
            sourceLabel = "Sample Card",
        )
    }
}

@Composable
fun VisionPlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
    app: ModelManagerApp = LocalContext.current.applicationContext as ModelManagerApp,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val followingBottom = remember { mutableStateOf(true) }
    val followMaxPx = remember { intArrayOf(-1) }

    val messages = app.playgroundVisionMessages
    val pendingAttachments = remember { mutableStateListOf<ImageAttachmentMeta>() }

    var sessionPeakRss by remember { mutableLongStateOf(0L) }
    var usedContextTokens by remember { mutableIntStateOf(estimatePlaygroundContextTokens(messages)) }
    // False until the engine reports its own count; the estimate stands in only until then.
    var sawEngineContext by remember { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showAttachMenu by remember { mutableStateOf(false) }
    val hears = PlaygroundAudio.hears(selectedModel)
    val seesVideo = PlaygroundVideo.seesVideo(selectedModel)
    var pendingVideo by remember { mutableStateOf<PlaygroundVideo.StagedVideo?>(null) }
    LaunchedEffect(selectedModel.id, seesVideo) {
        if (!seesVideo) pendingVideo = null
    }
    val mic = rememberPlaygroundMic(onError = { errorMessage = it })
    LaunchedEffect(selectedModel.id, hears) {
        if (!hears) mic.discardAll()
    }

    // Fullscreen image viewer state
    var fullscreenBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var fullscreenTitle by remember { mutableStateOf("") }
    var fullscreenSpecs by remember { mutableStateOf("") }

    val messageCount = messages.size
    val streamFollow = rememberFollowStreamConnection(scrollState, followingBottom, messageCount)

    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) {
            usedContextTokens = 0
            sawEngineContext = false
        } else if (!isGenerating && !sawEngineContext) {
            usedContextTokens = estimatePlaygroundContextTokens(messages)
        }
    }

    fun stageUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (pendingVideo != null) {
            Toast.makeText(context, "A turn carries a video clip or images, not both. Remove the clip first.", Toast.LENGTH_LONG).show()
            return
        }
        val plan = ImageAttachmentPicker.plan(uris, pendingAttachments.size, VisionPlaygroundDefaults.MAX_ATTACHMENTS)
        coroutineScope.launch(Dispatchers.IO) {
            for (uri in plan.accepted) {
                val staged = ImageAttachmentHelper.stagePickedImage(
                    context = context,
                    filesDir = context.filesDir,
                    uri = uri,
                )
                withContext(Dispatchers.Main) { pendingAttachments.add(staged) }
            }
            plan.message?.let { note ->
                withContext(Dispatchers.Main) { Toast.makeText(context, note, Toast.LENGTH_LONG).show() }
            }
        }
    }

    val multiImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ImageAttachmentPicker.contract(),
    ) { uris: List<Uri> ->
        stageUris(uris)
    }

    fun stageVideo(uri: Uri?) {
        if (uri == null) return
        if (pendingAttachments.isNotEmpty()) {
            Toast.makeText(context, "A turn carries a video clip or images, not both. Remove the images first.", Toast.LENGTH_LONG).show()
            return
        }
        coroutineScope.launch(Dispatchers.IO) {
            val staged = try {
                PlaygroundVideo.probe(context, uri)
            } catch (e: IllegalArgumentException) {
                withContext(Dispatchers.Main) { errorMessage = e.message ?: "Could not read the clip." }
                return@launch
            }
            withContext(Dispatchers.Main) { pendingVideo = staged }
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        stageVideo(uri)
    }

    fun attachSampleCard() {
        if (!ImageAttachmentHelper.canAddAttachment(pendingAttachments.size, VisionPlaygroundDefaults.MAX_ATTACHMENTS)) {
            Toast.makeText(
                context,
                "Up to ${VisionPlaygroundDefaults.MAX_ATTACHMENTS} image attachments per turn.",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        coroutineScope.launch(Dispatchers.IO) {
            val sampleIndex = pendingAttachments.size + 1
            val sample = VisionPlaygroundDefaults.createSyntheticTestAttachment(context, sampleIndex)
            withContext(Dispatchers.Main) {
                pendingAttachments.add(sample)
                if (inputText.isBlank()) {
                    inputText = VisionPlaygroundDefaults.SAMPLE_PROMPTS.first()
                }
            }
        }
    }

    fun stopGeneration() {
        activeJob?.cancel()
        activeJob = null
        isGenerating = false
        val lastIdx = messages.indexOfLast { it.role == ChatRole.ASSISTANT && it.isStreaming }
        if (lastIdx >= 0) {
            val curr = messages[lastIdx]
            messages[lastIdx] = curr.copy(
                text = curr.text + " [Evaluation Stopped]",
                isStreaming = false,
                isStillThinking = false,
            )
        }
    }

    fun sendMessage() {
        val rawPrompt = inputText.trim()
        val attachmentsSnapshot = pendingAttachments.toList()
        val videoSnapshot = pendingVideo
        val mediaCount = attachmentsSnapshot.size + (if (videoSnapshot != null) 1 else 0)
        if (!PlaygroundAudio.canSend(rawPrompt, mediaCount, mic.clips.size) || isGenerating || mic.isRecording) return
        if (videoSnapshot != null && attachmentsSnapshot.isNotEmpty()) {
            errorMessage = "A turn carries a video clip or images, not both."
            return
        }

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        val clips = mic.takeAll()
        val clipsMs = PlaygroundAudio.totalMs(clips)
        val effectiveUserText = if (videoSnapshot != null && rawPrompt.isBlank()) {
            PlaygroundVideo.DEFAULT_PROMPT
        } else {
            VisionPlaygroundDefaults.effectivePrompt(rawPrompt, attachmentsSnapshot.size, clips.size)
        }
        inputText = ""
        pendingAttachments.clear()
        pendingVideo = null

        val priorHistory = messages.toList()
        val userMessage = PlaygroundChatMessage(
            role = ChatRole.USER,
            text = effectiveUserText,
            attachments = attachmentsSnapshot,
            audioClips = clips.size,
            audioMs = clipsMs,
            videoLabel = videoSnapshot?.let { PlaygroundVideo.summary(it) },
            video = videoSnapshot?.let { it.uri.toString() to it.name },
        )
        messages.add(userMessage)
        val userIdx = messages.size - 1

        val assistantMessage = PlaygroundChatMessage(
            role = ChatRole.ASSISTANT,
            text = "",
            isStreaming = true,
        )
        messages.add(assistantMessage)
        val assistantIdx = messages.size - 1
        followingBottom.value = true
        coroutineScope.launch {
            scrollState.animateScrollTo(scrollState.maxValue)
        }

        val maxEdge = selectedModel.maxImageEdge.takeIf { it > 0 } ?: RgbaFrame.MAX_PATCH_EDGE
        val turnBaseEstimate = estimatePlaygroundContextTokens(messages)
        if (!sawEngineContext) usedContextTokens = turnBaseEstimate

        fun failAssistant(text: String) {
            if (assistantIdx in messages.indices) {
                messages[assistantIdx] = messages[assistantIdx].copy(text = text, isStreaming = false)
            }
            isGenerating = false
        }

        isGenerating = true
        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstTokenTime = 0L
            var pieces = 0
            var totalTokensGenerated = 0
            var contextBaseline = -1
            var contextGenerated = 0
            val accumulated = StringBuilder()
            val tracker = PlaygroundTurnTracker(startTime)
            messages.applyTurnClock(assistantIdx, tracker)
            onTelemetryUpdate(
                PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = true, contextTokens = usedContextTokens, phase = tracker.phase),
            )

            fun emitLiveTelemetry(now: Long = System.currentTimeMillis()): PlaygroundTelemetry {
                val liveTtft = if (firstTokenTime > 0L) (firstTokenTime - startTime).coerceAtLeast(1L) else 0L
                val liveDuration = (now - startTime).coerceAtLeast(1L)
                val liveTps = if (totalTokensGenerated > 0 && firstTokenTime > 0L && now > firstTokenTime) {
                    (totalTokensGenerated * 1000.0) / (now - firstTokenTime).coerceAtLeast(1L)
                } else {
                    0.0
                }
                val currentRss = getProcessRssMb(context)
                if (currentRss > sessionPeakRss) {
                    sessionPeakRss = currentRss
                }
                // The engine's count is the gauge. The estimate only runs ahead of the first engine value.
                if (!sawEngineContext) usedContextTokens = turnBaseEstimate + totalTokensGenerated
                return PlaygroundTelemetry(
                    ttftMs = liveTtft,
                    tokPerSec = liveTps,
                    totalTokens = totalTokensGenerated,
                    durationMs = liveDuration,
                    peakRssMb = sessionPeakRss,
                    isRunning = true,
                    contextTokens = usedContextTokens,
                    phase = TurnPhase.GENERATE,
                ).also(onTelemetryUpdate)
            }

            try {
                // Every attached image goes in ONE request, so the model sees them together.
                val frames = mutableListOf<RgbaImage>()
                for (att in attachmentsSnapshot) {
                    try {
                        frames += withContext(Dispatchers.IO) {
                            ImageFrameLoader.load(context, Uri.parse(att.uriString), maxEdge)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errorMessage = "Could not decode image ${att.name}: ${e.message}"
                        failAssistant("[Error: Could not decode attached image ${att.name}]")
                        return@launch
                    }
                }
                val videoFrames = if (videoSnapshot == null) {
                    emptyList()
                } else {
                    try {
                        withContext(Dispatchers.IO) {
                            PlaygroundVideo.decodeFrames(context, videoSnapshot, maxEdge) { extracted, total ->
                                if (userIdx in messages.indices) {
                                    messages[userIdx] = messages[userIdx].copy(videoProgress = extracted to total)
                                }
                            }
                        }.also {
                            if (userIdx in messages.indices) {
                                messages[userIdx] = messages[userIdx].copy(videoProgress = null)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errorMessage = "Could not decode video ${videoSnapshot.name}: ${e.message}"
                        failAssistant("[Error: Could not decode video ${videoSnapshot.name}: ${e.message}]")
                        return@launch
                    }
                }
                if (videoFrames.isNotEmpty()) {
                    android.util.Log.i(
                        "PlaygroundVideo",
                        "TEST_LFM3_VIDEO_SEND model=${selectedModel.id} frames=${videoFrames.size} " +
                            "size=${videoFrames[0].width}x${videoFrames[0].height} bytes=${videoFrames.sumOf { it.bytes.remaining().toLong() }}",
                    )
                }
                if (frames.isNotEmpty()) {
                    val budgetProblem = VisionPlaygroundDefaults.frameBudgetProblem(frames)
                    if (budgetProblem != null) {
                        errorMessage = "These images are too large to send together: $budgetProblem"
                        failAssistant("[Error: These images are too large to send together ($budgetProblem). Remove some or use smaller ones.]")
                        return@launch
                    }
                }

                val fullPrompt = VisionPlaygroundDefaults.buildVisionTurnPrompt(
                    history = priorHistory,
                    currentPrompt = effectiveUserText,
                    attachmentCount = attachmentsSnapshot.size,
                    audioCount = clips.size,
                )

                var request = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    prompt = fullPrompt,
                    modality = if (frames.isNotEmpty() || videoFrames.isNotEmpty()) Modality.VISION else Modality.TEXT_LLM,
                    preferredModelId = selectedModel.id,
                    textParams = TextGenerationParams(
                        maxTokens = 2048,
                        temperature = 0.4f,
                        applyChatTemplate = true,
                    ),
                    executionMode = ExecutionMode.INTERACTIVE,
                )
                if (frames.isNotEmpty()) {
                    request = FrameMemoryHelper.attachFrames(request, frames.map { it.toFrameInput() })
                }
                if (videoFrames.isNotEmpty()) {
                    request = try {
                        FrameMemoryHelper.attachVideoFrames(request, videoFrames)
                    } catch (e: IllegalArgumentException) {
                        errorMessage = "Video not sent: ${e.message}"
                        failAssistant("[Error: video not sent: ${e.message}]")
                        return@launch
                    }
                }
                if (clips.isNotEmpty()) {
                    request = try {
                        PlaygroundAudio.withAudio(request, clips)
                    } catch (e: IllegalArgumentException) {
                        FrameMemoryHelper.closeAll(request.frameMemories)
                        errorMessage = "Audio not sent: ${e.message}"
                        failAssistant("[Error: audio not sent: ${e.message}]")
                        return@launch
                    }
                    android.util.Log.i(
                        "PlaygroundMic",
                        "TEST_PLAYGROUND_AUDIO_SEND harness=vision model=${selectedModel.id} clips=${clips.size} ms=$clipsMs images=${frames.size} promptChars=${effectiveUserText.length}",
                    )
                }

                bindxClient.streamEvents(request)
                    .catch { e ->
                        isGenerating = false
                        if (assistantIdx in messages.indices) {
                            messages[assistantIdx] = messages[assistantIdx].copy(
                                text = accumulated.toString() + "\n[Error: ${e.message}]",
                                isStreaming = false,
                            )
                        }
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.Routing -> {
                                if (tracker.onRouted(System.currentTimeMillis())) messages.applyTurnClock(assistantIdx, tracker)
                            }

                            is InferenceEvent.StatusUpdate -> {
                                if (tracker.onStatus(event.statusCode, System.currentTimeMillis())) {
                                    messages.applyTurnClock(assistantIdx, tracker)
                                    onTelemetryUpdate(
                                        PlaygroundTelemetry(
                                            peakRssMb = sessionPeakRss,
                                            isRunning = true,
                                            contextTokens = usedContextTokens,
                                            phase = tracker.phase,
                                        ),
                                    )
                                }
                            }

                            is InferenceEvent.Prefill -> {
                                tracker.onPrefill(event.promptTokens, System.currentTimeMillis())
                                messages.applyTurnClock(assistantIdx, tracker)
                            }

                            is InferenceEvent.Token -> {
                                if (firstTokenTime == 0L) {
                                    firstTokenTime = System.currentTimeMillis()
                                }
                                if (tracker.onFirstToken(firstTokenTime)) messages.applyTurnClock(assistantIdx, tracker)
                                pieces++
                                totalTokensGenerated = TokenCounts.liveRateTokens(pieces, contextGenerated)
                                accumulated.append(event.text)
                                val liveTelemetry = emitLiveTelemetry()
                                applyStreamingTokenUpdate(
                                    messages = messages,
                                    assistantIdx = assistantIdx,
                                    rawAccumulated = accumulated.toString(),
                                    telemetry = liveTelemetry,
                                )
                            }

                            is InferenceEvent.ContextTokens -> {
                                if (event.contextTokens > 0) {
                                    sawEngineContext = true
                                    usedContextTokens = event.contextTokens
                                    if (contextBaseline < 0) contextBaseline = event.contextTokens
                                    contextGenerated = (event.contextTokens - contextBaseline).coerceAtLeast(0)
                                    totalTokensGenerated = TokenCounts.liveRateTokens(pieces, contextGenerated)
                                }
                            }

                            is InferenceEvent.Complete -> {
                                val engineContext = event.stats?.contextTokens ?: 0
                                if (engineContext > 0) {
                                    sawEngineContext = true
                                    usedContextTokens = engineContext
                                }
                                val resolvedCtx = if (sawEngineContext) {
                                    usedContextTokens
                                } else {
                                    turnBaseEstimate + estimateTextTokens(accumulated.toString())
                                }
                                usedContextTokens = resolvedCtx
                                // The final count is stats.completionTokens; the live count is the fallback.
                                sessionPeakRss = finalizeStreamedAssistantTurn(
                                    context = context,
                                    messages = messages,
                                    assistantIdx = assistantIdx,
                                    rawAccumulated = accumulated.toString(),
                                    startTime = startTime,
                                    firstTokenTime = firstTokenTime,
                                    tokenCount = totalTokensGenerated,
                                    stats = event.stats,
                                    previousPeakRss = sessionPeakRss,
                                    onTelemetryUpdate = onTelemetryUpdate,
                                    contextTokens = resolvedCtx,
                                    contextCapacity = selectedModel.contextWindow,
                                    imagesSent = frames.size,
                                    audioSent = clips.size,
                                    audioMsSent = clipsMs,
                                )
                                isGenerating = false
                            }

                            is InferenceEvent.Error -> {
                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = accumulated.toString() + "\n[Inference Error: ${event.message}]",
                                        isStreaming = false,
                                    )
                                }
                                isGenerating = false
                            }

                            else -> Unit
                        }
                    }
            } finally {
                isGenerating = false
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (messages.isNotEmpty() || pendingAttachments.isNotEmpty()) {
                PlaygroundSessionHeaderStrip(
                    statusText = if (messages.isNotEmpty()) {
                        "${messages.size / 2} turns • up to ${VisionPlaygroundDefaults.MAX_ATTACHMENTS} images/turn"
                    } else {
                        "${pendingAttachments.size} image(s) staged • up to ${VisionPlaygroundDefaults.MAX_ATTACHMENTS} images/turn"
                    },
                    onCopyMetrics = { copyPlaygroundMetrics(context, messages) },
                    onClearHistory = {
                        stopGeneration()
                        messages.clear()
                        pendingAttachments.clear()
                        usedContextTokens = 0
                        sawEngineContext = false
                        onTelemetryUpdate(PlaygroundTelemetry(sessionTurns = emptyList()))
                    },
                )
            }

            PlaygroundErrorBanner(errorMessage = errorMessage)

            // Messages transcript or empty state
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                if (messages.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            tint = Color(0xFF8B5CF6).copy(alpha = 0.6f),
                            modifier = Modifier.size(42.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Vision Multimodal Playground • ${selectedModel.displayName}",
                            color = Color(0xFFBBBBBB),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Attach one or multiple images via the + button (or tap 'Add Sample Card') and enter a prompt to evaluate visual question answering and OCR transcription.",
                            color = Color(0xFF777777),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = { multiImagePickerLauncher.launch(ImageAttachmentPicker.MIME) },
                                border = BorderStroke(1.dp, Color(0xFF8B5CF6)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFC4B5FD)),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Collections,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pick Images", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { attachSampleCard() },
                                border = BorderStroke(1.dp, Color(0xFF444444)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFCCCCCC)),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddPhotoAlternate,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add Sample Card", fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(streamFollow)
                            .pinFollowGrowth(scrollState, followingBottom, followMaxPx)
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for ((index, msg) in messages.withIndex()) {
                            key(msg.id) {
                                if (msg.role == ChatRole.USER) {
                                    val reply = messages.getOrNull(index + 1)?.takeIf { it.role == ChatRole.ASSISTANT }
                                    UserMessageBubble(
                                        text = PlaygroundVideo.bubbleText(
                                            PlaygroundAudio.bubbleText(msg.text, msg.audioClips, msg.audioMs),
                                            if (msg.video != null) null else msg.videoLabel,
                                        ),
                                        video = msg.video,
                                        videoProgress = msg.videoProgress,
                                        attachments = msg.attachments,
                                        captionSlot = { PlaygroundReadCaption(reply) },
                                        onImageClick = { bmp, title, specs ->
                                            fullscreenBitmap = bmp
                                            fullscreenTitle = title
                                            fullscreenSpecs = specs
                                        },
                                    )
                                } else {
                                    AssistantMessageBubble(
                                        text = msg.text,
                                        modelName = "${selectedModel.displayName} • Vision",
                                        thinkingText = msg.thinkingText,
                                        isGenerating = msg.isStreaming,
                                        isStillThinking = msg.isStillThinking,
                                        ttftMs = msg.telemetry?.ttftMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                                        tokensPerSec = msg.telemetry?.tokPerSec?.takeIf { msg.showsBubbleFooter() } ?: 0.0,
                                        totalTokens = msg.telemetry?.totalTokens?.takeIf { msg.showsBubbleFooter() } ?: 0,
                                        durationMs = msg.telemetry?.durationMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                                        modalityIcon = Icons.Default.Visibility,
                                        modalityTint = Color(0xFF8B5CF6),
                                        captionSlot = { PlaygroundTurnCaption(msg) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Sample prompt pills: only shown when conversation is deleted or not started, positioned near bottom composer
            if (messages.isEmpty() && !isGenerating) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(VisionPlaygroundDefaults.SAMPLE_PROMPTS.size) { idx ->
                        val sample = VisionPlaygroundDefaults.SAMPLE_PROMPTS[idx]
                        val label = when (idx) {
                            0 -> "Describe Scene"
                            1 -> "Transcribe Text (OCR)"
                            2 -> "Compare Images"
                            else -> "Objects & Layout"
                        }
                        val isSelected = inputText == sample
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    inputText = sample
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) Color(0xFF8B5CF6).copy(alpha = 0.22f) else Color(0xFF202024),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) Color(0xFF8B5CF6) else Color(0xFF333333),
                            ),
                        ) {
                            Text(
                                text = label,
                                color = if (isSelected) Color(0xFFC4B5FD) else Color(0xFFCCCCCC),
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            // Staged attachment thumbnail strip (shared component from bindx-common)
            DraftImageAttachmentStrip(
                attachments = pendingAttachments,
                onRemoveAttachment = { id -> pendingAttachments.removeAll { it.id == id } },
                onPreviewAttachment = { bmp, title, specs ->
                    fullscreenBitmap = bmp
                    fullscreenTitle = title
                    fullscreenSpecs = specs
                },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            pendingVideo?.let { video ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Movie, contentDescription = null, tint = Color(0xFFC4B5FD), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = PlaygroundVideo.summary(video),
                        color = Color(0xFFCCCCCC),
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { pendingVideo = null }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Remove video", tint = Color(0xFF999999), modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (hears) PlaygroundAudioChips(mic)

            // The shared composer (bindx-common), the same pill as Spoke's, with the image picker leading.
            ChatComposer(
                text = inputText,
                onTextChange = { inputText = it },
                state = ComposerState(
                    idlePlaceholder = when {
                        isGenerating -> "Evaluating visual input..."
                        pendingAttachments.isNotEmpty() -> "Ask about ${pendingAttachments.size} attached image(s)..."
                        pendingVideo != null -> "Ask about the video clip..."
                        else -> "Attach image(s) or ask ${selectedModel.displayName}..."
                    },
                    isGenerating = isGenerating,
                    isRecording = mic.isRecording,
                    hasStagedInput = pendingAttachments.isNotEmpty() || pendingVideo != null || mic.clips.isNotEmpty(),
                ),
                onSend = { sendMessage() },
                onStop = { stopGeneration() },
                mic = if (hears) mic.composerMic(enabled = !isGenerating) else null,
                accent = Color(0xFF8B5CF6),
                maxLines = 4,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                leading = {
                    Box {
                        IconButton(
                            onClick = { showAttachMenu = true },
                            enabled = !isGenerating,
                            modifier = Modifier.size(38.dp),
                        ) {
                            BadgedBox(
                                badge = {
                                    if (pendingAttachments.isNotEmpty()) {
                                        Badge(
                                            containerColor = Color(0xFF8B5CF6),
                                            contentColor = Color.White,
                                        ) {
                                            Text("${pendingAttachments.size}", fontSize = 9.sp)
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddPhotoAlternate,
                                    contentDescription = "Attach Images",
                                    tint = Color(0xFFC4B5FD),
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Pick Images") },
                                onClick = {
                                    showAttachMenu = false
                                    multiImagePickerLauncher.launch(ImageAttachmentPicker.MIME)
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Collections,
                                        contentDescription = null,
                                        tint = Color(0xFF8B5CF6),
                                    )
                                },
                            )
                            if (seesVideo) {
                                DropdownMenuItem(
                                    text = { Text("Pick Video Clip (2 fps, first ${PlaygroundVideo.MAX_FRAMES / PlaygroundVideo.FPS} s)") },
                                    onClick = {
                                        showAttachMenu = false
                                        videoPickerLauncher.launch(PlaygroundVideo.MIME)
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Movie,
                                            contentDescription = null,
                                            tint = Color(0xFF8B5CF6),
                                        )
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Attach Sample Test Card") },
                                onClick = {
                                    showAttachMenu = false
                                    attachSampleCard()
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Science,
                                        contentDescription = null,
                                        tint = Color(0xFF00E676),
                                    )
                                },
                            )
                        }
                    }
                },
            )
        }

        // Fullscreen zoomable viewer overlay (shared from bindx-common)
        val activeBitmap = fullscreenBitmap
        if (activeBitmap != null) {
            FullscreenImageViewer(
                bitmap = activeBitmap,
                alt = fullscreenTitle.ifBlank { "Attached Vision Image" },
                specs = fullscreenSpecs,
                onDismiss = { fullscreenBitmap = null },
                onSave = {
                    BitmapGalleryActions.saveToGallery(
                        context = context,
                        bitmap = activeBitmap,
                        namePrefix = "bindx_vision",
                    )
                },
                onCopy = {
                    BitmapGalleryActions.copyToClipboard(
                        context = context,
                        bitmap = activeBitmap,
                        clipLabel = "BindX Vision Image",
                    )
                },
                titleFallback = "Attached Vision Image",
            )
        }
    }
}
