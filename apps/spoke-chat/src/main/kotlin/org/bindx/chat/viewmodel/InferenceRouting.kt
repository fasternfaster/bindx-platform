package org.bindx.chat.viewmodel

import android.net.Uri
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.audio.SpeechInClips
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.frame.ImageFrameLoader
import org.bindx.chat.tools.SourceImageInfo
import org.bindx.chat.frame.RgbaFrame
import org.bindx.chat.frame.RgbaImage
import org.bindx.runtime.common.frame.RgbaFrame.VisionTokenBudget
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.tools.PictureTools
import org.bindx.chat.tools.ToolRun
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.chat.viewmodel.InferenceTurnText.branchImageUris
import org.bindx.chat.viewmodel.InferenceTurnText.branchPictureLimitProblem
import org.bindx.chat.viewmodel.InferenceTurnText.thisTurnAttachments
import org.bindx.chat.viewmodel.InferenceTurnText.thisTurnImageUris
import org.bindx.chat.viewmodel.InferenceTurnText.unreadablePictureMessage
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.attachment.VideoClipFrames

internal data class WarmVisionState(
    val sessionId: String,
    val modelId: String,
    val lastCompletedAiNodeId: String,
    val rememberedImageUris: List<String>,
) {
    fun matchesFollowUp(
        sessionId: String,
        model: ModelOption?,
        userParentNodeId: String?,
        branchImageUris: List<String>,
    ): Boolean {
        if (model == null || model.isCloud) return false
        if (this.sessionId != sessionId || this.modelId != model.id) return false
        if (userParentNodeId != lastCompletedAiNodeId) return false
        if (branchImageUris.size < rememberedImageUris.size) return false
        return branchImageUris.take(rememberedImageUris.size) == rememberedImageUris
    }
}

internal class RoutedTurn(
    val aiNode: MessageNode,
    val chosenTextModel: ModelOption?,
    val chosenModel: ModelOption?,
    val isImageGen: Boolean,
    val descriptions: String?,
    val describePromptTokens: Int,
    val describeCompletionTokens: Int,
    val nativeFrames: List<RgbaImage>,
    val nativeFrameMetas: List<SourceImageInfo> = emptyList(),
    val videoFrames: List<FrameMemoryHelper.FrameInput>?,
    val requestAudio: List<AudioMemoryHelper.AudioInput>,
    val speechInHeading: String?,
    val stampVisionHeading: Boolean,
    val visionHeadingName: String?,
    val effectiveModality: String,
    val cleanedPrompt: String,
    val turnSystemPrompt: String,
    val imageParams: ImageGenerationParams? = null,
    val expectWarmMedia: Boolean = false,
    val branchImageUris: List<String> = emptyList(),
)

internal suspend fun InferenceCoordinator.routeInferenceTurn(
    aiNode: MessageNode,
    conversationTree: ConversationTree,
    aiNodeId: String,
    client: BindXClient,
    prompt: String,
    effectivePrompt: String,
    currentModelName: String,
    availableModels: List<ModelOption>,
    customSystemPrompt: String,
    selectedImageGenModelId: String?,
    visionLinked: Boolean,
    selectedVisionModelId: String?,
    requestedModality: String?,
    onDisplayRefresh: () -> Unit,
    onInferenceFailed: ((Int, String) -> Unit)?,
    onActiveInferenceModality: ((String?) -> Unit)?,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
    setGenerating: (Boolean) -> Unit,
    draftImageParams: ImageGenerationParams? = null,
    warmVisionState: WarmVisionState? = null,
    forceFullVisionFrames: Boolean = false,
): RoutedTurn? {
    // The key is the catalog id. A display name still matches when no id does.
    val chosenTextModel = TextModelPick.resolve(availableModels, currentModelName)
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

    val primaryModel = if (isImageGen) chosenImageGenModel else chosenTextModel
    aiNode.isCloudTurn = primaryModel?.isCloud == true
    if (primaryModel != null && (!primaryModel.isAvailable || primaryModel.classificationError != null)) {
        val isChecking = primaryModel.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
        aiNode.isError = true
        aiNode.isGenerating = false
        aiNode.text = if (isChecking) {
            "${primaryModel.name} connectivity check is currently in progress. Please wait for endpoint verification or select a different model in the Models pipeline."
        } else {
            val err = primaryModel.classificationError?.takeIf { it.isNotBlank() } ?: "Model server is disconnected or unreachable."
            "${primaryModel.name} is currently disconnected ($err). Please select a different model in the Models pipeline."
        }
        onDisplayRefresh()
        onInferenceFailed?.invoke(503, aiNode.text)
        setGenerating(false)
        return null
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
        return null
    }
    if (describer != null && (!describer.isAvailable || describer.classificationError != null)) {
        val isChecking = describer.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
        aiNode.isError = true
        aiNode.isGenerating = false
        aiNode.text = if (isChecking) {
            "${describer.name} connectivity check is currently in progress. Please wait for endpoint verification or select a different vision model in the Models pipeline."
        } else {
            val err = describer.classificationError?.takeIf { it.isNotBlank() } ?: "Model server is disconnected or unreachable."
            "${describer.name} is currently disconnected ($err). Please select a different vision model in the Models pipeline."
        }
        onDisplayRefresh()
        onInferenceFailed?.invoke(503, aiNode.text)
        setGenerating(false)
        return null
    }

    // Each describe pass is its own request; the answer turn adds their counts to its own.
    var describePromptTokens = 0
    var describeCompletionTokens = 0
    val descriptions = if (describer != null) {
        val lines = mutableListOf<String>()
        for ((index, uri) in turnImageUris.withIndex()) {
            val frame = try {
                loadFrame(
                    uri,
                    maxImageEdgeFor(context, describer),
                    visionTokenBudgetFor(context, describer),
                )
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
                return null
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
                return null
            }
            describePromptTokens += described.promptTokens
            describeCompletionTokens += described.completionTokens
            lines += "Picture ${index + 1}: ${described.text}"
        }
        lines.joinToString("\n")
    } else {
        null
    }

    // NATIVE: reuse resident visual KV for remembered pictures when possible, loading only new frames.
    val userParentNodeId = conversationTree.nodes[aiNode.parentId]?.parentId
    val canReuseWarmMedia = photoPath == ConversationEngine.PhotoPath.NATIVE &&
        !forceFullVisionFrames &&
        warmVisionState?.matchesFollowUp(
            sessionId = conversationTree.auditSessionId,
            model = chosenTextModel,
            userParentNodeId = userParentNodeId,
            branchImageUris = branchImageUris,
        ) == true
    val urisToLoad = if (canReuseWarmMedia) {
        branchImageUris.drop(warmVisionState!!.rememberedImageUris.size)
    } else {
        branchImageUris
    }
    val nativeFrameMetas = mutableListOf<SourceImageInfo>()
    val nativeFrames: List<RgbaImage> = if (photoPath == ConversationEngine.PhotoPath.NATIVE && urisToLoad.isNotEmpty()) {
        val maxEdge = maxImageEdgeFor(context, chosenTextModel)
        val loaded = mutableListOf<RgbaImage>()
        val tooMany = branchPictureLimitProblem(urisToLoad.size)
        if (tooMany != null) {
            Log.w("SpokeChat", "TEST_SPOKE_07_BRANCH_LIMIT $tooMany")
            aiNode.isError = true
            aiNode.isGenerating = false
            aiNode.text = tooMany
            onDisplayRefresh()
            onInferenceFailed?.invoke(BindXError.ERROR_BAD_REQUEST, aiNode.text)
            setGenerating(false)
            return null
        }
        val budget = visionTokenBudgetFor(context, chosenTextModel)
        val uriOffset = if (canReuseWarmMedia) warmVisionState!!.rememberedImageUris.size else 0
        for ((index, uri) in urisToLoad.withIndex()) {
            try {
                val meta = loadFrameWithMeta(uri, maxEdge, budget)
                loaded += meta.image
                nativeFrameMetas += SourceImageInfo(
                    id = "image_${uriOffset + index + 1}",
                    uri = uri,
                    origWidth = meta.sourceWidth,
                    origHeight = meta.sourceHeight,
                    sentWidth = meta.image.width,
                    sentHeight = meta.image.height,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SpokeChat", "TEST_SPOKE_07_FRAME_FAIL #${uriOffset + index} ${e.message}")
                aiNode.isError = true
                aiNode.isGenerating = false
                aiNode.text = unreadablePictureMessage(uriOffset + index, branchImageUris.size)
                onDisplayRefresh()
                onInferenceFailed?.invoke(500, aiNode.text)
                setGenerating(false)
                return null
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
            return null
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
    val videoAttachment = if (isImageGen) {
        null
    } else {
        thisTurnAttachments(conversationTree, aiNodeId)
            .firstOrNull { it.mimeType.startsWith("video/") && !it.uriString.isNullOrBlank() }
    }
    val videoFrames: List<FrameMemoryHelper.FrameInput>? = if (videoAttachment != null) {
        val parentUserNode = aiNode.parentId?.let { conversationTree.nodes[it] }
        try {
            if (turnImageUris.isNotEmpty()) throw IllegalArgumentException("A video cannot be sent together with pictures.")
            withContext(Dispatchers.IO) {
                val uri = Uri.parse(videoAttachment.uriString)
                val clip = VideoClipFrames.probe(context, uri)
                val maxEdge = maxImageEdgeFor(context, chosenTextModel, fallback = VideoClipFrames.MAX_FRAME_EDGE)
                val videoTokenBudget = chosenTextModel?.takeIf { it.visionPatchPx > 0 && it.visionMaxTokens > 0 }?.let { m ->
                    val target = (m.visionVideoTokenBudget.takeIf { it > 0 } ?: 768)
                        .coerceIn(m.visionMinTokens.coerceAtLeast(1), m.visionMaxTokens)
                    VisionTokenBudget(
                        tokenBudget = target,
                        patchPx = m.visionPatchPx,
                        minTokens = m.visionMinTokens.coerceAtLeast(1),
                        maxTokens = m.visionMaxTokens,
                    )
                }
                val config = if (videoAttachment.videoSamplingFps != null) {
                    org.bindx.runtime.common.attachment.VideoSamplingConfig(
                        startMs = videoAttachment.videoSamplingStartMs ?: 0L,
                        endMs = videoAttachment.videoSamplingEndMs,
                        fps = videoAttachment.videoSamplingFps,
                        maxFrames = chosenTextModel?.contextWindow?.let { org.bindx.runtime.common.attachment.VideoSamplingConfig.maxFramesForContext(it) } ?: FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES,
                    )
                } else {
                    null
                }
                VideoClipFrames.decode(
                    context = context,
                    uri = uri,
                    clip = clip,
                    maxEdge = maxEdge,
                    config = config,
                    onProgress = { extracted, total ->
                        parentUserNode?.videoProgress = extracted to total
                        onDisplayRefresh()
                    },
                    visionTokenBudget = videoTokenBudget,
                )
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
            return null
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
            return null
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
        return null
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
    aiNode.isCloudTurn = chosenModel?.isCloud == true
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

    val parsedImageCmd = if (isImageGen && isImageSlash) ImageGenTurn.parseSlashCommand(prompt) else null
    val cleanedPrompt = if (isImageGen) {
        parsedImageCmd?.prompt ?: ImageGenTurn.imageDescription(prompt)
    } else if (descriptions != null) {
        ConversationEngine.withPictureDescriptions(effectivePrompt, descriptions)
    } else {
        effectivePrompt
    }
    return RoutedTurn(
        aiNode = aiNode,
        chosenTextModel = chosenTextModel,
        chosenModel = chosenModel,
        isImageGen = isImageGen,
        descriptions = descriptions,
        describePromptTokens = describePromptTokens,
        describeCompletionTokens = describeCompletionTokens,
        nativeFrames = nativeFrames,
        nativeFrameMetas = nativeFrameMetas,
        videoFrames = videoFrames,
        requestAudio = requestAudio,
        speechInHeading = speechInHeading,
        stampVisionHeading = stampVisionHeading,
        visionHeadingName = visionHeadingName,
        effectiveModality = effectiveModality,
        cleanedPrompt = cleanedPrompt,
        turnSystemPrompt = turnSystemPrompt,
        imageParams = ImageGenTurn.mergeParams(draftImageParams, parsedImageCmd?.params),
        expectWarmMedia = canReuseWarmMedia,
        branchImageUris = if (photoPath == ConversationEngine.PhotoPath.NATIVE) branchImageUris else emptyList(),
    )
}

private fun thisTurnAttachedPhoto(tree: ConversationTree, aiNodeId: String): Boolean = thisTurnImageUris(tree, aiNodeId).isNotEmpty()

/** The bytes of one attachment's file. Throws when it cannot be opened. */
private fun InferenceCoordinator.readAttachment(att: AttachmentItem): ByteArray {
    val uri = att.uriString?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("${att.name} has no file")
    return context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
        ?: throw IllegalArgumentException("${att.name} could not be opened")
}

internal fun appVisionLocalTokenBudget(context: android.content.Context): Int =
    context.getSharedPreferences("spoke_chat_prefs", android.content.Context.MODE_PRIVATE)
        .getInt("vision_local_token_budget", 0)
        .coerceIn(0, 1024)

internal fun appVisionCloudMaxEdge(context: android.content.Context): Int =
    context.getSharedPreferences("spoke_chat_prefs", android.content.Context.MODE_PRIVATE)
        .getInt("vision_cloud_max_edge", 2048)
        .coerceIn(512, 4096)

internal fun visionTokenBudgetFor(
    context: android.content.Context,
    model: ModelOption?,
): VisionTokenBudget? = visionTokenBudgetFor(model, appVisionLocalTokenBudget(context))

internal fun visionTokenBudgetFor(
    model: ModelOption?,
    appLocalTokenBudget: Int = 0,
): VisionTokenBudget? {
    if (model == null) return null
    if (model.visionPatchPx > 0 && model.visionMaxTokens > 0) {
        val minT = model.visionMinTokens.coerceAtLeast(1)
        val localMaxT = if (model.isCloud) model.visionMaxTokens else minOf(model.visionMaxTokens, 1024).coerceAtLeast(minT)
        val budget = when {
            model.visionTokenBudgetImportant && model.visionTokenBudget > 0 -> model.visionTokenBudget
            appLocalTokenBudget > 0 -> appLocalTokenBudget
            model.visionTokenBudget > 0 -> model.visionTokenBudget
            else -> localMaxT
        }.coerceIn(minT, localMaxT)
        return VisionTokenBudget(
            tokenBudget = budget,
            patchPx = model.visionPatchPx,
            minTokens = minT,
            maxTokens = localMaxT,
        )
    }
    // Non-GGUF LiteRT-LM fallback when no GGUF mmproj metadata is available.
    if (model.format.equals("LITERTLM", ignoreCase = true) && RgbaFrame.isGemmaVisionModel(model.id, model.name)) {
        return VisionTokenBudget(
            tokenBudget = RgbaFrame.GEMMA_DEFAULT_SOFT_TOKENS,
            patchPx = RgbaFrame.GEMMA_SOFT_TOKEN_PX,
            minTokens = 1,
            maxTokens = RgbaFrame.GEMMA_MAX_SOFT_TOKENS,
        )
    }
    return null
}

internal fun maxImageEdgeFor(
    context: android.content.Context,
    model: ModelOption?,
    fallback: Int = RgbaFrame.MAX_PATCH_EDGE,
): Int = maxImageEdgeFor(model, appVisionCloudMaxEdge(context), fallback)

internal fun maxImageEdgeFor(
    model: ModelOption?,
    appCloudMaxEdge: Int = 2048,
    fallback: Int = RgbaFrame.MAX_PATCH_EDGE,
): Int {
    if (model == null) return fallback
    if (model.visionMaxEdgeImportant && model.maxImageEdge > 0) return model.maxImageEdge
    if (model.isCloud && appCloudMaxEdge > 0) return appCloudMaxEdge
    return model.maxImageEdge.takeIf { it > 0 } ?: fallback
}

internal fun softTokenBudgetFor(model: ModelOption?): Int? =
    visionTokenBudgetFor(model, 0)?.tokenBudget

private suspend fun InferenceCoordinator.loadFrameWithMeta(
    uri: String,
    maxEdge: Int = RgbaFrame.MAX_PATCH_EDGE,
    visionTokenBudget: VisionTokenBudget? = null,
) = withContext(Dispatchers.IO) {
    ImageFrameLoader.loadWithMeta(context, Uri.parse(uri), maxEdge, visionTokenBudget = visionTokenBudget)
}

private suspend fun InferenceCoordinator.loadFrame(
    uri: String,
    maxEdge: Int = RgbaFrame.MAX_PATCH_EDGE,
    visionTokenBudget: VisionTokenBudget? = null,
): RgbaImage = withContext(Dispatchers.IO) {
    ImageFrameLoader.load(context, Uri.parse(uri), maxEdge, visionTokenBudget = visionTokenBudget)
}

private suspend fun InferenceCoordinator.runDescribe(
    client: BindXClient,
    model: ModelOption,
    rgba: RgbaImage,
    sessionId: String,
    parentSessionId: String?,
    branchId: String?,
    onActiveInferenceModality: ((String?) -> Unit)?,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
    prompt: String = "Describe this picture.",
    systemPrompt: String = ConversationEngine.DESCRIBE_ONE_PICTURE,
): Described {
    onActiveInferenceModality?.invoke(Modality.VISION)
    var request = if (systemPrompt == PictureTools.ASK_SYSTEM) {
        PictureTools.visionRequest(prompt, model, sessionId, parentSessionId, branchId)
    } else {
        InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            parentSessionId = parentSessionId,
            branchId = branchId,
            prompt = prompt,
            systemPrompt = systemPrompt,
            modality = Modality.VISION,
            preferredModelId = model.id,
            allowWebApi = false,
            textParams = TextGenerationParams(maxTokens = 512),
        )
    }
    request = FrameMemoryHelper.attachFrames(request, listOf(rgba.toFrameInput()))
    val text = StringBuilder()
    var failed: String? = null
    var promptTokens = 0
    var completionTokens = 0
    // VIS-03.1 / SPOKE-01.8: 35s silence window. The 120s ceiling is not an abort while the worker is alive.
    val idleTimeoutMs = SpokeTurnWatch.describeIdleTimeoutMs()
    openStream(client, request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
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
internal class Described(val text: String, val promptTokens: Int, val completionTokens: Int)

/**
 * Nested image request. The text turn stays open. The engine unloads the text model or keeps both.
 */
internal suspend fun InferenceCoordinator.runGenerateImageTool(
    client: BindXClient,
    model: ModelOption,
    prompt: String,
    negativePrompt: String = "",
    sessionId: String,
    parentSessionId: String?,
    branchId: String?,
    onProgress: (String) -> Unit,
    onActiveInferenceModality: ((String?) -> Unit)?,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
): ToolRun {
    val picture = PictureTools.imageDescription(prompt)
    if (picture.isBlank()) return ToolRun(PictureTools.MISSING_PROMPT, error = true)
    onActiveInferenceModality?.invoke(Modality.TEXT_TO_IMAGE)
    val request = PictureTools.imageRequest(
        prompt = picture,
        model = model,
        sessionId = sessionId,
        parentSessionId = parentSessionId,
        branchId = branchId,
        negativePrompt = negativePrompt,
    )
    var parking: HubParkingStatus? = null
    return try {
        val collected = collectGeneratedImage(
            events = openStream(client, request).timeoutAfterIdle(SpokeTurnWatch.idleTimeoutMs(Modality.TEXT_TO_IMAGE)),
            save = { image ->
                withContext(Dispatchers.IO) {
                    val copied = GeneratedImageFiles.importFinal(context.filesDir, image)
                    if (copied != null) GeneratedImageFiles.deletePreviews(context.cacheDir, request.requestId)
                    copied?.let { GeneratedImageFiles.fileUri(it) }
                }
            },
            onProgress = onProgress,
            onStatus = { code, detail ->
                val decoded = InferenceStatusDetail.decode(detail)
                parking = reduceHubParkingStatus(parking, code, decoded)
                onHubParkingStatus?.invoke(parking)
            },
        )
        val uri = collected.uri
        if (uri.isNullOrBlank()) {
            ToolRun(collected.error ?: PictureTools.IMAGE_FAILED, error = true)
        } else {
            ToolRun(PictureTools.generatedResult(picture), error = false, imageUri = uri)
        }
    } catch (_: TimeoutCancellationException) {
        ToolRun("Image generation timed out.", error = true)
    } finally {
        onActiveInferenceModality?.invoke(Modality.TEXT_LLM)
    }
}

/** Nested vision request about the latest picture already in this chat. */
internal suspend fun InferenceCoordinator.runAskPictureTool(
    client: BindXClient,
    model: ModelOption?,
    arguments: String,
    tree: ConversationTree,
    aiNodeId: String,
    onActiveInferenceModality: ((String?) -> Unit)?,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
): ToolRun {
    val question = PictureTools.questionOf(arguments)
    if (question.isBlank()) return ToolRun(PictureTools.MISSING_QUESTION, error = true)
    val uri = InferenceTurnText.sessionPictureUris(tree, aiNodeId).lastOrNull()
        ?: return ToolRun(PictureTools.NO_PICTURE, error = true)
    if (model == null) return ToolRun(PictureTools.NO_VISION, error = true)
    onActiveInferenceModality?.invoke(Modality.VISION)
    return try {
        val frame = loadFrame(uri, maxImageEdgeFor(context, model), visionTokenBudgetFor(context, model))
        val described = runDescribe(
            client = client,
            model = model,
            rgba = frame,
            sessionId = tree.auditSessionId,
            parentSessionId = tree.parentSessionId,
            branchId = tree.branchId,
            onActiveInferenceModality = onActiveInferenceModality,
            onHubParkingStatus = onHubParkingStatus,
            prompt = question,
            systemPrompt = PictureTools.ASK_SYSTEM,
        )
        val text = described.text.trim()
        if (text.isBlank()) ToolRun(PictureTools.DESCRIBE_FAILED, error = true) else ToolRun(text, error = false)
    } catch (_: TimeoutCancellationException) {
        ToolRun("Asking about the picture timed out.", error = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SpokeChat", "ask_about_picture failed: ${e.message}")
        ToolRun(PictureTools.DESCRIBE_FAILED, error = true)
    } finally {
        onActiveInferenceModality?.invoke(Modality.TEXT_LLM)
    }
}
