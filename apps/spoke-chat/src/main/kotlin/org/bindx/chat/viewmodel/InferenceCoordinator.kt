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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.LiveContextGauge
import org.bindx.chat.data.MessageNode
import org.bindx.chat.data.VocabCounts
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.frame.ImageFrameLoader
import org.bindx.chat.frame.RgbaFrame
import org.bindx.chat.frame.RgbaImage
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.routing.ModalityIntentRouter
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
import org.bindx.chat.audio.SpeechInClips
import org.bindx.chat.data.AttachmentItem
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.runtime.common.attachment.VideoClipFrames
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.stats.TurnPhases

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
            // Every picture on the active branch since the last anchor, this turn's last. A native model gets all of
            // them on every turn, so a follow-up about earlier photos still sees them after a cold reload.
            val branchImageUris = if (isImageGen) emptyList() else branchImageUris(conversationTree, aiNodeId)
            val photoPath = ConversationEngine.photoPath(turnImageUris.size, branchImageUris.size, visionLinked, engineSeesImages)
            val visionModel = availableModels.find { it.id == selectedVisionModelId && ConversationEngine.isVisionCapable(it) }
                ?: availableModels.find { ConversationEngine.isVisionCapable(it) }
            // Only a separate vision model describes. NATIVE sends every picture to the chat model itself.
            val describer = if (photoPath == ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER) visionModel else null
            if (photoPath == ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER && describer == null) {
                aiNode.isError = true
                aiNode.isGenerating = false
                aiNode.text = "No vision model is installed to describe pictures."
                onDisplayRefresh()
                onInferenceFailed?.invoke(404, aiNode.text)
                setGenerating(false)
                return@launch
            }

            // Each describe pass is its own request; the answer turn adds their counts to its own.
            var describePromptTokens = 0
            var describeCompletionTokens = 0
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
                    describePromptTokens += described.promptTokens
                    describeCompletionTokens += described.completionTokens
                    lines += "Picture ${index + 1}: ${described.text}"
                }
                lines.joinToString("\n")
            } else {
                null
            }

            // NATIVE: load every picture now, so a bad file or a blown budget fails before any request.
            val nativeFrames: List<RgbaImage> = if (photoPath == ConversationEngine.PhotoPath.NATIVE) {
                val maxEdge = chosenTextModel?.maxImageEdge?.takeIf { it > 0 } ?: RgbaFrame.MAX_PATCH_EDGE
                val loaded = mutableListOf<RgbaImage>()
                val tooMany = branchPictureLimitProblem(branchImageUris.size)
                if (tooMany != null) {
                    Log.w("SpokeChat", "TEST_SPOKE_07_BRANCH_LIMIT $tooMany")
                    aiNode.isError = true
                    aiNode.isGenerating = false
                    aiNode.text = tooMany
                    onDisplayRefresh()
                    onInferenceFailed?.invoke(BindXError.ERROR_BAD_REQUEST, aiNode.text)
                    setGenerating(false)
                    return@launch
                }
                for ((index, uri) in branchImageUris.withIndex()) {
                    try {
                        loaded += loadFrame(uri, maxEdge)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SpokeChat", "TEST_SPOKE_07_FRAME_FAIL #$index ${e.message}")
                        aiNode.isError = true
                        aiNode.isGenerating = false
                        aiNode.text = unreadablePictureMessage(index, branchImageUris.size)
                        onDisplayRefresh()
                        onInferenceFailed?.invoke(500, aiNode.text)
                        setGenerating(false)
                        return@launch
                    }
                }
                val budgetProblem = try {
                    FrameMemoryHelper.requireInputsWithinBudget(loaded.map { it.toFrameInput() })
                    null
                } catch (e: IllegalArgumentException) {
                    e.message ?: "The attached images are too large."
                }
                if (budgetProblem != null) {
                    Log.w("SpokeChat", "TEST_SPOKE_07_BUDGET_FAIL $budgetProblem")
                    aiNode.isError = true
                    aiNode.isGenerating = false
                    aiNode.text = "These pictures are too large to send together ($budgetProblem). " +
                        "Remove some or use smaller ones."
                    onDisplayRefresh()
                    onInferenceFailed?.invoke(BindXError.ERROR_BAD_REQUEST, aiNode.text)
                    setGenerating(false)
                    return@launch
                }
                loaded.forEachIndexed { index, frame ->
                    Log.i("SpokeChat", "TEST_SPOKE_07_FRAME #$index ${frame.width}x${frame.height}")
                }
                loaded
            } else {
                emptyList()
            }
            // Video: this turn's clip is sampled into JPEG frames off the main thread and rides as one video clip.
            // A clip cannot share a turn with pictures, so earlier branch pictures are not sent on a video turn.
            val videoAttachment = if (isImageGen) null else thisTurnAttachments(conversationTree, aiNodeId)
                .firstOrNull { it.mimeType.startsWith("video/") && !it.uriString.isNullOrBlank() }
            val videoFrames: List<FrameMemoryHelper.FrameInput>? = if (videoAttachment != null) {
                val parentUserNode = aiNode.parentId?.let { conversationTree.nodes[it] }
                try {
                    if (turnImageUris.isNotEmpty()) throw IllegalArgumentException("A video cannot be sent together with pictures.")
                    withContext(Dispatchers.IO) {
                        val uri = Uri.parse(videoAttachment.uriString)
                        val clip = VideoClipFrames.probe(context, uri)
                        val maxEdge = chosenTextModel?.maxImageEdge?.takeIf { it > 0 } ?: VideoClipFrames.MAX_FRAME_EDGE
                        val config = if (videoAttachment.videoSamplingFps != null) {
                            org.bindx.runtime.common.attachment.VideoSamplingConfig(
                                startMs = videoAttachment.videoSamplingStartMs ?: 0L,
                                endMs = videoAttachment.videoSamplingEndMs,
                                fps = videoAttachment.videoSamplingFps,
                                maxFrames = chosenTextModel?.contextWindow?.let { org.bindx.runtime.common.attachment.VideoSamplingConfig.maxFramesForContext(it) } ?: FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES,
                            )
                        } else null
                        VideoClipFrames.decode(context, uri, clip, maxEdge, config) { extracted, total ->
                            parentUserNode?.videoProgress = extracted to total
                            onDisplayRefresh()
                        }
                    }.also {
                        parentUserNode?.videoProgress = null
                        onDisplayRefresh()
                        val maxFramesAllowed = chosenTextModel?.contextWindow?.let { org.bindx.runtime.common.attachment.VideoSamplingConfig.maxFramesForContext(it) } ?: FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES
                        FrameMemoryHelper.requireInputsWithinBudget(it, video = true, maxVideoFrames = maxFramesAllowed)
                    }
                } catch (e: CancellationException) {
                    parentUserNode?.videoProgress = null
                    onDisplayRefresh()
                    throw e
                } catch (e: Exception) {
                    parentUserNode?.videoProgress = null
                    Log.w("SpokeChat", "TEST_SPOKE_VIDEO_FAIL ${e.message}")
                    aiNode.isError = true
                    aiNode.isGenerating = false
                    aiNode.text = e.message ?: "Could not read the attached video."
                    onDisplayRefresh()
                    onInferenceFailed?.invoke(BindXError.ERROR_BAD_REQUEST, aiNode.text)
                    setGenerating(false)
                    return@launch
                }
            } else {
                null
            }
            // Speech-in (Task 15): this turn's dictation recordings ride on the request as clips, in the order
            // they were attached, and only when the chat model hears. A recording that cannot be read or is
            // over the budget fails the turn here, before any request.
            val speechInModel = chosenTextModel?.takeIf { !isImageGen && ConversationEngine.canLinkSpeechIn(it) }
            val speechInClips: List<AudioMemoryHelper.AudioInput> = if (speechInModel != null) {
                try {
                    withContext(Dispatchers.IO) {
                        SpeechInClips.clipsFor(thisTurnAttachments(conversationTree, aiNodeId)) { readAttachment(it) }
                    }.also { if (it.isNotEmpty()) AudioMemoryHelper.requireInputsWithinBudget(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SpokeChat", "TEST_GEMMA_SPEECH_IN_FAIL ${e.message}")
                    aiNode.isError = true
                    aiNode.isGenerating = false
                    aiNode.text = "Could not send the recording to ${speechInModel.name}: ${e.message}"
                    onDisplayRefresh()
                    onInferenceFailed?.invoke(BindXError.ERROR_BAD_REQUEST, aiNode.text)
                    setGenerating(false)
                    return@launch
                }
            } else {
                emptyList()
            }
            // A clip's soundtrack rides beside its frames, only when the chat model hears (Omni, not VL). A clip
            // with no audio track, or one that cannot be decoded, still goes out as silent video.
            val videoAudio: AudioMemoryHelper.AudioInput? = if (videoAttachment != null && speechInModel != null) {
                try {
                    withContext(Dispatchers.IO) { VideoClipFrames.decodeAudio(context, Uri.parse(videoAttachment.uriString)) }
                        ?.let { AudioMemoryHelper.AudioInput(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SpokeChat", "TEST_SPOKE_VIDEO_AUDIO_FAIL ${e.message}")
                    null
                }
            } else {
                null
            }
            val requestAudio = speechInClips + listOfNotNull(videoAudio)
            if (speechInModel != null && speechInClips.isEmpty()) {
                Log.i("SpokeChat", "TEST_GEMMA_SPEECH_IN_NONE model=${speechInModel.name} (no recording attached to this turn; a dictated transcript is text)")
            }
            // The bubble says Speech-in only when clips are on the request.
            val speechInHeading = speechInModel?.takeIf { speechInClips.isNotEmpty() }
                ?.let { ConversationEngine.speechInHeading(it.name, speechInClips.size) }
            if (speechInHeading != null) {
                aiNode.route = speechInHeading
                Log.i(
                    "SpokeChat",
                    "TEST_GEMMA_SPEECH_IN: model=${speechInModel?.id} clips=${speechInClips.size} " +
                        "ms=${speechInClips.joinToString(",") { (it.samples.size * 1000L / AudioMemoryHelper.SAMPLE_RATE).toString() }}",
                )
            }
            val stampVisionHeading = photoPath == ConversationEngine.PhotoPath.NATIVE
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
                nativeFrames.isNotEmpty() -> Modality.VISION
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
            val describeImage = nativeFrames.isNotEmpty() && thisTurnAttachedPhoto(conversationTree, aiNodeId)
            val turnSystemPrompt = ConversationEngine.systemText(
                customSystemPrompt,
                describeImage,
                imageCount = turnImageUris.size,
                earlierImages = (nativeFrames.size - turnImageUris.size).coerceAtLeast(0),
            )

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
                    // The gauge holds the size the branch already had until the reply starts, then draws the engine's count.
                    val gauge = LiveContextGauge(contextBeforeTurn(conversationTree, aiNodeId))
                    var finishReason: String? = null
                    var lastHubRoute: String? = null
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

                    val spokeChatPrefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
                    val modelThoughtTier = chosenModel?.id?.let { id ->
                        spokeChatPrefs.getString("thought_tier_$id", null)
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
                        textParams = TextGenerationParams(
                            maxTokens = if (nativeFrames.isNotEmpty()) ConversationEngine.PICTURE_TURN_MAX_TOKENS else null,
                            thoughtTier = modelThoughtTier,
                        ),
                        // The prompt above already carries every earlier turn of this branch, so the runtime must
                        // not add the session's stored rows, which also hold discarded and regenerated turns.
                        historyInPrompt = true,
                    )
                    if (videoFrames != null) {
                        request = FrameMemoryHelper.attachVideoFrames(request, videoFrames)
                    } else if (nativeFrames.isNotEmpty()) {
                        // One request carries every picture, in order. streamEvents closes the regions when
                        // the call returns, so each attempt attaches again.
                        request = FrameMemoryHelper.attachFrames(request, nativeFrames.map { it.toFrameInput() })
                    }
                    if (requestAudio.isNotEmpty()) {
                        // Beside the prompt and any pictures; replaces neither. Closed with the frames.
                        request = AudioMemoryHelper.attachAudio(request, requestAudio)
                    }

                    // Walls stay 300s text / 120s vision / 60s image. Fresh heartbeats,
                    // tokens, thinking, or diffusion steps outrun them (SPOKE-01.8).
                    val idleTimeoutMs = SpokeTurnWatch.idleTimeoutMs(effectiveModality)
                    try {
                        client.streamEvents(request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
                            when (event) {
                                is InferenceEvent.Routing -> {
                                    // The runtime has answered: from here Load or Read may show, not before.
                                    val routed = TurnPhases.onRouted(aiNode.bubbleTimerMarks(), System.currentTimeMillis())
                                    aiNode.shiftBubbleTimer(routed)
                                    lastHubRoute = event.route
                                    aiNode.route = speechInHeading ?: if (stampVisionHeading && visionHeadingName != null) {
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
                                    val marks = TurnPhases.onStatus(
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
                                        // The reply's token count grows from the first beat after its first token.
                                        // Earlier beats are prefill, which moves the gauge but not the rate.
                                        val drawn = gauge.onBeat(event.contextTokens, generating = pieces > 0)
                                        contextGenerated = gauge.generatedSince(event.contextTokens)
                                        tokenCount = VocabCounts.liveRateTokens(pieces, contextGenerated)
                                        aiNode.bubbleTokensSent = tokenCount
                                        if (drawn > 0) aiNode.contextTokens = drawn
                                        onContextTokens?.invoke(drawn)
                                        onDisplayRefresh()
                                    }
                                }

                                is InferenceEvent.Prefill -> {
                                    if (effectiveModality != Modality.TEXT_TO_IMAGE &&
                                        (event.promptTokens > 0 || event.prefillMs > 0L)
                                    ) {
                                        // The engine's tokens, but the time is the Read the clock showed up to now.
                                        val stopped = TurnPhases.onPrefill(aiNode.bubbleTimerMarks(), System.currentTimeMillis())
                                        aiNode.shiftBubbleTimer(stopped)
                                        aiNode.promptTokens = event.promptTokens
                                        aiNode.prefillMs = TurnPhases.measuredReadMs(stopped)
                                        onDisplayRefresh()
                                    }
                                }

                                is InferenceEvent.Token -> {
                                    val token = event.text
                                    markHubGenerating()
                                    val marks = TurnPhases.onFirstToken(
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
                                    val liveShownBeforeFinal = gauge.value
                                    finishReason = stats?.finishReason
                                    if (effectiveModality != Modality.TEXT_TO_IMAGE) aiNode.finishReason = finishReason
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
                                    val finalMarks = aiNode.bubbleTimerMarks()
                                    val appliedRuntimeClock = effectiveModality != Modality.TEXT_TO_IMAGE &&
                                        stats != null &&
                                        aiNode.applyRuntimeClock(
                                            // The Load the clock showed, so the pill matches what was on screen.
                                            if (finalMarks.hadLoad) TurnPhases.measuredLoadMs(finalMarks) else stats.loadMs,
                                            stats.durationMs,
                                            stats.ttftMs,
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
                                    aiNode.prefillMs = when {
                                        !enginePublished -> 0L
                                        TurnPhases.readStopped(finalMarks) -> TurnPhases.measuredReadMs(finalMarks)
                                        else -> stats?.prefillMs ?: 0L
                                    }
                                    if (enginePublished) {
                                        val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                                        if (parent != null && parent.sender == "USER") {
                                            parent.promptTokens = aiNode.promptTokens
                                            parent.prefillMs = aiNode.prefillMs
                                        }
                                        val finalContext = stats?.contextTokens ?: 0
                                        if (finalContext > 0) {
                                            aiNode.contextTokens = gauge.onFinal(finalContext)
                                            onContextTokens?.invoke(aiNode.contextTokens)
                                        }
                                    } else if (effectiveModality == Modality.TEXT_TO_IMAGE) {
                                        val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                                        if (parent != null && parent.sender == "USER") {
                                            parent.promptTokens = 0
                                            parent.prefillMs = 0L
                                        }
                                    }
                                    Log.i(
                                        "SpokeChat",
                                        spokeContextTurnLine(
                                            nodeId = aiNode.id,
                                            parentId = aiNode.parentId,
                                            modality = effectiveModality.toString(),
                                            statsPresent = stats != null,
                                            statsContextTokens = stats?.contextTokens ?: 0,
                                            sawBeat = sawContext,
                                            lastBeat = gauge.lastBeat,
                                            liveShown = liveShownBeforeFinal,
                                            finishReason = finishReason,
                                            enginePublished = enginePublished,
                                            nodeContextTokens = aiNode.contextTokens,
                                            contextWindow = chosenTextModel?.contextWindow ?: 0,
                                            model = chosenTextModel?.name,
                                            route = aiNode.route,
                                            hubRoute = lastHubRoute,
                                        ),
                                    )
                                    if (!appliedRuntimeClock && !frozeLiveClock && aiNode.completionTokens > 0 && fallbackGenMs > 0L) {
                                        aiNode.tokensPerSec = (aiNode.completionTokens * 1000f) / fallbackGenMs
                                    }
                                    if (describePromptTokens > 0 || describeCompletionTokens > 0) {
                                        // The describe passes ran before this request; the turn's totals include them.
                                        // The rate above stays the answer pass alone.
                                        aiNode.promptTokens += describePromptTokens
                                        aiNode.completionTokens += describeCompletionTokens
                                        val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                                        if (parent != null && parent.sender == "USER") {
                                            parent.promptTokens = aiNode.promptTokens
                                        }
                                    }
                                    aiNode.route = speechInHeading ?: if (stampVisionHeading && visionHeadingName != null) {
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

        /**
         * Context total the engine published for the last finished reply on the active thread.
         * 0 when that reply has none, or a Context Memory Anchor came after it.
         */
        /**
         * One line per finished turn for the Context Capacity gauge and the assistant heading.
         * `source` says where the gauge number came from: engine_complete (stats total),
         * engine_beat (live beat only), or none (nothing arrived, so the gauge stays 0).
         * `hubRoute` is the label the daemon sent; `route` is what the bubble shows.
         */
        internal fun spokeContextTurnLine(
            nodeId: String,
            parentId: String?,
            modality: String,
            statsPresent: Boolean,
            statsContextTokens: Int,
            sawBeat: Boolean,
            lastBeat: Int,
            liveShown: Int = -1,
            finishReason: String? = null,
            enginePublished: Boolean,
            nodeContextTokens: Int,
            contextWindow: Int,
            model: String?,
            route: String?,
            hubRoute: String?,
        ): String {
            val source = when {
                enginePublished && statsContextTokens > 0 -> "engine_complete"
                lastBeat > 0 -> "engine_beat"
                else -> "none"
            }
            return "TEST_SPOKE_CTX_TURN source=$source node=$nodeId parent=$parentId modality=$modality " +
                "statsPresent=$statsPresent statsContextTokens=$statsContextTokens sawBeat=$sawBeat lastBeat=$lastBeat liveShown=$liveShown finish=$finishReason " +
                "enginePublished=$enginePublished nodeContextTokens=$nodeContextTokens nCtx=$contextWindow model=$model " +
                "route='$route' hubRoute='$hubRoute'"
        }

        /** What [storedContextTokens] looks at, for the gauge log: node id, its count, and the reason for 0. */
        internal fun describeStoredContext(conversationTree: ConversationTree): String {
            val thread = conversationTree.getActiveDisplayThread()
            for (index in thread.indices.reversed()) {
                val node = thread[index].node
                if (node.route == "Context Memory Anchor") return "anchor node=${node.id} threadSize=${thread.size}"
                if (node.sender == "AI" && !node.isGenerating) {
                    return "aiNode=${node.id} contextTokens=${node.contextTokens} threadSize=${thread.size}"
                }
            }
            return "noFinishedAiNode threadSize=${thread.size}"
        }

        /**
         * Context total the last finished reply on the chain this turn continues published, so the gauge starts
         * the turn there. It walks the reply's own parents, not the display thread, so a regenerate or an edit
         * on an earlier turn starts from that turn's history and never from a discarded branch. 0 at a Context
         * Memory Anchor, or when no finished reply precedes the turn.
         */
        internal fun contextBeforeTurn(conversationTree: ConversationTree, aiNodeId: String): Int {
            var curr: MessageNode? = conversationTree.nodes[aiNodeId]?.parentId?.let { conversationTree.nodes[it] }
            while (curr != null) {
                if (curr.route == "Context Memory Anchor") return 0
                if (curr.sender == "AI" && !curr.isGenerating) return curr.contextTokens
                curr = curr.parentId?.let { conversationTree.nodes[it] }
            }
            return 0
        }

        /** Picture URIs attached to one user message, in attach order. */
        private fun userImageUris(node: MessageNode): List<String> {
            if (node.sender != "USER") return emptyList()
            return node.attachments
                .filter { it.mimeType.startsWith("image/") && !it.uriString.isNullOrBlank() }
                .mapNotNull { it.uriString }
                .take(ConversationEngine.MAX_ATTACHMENTS)
        }

        /** Everything attached to the message this reply answers, in order. */
        internal fun thisTurnAttachments(tree: ConversationTree, aiNodeId: String): List<AttachmentItem> {
            val parentId = tree.nodes[aiNodeId]?.parentId ?: return emptyList()
            return tree.nodes[parentId]?.attachments.orEmpty()
        }

        /** Pictures attached to the message this reply answers. */
        internal fun thisTurnImageUris(tree: ConversationTree, aiNodeId: String): List<String> {
            val parentId = tree.nodes[aiNodeId]?.parentId ?: return emptyList()
            val parent = tree.nodes[parentId] ?: return emptyList()
            return userImageUris(parent)
        }

        /**
         * Every picture on the chain from the last Context Memory Anchor to the message this reply answers,
         * oldest first and this turn's last. Only the reply's own parents count, so a discarded or regenerated
         * branch never leaks its pictures in. The prompt text is cut at the same anchor.
         */
        internal fun branchImageUris(tree: ConversationTree, aiNodeId: String): List<String> {
            val ancestors = mutableListOf<MessageNode>()
            var curr: MessageNode? = tree.nodes[aiNodeId]?.parentId?.let { tree.nodes[it] }
            while (curr != null) {
                ancestors.add(0, curr)
                curr = curr.parentId?.let { tree.nodes[it] }
            }
            val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
            val inContext = if (anchorAt >= 0) ancestors.subList(anchorAt + 1, ancestors.size) else ancestors
            return inContext.flatMap { userImageUris(it) }
        }

        /** Explains a branch that holds more pictures than the model takes at once; null when it fits. */
        internal fun branchPictureLimitProblem(count: Int): String? {
            if (count <= FrameMemoryHelper.MAX_FRAMES) return null
            return "This branch holds $count pictures and the model can look at  at once. " +
                "Branch from an earlier message or start a new chat."
        }

        /** Message for a stored picture that can no longer be read. [index] is 0-based among [total] on the branch. */
        internal fun unreadablePictureMessage(index: Int, total: Int): String = if (total > 1) {
            "Could not read picture ${index + 1} of $total in this conversation. The file may have been deleted or moved."
        } else {
            "Could not read the attached image."
        }

        fun storedContextTokens(conversationTree: ConversationTree): Int {
            val thread = conversationTree.getActiveDisplayThread()
            for (index in thread.indices.reversed()) {
                val node = thread[index].node
                if (node.route == "Context Memory Anchor") return 0
                if (node.sender == "AI" && !node.isGenerating) return node.contextTokens
            }
            return 0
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

    private fun thisTurnAttachedPhoto(tree: ConversationTree, aiNodeId: String): Boolean = thisTurnImageUris(tree, aiNodeId).isNotEmpty()


    /** The bytes of one attachment's file. Throws when it cannot be opened. */
    private fun readAttachment(att: AttachmentItem): ByteArray {
        val uri = att.uriString?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("${att.name} has no file")
        return context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
            ?: throw IllegalArgumentException("${att.name} could not be opened")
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
    ): Described {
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
        request = FrameMemoryHelper.attachFrames(request, listOf(rgba.toFrameInput()))
        val text = StringBuilder()
        var failed: String? = null
        var promptTokens = 0
        var completionTokens = 0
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

                is InferenceEvent.Complete -> {
                    val stats = event.stats
                    promptTokens = stats?.promptTokens ?: event.promptTokens
                    completionTokens = stats?.completionTokens ?: event.completionTokens
                }

                is InferenceEvent.Error -> failed = event.message

                else -> Unit
            }
        }
        if (failed != null) error(failed)
        return Described(ConversationEngine.plainDescription(text.toString()), promptTokens, completionTokens)
    }

    /** One describe pass: the plain description and that request's own token counts. */
    private class Described(val text: String, val promptTokens: Int, val completionTokens: Int)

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
