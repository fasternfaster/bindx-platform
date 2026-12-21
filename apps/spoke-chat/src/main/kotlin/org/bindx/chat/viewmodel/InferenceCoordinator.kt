package org.bindx.chat.viewmodel

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.time.ZonedDateTime
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.bindx.chat.data.ChatSessionManager
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.sandbox.IsolatedCodeSandbox
import org.bindx.chat.tools.AndroidAllChatsSource
import org.bindx.chat.tools.AndroidClipboard
import org.bindx.chat.tools.AndroidLocation
import org.bindx.chat.tools.AndroidPhoneDataProviders
import org.bindx.chat.tools.ApprovalChoice
import org.bindx.chat.tools.ApprovalPolicy
import org.bindx.chat.tools.ApprovalPrompt
import org.bindx.chat.tools.AskUser
import org.bindx.chat.tools.AskUserPlan
import org.bindx.chat.tools.AskUserPrompt
import org.bindx.chat.tools.CallSignature
import org.bindx.chat.tools.ChatDocuments
import org.bindx.chat.tools.ChatSearch
import org.bindx.chat.tools.ChatToolTrust
import org.bindx.chat.tools.DocumentPrompt
import org.bindx.chat.tools.DocumentStore
import org.bindx.chat.tools.ImagePromptSkill
import org.bindx.chat.tools.PageCache
import org.bindx.chat.tools.ParsedToolCall
import org.bindx.chat.tools.PictureTools
import org.bindx.chat.tools.PlatformToolManager
import org.bindx.chat.tools.PrefsSpokeSettingsPort
import org.bindx.chat.tools.RememberedFacts
import org.bindx.chat.tools.ResultCaps
import org.bindx.chat.tools.SafWorkspace
import org.bindx.chat.tools.SettingsSkill
import org.bindx.chat.tools.SkillKind
import org.bindx.chat.tools.SpokeSettingsPort
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeToolRunner
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolApproval
import org.bindx.chat.tools.ToolAudit
import org.bindx.chat.tools.ToolCallGate
import org.bindx.chat.tools.ToolDiscovery
import org.bindx.chat.tools.ToolLoop
import org.bindx.chat.tools.ToolLoopDecision
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRun
import org.bindx.chat.tools.ToolTurnContext
import org.bindx.chat.tools.TurnSecurityState
import org.bindx.chat.tools.WebChallengePrompt
import org.bindx.chat.tools.WebChallengeResult
import org.bindx.chat.tools.WebSearchCache
import org.bindx.chat.tools.WebTools
import org.bindx.chat.tools.WebViewHop
import org.bindx.chat.tools.WebViewPageViewer
import org.bindx.chat.tools.WorkspaceEntry
import org.bindx.chat.tools.WorkspacePlan
import org.bindx.chat.tools.WorkspaceProposal
import org.bindx.chat.tools.WorkspaceTools
import org.bindx.chat.tools.mcp.McpManager
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.beginBubbleLoad
import org.bindx.chat.ui.components.pauseGenerationClock
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.viewmodel.InferenceTurnText.buildFullContextPrompt
import org.bindx.chat.viewmodel.coordinators.PromptCoordinator
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.client.InferenceEvent
import org.bindx.core.BindXError
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality

open class InferenceCoordinator(internal val context: Context) {

    var activeJob: Job? = null
        private set

    /** The chat screen completes this when the user allows or denies a blocked call. */
    internal var confirmAction: suspend (ApprovalPrompt) -> ApprovalChoice = { ApprovalChoice.Deny("") }
    internal var onAlwaysApproveTool: (String) -> Unit = {}

    /** Paths and hosts the user trusted for the open chat. The view model clears this on a chat switch. */
    internal var sessionTrust: ChatToolTrust = ChatToolTrust()

    /** Composer draft image-generation parameter overrides (`IMG-02.4`). */
    internal var draftImageParams: ImageGenerationParams? = null

    /** Resident session image memory (`VIS-04`) for avoiding redundant frame re-uploads on follow-ups. */
    internal var warmVisionState: WarmVisionState? = null

    private val webSearchCache = WebSearchCache()

    /** The chat screen completes this with the chosen label, or null when the user declines. */
    internal var askUser: suspend (AskUserPrompt) -> String? = { null }

    /** Clears the ask card after the choice is on the thread. The card stays up until then. */
    internal var onAskSettled: () -> Unit = {}

    /** Pauses the tool loop so the user can solve a CAPTCHA or bot check in an interactive WebView. */
    internal var challengeTakeover: (suspend (WebChallengePrompt) -> WebChallengeResult)? = null

    /** Port for reading and writing Spoke Chat settings via [SkillKind.SETTINGS]. */
    internal var settingsPort: SpokeSettingsPort? = null

    /** Manager for configured MCP server connections and tools (`SPOKE-17`). */
    internal var mcpManager: McpManager? = null

    /** Manager for platform-brokered tools exposed by BindX Manager (e.g. BYOK search). */
    internal var platformToolManager: PlatformToolManager? = null

    /** The assistant node voice should follow. An ask answer moves this to the next reply. */
    internal var replyNodeId: String? = null

    /** True while the ask card is up, so ending that turn does not start a model preload. */
    internal var awaitingUser: Boolean by mutableStateOf(false)

    /** Opt-in `FINISH_IN_BACKGROUND` (`BACKGROUND_BATCH`) lifecycle mode (`SPOKE-27`, `RT-01.4`). */
    internal var finishInBackground: Boolean = false

    /** Policy for retaining prior turns' thinking on follow-up turns (`ENG-01.3.6`). */
    internal var preservePriorThinkingMode: org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode =
        org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode.AUTO

    /** Auto-generate a short session title on the opening message (`SPOKE-01.11`). */
    internal var autoNameChats: Boolean = true

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
    }

    /**
     * One turn [cancelActiveJob] can stop. A later turn replaces the job, and this
     * turn's cleanup must not clear that later turn.
     */
    fun launchTurn(scope: CoroutineScope, block: suspend () -> Unit) {
        cancelActiveJob()
        activeJob = scope.launch {
            val job = coroutineContext[Job]
            try {
                block()
            } finally {
                if (activeJob === job) activeJob = null
            }
        }
    }

    /** Open so a unit test can script the stream. Production calls [BindXClient.streamEvents]. */
    internal open fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> = client.streamEvents(request)

    /**
     * One Inspector row for a tool that already finished. Capture-off skips the insert in the daemon.
     * Open so a unit test can record the row without a binder call.
     */
    internal open fun recordToolAudit(
        client: BindXClient,
        sessionId: String?,
        parentSessionId: String?,
        branchId: String?,
        name: String,
        arguments: String,
        outcome: ToolRun,
        durationMs: Long,
        timestampMs: Long,
    ) {
        val row = ToolAudit.row(name, arguments, outcome, durationMs)
        try {
            client.recordSpokeAudit(
                prompt = row.prompt,
                responseText = row.responseText,
                modality = Modality.TEXT_LLM,
                sessionId = sessionId,
                routeUsed = row.routeUsed,
                durationMs = row.durationMs,
                timestampMs = timestampMs,
                parentSessionId = parentSessionId,
                branchId = branchId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SpokeChat", "tool audit failed: ${e.message}")
        }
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
        onThinkingTextDelta: ((delta: String, accumulated: String) -> Unit)? = null,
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
        /** Live interleaved audio chunk from mixed audio inference (Option A). */
        onAudioChunk: ((ByteArray, Int) -> Unit)? = null,
        /** Emits terminal turn stats including active loaded context window & grow notice flag. */
        onCompleteStats: ((org.bindx.core.InferenceStats) -> Unit)? = null,
        /** Provisional title set for a brand-new chat; non-null triggers one-shot auto-naming (`SPOKE-01.11`). */
        autoNameProvisionalTitle: String? = null,
        /** Called when auto-naming replaces the provisional session title. */
        onSessionTitleUpdated: (() -> Unit)? = null,
    ) {
        val startTime = System.currentTimeMillis()
        replyNodeId = aiNodeId
        val spokePrefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        val clockEnabled = PromptCoordinator.includeTime(spokePrefs)
        val systemForModel = RememberedFacts(File(context.filesDir, RememberedFacts.FILE_NAME))
            .appendPrompt(customSystemPrompt, includeDates = clockEnabled)
        val resolvedTextModel = TextModelPick.resolve(availableModels, currentModelName)
        val contextTokens = resolvedTextModel?.contextWindow ?: 0
        val isTextModelLocal = resolvedTextModel?.isCloud != true
        val documentStore = DocumentStore(context.filesDir)
        val pageCache = PageCache(context.filesDir)
        val canvasStorage = org.bindx.chat.tools.CanvasStorage(File(context.filesDir, "canvases"))
        val canvasSession = canvasStorage.sessionFor(conversationTree.sessionId).also {
            it.beginTurn(conversationTree.ancestorNodeIds(aiNodeId))
        }
        val toolSettings = SpokeTools.read(spokePrefs)
        val turnSkills = SpokeSkills.read(spokePrefs)
        val skillsMasterMode = SpokeSkills.readMasterMode(spokePrefs)
        val effectivePrompt = buildFullContextPrompt(
            conversationTree,
            aiNodeId,
            prompt,
            systemForModel,
            clockEnabled,
            documentStore,
            contextTokens,
            pasteConverted = !SpokeTools.isMasterActive(toolSettings, isTextModelLocal) ||
                !SpokeTools.isDocumentsActive(toolSettings, isTextModelLocal),
            preservePriorThinking = preservePriorThinkingMode.isEnabledFor(isCloudModel = !isTextModelLocal),
            targetModelId = resolvedTextModel?.id,
        )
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
            yield()
            val aiNode = conversationTree.nodes[aiNodeId] ?: return@launch
            if (autoNameChats && autoNameProvisionalTitle != null) {
                runAutoNameSession(
                    client = client,
                    conversationTree = conversationTree,
                    aiNodeId = aiNodeId,
                    currentModelName = currentModelName,
                    availableModels = availableModels,
                    selectedVisionModelId = selectedVisionModelId,
                    provisionalTitle = autoNameProvisionalTitle,
                    onHubParkingStatus = onHubParkingStatus,
                    onSessionTitleUpdated = { onSessionTitleUpdated?.invoke() },
                )
            }
            var forceFullVisionFrames = false
            while (true) {
                val turn = routeInferenceTurn(
                    aiNode = aiNode,
                    conversationTree = conversationTree,
                    aiNodeId = aiNodeId,
                    client = client,
                    prompt = prompt,
                    effectivePrompt = effectivePrompt,
                    currentModelName = currentModelName,
                    availableModels = availableModels,
                    customSystemPrompt = customSystemPrompt,
                    selectedImageGenModelId = selectedImageGenModelId,
                    visionLinked = visionLinked,
                    selectedVisionModelId = selectedVisionModelId,
                    requestedModality = requestedModality,
                    onDisplayRefresh = onDisplayRefresh,
                    onInferenceFailed = onInferenceFailed,
                    onActiveInferenceModality = onActiveInferenceModality,
                    onHubParkingStatus = onHubParkingStatus,
                    setGenerating = ::setGenerating,
                    draftImageParams = draftImageParams,
                    warmVisionState = warmVisionState,
                    forceFullVisionFrames = forceFullVisionFrames,
                ) ?: return@launch
                val stream = InferenceStream(
                    turn = turn,
                    conversationTree = conversationTree,
                    prompt = prompt,
                    startTime = startTime,
                    context = context,
                    setGenerating = ::setGenerating,
                    onDisplayRefresh = onDisplayRefresh,
                    onVoiceTranscriptUpdated = onVoiceTranscriptUpdated,
                    onVisibleTextDelta = onVisibleTextDelta,
                    onThinkingActiveChanged = onThinkingActiveChanged,
                    onThinkingTextDelta = onThinkingTextDelta,
                    onInferenceCompleted = onInferenceCompleted,
                    onInferenceFailed = onInferenceFailed,
                    onHubParkingStatus = onHubParkingStatus,
                    onContextTokens = onContextTokens,
                    onAudioChunk = onAudioChunk,
                    onCompleteStats = onCompleteStats,
                    executionMode = org.bindx.chat.notifications.resolveExecutionMode(finishInBackground),
                    canvasSession = canvasSession,
                    canvasStorage = canvasStorage,
                    preservePriorThinking = preservePriorThinkingMode.isEnabledFor(
                        isCloudModel = turn.chosenModel?.isCloud == true,
                    ),
                )
                val turnIsLocal = turn.chosenModel?.isCloud != true
                val turnMasterActive = SpokeTools.isMasterActive(toolSettings, turnIsLocal)
                val turnWebAccessActive = SpokeTools.isWebAccessActive(toolSettings, turnIsLocal)
                val mcpTools = mcpManager?.offeredTools(
                    masterEnabled = turnMasterActive,
                    webAccess = turnWebAccessActive,
                    localModel = turnIsLocal,
                ).orEmpty()
                val platformTools = platformToolManager?.offeredTools(
                    masterEnabled = turnMasterActive,
                    webAccess = turnWebAccessActive,
                    localModel = turnIsLocal,
                ).orEmpty()
                stream.configureTools(
                    client,
                    PictureTools.availability(availableModels, turn.chosenTextModel, selectedVisionModelId, selectedImageGenModelId),
                    turnSkills,
                    mcpTools,
                    mcpManager?.servers().orEmpty(),
                    mcpManager?.states().orEmpty(),
                    platformTools,
                )
                val pageViewer = WebViewPageViewer(context)
                var retryColdMedia = false
                try {
                    var executed = 0
                    var discoveryCalls = 0
                    var answerOnly = false
                    var security = TurnSecurityState()
                    while (true) {
                        // A later tool round is not retried. A retry would run the same call again.
                        val maxAttempts = if (executed > 0 || stream.effectiveModality == Modality.TEXT_TO_IMAGE) {
                            1
                        } else {
                            LlmRetryPolicy.MAX_ATTEMPTS
                        }
                        for (attempt in 1..maxAttempts) {
                            if (attempt > 1) {
                                val retryIndex = attempt - 1
                                val msg = LlmRetryPolicy.retryMessage(retryIndex)
                                onInferenceRetrying?.invoke(retryIndex, LlmRetryPolicy.MAX_RETRIES, msg)
                                stream.aiNode.isError = false
                                stream.aiNode.isGenerating = true
                                stream.aiNode.text = msg
                                stream.aiNode.thinkingText = stream.descriptions
                                stream.aiNode.beginBubbleLoad(System.currentTimeMillis())
                                onVoiceTranscriptUpdated(msg)
                                onDisplayRefresh()
                                setGenerating(true)
                                delay(LlmRetryPolicy.delayMsBeforeRetry(retryIndex))
                            }
                            stream.prepareAttempt(conversationTree, stream.aiNode.id)
                            stream.prepareRequest(answerOnly)
                            val idleTimeoutMs = SpokeTurnWatch.idleTimeoutMs(stream.effectiveModality)
                            try {
                                openStream(client, stream.request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
                                    if (stream.handle(event)) return@collect
                                }
                            } catch (_: TimeoutCancellationException) {
                                stream.onIdleTimeout(idleTimeoutMs)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: BindXException) {
                                stream.recordBindXException(e)
                            } catch (e: Exception) {
                                stream.recordStreamException(e)
                            }
                            if (stream.gotComplete) {
                                stream.succeeded = true
                                break
                            }
                            if (executed == 0 && stream.gotError &&
                                LlmRetryPolicy.shouldRetry(attempt, stream.lastErrorCode, stream.effectiveModality)
                            ) {
                                continue
                            }
                            break
                        }
                        if (!stream.succeeded) break
                        when (val decision = ToolLoop.decide(stream.pendingToolCallsJson, executed, stream.maxToolRounds)) {
                            ToolLoopDecision.Answer, ToolLoopDecision.Cap -> break

                            is ToolLoopDecision.Run -> {
                            if (!isActive) throw CancellationException()
                            // This pass's reasoning and Gen clock belong on the tool row.
                            // The next pass must not overwrite them, and the tool's wall time is not Gen.
                            val thinking = stream.aiNode.thinkingText?.takeIf { it.isNotBlank() }
                                ?: stream.thinkingBuffer.toString()
                            val roundGenMs = (stream.aiNode.latencyMs - stream.aiNode.loadDurationMs).coerceAtLeast(0L)
                            val roundLoadMs = stream.aiNode.loadDurationMs
                            val roundApiTimings = stream.aiNode.apiTimings
                            val roundTps = stream.aiNode.tokensPerSec
                            val roundCompletion = stream.aiNode.completionTokens
                            val roundPrefillMs = stream.aiNode.prefillMs
                            val roundPromptTokens = stream.aiNode.promptTokens
                            if (stream.aiNode.workStartedAtMs == 0L) {
                                stream.aiNode.workStartedAtMs = stream.workOriginMs
                            }
                            stream.aiNode.pauseGenerationClock()
                            stream.onDisplayRefresh()
                            if (decision.calls.size > 1) {
                                val batchId = "batch-$executed"
                                val batchStartedAt = System.currentTimeMillis()
                                val hasInteractiveCall = decision.calls.any { c ->
                                    c.name == SpokeTools.ASK_USER.functionName ||
                                        c.name == SpokeTools.GENERATE_IMAGE.functionName ||
                                        c.name == SpokeTools.ASK_PICTURE.functionName ||
                                        ToolApproval.phoneDataPrompt(c.name, c.arguments) != null
                                }
                                if (thinking.isNotBlank() && stream.aiNode.thinkingMs == 0L && roundGenMs > 0L) {
                                    stream.aiNode.thinkingMs = roundGenMs
                                }
                                val currentSettings = SpokeTools.read(spokePrefs)
                                val currentMcpServers = mcpManager?.servers().orEmpty()
                                val currentMcpStates = mcpManager?.states().orEmpty()
                                for (c in decision.calls) {
                                    val gate = ToolCallGate.check(
                                        callName = c.name,
                                        offeredTools = stream.offeredTools,
                                        settings = currentSettings,
                                        mcpServers = currentMcpServers,
                                        mcpStates = currentMcpStates,
                                        localModel = turnIsLocal,
                                        deferredTools = stream.deferredTools,
                                        unlockedDeferredNames = stream.unlockedDeferredTools,
                                        argumentsJson = c.arguments,
                                    )
                                    if (gate == null && (
                                            SpokeTools.leavesPhone(c.name) ||
                                                stream.offeredTools.any { it.functionName == c.name && it.leavesPhone } ||
                                                stream.deferredTools.any { it.functionName == c.name && it.leavesPhone }
                                            )
                                    ) {
                                        stream.aiNode.usedWeb = true
                                    }
                                }
                                stream.aiNode.liveToolName = decision.calls.joinToString(", ") { it.name }
                                stream.aiNode.liveToolArguments = ""
                                stream.onDisplayRefresh()

                                suspend fun executeBatchCall(call: ParsedToolCall): ToolRun {
                                    val gate = synchronized(stream.unlockedDeferredTools) {
                                        ToolCallGate.check(
                                            callName = call.name,
                                            offeredTools = stream.offeredTools,
                                            settings = currentSettings,
                                            mcpServers = currentMcpServers,
                                            mcpStates = currentMcpStates,
                                            localModel = turnIsLocal,
                                            deferredTools = stream.deferredTools,
                                            unlockedDeferredNames = stream.unlockedDeferredTools,
                                            argumentsJson = call.arguments,
                                        )
                                    }
                                    if (gate != null) return gate
                                    if (call.name == ToolDiscovery.LOAD_TOOLS_FUNCTION_NAME) {
                                        return synchronized(stream.unlockedDeferredTools) {
                                            if (discoveryCalls >= ToolDiscovery.MAX_DISCOVERY_ROUNDS) {
                                                ToolRun(
                                                    "Error: Discovery limit reached (${ToolDiscovery.MAX_DISCOVERY_ROUNDS} calls). Call one of the loaded tools or answer directly.",
                                                    error = true,
                                                )
                                            } else {
                                                discoveryCalls++
                                                ToolDiscovery.executeLoadTools(
                                                    argumentsJson = call.arguments,
                                                    deferredTools = stream.deferredTools,
                                                    unlockedOut = stream.unlockedDeferredTools,
                                                )
                                            }
                                        }
                                    }
                                    return try {
                                        runApproved(call.name, call.arguments, security) { name, arguments ->
                                            val matchedSkill = if (
                                                turnMasterActive &&
                                                skillsMasterMode.isActive(turnIsLocal) &&
                                                SpokeTools.byFunction(name) == null
                                            ) {
                                                SpokeSkills.findEnabledSkill(name, turnSkills, localModel = turnIsLocal)
                                            } else {
                                                null
                                            }
                                            val activeMcp = if (matchedSkill == null && turnMasterActive) {
                                                mcpManager?.takeIf { it.isMcpTool(name) }
                                            } else {
                                                null
                                            }
                                            val activePlatform = if (matchedSkill == null && activeMcp == null && turnMasterActive) {
                                                platformToolManager?.takeIf { it.isPlatformTool(name) }
                                            } else {
                                                null
                                            }
                                            when {
                                                matchedSkill?.kind == SkillKind.IMAGE_PROMPT -> ImagePromptSkill.run(
                                                    model = PictureTools.imageModel(availableModels, selectedImageGenModelId),
                                                    contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                )
                                                matchedSkill?.kind == SkillKind.SETTINGS -> {
                                                    val port = settingsPort ?: PrefsSpokeSettingsPort(spokePrefs)
                                                    val outcome = SettingsSkill.run(
                                                        arguments = arguments,
                                                        port = port,
                                                        contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                    )
                                                    mcpManager?.onWebAccessChanged(SpokeTools.read(spokePrefs).webAccess)
                                                    outcome
                                                }
                                                activeMcp != null -> {
                                                    val liveSettings = SpokeTools.read(spokePrefs)
                                                    if (!SpokeTools.isMasterActive(liveSettings, turnIsLocal)) {
                                                        ToolRun("Tools are turned off.", error = true)
                                                    } else {
                                                        val (leavesPhone, mcpRun) = activeMcp.callTool(
                                                            functionName = name,
                                                            argumentsJson = arguments,
                                                            webAccess = SpokeTools.isWebAccessActive(liveSettings, turnIsLocal),
                                                            contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                            localModel = turnIsLocal,
                                                        )
                                                        if (leavesPhone && !stream.aiNode.usedWeb) stream.aiNode.usedWeb = true
                                                        mcpRun
                                                    }
                                                }
                                                activePlatform != null -> {
                                                    val liveSettings = SpokeTools.read(spokePrefs)
                                                    if (!SpokeTools.isMasterActive(liveSettings, turnIsLocal)) {
                                                        ToolRun("Tools are turned off.", error = true)
                                                    } else {
                                                        val (leavesPhone, platformRun) = activePlatform.callTool(
                                                            client = client,
                                                            functionName = name,
                                                            argumentsJson = arguments,
                                                            webAccess = SpokeTools.isWebAccessActive(liveSettings, turnIsLocal),
                                                        )
                                                        if (leavesPhone && !stream.aiNode.usedWeb) stream.aiNode.usedWeb = true
                                                        platformRun
                                                    }
                                                }
                                                else -> withContext(Dispatchers.IO) {
                                                    val skillOutcome = if (matchedSkill != null) {
                                                        SpokeSkills.runSkill(
                                                            name = name,
                                                            arguments = arguments,
                                                            skills = turnSkills,
                                                            contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                            localModel = turnIsLocal,
                                                        )
                                                    } else {
                                                        null
                                                    }
                                                    skillOutcome ?: SpokeToolRunner.run(
                                                        name,
                                                        arguments,
                                                        ToolTurnContext(
                                                            turns = ChatSearch.earlierTurns(conversationTree, stream.aiNode.id),
                                                            facts = RememberedFacts(File(context.filesDir, RememberedFacts.FILE_NAME)),
                                                            webFallback = WebViewHop(context),
                                                            cancelled = { !isActive },
                                                            workspace = openWorkspace(),
                                                            sandbox = IsolatedCodeSandbox(context),
                                                            contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                            documents = ChatDocuments(
                                                                DocumentPrompt.idsIn(conversationTree),
                                                                documentStore,
                                                                DocumentPrompt.namesByIdIn(conversationTree),
                                                            ),
                                                            pages = pageCache,
                                                            chatId = conversationTree.sessionId,
                                                            clipboard = AndroidClipboard(context),
                                                            location = AndroidLocation(context),
                                                            pageViewer = pageViewer,
                                                            visionZoom = stream.visionZoomSession,
                                                            webSearchConfig = toolSettings.webSearchConfig(),
                                                            webSearchCache = webSearchCache,
                                                            allChats = runCatching { AndroidAllChatsSource(ChatSessionManager(context)) }.getOrNull(),
                                                            phoneData = runCatching { AndroidPhoneDataProviders.create(context) }.getOrNull(),
                                                            canvas = canvasSession,
                                                            canvasSmokeCheck = buildCanvasSmokeChecker(security, stream.aiNode),
                                                            activeMessageId = stream.aiNode.id,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        val detail = e.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                                        ToolRun("Error: ${detail.ifBlank { "The tool failed." }}", error = true)
                                    }
                                }

                                val outcomes = try {
                                    if (hasInteractiveCall) {
                                        decision.calls.map { call -> executeBatchCall(call) }
                                    } else {
                                        coroutineScope {
                                            decision.calls.map { call -> async(Dispatchers.IO) { executeBatchCall(call) } }.awaitAll()
                                        }
                                    }
                                } finally {
                                    stream.aiNode.liveToolName = null
                                    stream.aiNode.liveToolArguments = null
                                }
                                val batchDurationMs = System.currentTimeMillis() - batchStartedAt
                                if (!isActive) throw CancellationException()
                                val preface = stream.textBuffer.toString().trim()
                                stream.textBuffer.clear()
                                stream.thinkingBuffer.clear()
                                stream.aiNode.text = ""
                                stream.aiNode.thinkingText = null
                                stream.aiNode.thinkingMs = 0L
                                stream.onVoiceTranscriptUpdated("")
                                val newRounds = decision.calls.mapIndexed { idx, call ->
                                    val outcome = outcomes[idx]
                                    val shown = outcome.forModel()
                                    val candidateId = call.id
                                    val roundId = if (
                                        candidateId.isBlank() ||
                                        stream.aiNode.toolRounds.any { it.id == candidateId }
                                    ) {
                                        "call-${executed + idx}"
                                    } else {
                                        candidateId
                                    }
                                    ToolRound(
                                        id = roundId,
                                        name = call.name,
                                        arguments = call.arguments,
                                        result = shown.text,
                                        error = shown.error,
                                        preface = if (idx == 0) preface else "",
                                        thinking = if (idx == 0) thinking else "",
                                        genMs = if (idx == 0) roundGenMs else 0L,
                                        tokensPerSec = if (idx == 0) roundTps else 0f,
                                        completionTokens = if (idx == 0) roundCompletion else 0,
                                        prefillMs = if (idx == 0) roundPrefillMs else 0L,
                                        promptTokens = if (idx == 0) roundPromptTokens else 0,
                                        loadMs = if (idx == 0) roundLoadMs else 0L,
                                        apiTimings = if (idx == 0) roundApiTimings else false,
                                        imageUri = outcome.imageUri,
                                        imageUris = outcome.effectiveImageUris(),
                                        attachImageToModel = outcome.attachImageToModel,
                                        memoryUndo = outcome.memoryUndo,
                                        debugImageUri = outcome.debugImageUri,
                                        thoughtSignature = call.thoughtSignature,
                                        batchId = batchId,
                                        toolDurationMs = if (idx == 0) batchDurationMs else 0L,
                                    )
                                }
                                stream.aiNode.toolRounds = stream.aiNode.toolRounds + newRounds
                                withContext(Dispatchers.IO) {
                                    newRounds.forEach { r ->
                                        recordToolAudit(
                                            client = client,
                                            sessionId = conversationTree.auditSessionId,
                                            parentSessionId = conversationTree.parentSessionId,
                                            branchId = conversationTree.branchId,
                                            name = r.name,
                                            arguments = r.arguments,
                                            outcome = ToolRun(r.result, r.error),
                                            durationMs = batchDurationMs,
                                            timestampMs = batchStartedAt,
                                        )
                                    }
                                }
                                stream.onDisplayRefresh()
                                stream.refreshTurnTools(client)
                                executed += decision.calls.count { it.name != ToolDiscovery.LOAD_TOOLS_FUNCTION_NAME }
                                answerOnly = stream.maxToolRounds > SpokeTools.UNLIMITED_ROUNDS &&
                                    executed >= stream.maxToolRounds
                                continue
                            }
                            val gateRejection = ToolCallGate.check(
                                callName = decision.call.name,
                                offeredTools = stream.offeredTools,
                                settings = SpokeTools.read(spokePrefs),
                                mcpServers = mcpManager?.servers().orEmpty(),
                                mcpStates = mcpManager?.states().orEmpty(),
                                localModel = turnIsLocal,
                                deferredTools = stream.deferredTools,
                                unlockedDeferredNames = stream.unlockedDeferredTools,
                                argumentsJson = decision.call.arguments,
                            )
                            if (gateRejection == null && (
                                    SpokeTools.leavesPhone(decision.call.name) ||
                                        stream.offeredTools.any {
                                            it.functionName == decision.call.name && it.leavesPhone
                                        } ||
                                        stream.deferredTools.any {
                                            it.functionName == decision.call.name && it.leavesPhone
                                        }
                                )
                            ) {
                                stream.aiNode.usedWeb = true
                                stream.onDisplayRefresh()
                            }
                            val startedAt = System.currentTimeMillis()
                            val askFollow = if (
                                gateRejection == null &&
                                decision.call.name == SpokeTools.ASK_USER.functionName
                            ) {
                                askTheUser(
                                    stream = stream,
                                    client = client,
                                    tree = conversationTree,
                                    call = decision.call,
                                    executed = executed,
                                    thinking = thinking,
                                    roundGenMs = roundGenMs,
                                    roundTps = roundTps,
                                    roundCompletion = roundCompletion,
                                    roundPrefillMs = roundPrefillMs,
                                    roundPromptTokens = roundPromptTokens,
                                    roundLoadMs = roundLoadMs,
                                    roundApiTimings = roundApiTimings,
                                    startedAt = startedAt,
                                )
                            } else {
                                null
                            }
                            when (askFollow) {
                                AskFollowUp.Continued -> {
                                    // The choice is a new user turn. The next reply has its own tool budget.
                                    executed = 0
                                    discoveryCalls = 0
                                    answerOnly = false
                                    security = TurnSecurityState()
                                    continue
                                }

                                AskFollowUp.Ended -> break

                                else -> Unit
                            }
                            val initialOutcome = if (gateRejection != null) {
                                gateRejection
                            } else if (askFollow is AskFollowUp.SameTurn) {
                                askFollow.run
                            } else {
                                stream.aiNode.liveToolName = decision.call.name
                                stream.aiNode.liveToolArguments = decision.call.arguments
                                if (thinking.isNotBlank() && stream.aiNode.thinkingMs == 0L && roundGenMs > 0L) {
                                    stream.aiNode.thinkingMs = roundGenMs
                                }
                                stream.onDisplayRefresh()
                                try {
                                    runApproved(decision.call.name, decision.call.arguments, security) { name, arguments ->
                                        when (name) {
                                            ToolDiscovery.LOAD_TOOLS_FUNCTION_NAME -> {
                                                if (discoveryCalls >= ToolDiscovery.MAX_DISCOVERY_ROUNDS) {
                                                    ToolRun(
                                                        "Error: Discovery limit reached (${ToolDiscovery.MAX_DISCOVERY_ROUNDS} calls). Call one of the loaded tools or answer directly.",
                                                        error = true,
                                                    )
                                                } else {
                                                    discoveryCalls++
                                                    ToolDiscovery.executeLoadTools(
                                                        argumentsJson = arguments,
                                                        deferredTools = stream.deferredTools,
                                                        unlockedOut = stream.unlockedDeferredTools,
                                                    )
                                                }
                                            }

                                            SpokeTools.GENERATE_IMAGE.functionName -> {
                                                val imageModel = PictureTools.imageModel(availableModels, selectedImageGenModelId)
                                                if (imageModel == null) {
                                                    ToolRun(PictureTools.NO_IMAGE_MODEL, error = true)
                                                } else {
                                                    runGenerateImageTool(
                                                        client = client,
                                                        model = imageModel,
                                                        prompt = PictureTools.promptOf(arguments),
                                                        negativePrompt = PictureTools.negativePromptOf(arguments),
                                                        sessionId = conversationTree.auditSessionId,
                                                        parentSessionId = conversationTree.parentSessionId,
                                                        branchId = conversationTree.branchId,
                                                        onProgress = { label ->
                                                            stream.aiNode.text = label
                                                            stream.onDisplayRefresh()
                                                        },
                                                        onActiveInferenceModality = onActiveInferenceModality,
                                                        onHubParkingStatus = onHubParkingStatus,
                                                    )
                                                }
                                            }

                                            SpokeTools.ASK_PICTURE.functionName -> runAskPictureTool(
                                                client = client,
                                                model = PictureTools.visionModel(availableModels, selectedVisionModelId),
                                                arguments = arguments,
                                                tree = conversationTree,
                                                aiNodeId = stream.aiNode.id,
                                                onActiveInferenceModality = onActiveInferenceModality,
                                                onHubParkingStatus = onHubParkingStatus,
                                            )

                                            else -> {
                                                val matchedSkill = if (
                                                    turnMasterActive &&
                                                    skillsMasterMode.isActive(turnIsLocal) &&
                                                    SpokeTools.byFunction(name) == null
                                                ) {
                                                    SpokeSkills.findEnabledSkill(name, turnSkills, localModel = turnIsLocal)
                                                } else {
                                                    null
                                                }
                                                val activeMcp = if (matchedSkill == null && turnMasterActive) {
                                                    mcpManager?.takeIf { it.isMcpTool(name) }
                                                } else {
                                                    null
                                                }
                                                val activePlatform = if (matchedSkill == null && activeMcp == null && turnMasterActive) {
                                                    platformToolManager?.takeIf { it.isPlatformTool(name) }
                                                } else {
                                                    null
                                                }
                                                when {
                                                    matchedSkill?.kind == SkillKind.IMAGE_PROMPT -> {
                                                        ImagePromptSkill.run(
                                                            model = PictureTools.imageModel(availableModels, selectedImageGenModelId),
                                                            contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                        )
                                                    }

                                                    matchedSkill?.kind == SkillKind.SETTINGS -> {
                                                        val port = settingsPort ?: PrefsSpokeSettingsPort(spokePrefs)
                                                        val outcome = SettingsSkill.run(
                                                            arguments = arguments,
                                                            port = port,
                                                            contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                        )
                                                        mcpManager?.onWebAccessChanged(
                                                            SpokeTools.read(spokePrefs).webAccess,
                                                        )
                                                        outcome
                                                    }

                                                    activeMcp != null -> {
                                                        val liveSettings = SpokeTools.read(spokePrefs)
                                                        if (!SpokeTools.isMasterActive(liveSettings, turnIsLocal)) {
                                                            ToolRun("Tools are turned off.", error = true)
                                                        } else {
                                                            val (leavesPhone, mcpRun) = activeMcp.callTool(
                                                                functionName = name,
                                                                argumentsJson = arguments,
                                                                webAccess = SpokeTools.isWebAccessActive(
                                                                    liveSettings,
                                                                    turnIsLocal,
                                                                ),
                                                                contextTokens = turn.chosenTextModel?.contextWindow
                                                                    ?: 0,
                                                                localModel = turnIsLocal,
                                                            )
                                                            if (leavesPhone && !stream.aiNode.usedWeb) {
                                                                stream.aiNode.usedWeb = true
                                                            }
                                                            mcpRun
                                                        }
                                                    }

                                                    activePlatform != null -> {
                                                        val liveSettings = SpokeTools.read(spokePrefs)
                                                        if (!SpokeTools.isMasterActive(liveSettings, turnIsLocal)) {
                                                            ToolRun("Tools are turned off.", error = true)
                                                        } else {
                                                            val (leavesPhone, platformRun) = activePlatform.callTool(
                                                                client = client,
                                                                functionName = name,
                                                                argumentsJson = arguments,
                                                                webAccess = SpokeTools.isWebAccessActive(
                                                                    liveSettings,
                                                                    turnIsLocal,
                                                                ),
                                                            )
                                                            if (leavesPhone && !stream.aiNode.usedWeb) {
                                                                stream.aiNode.usedWeb = true
                                                            }
                                                            platformRun
                                                        }
                                                    }

                                                    else -> withContext(Dispatchers.IO) {
                                                        val skillOutcome = if (matchedSkill != null) {
                                                            SpokeSkills.runSkill(
                                                                name = name,
                                                                arguments = arguments,
                                                                skills = turnSkills,
                                                                contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                                localModel = turnIsLocal,
                                                            )
                                                        } else {
                                                            null
                                                        }
                                                        skillOutcome ?: SpokeToolRunner.run(
                                                            name,
                                                            arguments,
                                                            ToolTurnContext(
                                                                turns = ChatSearch.earlierTurns(conversationTree, stream.aiNode.id),
                                                                facts = RememberedFacts(File(context.filesDir, RememberedFacts.FILE_NAME)),
                                                                webFallback = WebViewHop(context),
                                                                cancelled = { !isActive },
                                                                workspace = openWorkspace(),
                                                                sandbox = IsolatedCodeSandbox(context),
                                                                contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                                                documents = ChatDocuments(
                                                                    DocumentPrompt.idsIn(conversationTree),
                                                                    documentStore,
                                                                    DocumentPrompt.namesByIdIn(conversationTree),
                                                                ),
                                                                pages = pageCache,
                                                                chatId = conversationTree.sessionId,
                                                                clipboard = AndroidClipboard(context),
                                                                location = AndroidLocation(context),
                                                                pageViewer = pageViewer,
                                                                visionZoom = stream.visionZoomSession,
                                                                webSearchConfig = toolSettings.webSearchConfig(),
                                                                webSearchCache = webSearchCache,
                                                                allChats = runCatching { AndroidAllChatsSource(ChatSessionManager(context)) }.getOrNull(),
                                                                phoneData = runCatching { AndroidPhoneDataProviders.create(context) }.getOrNull(),
                                                                canvas = canvasSession,
                                                                canvasSmokeCheck = buildCanvasSmokeChecker(security, stream.aiNode),
                                                                activeMessageId = stream.aiNode.id,
                                                            ),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    val detail = e.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                                    ToolRun("Error: ${detail.ifBlank { "The tool failed." }}", error = true)
                                } finally {
                                    stream.aiNode.liveToolName = null
                                    stream.aiNode.liveToolArguments = null
                                }
                            }
                            val outcome = if (initialOutcome.challengeUrl.isNotBlank() && challengeTakeover != null) {
                                val takeover = challengeTakeover?.invoke(
                                    WebChallengePrompt.forUrl(
                                        url = initialOutcome.challengeUrl,
                                        reason = initialOutcome.challengeReason.ifBlank {
                                            "This site showed a CAPTCHA or bot check."
                                        },
                                    ),
                                )
                                if (takeover is WebChallengeResult.Completed) {
                                    withContext(Dispatchers.IO) {
                                        when (decision.call.name) {
                                            SpokeTools.OPEN_PAGE.functionName -> WebTools.openPageFromHtml(
                                                requestedUrl = SpokeToolRunner.stringField(decision.call.arguments, "url")
                                                    .orEmpty()
                                                    .ifBlank { initialOutcome.challengeUrl },
                                                finalUrl = takeover.finalUrl,
                                                html = takeover.html,
                                                pages = pageCache,
                                                chatId = conversationTree.sessionId,
                                                now = ZonedDateTime.now(),
                                                contextTokens = turn.chosenTextModel?.contextWindow ?: 0,
                                            )
                                            SpokeTools.WEB_SEARCH.functionName -> WebTools.searchFromHtml(
                                                arguments = decision.call.arguments,
                                                html = takeover.html,
                                                budget = ResultCaps.forWindow(turn.chosenTextModel?.contextWindow ?: 0),
                                                config = toolSettings.webSearchConfig(),
                                                cache = webSearchCache,
                                            )
                                            SpokeTools.VIEW_PAGE.functionName -> {
                                                pageViewer?.view(
                                                    takeover.finalUrl,
                                                    refresh = true,
                                                    cancelled = { !isActive },
                                                )?.let { SpokeToolRunner.pageViewToolRun(it) } ?: initialOutcome
                                            }
                                            else -> initialOutcome
                                        }
                                    }
                                } else {
                                    initialOutcome
                                }
                            } else {
                                initialOutcome
                            }
                            val durationMs = System.currentTimeMillis() - startedAt
                            val shown = outcome.forModel()
                            if (!isActive) throw CancellationException()
                            val preface = stream.textBuffer.toString().trim()
                            stream.textBuffer.clear()
                            stream.thinkingBuffer.clear()
                            stream.aiNode.text = ""
                            stream.aiNode.thinkingText = null
                            stream.aiNode.thinkingMs = 0L
                            stream.onVoiceTranscriptUpdated("")
                            val roundId = if (
                                decision.call.id.isBlank() ||
                                stream.aiNode.toolRounds.any { it.id == decision.call.id }
                            ) {
                                "call-$executed"
                            } else {
                                decision.call.id
                            }
                            stream.aiNode.toolRounds = stream.aiNode.toolRounds + ToolRound(
                                id = roundId,
                                name = decision.call.name,
                                arguments = decision.call.arguments,
                                result = shown.text,
                                error = shown.error,
                                preface = preface,
                                thinking = thinking,
                                genMs = roundGenMs,
                                tokensPerSec = roundTps,
                                completionTokens = roundCompletion,
                                prefillMs = roundPrefillMs,
                                promptTokens = roundPromptTokens,
                                loadMs = roundLoadMs,
                                apiTimings = roundApiTimings,
                                imageUri = outcome.imageUri,
                                imageUris = outcome.effectiveImageUris(),
                                attachImageToModel = outcome.attachImageToModel,
                                memoryUndo = outcome.memoryUndo,
                                debugImageUri = outcome.debugImageUri,
                                thoughtSignature = decision.call.thoughtSignature,
                                toolDurationMs = durationMs,
                            )
                            withContext(Dispatchers.IO) {
                                recordToolAudit(
                                    client = client,
                                    sessionId = conversationTree.auditSessionId,
                                    parentSessionId = conversationTree.parentSessionId,
                                    branchId = conversationTree.branchId,
                                    name = decision.call.name,
                                    arguments = decision.call.arguments,
                                    outcome = shown,
                                    durationMs = durationMs,
                                    timestampMs = startedAt,
                                )
                            }
                            stream.onDisplayRefresh()
                            stream.refreshTurnTools(client)
                            if (decision.call.name != ToolDiscovery.LOAD_TOOLS_FUNCTION_NAME) {
                                executed++
                            }
                            // One more generation writes the answer. It does not count as a tool round.
                            answerOnly = stream.maxToolRounds > SpokeTools.UNLIMITED_ROUNDS &&
                                executed >= stream.maxToolRounds
                        }
                    }
                }
                    if (!stream.succeeded &&
                        !forceFullVisionFrames &&
                        turn.expectWarmMedia &&
                        stream.lastErrorCode == BindXError.ERROR_MEDIA_CACHE_MISS
                    ) {
                        warmVisionState = null
                        forceFullVisionFrames = true
                        retryColdMedia = true
                        aiNode.isError = false
                        aiNode.isGenerating = true
                        aiNode.text = ""
                        aiNode.thinkingText = null
                        aiNode.beginBubbleLoad(System.currentTimeMillis())
                    } else {
                        if (stream.succeeded) {
                            stream.completeAnswer()
                            val chosen = turn.chosenModel
                            if (chosen != null && !chosen.isCloud && turn.branchImageUris.isNotEmpty() && stream.offeredTools.isEmpty()) {
                                warmVisionState = WarmVisionState(
                                    sessionId = conversationTree.auditSessionId,
                                    modelId = chosen.id,
                                    lastCompletedAiNodeId = aiNode.id,
                                    rememberedImageUris = turn.branchImageUris,
                                )
                            } else if (warmVisionState?.sessionId == conversationTree.auditSessionId) {
                                warmVisionState = null
                            }
                        }
                        stream.applyUnsuccessfulTurn()
                    }
                } catch (_: CancellationException) {
                    stream.applyCancellation()
                } finally {
                    pageViewer.close()
                    if (!retryColdMedia) stream.finishTurn(scope)
                }
                if (!retryColdMedia) break
            }
        }
    }

    private suspend fun askTheUser(
        stream: InferenceStream,
        client: BindXClient,
        tree: ConversationTree,
        call: ParsedToolCall,
        executed: Int,
        thinking: String,
        roundGenMs: Long,
        roundTps: Float,
        roundCompletion: Int,
        roundPrefillMs: Long,
        roundPromptTokens: Int,
        roundLoadMs: Long,
        roundApiTimings: Boolean,
        startedAt: Long,
    ): AskFollowUp {
        val prompt = when (val plan = AskUser.propose(call.arguments)) {
            is AskUserPlan.Failed -> return AskFollowUp.SameTurn(plan.run)
            is AskUserPlan.Ready -> plan.prompt
        }
        val roundId = if (call.id.isBlank() || stream.aiNode.toolRounds.any { it.id == call.id }) {
            "call-$executed"
        } else {
            call.id
        }
        val pending = ToolRound(
            id = roundId,
            name = call.name,
            arguments = call.arguments,
            result = "",
            error = false,
            preface = stream.textBuffer.toString().trim(),
            thinking = thinking,
            genMs = roundGenMs,
            tokensPerSec = roundTps,
            completionTokens = roundCompletion,
            prefillMs = roundPrefillMs,
            promptTokens = roundPromptTokens,
            loadMs = roundLoadMs,
            apiTimings = roundApiTimings,
            thoughtSignature = call.thoughtSignature,
        )
        stream.textBuffer.clear()
        stream.thinkingBuffer.clear()
        stream.aiNode.text = ""
        stream.aiNode.thinkingText = null
        stream.aiNode.thinkingMs = 0L
        stream.onVoiceTranscriptUpdated("")
        stream.aiNode.toolRounds = stream.aiNode.toolRounds + pending
        stream.finishAskTurn()
        awaitingUser = true
        return try {
            val outcome = AskUser.answer(prompt, askUser)
            val asked = stream.aiNode
            asked.toolRounds = asked.toolRounds.dropLast(1) + pending.copy(
                result = outcome.text,
                error = outcome.error,
            )
            val durationMs = System.currentTimeMillis() - startedAt
            withContext(Dispatchers.IO) {
                recordToolAudit(
                    client = client,
                    sessionId = tree.auditSessionId,
                    parentSessionId = tree.parentSessionId,
                    branchId = tree.branchId,
                    name = call.name,
                    arguments = call.arguments,
                    outcome = outcome,
                    durationMs = durationMs,
                    timestampMs = startedAt,
                )
            }
            if (!outcome.error) stream.openUserTurn(outcome.text)
            replyNodeId = stream.aiNode.id
            onAskSettled()
            stream.onDisplayRefresh()
            if (outcome.error) AskFollowUp.Ended else AskFollowUp.Continued
        } finally {
            awaitingUser = false
        }
    }

    /** The choice is a user message. The next assistant reply starts with a fresh Working clock. */
    private fun InferenceStream.openUserTurn(answer: String) {
        val asked = aiNode
        val user = conversationTree.appendChild(asked.id, "USER", answer)
        val next = conversationTree.appendChild(user.id, "AI", "", route = asked.route)
        val now = System.currentTimeMillis()
        next.isGenerating = true
        next.beginBubbleLoad(now)
        aiNode = next
        prompt = answer
        workOriginMs = now
        setGenerating(true)
        onDisplayRefresh()
    }

    /**
     * One call, as soon as it is emitted. A repeat of a call the user already denied
     * returns that denial and does not show the card again.
     */
    private suspend fun runApproved(
        name: String,
        arguments: String,
        security: TurnSecurityState,
        run: suspend (String, String) -> ToolRun,
    ): ToolRun {
        val signature = ToolApproval.signature(name, arguments)
        security.denialOf(signature)?.let { return ToolRun(it, error = false) }
        val policy = SpokeTools.byFunction(name)?.approval ?: ApprovalPolicy.AUTO
        if (policy == ApprovalPolicy.ALWAYS_ASK) {
            val phonePrompt = ToolApproval.phoneDataPrompt(name, arguments)
            if (phonePrompt != null) {
                val denied = gatePhoneData(name, phonePrompt, signature, security)
                if (denied != null) return denied
                val outcome = run(name, arguments)
                if (ToolApproval.taints(name)) security.localSensitiveReadOccurred = true
                return outcome
            }
            return runFileChange(name, arguments, signature, security)
        }
        if (policy == ApprovalPolicy.DYNAMIC_NETWORK) {
            val denied = gateNetwork(name, arguments, signature, security)
            if (denied != null) return denied
            val outcome = run(name, arguments)
            ToolApproval.noteVisit(sessionTrust, arguments, outcome)
            return outcome
        }
        val outcome = run(name, arguments)
        if (ToolApproval.taints(name)) security.localSensitiveReadOccurred = true
        return outcome
    }

    private suspend fun gateNetwork(
        name: String,
        arguments: String,
        signature: CallSignature,
        security: TurnSecurityState,
    ): ToolRun? {
        val needs = if (name == SpokeTools.WEB_REQUEST.functionName) {
            ToolApproval.webRequestNeedsApproval(
                arguments,
                security.localSensitiveReadOccurred,
                sessionTrust.trustedHosts,
            )
        } else {
            ToolApproval.openPageNeedsApproval(
                arguments,
                security.localSensitiveReadOccurred,
                sessionTrust.trustedHosts,
                sessionTrust.visitedHosts,
            )
        }
        if (!needs) return null
        val prompt = ToolApproval.networkPrompt(name, arguments, security.localSensitiveReadOccurred)
            ?: return null
        if (!coroutineContext.isActive) throw CancellationException()
        val choice = confirmAction(prompt)
        if (!coroutineContext.isActive) throw CancellationException()
        return when (choice) {
            ApprovalChoice.Allow -> null

            ApprovalChoice.AllowForChat, ApprovalChoice.AllowAlways -> {
                sessionTrust.trustedHosts.add(prompt.host)
                null
            }

            is ApprovalChoice.Deny -> denial(signature, security, choice.feedback)
        }
    }

    private suspend fun runFileChange(
        name: String,
        arguments: String,
        signature: CallSignature,
        security: TurnSecurityState,
    ): ToolRun {
        val root = withContext(Dispatchers.IO) { openWorkspace() }
            ?: return ToolRun(WorkspaceTools.NO_FOLDER, error = true)
        val plan = withContext(Dispatchers.IO) {
            if (name == SpokeTools.WRITE_FILE.functionName) {
                WorkspaceTools.proposeWrite(root, arguments)
            } else {
                WorkspaceTools.proposeEdit(root, arguments)
            }
        }
        val proposal = when (plan) {
            is WorkspacePlan.Failed -> return plan.run
            is WorkspacePlan.Ready -> plan.proposal
        }
        if (proposal.path in sessionTrust.trustedWorkspacePaths) {
            return applyFileChange(proposal)
        }
        if (!coroutineContext.isActive) throw CancellationException()
        val choice = confirmAction(ApprovalPrompt.File(proposal))
        if (!coroutineContext.isActive) throw CancellationException()
        return when (choice) {
            ApprovalChoice.Allow -> applyFileChange(proposal)

            ApprovalChoice.AllowForChat, ApprovalChoice.AllowAlways -> {
                sessionTrust.trustedWorkspacePaths.add(proposal.path)
                applyFileChange(proposal)
            }

            is ApprovalChoice.Deny -> denial(signature, security, choice.feedback)
        }
    }

    private fun buildCanvasSmokeChecker(
        security: TurnSecurityState,
        aiNode: MessageNode,
    ): org.bindx.chat.tools.CanvasSmokeChecker = org.bindx.chat.tools.CanvasSmokeChecker { html ->
        val spokePrefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        val autoAllowWeb = spokePrefs.getBoolean(org.bindx.chat.tools.CanvasSmokePolicy.PREF_ALLOW_WEB_PREVIEW, false)
        val access = org.bindx.chat.tools.CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = autoAllowWeb,
            trustedHosts = sessionTrust.trustedCanvasHosts,
            deniedHosts = security.deniedCanvasHosts,
        )
        val result = when (access) {
            org.bindx.chat.tools.CanvasSmokeAccess.RunOffline ->
                org.bindx.chat.tools.AndroidCanvasSmokeRunner.run(context, html, allowExternalWeb = false)

            is org.bindx.chat.tools.CanvasSmokeAccess.RunWithWeb ->
                org.bindx.chat.tools.AndroidCanvasSmokeRunner.run(
                    context = context,
                    html = html,
                    allowExternalWeb = true,
                    allowedHosts = if (autoAllowWeb) emptySet() else access.hosts.toSet(),
                )

            is org.bindx.chat.tools.CanvasSmokeAccess.SkipExternal ->
                org.bindx.chat.tools.CanvasSmokePolicy.formatSkippedExternal(access.hosts)

            is org.bindx.chat.tools.CanvasSmokeAccess.AskPermission -> {
                val hostList = access.hosts.joinToString(", ")
                val prompt = ApprovalPrompt.Network(
                    title = "Verify canvas with external scripts?",
                    method = "GET",
                    url = hostList,
                    host = access.hosts.first(),
                    headersPreview = "Sandboxed preview check (sandbox=\"allow-scripts\", no cookies/storage).",
                    bodyPreview = "External hosts referenced by index.html: $hostList",
                    highlightQuery = false,
                )
                val choice = kotlinx.coroutines.runBlocking { confirmAction(prompt) }
                when (choice) {
                    ApprovalChoice.Allow ->
                        org.bindx.chat.tools.AndroidCanvasSmokeRunner.run(
                            context = context,
                            html = html,
                            allowExternalWeb = true,
                            allowedHosts = access.hosts.toSet(),
                        )

                    ApprovalChoice.AllowForChat, ApprovalChoice.AllowAlways -> {
                        sessionTrust.trustedCanvasHosts.addAll(access.hosts)
                        org.bindx.chat.tools.AndroidCanvasSmokeRunner.run(
                            context = context,
                            html = html,
                            allowExternalWeb = true,
                            allowedHosts = access.hosts.toSet(),
                        )
                    }

                    is ApprovalChoice.Deny -> {
                        security.deniedCanvasHosts.addAll(access.hosts)
                        org.bindx.chat.tools.CanvasSmokePolicy.formatSkippedExternal(access.hosts)
                    }
                }
            }
        }
        aiNode.canvasSmokeClean = !result.hasErrors
        result
    }

    private suspend fun gatePhoneData(
        name: String,
        prompt: ApprovalPrompt.PhoneData,
        signature: CallSignature,
        security: TurnSecurityState,
    ): ToolRun? {
        val prefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        if (SpokeTools.isAlwaysApproved(SpokeTools.read(prefs), name)) return null
        if (name in sessionTrust.trustedPhoneDataTools) return null
        if (!coroutineContext.isActive) throw CancellationException()
        val choice = confirmAction(prompt)
        if (!coroutineContext.isActive) throw CancellationException()
        return when (choice) {
            ApprovalChoice.Allow -> null
            ApprovalChoice.AllowForChat -> {
                sessionTrust.trustedPhoneDataTools.add(name)
                null
            }
            ApprovalChoice.AllowAlways -> {
                onAlwaysApproveTool(name)
                null
            }
            is ApprovalChoice.Deny -> denial(signature, security, choice.feedback)
        }
    }

    private fun denial(
        signature: CallSignature,
        security: TurnSecurityState,
        feedback: String,
    ): ToolRun {
        val payload = ToolApproval.denied(feedback)
        security.rememberDenial(signature, payload)
        return ToolRun(payload, error = false)
    }

    private suspend fun applyFileChange(proposal: WorkspaceProposal): ToolRun = withContext(Dispatchers.IO) {
        val again = openWorkspace() ?: return@withContext ToolRun(WorkspaceTools.NO_FOLDER, error = true)
        WorkspaceTools.apply(again, proposal)
    }

    private fun openWorkspace(): WorkspaceEntry? {
        val prefs = context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
        return SafWorkspace.open(context, SpokeTools.read(prefs).workspaceUri)
    }

    private sealed class AskFollowUp {
        data class SameTurn(val run: ToolRun) : AskFollowUp()
        data object Continued : AskFollowUp()
        data object Ended : AskFollowUp()
    }
}
