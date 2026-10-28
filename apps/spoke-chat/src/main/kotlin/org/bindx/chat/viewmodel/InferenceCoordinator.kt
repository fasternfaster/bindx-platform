package org.bindx.chat.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeout
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.data.VocabCounts
import org.bindx.chat.frame.ImageFrameLoader
import org.bindx.chat.frame.RgbaFrame
import org.bindx.chat.frame.RgbaImage
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.ui.components.BubbleTurnTimer
import org.bindx.chat.ui.components.ImagePanelDetails
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.applyRuntimeClock
import org.bindx.chat.ui.components.beginBubbleLoad
import org.bindx.chat.ui.components.bubbleTimerMarks
import org.bindx.chat.ui.components.freezeBubbleClock
import org.bindx.chat.ui.components.shiftBubbleTimer
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingOnToken
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.client.InferenceEvent
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

class InferenceCoordinator(private val context: Context) {

    var activeJob: Job? = null
        private set

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
    }

    fun streamInference(
        scope: CoroutineScope,
        client: BindXClient,
        conversationTree: ConversationTree,
        aiNodeId: String,
        prompt: String,
        currentModelName: String,
        availableModels: List<ModelOption>,
        customSystemPrompt: String,
        onDisplayRefresh: () -> Unit,
        onVoiceTranscriptUpdated: (String) -> Unit,
        onVisibleTextDelta: ((delta: String, accumulated: String) -> Unit)? = null,
        /** Fired when <think> opens/closes so voice UI can show working (not dump CoT). */
        onThinkingActiveChanged: ((active: Boolean) -> Unit)? = null,
        onInferenceCompleted: (aiNode: MessageNode, fullText: String) -> Unit,
        onInferenceFailed: ((code: Int, message: String) -> Unit)? = null,
        /** retryIndex is 1..3 with message like "Retrying 1/3...". */
        onInferenceRetrying: ((retryIndex: Int, maxRetries: Int, message: String) -> Unit)? = null,
        onGenerationStateChanged: (Boolean) -> Unit,
        selectedImageGenModelId: String? = null,
        /** When false, the vision slot describes pictures and the text engine answers from that text. */
        visionLinked: Boolean = true,
        selectedVisionModelId: String? = null,
        /** Optional pre-resolved Hub modality from Spoke routing (TEXT_LLM / TEXT_TO_IMAGE / VISION). */
        requestedModality: String? = null,
        /** Notifies UI which modality is actually running this turn (for parking chrome). */
        onActiveInferenceModality: ((String?) -> Unit)? = null,
        /** IPC-01.2 phase for the parking strip. Null falls back to the client derivation. */
        onHubParkingStatus: ((HubParkingStatus?) -> Unit)? = null,
        /** Runtime session occupancy. The gauge draws this number. */
        onContextTokens: ((Int) -> Unit)? = null,
    ) {
        val startTime = System.currentTimeMillis()
        val effectivePrompt = buildFullContextPrompt(conversationTree, aiNodeId, prompt, customSystemPrompt)
        // INSP-04.2: the in-bubble line starts counting as soon as the turn is waiting.
        conversationTree.nodes[aiNodeId]?.beginBubbleLoad(startTime)

        fun setGenerating(active: Boolean) {
            onGenerationStateChanged(active)
            if (!active) {
                onActiveInferenceModality?.invoke(null)
                onHubParkingStatus?.invoke(null)
            }
        }

        cancelActiveJob()
        setGenerating(true)
        onDisplayRefresh()

        activeJob = scope.launch {
            val aiNode = conversationTree.nodes[aiNodeId] ?: return@launch
            val chosenTextModel = availableModels.find { it.name == currentModelName || it.id == currentModelName }
            val engineSeesImages = chosenTextModel?.let { ConversationEngine.seesImages(it) } == true
            val chosenImageGenModel = availableModels.find { it.id == selectedImageGenModelId }
                ?: availableModels.find {
                    it.modality == Modality.TEXT_TO_IMAGE ||
                        it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_TO_IMAGE)
                }

            // Only THIS composer turn. Prefer Spoke router / requestedModality; fall back
            // to slash + NL intent. Do not stick in image mode from a prior turn.
            val isImageSlash = ImageGenTurn.isSlashCommand(prompt)
            val isImageGen = when (requestedModality) {
                Modality.TEXT_TO_IMAGE -> true
                Modality.TEXT_LLM, Modality.VISION -> false
                else -> isImageSlash || ModalityIntentRouter.isImageGenIntent(prompt)
            }

            val turnImageUris = if (isImageGen) emptyList() else thisTurnImageUris(conversationTree, aiNodeId)
            val photoPath = ConversationEngine.photoPath(turnImageUris.size, visionLinked, engineSeesImages)
            val visionModel = availableModels.find { it.id == selectedVisionModelId && ConversationEngine.isVisionCapable(it) }
                ?: availableModels.find { ConversationEngine.isVisionCapable(it) }
            val describer = when (photoPath) {
                ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER ->
                    if (visionLinked && engineSeesImages) chosenTextModel else visionModel
                else -> null
            }
            if (photoPath == ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER && describer == null) {
                aiNode.isError = true
                aiNode.isGenerating = false
                aiNode.text = "No vision model is installed to describe pictures."
                onDisplayRefresh()
                onInferenceFailed?.invoke(404, aiNode.text)
                setGenerating(false)
                return@launch
            }

            val descriptions = if (describer != null) {
                val lines = mutableListOf<String>()
                for ((index, uri) in turnImageUris.withIndex()) {
                    val frame = try {
                        loadFrame(uri, describer.maxImageEdge)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SpokeChat", "TEST_SPOKE_07_FRAME_FAIL ${e.message}")
                        aiNode.isError = true
                        aiNode.isGenerating = false
                        aiNode.text = "Could not read the attached image."
                        onDisplayRefresh()
                        onInferenceFailed?.invoke(500, aiNode.text)
                        setGenerating(false)
                        return@launch
                    }
                    Log.i("SpokeChat", "TEST_SPOKE_07_FRAME ${frame.width}x${frame.height}")
                    aiNode.text = "Describing picture ${index + 1} of ${turnImageUris.size}…"
                    aiNode.isGenerating = true
                    onDisplayRefresh()
                    val described = try {
                        runDescribe(
                            client = client,
                            model = describer,
                            rgba = frame,
                            sessionId = conversationTree.auditSessionId,
                            parentSessionId = conversationTree.parentSessionId,
                            branchId = conversationTree.branchId,
                            onActiveInferenceModality = onActiveInferenceModality,
                            onHubParkingStatus = onHubParkingStatus,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SpokeChat", "TEST_SPOKE_07_DESCRIBE_FAIL ${e.message}")
                        aiNode.isError = true
                        aiNode.isGenerating = false
                        aiNode.text = "Could not describe the attached image."
                        onDisplayRefresh()
                        onInferenceFailed?.invoke(500, aiNode.text)
                        setGenerating(false)
                        return@launch
                    }
                    lines += "Picture ${index + 1}: $described"
                }
                lines.joinToString("\n")
            } else {
                null
            }

            val rgba = if (photoPath == ConversationEngine.PhotoPath.LINKED_SINGLE) {
                try {
                    val maxEdge = chosenTextModel?.maxImageEdge ?: RgbaFrame.MAX_PATCH_EDGE
                    loadFrame(turnImageUris.first(), maxEdge)
                } catch (e: Exception) {
                    Log.w("SpokeChat", "TEST_SPOKE_07_FRAME_FAIL ${e.message}")
                    aiNode.isError = true
                    aiNode.isGenerating = false
                    aiNode.text = "Could not read the attached image."
                    onDisplayRefresh()
                    onInferenceFailed?.invoke(500, aiNode.text)
                    setGenerating(false)
                    return@launch
                }
            } else {
                null
            }
            if (rgba != null) {
                Log.i("SpokeChat", "TEST_SPOKE_07_FRAME ${rgba.width}x${rgba.height}")
            }
            val stampVisionHeading = photoPath == ConversationEngine.PhotoPath.LINKED_SINGLE ||
                (photoPath == ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER && visionLinked && engineSeesImages)
            val visionHeadingName = chosenTextModel?.name
            if (descriptions != null) {
                aiNode.thinkingText = descriptions
                aiNode.text = ""
                onDisplayRefresh()
            }

            // Graceful degradation when no image generation model is installed
            if (isImageGen && chosenImageGenModel == null) {
                aiNode.isError = true
                aiNode.isGenerating = false
                aiNode.text = "No text-to-image model is installed to generate images. Please install a Text-to-Image model in BindX."
                onDisplayRefresh()
                onInferenceFailed?.invoke(404, aiNode.text)
                setGenerating(false)
                return@launch
            }

            val effectiveModality = when {
                rgba != null -> Modality.VISION
                isImageGen -> Modality.TEXT_TO_IMAGE
                else -> Modality.TEXT_LLM
            }
            onActiveInferenceModality?.invoke(effectiveModality)

            val chosenModel = when (effectiveModality) {
                Modality.TEXT_TO_IMAGE -> chosenImageGenModel
                else -> chosenTextModel
            }
            if (chosenModel != null && aiNode.route.isNullOrBlank()) {
                aiNode.route = chosenModel.name
            }
            val describeImage = rgba != null && thisTurnAttachedPhoto(conversationTree, aiNodeId)
            val turnSystemPrompt = ConversationEngine.systemText(customSystemPrompt, describeImage)

            val cleanedPrompt = if (isImageGen) {
                if (isImageSlash) ImageGenTurn.stripSlashPrefix(prompt) else prompt
            } else if (descriptions != null) {
                ConversationEngine.withPictureDescriptions(effectivePrompt, descriptions)
            } else {
                effectivePrompt
            }

            var lastErrorCode = 500
            var lastErrorMessage = ""
            var succeeded = false
            /** Request id of the latest attempt; scopes diffusion preview cache files. */
            var imageTurnRequestId: String? = null

            val maxAttempts = if (effectiveModality == Modality.TEXT_TO_IMAGE) 1 else LlmRetryPolicy.MAX_ATTEMPTS
            try {
                for (attempt in 1..maxAttempts) {
                    if (attempt > 1) {
                        val retryIndex = attempt - 1
                        val msg = LlmRetryPolicy.retryMessage(retryIndex)
                        onInferenceRetrying?.invoke(retryIndex, LlmRetryPolicy.MAX_RETRIES, msg)
                        aiNode.isError = false
                        aiNode.isGenerating = true
                        aiNode.text = msg
                        aiNode.thinkingText = descriptions
                        aiNode.beginBubbleLoad(System.currentTimeMillis())
                        onVoiceTranscriptUpdated(msg)
                        onDisplayRefresh()
                        setGenerating(true)
                        delay(LlmRetryPolicy.delayMsBeforeRetry(retryIndex))
                    }

                    var inThinking = false
                    val thinkingBuffer = StringBuilder()
                    val textBuffer = StringBuilder()
                    var pieces = 0
                    var tokenCount = 0
                    var contextGenerated = 0
                    var sawContext = false
                    var contextBaseline = -1
                    var thinkingNotified = false
                    var gotComplete = false
                    var gotError = false
                    // IMG-01.2.1 progressive image state (TEXT_TO_IMAGE only),
                    // driven by typed Lane 1 events (DiffusionStep / PreviewFrame / ImageReady);
                    // Lane 2 is empty for image turns, so there is no stream parsing or Base64 here.
                    var imageGenProgressLabel: String? = null
                    var lastImagePreviewMarkdown: String? = null
                    var hubParking: HubParkingStatus? = null
                    if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                        aiNode.generatedImageUri = null
                        aiNode.imageSettingsJson = null
                    }

                    fun markHubGenerating() {
                        // Lane 2 token/partial can race ahead of Lane 1 status code 4 — deduce GENERATING from Hub stream.
                        val generated = reduceHubParkingOnToken(hubParking)
                        if (generated != hubParking) {
                            hubParking = generated
                            onHubParkingStatus?.invoke(generated)
                        }
                    }

                    fun renderImageProgress() {
                        // Progress stays in the chat bubble only — do not bloat model/route title
                        textBuffer.clear()
                        imageGenProgressLabel?.let { textBuffer.append('*').append(it).append("*\n\n") }
                        lastImagePreviewMarkdown?.let { textBuffer.append(it).append('\n') }
                        aiNode.text = textBuffer.toString()
                        onDisplayRefresh()
                    }

                    var request = InferenceRequest(
                        requestId = UUID.randomUUID().toString().also { imageTurnRequestId = it },
                        sessionId = conversationTree.auditSessionId,
                        parentSessionId = conversationTree.parentSessionId,
                        branchId = conversationTree.branchId,
                        prompt = cleanedPrompt,
                        systemPrompt = if (isImageGen) null else turnSystemPrompt.takeIf { it.isNotBlank() },
                        modality = effectiveModality,
                        preferredModelId = chosenModel?.id,
                        allowCloudFallback = false,
                        textParams = TextGenerationParams(maxTokens = 1024),
                    )
                    if (rgba != null) {
                        // streamEvents closes the region when the call returns, so each attempt attaches again.
                        request = if (rgba.format == FrameMemoryHelper.FORMAT_JPEG) {
                            FrameMemoryHelper.attachCompressed(request, rgba.pixels, rgba.width, rgba.height, FrameMemoryHelper.FORMAT_JPEG)
                        } else {
                            FrameMemoryHelper.attach(request, rgba.pixels, rgba.width, rgba.height)
                        }
                    }

                    // Walls stay 300s text / 120s vision / 60s image. Fresh heartbeats,
                    // tokens, thinking, or diffusion steps outrun them (SPOKE-01.8).
                    val idleTimeoutMs = SpokeTurnWatch.idleTimeoutMs(effectiveModality)
                    try {
                        client.streamEvents(request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
                                when (event) {
                                    is InferenceEvent.Routing -> {
                                        aiNode.route = if (stampVisionHeading && visionHeadingName != null) {
                                            ConversationEngine.visionBubbleHeading(visionHeadingName)
                                        } else {
                                            event.route
                                        }
                                        onDisplayRefresh()
                                    }

                                    is InferenceEvent.ParamsAcknowledged -> {
                                        // IMG-01.2.3: Hub told us asked≠provided — log for now; UI toast is follow-up
                                        android.util.Log.i(
                                            "InferenceCoordinator",
                                            "PARAMS_ACK reasons=${event.ack.reasons} msg=${event.ack.message} model=${event.ack.providedModelId}",
                                        )
                                        val note = event.ack.message.takeIf { it.isNotBlank() }
                                        if (note != null && aiNode.text.isBlank()) {
                                            // Soft status line until tokens arrive; does not replace the answer.
                                            aiNode.route = (aiNode.route?.let { "$it | " } ?: "") + "Hub adjusted: $note"
                                            onDisplayRefresh()
                                        }
                                    }

                                    is InferenceEvent.StatusUpdate -> {
                                        val detail = InferenceStatusDetail.decode(event.detailMessage)
                                        val next = reduceHubParkingStatus(hubParking, event.statusCode, detail)
                                        if (next != hubParking) {
                                            hubParking = next
                                            onHubParkingStatus?.invoke(next)
                                        }
                                        val marks = BubbleTurnTimer.onHubStatus(
                                            aiNode.bubbleTimerMarks(),
                                            event.statusCode,
                                            System.currentTimeMillis(),
                                        )
                                        if (aiNode.shiftBubbleTimer(marks)) onDisplayRefresh()
                                    }

                                    is InferenceEvent.DiffusionStep -> {
                                        // IMG-01.2.1: typed step progress replaces the label in place.
                                        markHubGenerating()
                                        if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                            imageGenProgressLabel = GeneratedImageFiles.progressLabel(event.progress)
                                            renderImageProgress()
                                        }
                                    }

                                    is InferenceEvent.PreviewFrame -> {
                                        // IMG-01.2.1: raw JPEG bytes -> per-step cache file -> file:// markdown.
                                        markHubGenerating()
                                        if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                            val turnId = request.requestId
                                            val file = withContext(Dispatchers.IO) {
                                                GeneratedImageFiles.writePreview(context.cacheDir, turnId, event.preview)
                                            }
                                            if (file != null) {
                                                lastImagePreviewMarkdown = "![preview](${GeneratedImageFiles.fileUri(file)})"
                                                renderImageProgress()
                                            }
                                        }
                                    }

                                    is InferenceEvent.ImageReady -> {
                                        // IMG-01.2: final image file (copied from the Hub fd) replaces progress/preview.
                                        val image = event.image
                                        val turnId = request.requestId
                                        val saved = withContext(Dispatchers.IO) {
                                            val copied = GeneratedImageFiles.importFinal(context.filesDir, image)
                                            GeneratedImageFiles.deletePreviews(context.cacheDir, turnId)
                                            copied
                                        }
                                        imageGenProgressLabel = null
                                        lastImagePreviewMarkdown = null
                                        textBuffer.clear()
                                        if (saved != null) {
                                            aiNode.generatedImageUri = GeneratedImageFiles.fileUri(saved)
                                            aiNode.imageSettingsJson = image.appliedParams?.let { applied ->
                                                ImagePanelDetails.settingsJson(
                                                    steps = applied.steps,
                                                    cfgScale = applied.cfgScale,
                                                    seed = applied.seed,
                                                    negativePrompt = applied.negativePrompt,
                                                    inspectAllSteps = applied.inspectAllSteps,
                                                    width = image.width,
                                                    height = image.height,
                                                    seedRandom = applied.seedRandom,
                                                )
                                            }
                                            textBuffer.append(GeneratedImageFiles.imageMarkdown(cleanedPrompt, saved)).append("\n\n")
                                            // Stamp wall-clock now so ImagePreviewCard can show seconds
                                            // even if Complete races the turn timeout.
                                            if (aiNode.latencyMs <= 0L) {
                                                aiNode.latencyMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1)
                                            }
                                        } else {
                                            Log.w("SpokeChat", "TEST_SPOKE_IMAGE_IMPORT_FAIL path=${image.filePath} fd=${image.imageFd != null}")
                                        }
                                        aiNode.text = textBuffer.toString()
                                        onVoiceTranscriptUpdated(aiNode.text)
                                        onDisplayRefresh()
                                    }

                                    is InferenceEvent.ContextTokens -> {
                                        if (effectiveModality != Modality.TEXT_TO_IMAGE) {
                                            sawContext = true
                                            if (contextBaseline < 0) contextBaseline = event.contextTokens
                                            contextGenerated = (event.contextTokens - contextBaseline).coerceAtLeast(0)
                                            tokenCount = VocabCounts.liveRateTokens(pieces, contextGenerated)
                                            aiNode.bubbleTokensSent = tokenCount
                                            onContextTokens?.invoke(event.contextTokens)
                                            onDisplayRefresh()
                                        }
                                    }

                                    is InferenceEvent.Prefill -> {
                                        if (effectiveModality != Modality.TEXT_TO_IMAGE &&
                                            (event.promptTokens > 0 || event.prefillMs > 0L)
                                        ) {
                                            aiNode.promptTokens = event.promptTokens
                                            aiNode.prefillMs = event.prefillMs
                                            onDisplayRefresh()
                                        }
                                    }

                                    is InferenceEvent.Token -> {
                                        val token = event.text
                                        markHubGenerating()
                                        val marks = BubbleTurnTimer.onFirstToken(
                                            aiNode.bubbleTimerMarks(),
                                            System.currentTimeMillis(),
                                        )
                                        if (aiNode.shiftBubbleTimer(marks)) onDisplayRefresh()
                                        pieces++
                                        tokenCount = VocabCounts.liveRateTokens(pieces, contextGenerated)
                                        aiNode.bubbleTokensSent = tokenCount
                                            if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                                // Image turns leave Lane 2 empty; ignore stray bytes.
                                                Log.w("SpokeChat", "Unexpected Lane 2 bytes on TEXT_TO_IMAGE turn (${token.length} chars)")
                                            } else {
                                                val openIdx = indexOfThinkOpen(token)
                                                val closeIdx = indexOfThinkClose(token)
                                                var answerDelta: String? = null
                                                when {
                                                    openIdx >= 0 && (closeIdx < 0 || openIdx < closeIdx) -> {
                                                        if (!inThinking && openIdx > 0) {
                                                            val pre = token.substring(0, openIdx)
                                                            textBuffer.append(pre)
                                                            answerDelta = pre
                                                        }
                                                        inThinking = true
                                                        if (!thinkingNotified) {
                                                            thinkingNotified = true
                                                            onThinkingActiveChanged?.invoke(true)
                                                        }
                                                        val afterOpen = token.substring(openIdx + thinkOpenLen(token, openIdx))
                                                        val closeInRest = indexOfThinkClose(afterOpen)
                                                        if (closeInRest >= 0) {
                                                            thinkingBuffer.append(afterOpen.substring(0, closeInRest))
                                                            inThinking = false
                                                            if (thinkingNotified) onThinkingActiveChanged?.invoke(false)
                                                            val after = afterOpen.substring(closeInRest + thinkCloseLen(afterOpen, closeInRest))
                                                            if (after.isNotBlank()) {
                                                                textBuffer.append(after)
                                                                answerDelta = (answerDelta ?: "") + after
                                                            }
                                                        } else if (afterOpen.isNotBlank()) {
                                                            thinkingBuffer.append(afterOpen)
                                                        }
                                                    }

                                                    closeIdx >= 0 -> {
                                                        if (inThinking && closeIdx > 0) {
                                                            thinkingBuffer.append(token.substring(0, closeIdx))
                                                        }
                                                        inThinking = false
                                                        if (thinkingNotified) onThinkingActiveChanged?.invoke(false)
                                                        val after = token.substring(closeIdx + thinkCloseLen(token, closeIdx))
                                                        if (after.isNotBlank()) {
                                                            textBuffer.append(after)
                                                            answerDelta = after
                                                        }
                                                    }

                                                    inThinking -> {
                                                        thinkingBuffer.append(token)
                                                        val early = tryEarlySalvageFromThinking(thinkingBuffer.toString())
                                                        if (early != null) {
                                                            thinkingBuffer.clear()
                                                            thinkingBuffer.append(early.first)
                                                            textBuffer.append(early.second)
                                                            inThinking = false
                                                            if (thinkingNotified) onThinkingActiveChanged?.invoke(false)
                                                            answerDelta = early.second
                                                        }
                                                    }

                                                    else -> {
                                                        textBuffer.append(token)
                                                        answerDelta = token
                                                    }
                                                }

                                                aiNode.thinkingText = thinkingBuffer.toString().ifBlank { null }
                                                val visible = textBuffer.toString()
                                                aiNode.text = visible
                                                onVoiceTranscriptUpdated(visible)
                                                if (!answerDelta.isNullOrEmpty()) {
                                                    onVisibleTextDelta?.invoke(answerDelta, visible)
                                                }
                                                onDisplayRefresh()
                                            } // end non-image Token path
                                    }

                                    is InferenceEvent.Complete -> {
                                        if (effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri == null) {
                                            // Hub finished but no readable ImageReady arrived: surface as a failure.
                                            gotError = true
                                            lastErrorCode = 500
                                            lastErrorMessage = "Image finished but the generated file could not be read"
                                            aiNode.isError = true
                                            aiNode.text = "Inference Error ($lastErrorCode): $lastErrorMessage"
                                            onDisplayRefresh()
                                            return@collect
                                        }
                                        if (inThinking || textBuffer.isBlank()) {
                                            val salvaged = salvageAnswerFromBuffers(thinkingBuffer.toString(), textBuffer.toString())
                                            thinkingBuffer.clear()
                                            thinkingBuffer.append(salvaged.first)
                                            textBuffer.clear()
                                            textBuffer.append(salvaged.second)
                                            inThinking = false
                                            aiNode.thinkingText = thinkingBuffer.toString().ifBlank { null }
                                            aiNode.text = textBuffer.toString()
                                            onVoiceTranscriptUpdated(aiNode.text)
                                        }
                                        val nowMs = System.currentTimeMillis()
                                        val wallMs = (nowMs - startTime).coerceAtLeast(1)
                                        val stats = event.stats
                                        val enginePublished = effectiveModality != Modality.TEXT_TO_IMAGE &&
                                            VocabCounts.enginePublished(
                                                sawContext,
                                                stats?.contextTokens ?: 0,
                                                stats?.prefillMs ?: 0L,
                                            )
                                        if (enginePublished) {
                                            tokenCount = VocabCounts.completionTokens(
                                                enginePublished = true,
                                                vocabulary = stats?.completionTokens ?: event.completionTokens,
                                                pieces = pieces,
                                            )
                                            aiNode.bubbleTokensSent = tokenCount
                                        }
                                        aiNode.completionTokens = if (enginePublished) {
                                            tokenCount
                                        } else if (pieces > 0) {
                                            pieces
                                        } else {
                                            stats?.completionTokens ?: event.completionTokens
                                        }
                                        // The running line stays Spoke's estimate. On complete, a text
                                        // turn copies the runtime Load, Gen, and tok/s. Image turns
                                        // keep the worker clocks; their card is one duration, not Load/Gen.
                                        val appliedRuntimeClock = effectiveModality != Modality.TEXT_TO_IMAGE &&
                                            stats != null &&
                                            aiNode.applyRuntimeClock(
                                                stats.loadMs,
                                                stats.durationMs,
                                                aiNode.completionTokens,
                                            )
                                        val frozeLiveClock = !appliedRuntimeClock &&
                                            effectiveModality != Modality.TEXT_TO_IMAGE &&
                                            aiNode.freezeBubbleClock(nowMs, tokenCount)
                                        var fallbackGenMs = 0L
                                        if (!appliedRuntimeClock && !frozeLiveClock) {
                                            // Prefer Hub generation-only duration (excludes load). Fall back to event.durationMs or wall - load.
                                            fallbackGenMs = when {
                                                stats != null && stats.durationMs > 0L -> stats.durationMs
                                                event.durationMs > 0L -> event.durationMs
                                                stats != null && stats.loadMs > 0L && wallMs > stats.loadMs -> wallMs - stats.loadMs
                                                else -> wallMs
                                            }.coerceAtLeast(1L)
                                            val loadMs = (stats?.loadMs ?: 0L).coerceAtLeast(0L)
                                            aiNode.loadDurationMs = loadMs
                                            // Total latency shown to user includes load when present.
                                            aiNode.latencyMs = if (loadMs > 0L) (loadMs + fallbackGenMs) else wallMs
                                        }
                                        aiNode.promptTokens = if (enginePublished) {
                                            VocabCounts.promptTokens(
                                                enginePublished = true,
                                                vocabulary = stats?.promptTokens ?: event.promptTokens,
                                                textLength = prompt.length,
                                            )
                                        } else if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                            0
                                        } else {
                                            (stats?.promptTokens ?: event.promptTokens).takeIf { it > 0 }
                                                ?: VocabCounts.promptTokens(false, 0, prompt.length)
                                        }
                                        aiNode.prefillMs = if (enginePublished) stats?.prefillMs ?: 0L else 0L
                                        if (enginePublished) {
                                            val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                                            if (parent != null && parent.sender == "USER") {
                                                parent.promptTokens = aiNode.promptTokens
                                                parent.prefillMs = aiNode.prefillMs
                                            }
                                            val finalContext = stats?.contextTokens ?: 0
                                            if (finalContext > 0) onContextTokens?.invoke(finalContext)
                                        } else if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                            val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                                            if (parent != null && parent.sender == "USER") {
                                                parent.promptTokens = 0
                                                parent.prefillMs = 0L
                                            }
                                        }
                                        if (!appliedRuntimeClock && !frozeLiveClock && aiNode.completionTokens > 0 && fallbackGenMs > 0L) {
                                            aiNode.tokensPerSec = (aiNode.completionTokens * 1000f) / fallbackGenMs
                                        }
                                        aiNode.route = if (stampVisionHeading && visionHeadingName != null) {
                                            ConversationEngine.visionBubbleHeading(visionHeadingName)
                                        } else {
                                            aiNode.route?.trim()?.ifBlank { null }
                                        }
                                        if (descriptions != null) {
                                            val modelThinking = aiNode.thinkingText?.trim().orEmpty()
                                            aiNode.thinkingText = if (modelThinking.isEmpty() || modelThinking == descriptions) {
                                                descriptions
                                            } else {
                                                "$descriptions\n\n$modelThinking"
                                            }
                                        }

                                        aiNode.isGenerating = false
                                        aiNode.isError = false
                                        setGenerating(false)
                                        onDisplayRefresh()
                                        onInferenceCompleted(aiNode, textBuffer.toString())
                                        gotComplete = true
                                    }

                                    is InferenceEvent.Error -> {
                                        gotError = true
                                        lastErrorCode = event.code
                                        lastErrorMessage = event.message
                                        if (event.code == BindXError.ERROR_CANCELLED) {
                                            // User stop. Keep the partial answer and the thinking text.
                                            aiNode.isError = false
                                            aiNode.text = stoppedAnswer(effectiveModality, aiNode, textBuffer.toString())
                                        } else {
                                            aiNode.isError = true
                                            aiNode.text = "Inference Error (${event.code}): ${event.message}"
                                        }
                                        onDisplayRefresh()
                                    }

                                    is InferenceEvent.ConsentRequired -> {}
                                }
                        }
                    } catch (e: TimeoutCancellationException) {
                        // If the final image already landed (ImageReady), treat as success even when
                        // Complete raced the turn timeout.
                        val hasImage = effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri != null
                        if (hasImage) {
                            if (aiNode.latencyMs <= 0L) {
                                aiNode.latencyMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1)
                            }
                            aiNode.isGenerating = false
                            aiNode.isError = false
                            setGenerating(false)
                            onDisplayRefresh()
                            onInferenceCompleted(aiNode, textBuffer.toString())
                            gotComplete = true
                        } else {
                            gotError = true
                            lastErrorCode = 408
                            lastErrorMessage =
                                "Inference timed out after ${idleTimeoutMs / 1000}s with no worker heartbeat, token, or diffusion step"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: BindXException) {
                        gotError = true
                        lastErrorCode = e.errorCode
                        lastErrorMessage = e.message ?: lastErrorMessage
                    } catch (e: Exception) {
                        val bx = generateSequence(e as Throwable?) { it.cause }
                            .filterIsInstance<BindXException>()
                            .firstOrNull()
                        if (bx != null) {
                            gotError = true
                            lastErrorCode = bx.errorCode
                            lastErrorMessage = bx.message ?: lastErrorMessage
                        } else {
                            gotError = true
                            lastErrorCode = 500
                            lastErrorMessage = e.message ?: "Unexpected inference failure"
                        }
                    }

                    if (gotComplete) {
                        succeeded = true
                        break
                    }
                    if (gotError && LlmRetryPolicy.shouldRetry(attempt, lastErrorCode, effectiveModality)) {
                        continue
                    }
                    break
                }

                if (!succeeded) {
                    aiNode.isGenerating = false
                    if (lastErrorCode == BindXError.ERROR_CANCELLED) {
                        aiNode.isError = false
                        aiNode.text = stoppedAnswer(effectiveModality, aiNode, aiNode.text)
                    } else {
                        aiNode.isError = true
                        if (aiNode.text.isBlank() || aiNode.text.startsWith("Retrying") ||
                            // Failed image turn: drop the cache-backed preview link (files deleted below).
                            (effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri == null)
                        ) {
                            aiNode.text = "Inference Error ($lastErrorCode): $lastErrorMessage"
                        }
                    }
                    setGenerating(false)
                    onDisplayRefresh()
                    if (lastErrorMessage.isNotBlank()) {
                        onInferenceFailed?.invoke(lastErrorCode, lastErrorMessage)
                    }
                }
            } catch (e: CancellationException) {
                aiNode.isGenerating = false
                aiNode.isError = false
                // Image turns drop the cache-backed preview link; those files are deleted below.
                aiNode.text = stoppedAnswer(effectiveModality, aiNode, aiNode.text)
                setGenerating(false)
                onDisplayRefresh()
            } finally {
                if (!succeeded) {
                    aiNode.isGenerating = false
                    setGenerating(false)
                    onDisplayRefresh()
                }
                if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                    val turnId = imageTurnRequestId
                    if (turnId != null) {
                        scope.launch(Dispatchers.IO) { GeneratedImageFiles.deletePreviews(context.cacheDir, turnId) }
                    }
                }
            }
        }
    }

    private fun stoppedAnswer(modality: String, node: MessageNode, answer: String): String {
        // A stopped image turn has no file to keep. Drop the preview link before those files are deleted.
        if (modality == Modality.TEXT_TO_IMAGE && node.generatedImageUri == null) {
            return GENERATION_STOPPED_MARK
        }
        return textAfterUserStop(answer)
    }

    companion object {
        fun buildFullContextPrompt(
            conversationTree: ConversationTree,
            aiNodeId: String,
            currentPrompt: String,
            customSystemPrompt: String,
        ): String {
            val aiNode = conversationTree.nodes[aiNodeId]
            val ancestors = mutableListOf<MessageNode>()
            var curr: MessageNode? = aiNode?.parentId?.let { conversationTree.nodes[it] }
            while (curr != null) {
                ancestors.add(0, curr)
                curr = curr.parentId?.let { conversationTree.nodes[it] }
            }

            val sb = StringBuilder()
            if (customSystemPrompt.isNotBlank()) {
                sb.append("System: ").append(customSystemPrompt.trim()).append("\n\n")
            }

            val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
            val contextNodes = if (anchorAt >= 0) ancestors.subList(anchorAt, ancestors.size) else ancestors
            if (contextNodes.size > 1) {
                for (node in contextNodes.dropLast(1)) {
                    if (node.route == "Context Memory Anchor") {
                        sb.append(node.text.trim()).append("\n\n")
                    } else if (node.sender == "USER") {
                        sb.append("User: ").append(sanitizeContextText(node.text).trim()).append("\n")
                    } else if (node.sender == "AI") {
                        sb.append(
                            ConversationEngine.assistantTranscript(
                                sanitizeContextText(node.text),
                                node.thinkingText,
                            ),
                        )
                    }
                }
                sb.append("User: ").append(currentPrompt.trim())
            } else if (contextNodes.isNotEmpty() && contextNodes[0].route == "Context Memory Anchor") {
                sb.append(contextNodes[0].text.trim()).append("\n\n")
                sb.append("User: ").append(currentPrompt.trim())
            } else {
                sb.append(currentPrompt.trim())
            }
            return sb.toString()
        }

        /** Text from the last Context Memory Anchor, in the form the next prefill would read. */
        fun contextSuffixForCount(conversationTree: ConversationTree, customSystemPrompt: String): String {
            val thread = conversationTree.getActiveDisplayThread()
            if (thread.isEmpty()) return ""
            val anchorAt = thread.indexOfLast { it.node.route == "Context Memory Anchor" }
            val nodes = if (anchorAt >= 0) thread.subList(anchorAt, thread.size) else thread
            val sb = StringBuilder()
            if (customSystemPrompt.isNotBlank()) {
                sb.append("System: ").append(customSystemPrompt.trim()).append("\n\n")
            }
            for (item in nodes) {
                val node = item.node
                when {
                    node.route == "Context Memory Anchor" ->
                        sb.append(node.text.trim()).append("\n\n")
                    node.sender == "USER" ->
                        sb.append("User: ").append(sanitizeContextText(node.text).trim()).append("\n")
                    node.sender == "AI" && node.text.isNotBlank() && !node.isGenerating ->
                        sb.append(
                            ConversationEngine.assistantTranscript(
                                sanitizeContextText(node.text),
                                node.thinkingText,
                            ),
                        )
                }
            }
            return sb.toString().trim()
        }

        /** The user bubble shows the prefill of the active reply on this thread. */
        fun syncUserPrefill(conversationTree: ConversationTree) {
            val thread = conversationTree.getActiveDisplayThread()
            for (index in thread.indices) {
                val user = conversationTree.nodes[thread[index].node.id] ?: continue
                if (user.sender != "USER") continue
                val childId = thread.getOrNull(index + 1)?.node?.id ?: continue
                val child = conversationTree.nodes[childId] ?: continue
                if (child.sender != "AI") continue
                user.promptTokens = child.promptTokens
                user.prefillMs = child.prefillMs
            }
        }

        private val openPat = Regex("""<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""", RegexOption.IGNORE_CASE)
        private val closePat = Regex("""<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""", RegexOption.IGNORE_CASE)

        fun indexOfThinkOpen(token: String): Int = openPat.find(token)?.range?.first ?: -1
        fun indexOfThinkClose(token: String): Int = closePat.find(token)?.range?.first ?: -1
        fun thinkOpenLen(token: String, at: Int): Int = openPat.find(token, at)?.value?.length ?: 0
        fun thinkCloseLen(token: String, at: Int): Int = closePat.find(token, at)?.value?.length ?: 0

        fun sanitizeContextText(text: String): String {
            var working = ImageGenTurn.stripSlashPrefix(text)
            if (!working.contains("data:image/") && !working.contains("![")) return working
            val imageMarkdownRegex = Regex("!\\[(.*?)\\]\\((?:data:image/|file:)[^)]+\\)")
            var sanitized = imageMarkdownRegex.replace(working) { match ->
                val alt = match.groupValues[1].ifBlank { "Image" }
                "[Generated Image: \"$alt\"]"
            }
            if (sanitized.contains("data:image/")) {
                sanitized = Regex("data:image/[a-zA-Z0-9+]+;base64,[A-Za-z0-9+/=]+").replace(sanitized, "[image data]")
            }
            return sanitized
        }

        /**
         * During an open think tag, promote only an explicit Answer:/Final: marker.
         * A blank line stays inside the block. Gemma's thought channel starts with one
         * line, a blank line, then the rest of the trace; splitting there spills the
         * rest into the answer before the close tag arrives.
         */
        fun tryEarlySalvageFromThinking(thinking: String): Pair<String, String>? {
            if (thinking.length < 32) return null
            val markers = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-–—]\s*""")
            val marker = markers.findAll(thinking).lastOrNull()
            if (marker != null) {
                val after = thinking.substring(marker.range.last + 1).trim()
                if (after.length >= 8) {
                    return thinking.substring(0, marker.range.first).trim() to after
                }
            }
            return null
        }

        /** Promote trailing answer buried inside CoT when think block never closed. */
        fun salvageAnswerFromBuffers(thinking: String, answer: String): Pair<String, String> {
            if (answer.isNotBlank()) return thinking to answer
            if (thinking.isBlank()) return "" to ""
            val markers = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-–—]\s*""")
            val marker = markers.findAll(thinking).lastOrNull()
            if (marker != null) {
                val after = thinking.substring(marker.range.last + 1).trim()
                if (after.length >= 8) {
                    return thinking.substring(0, marker.range.first).trim() to after
                }
            }
            val parts = thinking.split(Regex("\n\\s*\n"))
            if (parts.size >= 2) {
                val tail = parts.last().trim()
                val head = parts.dropLast(1).joinToString("\n\n").trim()
                if (tail.length >= 24) return head to tail
            }
            // Last resort: speak the whole block rather than hang silently (some models)
            return "" to thinking.trim()
        }
    }

    private fun thisTurnAttachedPhoto(tree: ConversationTree, aiNodeId: String): Boolean =
        thisTurnImageUris(tree, aiNodeId).isNotEmpty()

    private fun thisTurnImageUris(tree: ConversationTree, aiNodeId: String): List<String> {
        val parentId = tree.nodes[aiNodeId]?.parentId ?: return emptyList()
        val parent = tree.nodes[parentId] ?: return emptyList()
        if (parent.sender != "USER") return emptyList()
        return parent.attachments
            .filter { it.mimeType.startsWith("image/") && !it.uriString.isNullOrBlank() }
            .mapNotNull { it.uriString }
            .take(ConversationEngine.MAX_ATTACHMENTS)
    }

    private suspend fun loadFrame(uri: String, maxEdge: Int = RgbaFrame.MAX_PATCH_EDGE): RgbaImage = withContext(Dispatchers.IO) {
        ImageFrameLoader.load(context, Uri.parse(uri), maxEdge)
    }

    private suspend fun runDescribe(
        client: BindXClient,
        model: ModelOption,
        rgba: RgbaImage,
        sessionId: String,
        parentSessionId: String?,
        branchId: String?,
        onActiveInferenceModality: ((String?) -> Unit)?,
        onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
    ): String {
        onActiveInferenceModality?.invoke(Modality.VISION)
        var request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            parentSessionId = parentSessionId,
            branchId = branchId,
            prompt = "Describe this picture.",
            systemPrompt = ConversationEngine.DESCRIBE_ONE_PICTURE,
            modality = Modality.VISION,
            preferredModelId = model.id,
            allowCloudFallback = false,
            textParams = TextGenerationParams(maxTokens = 512),
        )
        request = if (rgba.format == FrameMemoryHelper.FORMAT_JPEG) {
            FrameMemoryHelper.attachCompressed(request, rgba.pixels, rgba.width, rgba.height, FrameMemoryHelper.FORMAT_JPEG)
        } else {
            FrameMemoryHelper.attach(request, rgba.pixels, rgba.width, rgba.height)
        }
        val text = StringBuilder()
        var failed: String? = null
        // VIS-03.1 / SPOKE-01.8: 35s silence window. The 120s ceiling is not an abort while the worker is alive.
        val idleTimeoutMs = SpokeTurnWatch.describeIdleTimeoutMs()
        client.streamEvents(request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
            when (event) {
                is InferenceEvent.Token -> {
                    text.append(event.text)
                }
                is InferenceEvent.StatusUpdate -> {
                    if (event.statusCode != InferenceStatus.WORKER_ALIVE) {
                        val detail = InferenceStatusDetail.decode(event.detailMessage)
                        onHubParkingStatus?.invoke(reduceHubParkingStatus(null, event.statusCode, detail))
                    }
                }
                is InferenceEvent.Error -> failed = event.message
                else -> Unit
            }
        }
        if (failed != null) error(failed)
        return ConversationEngine.plainDescription(text.toString())
    }

    private fun <T> Flow<T>.timeoutAfterIdle(idleTimeoutMs: Long): Flow<T> = flow {
        coroutineScope {
            val channel = produceIn(this)
            while (true) {
                val result = withTimeout(idleTimeoutMs) {
                    channel.receiveCatching()
                }
                if (result.isClosed) {
                    val cause = result.exceptionOrNull()
                    if (cause != null) throw cause
                    break
                }
                emit(result.getOrThrow())
            }
        }
    }
}

