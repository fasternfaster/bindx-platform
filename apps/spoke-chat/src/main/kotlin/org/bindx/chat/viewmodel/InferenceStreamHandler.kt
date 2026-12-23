package org.bindx.chat.viewmodel

import android.content.Context
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.LiveContextGauge
import org.bindx.chat.data.MessageNode
import org.bindx.chat.data.VocabCounts
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.tools.AndroidImageCropper
import org.bindx.chat.tools.ApiOnlyToolsPrompt
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.ChatToolTranscript
import org.bindx.chat.tools.DocumentPrompt
import org.bindx.chat.tools.DocumentStore
import org.bindx.chat.tools.OfferedTool
import org.bindx.chat.tools.PictureAvailability
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolCallGate
import org.bindx.chat.tools.ToolDiscovery
import org.bindx.chat.tools.ToolLoop
import org.bindx.chat.tools.ToolSupport
import org.bindx.chat.tools.VisionZoomSession
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.chat.ui.components.ImagePanelDetails
import org.bindx.chat.ui.components.applyApiClock
import org.bindx.chat.ui.components.applyRuntimeClock
import org.bindx.chat.ui.components.bubbleTimerMarks
import org.bindx.chat.ui.components.freezeBubbleClock
import org.bindx.chat.ui.components.shiftBubbleTimer
import org.bindx.chat.ui.components.stampThinkingDuration
import org.bindx.chat.ui.components.updateBubbleStatus
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingOnToken
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.chat.viewmodel.InferenceTurnText.buildFullContextPrompt
import org.bindx.chat.viewmodel.InferenceTurnText.contextBeforeTurn
import org.bindx.chat.viewmodel.InferenceTurnText.indexOfThinkClose
import org.bindx.chat.viewmodel.InferenceTurnText.indexOfThinkOpen
import org.bindx.chat.viewmodel.InferenceTurnText.salvageAnswerFromBuffers
import org.bindx.chat.viewmodel.InferenceTurnText.spokeContextTurnLine
import org.bindx.chat.viewmodel.InferenceTurnText.thinkCloseLen
import org.bindx.chat.viewmodel.InferenceTurnText.thinkOpenLen
import org.bindx.chat.viewmodel.InferenceTurnText.tryEarlySalvageFromThinking
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.common.stats.TurnPhases

internal class InferenceStream(
    turn: RoutedTurn,
    val conversationTree: ConversationTree,
    var prompt: String,
    val startTime: Long,
    val context: Context,
    val setGenerating: (Boolean) -> Unit,
    val onDisplayRefresh: () -> Unit,
    val onVoiceTranscriptUpdated: (String) -> Unit,
    val onVisibleTextDelta: ((String, String) -> Unit)?,
    val onThinkingActiveChanged: ((Boolean) -> Unit)?,
    val onThinkingTextDelta: ((String, String) -> Unit)? = null,
    val onInferenceCompleted: (MessageNode, String) -> Unit,
    val onInferenceFailed: ((Int, String) -> Unit)?,
    val onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
    val onContextTokens: ((Int) -> Unit)?,
    val onAudioChunk: ((ByteArray, Int) -> Unit)? = null,
    val onCompleteStats: ((InferenceStats) -> Unit)? = null,
    val executionMode: String = org.bindx.core.ExecutionMode.INTERACTIVE,
    val canvasSession: org.bindx.chat.tools.CanvasSession? = null,
    val canvasStorage: org.bindx.chat.tools.CanvasStorage? = null,
    val onCanvasUpdated: ((List<org.bindx.chat.tools.CanvasRevision>) -> Unit)? = null,
    val preservePriorThinking: Boolean = false,
) {
    /** The assistant node this stream opened on. A later ask answer continues on a new node. */
    private val openedAiNode = turn.aiNode
    var aiNode = openedAiNode

    /**
     * When the first tool call of this reply started the Working clock.
     * An ask answer starts a new reply, so that clock begins when the user answers.
     */
    var workOriginMs: Long = startTime
    val chosenTextModel = turn.chosenTextModel
    val chosenModel = turn.chosenModel
    val isImageGen = turn.isImageGen
    val descriptions = turn.descriptions
    val describePromptTokens = turn.describePromptTokens
    val describeCompletionTokens = turn.describeCompletionTokens
    val nativeFrames = turn.nativeFrames
    val videoFrames = turn.videoFrames
    val requestAudio = turn.requestAudio
    val speechInHeading = turn.speechInHeading
    val stampVisionHeading = turn.stampVisionHeading
    val visionHeadingName = turn.visionHeadingName
    val effectiveModality = turn.effectiveModality
    val cleanedPrompt = turn.cleanedPrompt
    val turnSystemPrompt = turn.turnSystemPrompt
    val imageParams = turn.imageParams
    val expectWarmMedia = turn.expectWarmMedia

    var lastErrorCode = 500
    var lastErrorMessage = ""
    var succeeded = false

    /** Request id of the latest attempt; scopes diffusion preview cache files. */
    var imageTurnRequestId: String? = null

    var inThinking = false
    val thinkingBuffer = StringBuilder()
    val textBuffer = StringBuilder()
    private var lastNodeTextSyncMs = 0L
    var pieces = 0
    var tokenCount = 0
    var contextGenerated = 0
    var sawContext = false
    lateinit var gauge: LiveContextGauge
    var finishReason: String? = null
    var lastHubRoute: String? = null
    var paramsAckNote: String? = null
    var thinkingNotified = false
    var turnThinkingExpected = false
    var gotComplete = false
    var gotError = false
    var offeredTools: List<OfferedTool> = emptyList()
    var deferredTools: List<OfferedTool> = emptyList()
    var deferredCatalogPrompt: String = ""
    val unlockedDeferredTools: MutableSet<String> = LinkedHashSet()
    var apiOnlyToolsNote: String = ""
    var maxToolRounds: Int = SpokeTools.DEFAULT_MAX_ROUNDS
    var pendingToolCallsJson: String = ""
    val visionZoomSession: VisionZoomSession? =
        if (nativeFrames.isNotEmpty() && turn.nativeFrameMetas.isNotEmpty()) {
            VisionZoomSession(
                sources = turn.nativeFrameMetas,
                cropper = AndroidImageCropper(
                    context = context,
                    maxEdge = maxImageEdgeFor(context, chosenModel),
                    visionTokenBudget = visionTokenBudgetFor(context, chosenModel),
                ),
            )
        } else {
            null
        }
    private var lastPictures: PictureAvailability = PictureAvailability()
    private var lastSkills: List<SpokeSkill> = emptyList()
    private var lastMcpTools: List<OfferedTool> = emptyList()
    private var lastPlatformTools: List<OfferedTool> = emptyList()
    private var lastMcpServers: List<McpServerConfig> = emptyList()
    private var lastMcpStates: Map<String, McpServerState> = emptyMap()

    /** The pass after the last allowed tool call. Schemas stay off, and a blank reply is filled in. */
    var answerOnly: Boolean = false
    private var answerClosed = false
    var imageGenProgressLabel: String? = null
    var lastImagePreviewMarkdown: String? = null
    var hubParking: HubParkingStatus? = null
    lateinit var request: InferenceRequest

    fun prepareAttempt(tree: ConversationTree, aiNodeId: String) {
        inThinking = false
        thinkingBuffer.clear()
        textBuffer.clear()
        lastNodeTextSyncMs = 0L
        pieces = 0
        tokenCount = 0
        contextGenerated = 0
        sawContext = false
        // The gauge holds the size the branch already had until the reply starts, then draws the engine's count.
        gauge = LiveContextGauge(contextBeforeTurn(tree, aiNodeId))
        finishReason = null
        lastHubRoute = null
        paramsAckNote = null
        thinkingNotified = false
        tree.nodes[aiNodeId]?.thinkingMs = 0L
        gotComplete = false
        gotError = false
        // A failed later round must not inherit the previous generation's success.
        succeeded = false
        pendingToolCallsJson = ""
        answerClosed = false
        // IMG-01.2.1 progressive image state (TEXT_TO_IMAGE only),
        // driven by typed Lane 1 events (DiffusionStep / PreviewFrame / ImageReady);
        // Lane 2 is empty for image turns, so there is no stream parsing or Base64 here.
        imageGenProgressLabel = null
        lastImagePreviewMarkdown = null
        hubParking = null
        if (effectiveModality == Modality.TEXT_TO_IMAGE) {
            aiNode.generatedImageUri = null
            aiNode.imageSettingsJson = null
        }
        if (aiNode.toolRounds.isNotEmpty()) {
            // This pass reads the tool result. Read starts here, not at the original send.
            val now = System.currentTimeMillis()
            aiNode.bubbleReadStartedAtMs = now
            aiNode.bubbleReadEndedAtMs = 0L
            aiNode.bubbleGenerateStartedAtMs = 0L
            aiNode.bubbleHadLoad = false
            aiNode.bubbleAnswered = true
        }
    }

    fun configureTools(
        client: BindXClient,
        pictures: PictureAvailability = PictureAvailability(),
        skills: List<SpokeSkill> = SpokeSkills.read(
            context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE),
        ),
        mcpTools: List<OfferedTool> = emptyList(),
        mcpServers: List<McpServerConfig> = emptyList(),
        mcpStates: Map<String, McpServerState> = emptyMap(),
        platformTools: List<OfferedTool> = emptyList(),
    ) {
        lastPictures = pictures
        lastSkills = skills
        lastMcpTools = mcpTools
        lastPlatformTools = platformTools
        lastMcpServers = mcpServers
        lastMcpStates = mcpStates
        val prefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        val settings = SpokeTools.read(prefs)
        maxToolRounds = settings.maxRounds
        val model = chosenModel
        val isLocalModel = model?.isCloud != true
        val masterActive = SpokeTools.isMasterActive(settings, isLocalModel)
        if (!masterActive || isImageGen || requestAudio.isNotEmpty()) {
            offeredTools = emptyList()
            deferredTools = emptyList()
            deferredCatalogPrompt = ""
        } else {
            val resident = if (model == null || model.isCloud || !ToolSupport.isGguf(model)) {
                -1
            } else {
                runCatching { client.templateSupportsTools() }.getOrDefault(-1)
            }
            val factsInPrompt = java.io.File(context.filesDir, org.bindx.chat.tools.RememberedFacts.FILE_NAME).let { file ->
                org.bindx.chat.tools.RememberedFacts(file).promptBlock() != null
            }
            val store = documentStore()
            val documentsInChat = DocumentPrompt.idsIn(conversationTree).any { store.exists(it) }
            val pagesOpenedInChat = hasSuccessfulToolInBranch(SpokeTools.OPEN_PAGE.functionName)
            val canvasActiveInChat = canvasSession?.activeContextLine() != null
            val viewedPageActive = aiNode.toolRounds.any {
                it.name == SpokeTools.VIEW_PAGE.functionName && !it.error
            }
            val skillTools = SpokeSkills.offeredTools(
                skills = skills,
                masterEnabled = masterActive && SpokeSkills.readMasterMode(prefs).isActive(isLocalModel),
                localModel = isLocalModel,
                imageModelInstalled = pictures.imageModelInstalled,
            )
            val effectivePictures = pictures.copy(
                hasDownscaledImage = visionZoomSession?.hasDownscaledImages() == true,
                hasZoomedView = visionZoomSession?.hasZoomedViews() == true,
            )
            val allTurnTools = ToolSupport.toolsForTurn(
                model,
                settings,
                resident,
                effectivePictures,
                factsInPrompt,
                documentsInChat,
                extraTools = skillTools + mcpTools + platformTools,
                pagesOpenedInChat = pagesOpenedInChat,
                canvasActiveInChat = canvasActiveInChat,
                viewedPageActive = viewedPageActive,
            )
            val partition = ToolDiscovery.partition(
                allEnabled = allTurnTools,
                discoveryEnabled = settings.deferredDiscovery.isActive(isLocalModel),
                unlockedNames = unlockedDeferredTools,
                promoteUnlockedToEager = !isLocalModel,
            )
            offeredTools = partition.eagerTools
            deferredTools = partition.deferredTools
            deferredCatalogPrompt = partition.catalogPrompt
        }
        apiOnlyToolsNote = if (!isImageGen && nativeFrames.isEmpty() && requestAudio.isEmpty()) {
            val apiOnly = ApiOnlyToolsPrompt.collect(
                settings = settings,
                mcpServers = mcpServers,
                mcpStates = mcpStates,
                localModel = isLocalModel,
            )
            val settingsSkillOffered = offeredTools.any { it.functionName == SpokeSkills.SETTINGS_FUNCTION_NAME }
            ApiOnlyToolsPrompt.buildNote(
                apiOnly = apiOnly,
                settingsSkillOffered = settingsSkillOffered,
                webGateIsApi = SpokeTools.webAccessMode(settings) == ApiScopeToggle.API,
            )
        } else {
            ""
        }
    }

    fun refreshVisionTools(client: BindXClient) {
        if (visionZoomSession == null) return
        configureTools(client, lastPictures, lastSkills, lastMcpTools, lastMcpServers, lastMcpStates, lastPlatformTools)
    }

    fun refreshTurnTools(client: BindXClient) {
        configureTools(client, lastPictures, lastSkills, lastMcpTools, lastMcpServers, lastMcpStates, lastPlatformTools)
    }

    private fun hasSuccessfulToolInBranch(functionName: String): Boolean {
        if (aiNode.toolRounds.any { it.name == functionName && !it.error }) return true
        var currId = aiNode.parentId
        while (currId != null) {
            val node = conversationTree.nodes[currId] ?: break
            if (node.toolRounds.any { it.name == functionName && !it.error }) return true
            currId = node.parentId
        }
        return false
    }

    private fun documentStore() = DocumentStore(context.filesDir)

    private fun syncBuffersToNode(syncThinking: Boolean, syncAnswer: Boolean) {
        if (syncThinking) {
            aiNode.thinkingText = thinkingBuffer.toString().ifBlank { null }
        }
        if (syncAnswer) {
            val visible = textBuffer.toString()
            aiNode.text = visible
            onVoiceTranscriptUpdated(visible)
        }
        lastNodeTextSyncMs = System.nanoTime() / 1_000_000L
    }

    /** Closes the visible turn once. A tool round leaves it open until the loop stops. */
    fun completeAnswer() {
        if (answerClosed) return
        syncBuffersToNode(syncThinking = true, syncAnswer = true)
        if (answerOnly && textBuffer.isBlank() && aiNode.toolRounds.isNotEmpty()) {
            val fallback = ToolLoop.cappedAnswer(aiNode.toolRounds)
            textBuffer.append(fallback)
            aiNode.text = fallback
            onVoiceTranscriptUpdated(fallback)
        }
        answerClosed = true
        freezeWorkClock()
        canvasSession?.let { session ->
            session.commitTurn(aiNode.id)
            val versions = session.committedVersionsInLastTurn()
            if (versions.isNotEmpty()) {
                aiNode.canvasVersions = versions
                canvasStorage?.save(session)
                onCanvasUpdated?.invoke(session.revisions())
            }
        }
        aiNode.isGenerating = false
        aiNode.liveToolName = null
        aiNode.liveToolArguments = null
        aiNode.isError = false
        setGenerating(false)
        onDisplayRefresh()
        if (nativeFrames.isNotEmpty()) {
            val toolsUsed = aiNode.toolRounds.joinToString(",") { it.name }
            val preview = textBuffer.toString().replace('\n', ' ').trim()
            Log.i("SpokeChat", "TEST_VISION_TURN_DONE rounds=${aiNode.toolRounds.size} tools=$toolsUsed answer=$preview")
        }
        onInferenceCompleted(aiNode, textBuffer.toString())
    }

    suspend fun prepareRequest(answerOnly: Boolean = false) {
        this.answerOnly = answerOnly
        val spokeChatPrefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        val modelThoughtTier = if (chosenModel?.canThink == false || chosenModel?.hubThinkingLockedOff == true) {
            null
        } else {
            chosenModel?.id?.let { id ->
                val rawTier = spokeChatPrefs.getString("thought_tier_$id", null)
                val supported = chosenModel.supportedReasoningEfforts
                if (supported.isNotEmpty() && rawTier != null && rawTier !in supported) {
                    val fallback = supported.first()
                    spokeChatPrefs.edit().putString("thought_tier_$id", fallback).apply()
                    fallback
                } else {
                    rawTier
                }
            }
        }
        turnThinkingExpected = chosenModel != null &&
            chosenModel.canThink != false &&
            !chosenModel.hubThinkingLockedOff &&
            effectiveModality != Modality.TEXT_TO_IMAGE &&
            (modelThoughtTier?.let { it != "off" } ?: chosenModel.hubThinkingEnabled)
        val mixedAudioEnabled = chosenModel?.id?.let { id ->
            org.bindx.runtime.common.ui.TtsOptionsPrefs.load(context, id).isMixedAudio
        } ?: false

        val chosenModelId = chosenModel?.id
        val voicePrompt = chosenModelId?.let { org.bindx.runtime.common.ui.TtsOptionsPrefs.load(context, it).voicePrompt }
        val parsedVoice = chosenModelId?.let { org.bindx.chat.audio.Lfm3Voices.promptFor(it, voicePrompt) } ?: voicePrompt

        val clockEnabled = org.bindx.chat.viewmodel.coordinators.PromptCoordinator.includeTime(spokeChatPrefs)
        val baseModelSystem = if (isImageGen) {
            turnSystemPrompt
        } else {
            val withFacts = org.bindx.chat.tools.RememberedFacts(
                java.io.File(context.filesDir, org.bindx.chat.tools.RememberedFacts.FILE_NAME),
            ).appendPrompt(turnSystemPrompt, includeDates = clockEnabled)
            if (clockEnabled) {
                val currentAt = aiNode.parentId?.let { conversationTree.nodes[it] }
                    ?.takeIf { it.sender == "USER" }?.timestamp ?: System.currentTimeMillis()
                val chatStartedAt = InferenceTurnText.chatStartTimestamp(conversationTree, aiNode.id)
                org.bindx.chat.tools.ClockTool.appendDateToSystem(withFacts, currentAt, chatStartedAt)
            } else {
                withFacts
            }
        }
        val hasZoomBox = offeredTools.any { it.functionName == SpokeTools.ZOOM_IMAGE.functionName }
        val hasZoomPoint = offeredTools.any { it.functionName == SpokeTools.ZOOM_POINT.functionName }
        val hasZoomTile = offeredTools.any { it.functionName == SpokeTools.ZOOM_TILE.functionName }
        val zoomHint = if (!isImageGen && visionZoomSession != null && (hasZoomBox || hasZoomPoint || hasZoomTile)) {
            visionZoomSession.overviewHint(hasZoomBox = hasZoomBox, hasZoomPoint = hasZoomPoint, hasZoomTile = hasZoomTile)
        } else {
            ""
        }
        val canvasWriteOffered = offeredTools.any { it.functionName == SpokeTools.CANVAS_WRITE.functionName }
        val canvasWriteDeferred = deferredTools.any { it.functionName == SpokeTools.CANVAS_WRITE.functionName }
        val canvasNote = if (!isImageGen && (canvasWriteOffered || canvasWriteDeferred)) {
            org.bindx.chat.tools.CanvasTools.promptNote(
                session = canvasSession,
                writeDeferred = canvasWriteDeferred && !canvasWriteOffered,
            )
        } else {
            ""
        }
        val modelSystem = listOf(
            baseModelSystem.trim(),
            if (!isImageGen) apiOnlyToolsNote.trim() else "",
            canvasNote,
            if (!isImageGen && !answerOnly) deferredCatalogPrompt else "",
        )
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        val effectiveSystemPrompt = if (isImageGen) {
            null
        } else {
            modelSystem.takeIf { it.isNotBlank() }
        }
        val userTurnPrompt = if (zoomHint.isNotBlank()) "$prompt\n$zoomHint" else prompt
        val library = documentStore()
        val contextTokens = chosenModel?.contextWindow ?: 0
        val pasteConverted = offeredTools.none { (it as? SpokeTool)?.documentReader == true }
        val messagesJson = when {
            answerOnly -> ChatToolTranscript.messagesJson(
                conversationTree,
                aiNode.id,
                userTurnPrompt,
                modelSystem,
                ToolLoop.ANSWER_ONLY_LINE,
                clockEnabled,
                library,
                contextTokens,
                pasteConverted,
                preservePriorThinking = preservePriorThinking,
            )

            offeredTools.isEmpty() -> null

            else -> ChatToolTranscript.messagesJson(
                conversationTree,
                aiNode.id,
                userTurnPrompt,
                modelSystem,
                clockEnabled = clockEnabled,
                documents = library,
                contextTokens = contextTokens,
                pasteConverted = pasteConverted,
                preservePriorThinking = preservePriorThinking,
            )
        }
        val flatPrompt = if (isImageGen) {
            cleanedPrompt
        } else if (messagesJson == null && aiNode.id == openedAiNode.id && !pasteConverted && apiOnlyToolsNote.isBlank()) {
            cleanedPrompt
        } else {
            val rebuilt = buildFullContextPrompt(
                conversationTree,
                aiNode.id,
                prompt,
                modelSystem,
                clockEnabled,
                library,
                contextTokens,
                pasteConverted,
                preservePriorThinking = preservePriorThinking,
                targetModelId = chosenModel?.id,
            )
            if (messagesJson == null && aiNode.id == openedAiNode.id && descriptions != null) {
                org.bindx.chat.engine.ConversationEngine.withPictureDescriptions(rebuilt, descriptions)
            } else {
                rebuilt
            }
        }
        val pipeMessages = messagesJson != null && TextPipeHelper.shouldUsePipe(messagesJson)

        var request = InferenceRequest(
            requestId = UUID.randomUUID().toString().also { imageTurnRequestId = it },
            sessionId = conversationTree.auditSessionId,
            parentSessionId = conversationTree.parentSessionId,
            branchId = conversationTree.branchId,
            prompt = if (pipeMessages) messagesJson!! else flatPrompt,
            systemPrompt = effectiveSystemPrompt,
            chatMessagesJson = when {
                messagesJson == null -> null
                pipeMessages -> InferenceRequest.CHAT_MESSAGES_IN_PROMPT
                else -> messagesJson
            },
            toolsJson = if (answerOnly || offeredTools.isEmpty()) {
                null
            } else {
                ChatToolTranscript.toolsJson(offeredTools)
            },
            modality = effectiveModality,
            preferredModelId = chosenModel?.id,
            allowWebApi = chosenModel?.isCloud == true,
            textParams = TextGenerationParams(
                maxTokens = if (nativeFrames.isNotEmpty()) ConversationEngine.PICTURE_TURN_MAX_TOKENS else null,
                thoughtTier = modelThoughtTier,
                mixedAudio = if (mixedAudioEnabled) true else null,
                mixedVoice = if (mixedAudioEnabled) parsedVoice else null,
            ),
            imageParams = imageParams,
            // The prompt above already carries every earlier turn of this branch, so the runtime must
            // not add the session's stored rows, which also hold discarded and regenerated turns.
            historyInPrompt = true,
            expectWarmMedia = expectWarmMedia,
            executionMode = executionMode,
        )
        val toolImageRound = if (videoFrames == null) {
            aiNode.toolRounds.lastOrNull()?.takeIf { it.attachImageToModel && it.effectiveImageUris().isNotEmpty() }
        } else {
            null
        }
        val attachOverview = nativeFrames.isNotEmpty() && aiNode.toolRounds.isEmpty() && toolImageRound == null
        if (videoFrames != null || attachOverview || toolImageRound != null || requestAudio.isNotEmpty()) {
            request = withContext(Dispatchers.IO) {
                var req = request
                if (videoFrames != null) {
                    req = FrameMemoryHelper.attachVideoFrames(req, videoFrames)
                } else if (toolImageRound != null) {
                    val maxEdge = maxImageEdgeFor(context, chosenModel)
                    val budget = visionTokenBudgetFor(context, chosenModel)
                    val frames = toolImageRound.effectiveImageUris().map { uri ->
                        org.bindx.chat.frame.ImageFrameLoader.load(
                            context,
                            android.net.Uri.parse(uri),
                            maxEdge,
                            visionTokenBudget = budget,
                        ).toFrameInput()
                    }
                    req = FrameMemoryHelper.attachFrames(req, frames)
                } else if (attachOverview) {
                    // One request carries every picture, in order. streamEvents closes the regions when
                    // the call returns, so each attempt attaches again.
                    req = FrameMemoryHelper.attachFrames(req, nativeFrames.map { it.toFrameInput() })
                }
                if (requestAudio.isNotEmpty()) {
                    // Beside the prompt and any pictures; replaces neither. Closed with the frames.
                    req = AudioMemoryHelper.attachAudio(req, requestAudio)
                }
                req
            }
        }
        this.request = request
    }

    suspend fun handle(event: InferenceEvent): Boolean {
        fun markHubGenerating() {
            aiNode.bubbleStatusLabel = null
            // Lane 2 token/partial can race ahead of Lane 1 status code 4 — deduce GENERATING from Hub stream.
            val generated = reduceHubParkingOnToken(hubParking).let { phase ->
                if (phase.modality.isBlank()) phase.copy(modality = effectiveModality) else phase
            }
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
        when (event) {
            is InferenceEvent.ModelAssigned -> Unit

            is InferenceEvent.Routing -> {
                // The runtime has answered: from here Load or Read may show, not before.
                val routed = TurnPhases.onRouted(aiNode.bubbleTimerMarks(), System.currentTimeMillis())
                aiNode.shiftBubbleTimer(routed)
                lastHubRoute = event.route
                val baseRoute = speechInHeading ?: if (stampVisionHeading && visionHeadingName != null) {
                    ConversationEngine.visionBubbleHeading(visionHeadingName)
                } else {
                    event.route
                }
                val note = paramsAckNote
                aiNode.route = if (note != null && aiNode.text.isBlank()) {
                    "$baseRoute | Hub adjusted: $note"
                } else {
                    baseRoute
                }
                onDisplayRefresh()
            }

            is InferenceEvent.ParamsAcknowledged -> {
                // AST-06.1 / IMG-01.2.3: Hub told us asked≠provided — preserve across Routing order.
                android.util.Log.i(
                    "InferenceCoordinator",
                    "PARAMS_ACK reasons=${event.ack.reasons} mode=${event.ack.systemPromptOverrideMode} msg=${event.ack.message} model=${event.ack.providedModelId}",
                )
                val note = event.ack.message.takeIf { it.isNotBlank() }
                if (note != null) {
                    paramsAckNote = note
                    if (aiNode.text.isBlank()) {
                        val base = aiNode.route?.substringBefore(" | Hub adjusted:")?.takeIf { it.isNotBlank() }
                        aiNode.route = if (base != null) "$base | Hub adjusted: $note" else "Hub adjusted: $note"
                        onDisplayRefresh()
                    }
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
                val timerChanged = aiNode.shiftBubbleTimer(marks)
                val phaseChanged = aiNode.updateBubbleStatus(event.statusCode, detail?.read)
                var toolStreamChanged = false
                if (detail != null && detail.toolName.isNotBlank()) {
                    val mergedArguments = if (aiNode.liveToolName == detail.toolName) {
                        org.bindx.chat.tools.CanvasStreamExtractor.mergePreview(
                            aiNode.liveToolArguments.orEmpty(),
                            detail.toolPreview,
                        )
                    } else {
                        detail.toolPreview
                    }
                    if (aiNode.liveToolName != detail.toolName || aiNode.liveToolArguments != mergedArguments) {
                        aiNode.liveToolName = detail.toolName
                        aiNode.liveToolArguments = mergedArguments
                        toolStreamChanged = true
                    }
                }
                if (timerChanged || phaseChanged || toolStreamChanged) onDisplayRefresh()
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
                    var thinkingDelta: String? = null
                    var notifyThinkingClosed = false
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
                                val thinkPiece = afterOpen.substring(0, closeInRest)
                                thinkingBuffer.append(thinkPiece)
                                thinkingDelta = thinkPiece
                                inThinking = false
                                if (thinkingNotified) notifyThinkingClosed = true
                                val after = afterOpen.substring(closeInRest + thinkCloseLen(afterOpen, closeInRest))
                                if (after.isNotBlank()) {
                                    textBuffer.append(after)
                                    answerDelta = (answerDelta ?: "") + after
                                }
                            } else if (afterOpen.isNotBlank()) {
                                thinkingBuffer.append(afterOpen)
                                thinkingDelta = afterOpen
                            }
                        }

                        closeIdx >= 0 -> {
                            if (inThinking && closeIdx > 0) {
                                val thinkPiece = token.substring(0, closeIdx)
                                thinkingBuffer.append(thinkPiece)
                                thinkingDelta = thinkPiece
                            }
                            inThinking = false
                            if (thinkingNotified) notifyThinkingClosed = true
                            val after = token.substring(closeIdx + thinkCloseLen(token, closeIdx))
                            if (after.isNotBlank()) {
                                textBuffer.append(after)
                                answerDelta = after
                            }
                        }

                        inThinking -> {
                            thinkingBuffer.append(token)
                            thinkingDelta = token
                            val early = InferenceTurnText.tryEarlySalvageFromThinkingTail(thinkingBuffer)
                            if (early != null) {
                                thinkingBuffer.clear()
                                thinkingBuffer.append(early.first)
                                textBuffer.append(early.second)
                                inThinking = false
                                if (thinkingNotified) notifyThinkingClosed = true
                                answerDelta = early.second
                            }
                        }

                        else -> {
                            textBuffer.append(token)
                            answerDelta = token
                        }
                    }

                    val thinkingChanged = thinkingDelta != null || notifyThinkingClosed
                    val answerChanged = answerDelta != null
                    val nowUptimeMs = System.nanoTime() / 1_000_000L
                    val mustSyncNow = notifyThinkingClosed ||
                        lastNodeTextSyncMs == 0L ||
                        (nowUptimeMs - lastNodeTextSyncMs) >= 24L ||
                        onVisibleTextDelta != null ||
                        onThinkingTextDelta != null
                    if (mustSyncNow) {
                        syncBuffersToNode(syncThinking = thinkingChanged, syncAnswer = answerChanged)
                    }
                    if (!answerDelta.isNullOrEmpty() && onVisibleTextDelta != null) {
                        onVisibleTextDelta.invoke(answerDelta, aiNode.text)
                    }
                    if (!thinkingDelta.isNullOrEmpty() && onThinkingTextDelta != null) {
                        onThinkingTextDelta.invoke(thinkingDelta, aiNode.thinkingText.orEmpty())
                    }
                    if (notifyThinkingClosed) {
                        aiNode.stampThinkingDuration()
                        onThinkingActiveChanged?.invoke(false)
                    }
                    onDisplayRefresh()
                } // end non-image Token path
            }

            is InferenceEvent.AudioChunk -> {
                onAudioChunk?.invoke(event.pcm, event.sampleRate)
            }

            is InferenceEvent.Complete -> {
                aiNode.bubbleStatusLabel = null
                if (effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri == null) {
                    // Hub finished but no readable ImageReady arrived: surface as a failure.
                    gotError = true
                    lastErrorCode = 500
                    lastErrorMessage = "Image finished but the generated file could not be read"
                    aiNode.isError = true
                    aiNode.text = "Inference Error ($lastErrorCode): $lastErrorMessage"
                    onDisplayRefresh()
                    return true
                }
                val stats = event.stats
                val toolCalls = if (isImageGen || effectiveModality == Modality.TEXT_TO_IMAGE) {
                    ""
                } else {
                    stats?.toolCallsJson.orEmpty()
                }
                if (inThinking || textBuffer.isBlank()) {
                    // A tool call is the reply. Do not turn the whole think block into preface text.
                    val salvaged = salvageAnswerFromBuffers(
                        thinkingBuffer.toString(),
                        textBuffer.toString(),
                        allowWholeBlock = toolCalls.isBlank(),
                    )
                    thinkingBuffer.clear()
                    thinkingBuffer.append(salvaged.first)
                    textBuffer.clear()
                    textBuffer.append(salvaged.second)
                    inThinking = false
                    aiNode.thinkingText = thinkingBuffer.toString().ifBlank { null }
                    aiNode.text = textBuffer.toString()
                    onVoiceTranscriptUpdated(aiNode.text)
                } else {
                    syncBuffersToNode(syncThinking = true, syncAnswer = true)
                }
                val nowMs = System.currentTimeMillis()
                val wallMs = (nowMs - startTime).coerceAtLeast(1)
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
                val apiTimed = effectiveModality != Modality.TEXT_TO_IMAGE && stats?.apiTimings == true
                aiNode.completionTokens = when {
                    apiTimed -> stats?.completionTokens ?: 0
                    enginePublished -> tokenCount
                    pieces > 0 -> pieces
                    else -> stats?.completionTokens ?: event.completionTokens
                }
                // The running line stays Spoke's estimate. On complete, a text
                // turn copies the runtime Load, Gen, and tok/s. A Web API server
                // that published timings replaces that estimate with its read,
                // its generation, and time to first token labeled TTFT.
                // Image turns keep the worker clocks; their card is one duration, not Load/Gen.
                val finalMarks = aiNode.bubbleTimerMarks()
                aiNode.apiTimings = false
                val timedStats = stats?.takeIf { apiTimed }
                val appliedApiClock = timedStats != null && aiNode.applyApiClock(
                    ttftMs = timedStats.ttftMs,
                    generationMs = timedStats.generationMs,
                    completionTokens = aiNode.completionTokens,
                )
                val appliedRuntimeClock = !appliedApiClock &&
                    effectiveModality != Modality.TEXT_TO_IMAGE &&
                    stats != null &&
                    aiNode.applyRuntimeClock(
                        // The Load the clock showed, so the pill matches what was on screen.
                        if (finalMarks.hadLoad) TurnPhases.measuredLoadMs(finalMarks) else stats.loadMs,
                        stats.durationMs,
                        stats.ttftMs,
                        aiNode.completionTokens,
                    )
                val frozeLiveClock = !appliedApiClock && !appliedRuntimeClock &&
                    effectiveModality != Modality.TEXT_TO_IMAGE &&
                    aiNode.freezeBubbleClock(nowMs, tokenCount)
                var fallbackGenMs = 0L
                if (!appliedApiClock && !appliedRuntimeClock && !frozeLiveClock) {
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
                aiNode.promptTokens = when {
                    apiTimed -> stats?.promptTokens ?: 0

                    enginePublished -> VocabCounts.promptTokens(
                        enginePublished = true,
                        vocabulary = stats?.promptTokens ?: event.promptTokens,
                        textLength = prompt.length,
                    )

                    effectiveModality == Modality.TEXT_TO_IMAGE -> 0

                    else -> (stats?.promptTokens ?: event.promptTokens).takeIf { it > 0 }
                        ?: VocabCounts.promptTokens(false, 0, prompt.length)
                }
                aiNode.prefillMs = when {
                    apiTimed -> stats?.prefillMs ?: 0L
                    !enginePublished -> 0L
                    TurnPhases.readStopped(finalMarks) -> TurnPhases.measuredReadMs(finalMarks)
                    else -> stats?.prefillMs ?: 0L
                }
                if (enginePublished || apiTimed) {
                    if (aiNode.toolRounds.isEmpty()) {
                        // Later rounds read the tool result. That Read stays on the assistant pass.
                        val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                        if (parent != null && parent.sender == "USER") {
                            parent.promptTokens = aiNode.promptTokens
                            parent.prefillMs = aiNode.prefillMs
                        }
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
                stats?.let { onCompleteStats?.invoke(it) }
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
                if (!appliedApiClock && !appliedRuntimeClock && !frozeLiveClock && aiNode.completionTokens > 0 && fallbackGenMs > 0L) {
                    aiNode.tokensPerSec = (aiNode.completionTokens * 1000f) / fallbackGenMs
                }
                if (describePromptTokens > 0 || describeCompletionTokens > 0) {
                    // The describe passes ran before this request; the turn's totals include them.
                    // The rate above stays the answer pass alone.
                    aiNode.promptTokens += describePromptTokens
                    aiNode.completionTokens += describeCompletionTokens
                    if (aiNode.toolRounds.isEmpty()) {
                        val parent = aiNode.parentId?.let { conversationTree.nodes[it] }
                        if (parent != null && parent.sender == "USER") {
                            parent.promptTokens = aiNode.promptTokens
                        }
                    }
                }
                aiNode.route = speechInHeading ?: if (stampVisionHeading && visionHeadingName != null) {
                    ConversationEngine.visionBubbleHeading(visionHeadingName)
                } else {
                    aiNode.route?.trim()?.ifBlank { null }
                }
                val modelProducedThinking = ThinkingWarningGuard.hasThinking(aiNode)
                if (descriptions != null && aiNode.toolRounds.isEmpty()) {
                    val modelThinking = aiNode.thinkingText?.trim().orEmpty()
                    aiNode.thinkingText = if (modelThinking.isEmpty() || modelThinking == descriptions) {
                        descriptions
                    } else {
                        "$descriptions\n\n$modelThinking"
                    }
                }
                if (!aiNode.thinkingText.isNullOrBlank()) {
                    aiNode.stampThinkingDuration(nowMs)
                }
                if (!gotError && aiNode.text.isNotBlank()) {
                    val spokeChatPrefs = context.getSharedPreferences(ThinkingWarningGuard.PREFS_NAME, Context.MODE_PRIVATE)
                    if (modelProducedThinking) {
                        ThinkingWarningGuard.markModelHasThought(spokeChatPrefs, chosenModel?.id)
                    }
                    aiNode.thinkingExpected = turnThinkingExpected
                    val parentUser = aiNode.parentId?.let { conversationTree.nodes[it] }?.takeIf { it.sender == "USER" }
                    val hasTurnAttachments = (parentUser?.attachments?.isNotEmpty() == true) || requestAudio != null
                    aiNode.thinkingExpectedButEmpty = ThinkingWarningGuard.shouldWarnOnBranch(
                        tree = conversationTree,
                        aiNode = aiNode,
                        currentPrompt = cleanedPrompt,
                        currentHasAttachments = hasTurnAttachments,
                        turnThinkingExpected = turnThinkingExpected,
                        modelHasEverThought = ThinkingWarningGuard.hasModelEverThought(spokeChatPrefs, chosenModel?.id),
                        warningDismissed = ThinkingWarningGuard.isWarningDismissed(spokeChatPrefs, chosenModel?.id),
                    )
                }

                pendingToolCallsJson = toolCalls
                gotComplete = true
                if (toolCalls.isBlank()) {
                    completeAnswer()
                } else {
                    onDisplayRefresh()
                }
            }

            is InferenceEvent.Error -> {
                aiNode.bubbleStatusLabel = null
                gotError = true
                lastErrorCode = event.code
                lastErrorMessage = event.message
                if (event.code == 400 && chosenModel != null) {
                    val supported = org.bindx.runtime.common.ReasoningEffortSupport
                        .parseSupportedLevelsFromError(event.message)
                    if (!supported.isNullOrEmpty()) {
                        val spokeChatPrefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
                        spokeChatPrefs.edit().putString("thought_tier_${chosenModel.id}", supported.first()).apply()
                    }
                }
                if (event.code == BindXError.ERROR_CANCELLED) {
                    // User stop. Keep the partial answer and the thinking text.
                    syncBuffersToNode(syncThinking = true, syncAnswer = false)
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
        return false
    }
}

internal fun <T> Flow<T>.timeoutAfterIdle(idleTimeoutMs: Long): Flow<T> = flow {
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
