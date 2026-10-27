package org.bindx.manager.ui.components.playground

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import org.bindx.runtime.common.attachment.ImageAttachmentMeta
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.frame.RgbaFrame
import org.bindx.runtime.common.frame.RgbaImage
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.DraftImageAttachmentStrip
import org.bindx.runtime.common.ui.chat.UserMessageBubble
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.chat.rememberFollowStreamConnection

object VisionPlaygroundDefaults {
    const val MAX_ATTACHMENTS = ImageAttachmentHelper.MAX_ATTACHMENTS
    const val DEFAULT_VISION_PROMPT = "Describe this image in detail and transcribe any visible text."
    const val DESCRIBE_ONE_PICTURE_SYSTEM =
        "Describe this picture in detail and transcribe any visible text. The description is the whole reply."

    val SAMPLE_PROMPTS = listOf(
        "Describe everything you see in detail and transcribe any visible text.",
        "Extract and transcribe all visible text, numbers, and labels (OCR).",
        "Compare the attached images and summarize their key similarities and differences.",
        "Identify the main objects, colors, and spatial layout in the scene.",
    )

    fun effectivePrompt(rawPrompt: String, attachmentCount: Int): String {
        val trimmed = rawPrompt.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return if (attachmentCount > 1) {
            "Describe each attached image and compare what they show."
        } else {
            DEFAULT_VISION_PROMPT
        }
    }

    fun buildMultiImageSynthesisPrompt(
        userPrompt: String,
        perImageTranscriptions: List<Pair<String, String>>,
    ): String = buildString {
        append("Attached image transcriptions:\n")
        for ((index, pair) in perImageTranscriptions.withIndex()) {
            val (_, desc) = pair
            append("Image ").append(index + 1).append(": ").append(desc.trim()).append('\n')
        }
        append('\n')
        append(effectivePrompt(userPrompt, perImageTranscriptions.size))
    }

    fun formatPerImageThinking(
        perImageTranscriptions: List<Pair<String, String>>,
        inProgressIndex: Int? = null,
        totalCount: Int = perImageTranscriptions.size,
    ): String = buildString {
        for ((idx, pair) in perImageTranscriptions.withIndex()) {
            val (_, desc) = pair
            append("Image ").append(idx + 1).append(": ").append(desc.trim()).append('\n')
        }
        if (inProgressIndex != null) {
            append("Transcribing image ").append(inProgressIndex + 1).append(" of ").append(totalCount).append("…")
        }
    }.trim()

    fun buildVisionTurnPrompt(
        history: List<PlaygroundChatMessage>,
        currentPrompt: String,
        attachmentCount: Int,
    ): String {
        val resolved = effectivePrompt(currentPrompt, attachmentCount)
        if (history.isEmpty()) return resolved
        val sb = StringBuilder()
        for (msg in history) {
            when (msg.role) {
                ChatRole.USER -> {
                    val attNote = if (msg.attachments.isNotEmpty()) {
                        "[Attached ${msg.attachments.size} image(s)] "
                    } else {
                        ""
                    }
                    sb.append("User: ").append(attNote).append(msg.text.trim()).append("\n")
                }

                ChatRole.ASSISTANT -> sb.append("Assistant: ").append(msg.text.trim()).append("\n")

                ChatRole.SYSTEM -> sb.append("System: ").append(msg.text.trim()).append("\n\n")
            }
        }
        sb.append("User: ").append(resolved)
        return sb.toString()
    }

    fun attachFrameToRequest(request: InferenceRequest, frame: RgbaImage): InferenceRequest = if (frame.format == FrameMemoryHelper.FORMAT_JPEG) {
        FrameMemoryHelper.attachCompressed(
            request,
            frame.pixels,
            frame.width,
            frame.height,
            FrameMemoryHelper.FORMAT_JPEG,
        )
    } else {
        FrameMemoryHelper.attach(request, frame.pixels, frame.width, frame.height)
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
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showAttachMenu by remember { mutableStateOf(false) }

    // Fullscreen image viewer state
    var fullscreenBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var fullscreenTitle by remember { mutableStateOf("") }
    var fullscreenSpecs by remember { mutableStateOf("") }

    val messageCount = messages.size
    val streamFollow = rememberFollowStreamConnection(scrollState, followingBottom, messageCount)

    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) {
            usedContextTokens = 0
        } else if (!isGenerating) {
            val estimated = estimatePlaygroundContextTokens(messages)
            if (estimated > usedContextTokens) {
                usedContextTokens = estimated
            }
        }
    }

    fun stageUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        coroutineScope.launch(Dispatchers.IO) {
            for (uri in uris) {
                if (!ImageAttachmentHelper.canAddAttachment(pendingAttachments.size, VisionPlaygroundDefaults.MAX_ATTACHMENTS)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "Up to ${VisionPlaygroundDefaults.MAX_ATTACHMENTS} image attachments per turn.",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    break
                }
                val staged = ImageAttachmentHelper.stagePickedImage(
                    context = context,
                    filesDir = context.filesDir,
                    uri = uri,
                )
                withContext(Dispatchers.Main) {
                    if (ImageAttachmentHelper.canAddAttachment(pendingAttachments.size, VisionPlaygroundDefaults.MAX_ATTACHMENTS)) {
                        pendingAttachments.add(staged)
                    }
                }
            }
        }
    }

    val multiImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris: List<Uri> ->
        stageUris(uris)
    }

    val singleImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            stageUris(listOf(uri))
        }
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
        if ((rawPrompt.isBlank() && attachmentsSnapshot.isEmpty()) || isGenerating) return

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        val effectiveUserText = VisionPlaygroundDefaults.effectivePrompt(rawPrompt, attachmentsSnapshot.size)
        inputText = ""
        pendingAttachments.clear()

        val priorHistory = messages.toList()
        val userMessage = PlaygroundChatMessage(
            role = ChatRole.USER,
            text = effectiveUserText,
            attachments = attachmentsSnapshot,
        )
        messages.add(userMessage)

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
        if (turnBaseEstimate > usedContextTokens) {
            usedContextTokens = turnBaseEstimate
        }

        isGenerating = true
        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstTokenTime = 0L
            var totalTokensGenerated = 0
            val accumulated = StringBuilder()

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
                val liveCtx = maxOf(usedContextTokens, turnBaseEstimate + totalTokensGenerated)
                usedContextTokens = liveCtx
                return PlaygroundTelemetry(
                    ttftMs = liveTtft,
                    tokPerSec = liveTps,
                    totalTokens = totalTokensGenerated,
                    durationMs = liveDuration,
                    peakRssMb = sessionPeakRss,
                    isRunning = true,
                    contextTokens = liveCtx,
                ).also(onTelemetryUpdate)
            }

            try {
                if (attachmentsSnapshot.size <= 1) {
                    // Single image (or follow-up text turn in vision session)
                    val frame: RgbaImage? = if (attachmentsSnapshot.size == 1) {
                        val att = attachmentsSnapshot.first()
                        try {
                            withContext(Dispatchers.IO) {
                                ImageFrameLoader.load(context, Uri.parse(att.uriString), maxEdge)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            errorMessage = "Could not decode image ${att.name}: ${e.message}"
                            if (assistantIdx in messages.indices) {
                                messages[assistantIdx] = messages[assistantIdx].copy(
                                    text = "[Error: Could not decode attached image ${att.name}]",
                                    isStreaming = false,
                                )
                            }
                            isGenerating = false
                            return@launch
                        }
                    } else {
                        null
                    }

                    val fullPrompt = VisionPlaygroundDefaults.buildVisionTurnPrompt(
                        history = priorHistory,
                        currentPrompt = effectiveUserText,
                        attachmentCount = attachmentsSnapshot.size,
                    )

                    var request = InferenceRequest(
                        requestId = UUID.randomUUID().toString(),
                        prompt = fullPrompt,
                        modality = if (frame != null) Modality.VISION else Modality.TEXT_LLM,
                        preferredModelId = selectedModel.id,
                        textParams = TextGenerationParams(
                            maxTokens = 2048,
                            temperature = 0.4f,
                            applyChatTemplate = true,
                        ),
                        executionMode = ExecutionMode.INTERACTIVE,
                    )
                    if (frame != null) {
                        request = VisionPlaygroundDefaults.attachFrameToRequest(request, frame)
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
                                is InferenceEvent.Token -> {
                                    if (firstTokenTime == 0L) {
                                        firstTokenTime = System.currentTimeMillis()
                                    }
                                    totalTokensGenerated++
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
                                    if (event.contextTokens > 0) usedContextTokens = event.contextTokens
                                }

                                is InferenceEvent.Prefill -> {
                                    if (event.promptTokens > usedContextTokens) usedContextTokens = event.promptTokens
                                }

                                is InferenceEvent.Complete -> {
                                    val resolvedCtx = maxOf(
                                        usedContextTokens,
                                        event.stats?.contextTokens ?: 0,
                                        turnBaseEstimate + estimateTextTokens(accumulated.toString()),
                                    )
                                    usedContextTokens = resolvedCtx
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
                } else {
                    // Multi-file image attachment flow:
                    // Step 1: Transcribe/describe each image via Lane 3 FrameMemoryHelper
                    val transcriptions = mutableListOf<Pair<String, String>>()
                    for (att in attachmentsSnapshot) {
                        val frame = try {
                            withContext(Dispatchers.IO) {
                                ImageFrameLoader.load(context, Uri.parse(att.uriString), maxEdge)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            errorMessage = "Could not decode image ${att.name}: ${e.message}"
                            if (assistantIdx in messages.indices) {
                                messages[assistantIdx] = messages[assistantIdx].copy(
                                    text = "[Error: Could not decode image ${att.name}]",
                                    isStreaming = false,
                                )
                            }
                            isGenerating = false
                            return@launch
                        }

                        val singleImageBuilder = StringBuilder()
                        var req = InferenceRequest(
                            requestId = UUID.randomUUID().toString(),
                            prompt = "Describe this picture and transcribe any visible text.",
                            systemPrompt = VisionPlaygroundDefaults.DESCRIBE_ONE_PICTURE_SYSTEM,
                            modality = Modality.VISION,
                            preferredModelId = selectedModel.id,
                            textParams = TextGenerationParams(
                                maxTokens = 512,
                                temperature = 0.3f,
                                applyChatTemplate = true,
                            ),
                            executionMode = ExecutionMode.INTERACTIVE,
                        )
                        req = VisionPlaygroundDefaults.attachFrameToRequest(req, frame)

                        var stepError: String? = null
                        bindxClient.streamEvents(req)
                            .catch { e -> stepError = e.message ?: "Vision pass failed" }
                            .collect { event ->
                                when (event) {
                                    is InferenceEvent.ContextTokens -> {
                                        if (event.contextTokens > usedContextTokens) {
                                            usedContextTokens = event.contextTokens
                                        }
                                    }

                                    is InferenceEvent.Token -> {
                                        if (firstTokenTime == 0L) {
                                            firstTokenTime = System.currentTimeMillis()
                                        }
                                        totalTokensGenerated++
                                        singleImageBuilder.append(event.text)
                                        val liveTelemetry = emitLiveTelemetry()
                                        val cleanStreamingDesc = stripThoughtTagsFromDescription(
                                            raw = singleImageBuilder.toString(),
                                            isStreaming = true,
                                        )
                                        val partialList = if (cleanStreamingDesc.isNotEmpty()) {
                                            transcriptions + (att.name to cleanStreamingDesc)
                                        } else {
                                            transcriptions
                                        }
                                        val thinkingPreview = VisionPlaygroundDefaults.formatPerImageThinking(
                                            perImageTranscriptions = partialList,
                                        )
                                        if (assistantIdx in messages.indices) {
                                            messages[assistantIdx] = messages[assistantIdx].copy(
                                                thinkingText = thinkingPreview.ifBlank { null },
                                                isStillThinking = false,
                                                isStreaming = true,
                                                telemetry = liveTelemetry,
                                            )
                                        }
                                    }

                                    is InferenceEvent.Error -> {
                                        stepError = event.message
                                    }

                                    else -> Unit
                                }
                            }

                        if (stepError != null) {
                            if (assistantIdx in messages.indices) {
                                messages[assistantIdx] = messages[assistantIdx].copy(
                                    text = "[Inference Error on ${att.name}: $stepError]",
                                    isStillThinking = false,
                                    isStreaming = false,
                                )
                            }
                            isGenerating = false
                            return@launch
                        }

                        val cleanedDesc = stripThoughtTagsFromDescription(
                            raw = singleImageBuilder.toString(),
                            isStreaming = false,
                        )
                        transcriptions.add(att.name to cleanedDesc)
                    }

                    val completedThinking = VisionPlaygroundDefaults.formatPerImageThinking(transcriptions)
                    val synthesisPrompt = VisionPlaygroundDefaults.buildMultiImageSynthesisPrompt(
                        userPrompt = effectiveUserText,
                        perImageTranscriptions = transcriptions,
                    )

                    val synthRequest = InferenceRequest(
                        requestId = UUID.randomUUID().toString(),
                        prompt = synthesisPrompt,
                        modality = Modality.TEXT_LLM,
                        preferredModelId = selectedModel.id,
                        textParams = TextGenerationParams(
                            maxTokens = 1536,
                            temperature = 0.5f,
                            applyChatTemplate = true,
                        ),
                        executionMode = ExecutionMode.INTERACTIVE,
                    )

                    bindxClient.streamEvents(synthRequest)
                        .catch { e ->
                            // If pure vision model doesn't run a separate text synthesis pass, surface per-image transcriptions directly
                            val fallbackAnswer = transcriptions.mapIndexed { idx, (_, desc) ->
                                "**Image ${idx + 1}:**\n$desc"
                            }.joinToString("\n\n")
                            if (assistantIdx in messages.indices) {
                                messages[assistantIdx] = messages[assistantIdx].copy(
                                    text = fallbackAnswer.ifBlank { "[Error: ${e.message}]" },
                                    thinkingText = completedThinking,
                                    isStillThinking = false,
                                    isStreaming = false,
                                )
                            }
                            isGenerating = false
                        }
                        .collect { event ->
                            when (event) {
                                is InferenceEvent.Token -> {
                                    if (firstTokenTime == 0L) {
                                        firstTokenTime = System.currentTimeMillis()
                                    }
                                    totalTokensGenerated++
                                    accumulated.append(event.text)
                                    val liveTelemetry = emitLiveTelemetry()
                                    applyStreamingTokenUpdate(
                                        messages = messages,
                                        assistantIdx = assistantIdx,
                                        rawAccumulated = accumulated.toString(),
                                        telemetry = liveTelemetry,
                                        overrideThinking = completedThinking,
                                    )
                                }

                                is InferenceEvent.ContextTokens -> {
                                    if (event.contextTokens > usedContextTokens) usedContextTokens = event.contextTokens
                                }

                                is InferenceEvent.Prefill -> {
                                    if (event.promptTokens > usedContextTokens) usedContextTokens = event.promptTokens
                                }

                                is InferenceEvent.Complete -> {
                                    val fallbackAnswer = transcriptions.mapIndexed { idx, (_, desc) ->
                                        "**Image ${idx + 1}:**\n$desc"
                                    }.joinToString("\n\n")
                                    val resolvedCtx = maxOf(
                                        usedContextTokens,
                                        event.stats?.contextTokens ?: 0,
                                        turnBaseEstimate + estimateTextTokens(synthesisPrompt) + estimateTextTokens(accumulated.toString()),
                                    )
                                    usedContextTokens = resolvedCtx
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
                                        overrideThinking = completedThinking,
                                        fallbackAnswer = fallbackAnswer,
                                        contextTokens = resolvedCtx,
                                    )
                                    isGenerating = false
                                }

                                is InferenceEvent.Error -> {
                                    val fallbackAnswer = transcriptions.mapIndexed { idx, (_, desc) ->
                                        "**Image ${idx + 1}:**\n$desc"
                                    }.joinToString("\n\n")
                                    if (assistantIdx in messages.indices) {
                                        messages[assistantIdx] = messages[assistantIdx].copy(
                                            text = fallbackAnswer.ifBlank { "[Inference Error: ${event.message}]" },
                                            thinkingText = completedThinking,
                                            isStillThinking = false,
                                            isStreaming = false,
                                        )
                                    }
                                    isGenerating = false
                                }

                                else -> Unit
                            }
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
                    onClearHistory = {
                        stopGeneration()
                        messages.clear()
                        pendingAttachments.clear()
                        usedContextTokens = 0
                        onTelemetryUpdate(PlaygroundTelemetry())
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
                                onClick = { multiImagePickerLauncher.launch("image/*") },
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
                        for (msg in messages) {
                            key(msg.id) {
                                if (msg.role == ChatRole.USER) {
                                    UserMessageBubble(
                                        text = msg.text,
                                        attachments = msg.attachments,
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
                                        ttftMs = msg.telemetry?.ttftMs ?: 0L,
                                        tokensPerSec = msg.telemetry?.tokPerSec ?: 0.0,
                                        totalTokens = msg.telemetry?.totalTokens ?: 0,
                                        durationMs = msg.telemetry?.durationMs ?: 0L,
                                        modalityIcon = Icons.Default.Visibility,
                                        modalityTint = Color(0xFF8B5CF6),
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

            // Bottom Input Composer Dock with multi-image picker button
            PlaygroundComposerDock(
                inputText = inputText,
                onInputChange = { inputText = it },
                placeholderText = when {
                    isGenerating -> "Evaluating visual input…"
                    pendingAttachments.isNotEmpty() -> "Ask about ${pendingAttachments.size} attached image(s)…"
                    else -> "Attach image(s) or ask ${selectedModel.displayName}…"
                },
                isGenerating = isGenerating,
                canSend = inputText.isNotBlank() || pendingAttachments.isNotEmpty(),
                onSend = { sendMessage() },
                onStop = { stopGeneration() },
                sendButtonColor = Color(0xFF8B5CF6),
                sendIconTint = Color.White,
                leadingSlot = {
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
                                text = { Text("Pick Multiple Images") },
                                onClick = {
                                    showAttachMenu = false
                                    multiImagePickerLauncher.launch("image/*")
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Collections,
                                        contentDescription = null,
                                        tint = Color(0xFF8B5CF6),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Pick Single Image") },
                                onClick = {
                                    showAttachMenu = false
                                    singleImagePickerLauncher.launch("image/*")
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Image,
                                        contentDescription = null,
                                        tint = Color(0xFF64B5F6),
                                    )
                                },
                            )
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
