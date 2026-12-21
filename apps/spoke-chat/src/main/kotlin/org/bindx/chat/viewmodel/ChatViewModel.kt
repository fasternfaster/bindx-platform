package org.bindx.chat.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.time.LocalDate
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.ChatThemeStore
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.audio.Lfm3Voices
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ChatSessionManager
import org.bindx.chat.data.CompactionMessage
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.data.ConversationSearch
import org.bindx.chat.data.ConversationSearchHit
import org.bindx.chat.data.ConversationSearchOptions
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.data.SearchHitFocus
import org.bindx.chat.data.SearchMatchKind
import org.bindx.chat.data.SessionSummary
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.ui.components.PinnedBranchEntry
import org.bindx.core.ImageGenerationParams
import org.bindx.chat.tools.ApiOnlyToolsPrompt
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.ApprovalChoice
import org.bindx.chat.tools.ApprovalPrompt
import org.bindx.chat.tools.AskUserPrompt
import org.bindx.chat.tools.ChatToolTrust
import org.bindx.chat.tools.DocumentPrompt
import org.bindx.chat.tools.DocumentStore
import org.bindx.chat.tools.ClockTool
import org.bindx.chat.tools.EndpointTogglePrefs
import org.bindx.chat.tools.LocalScopeToggle
import org.bindx.chat.tools.MemoryUndo
import org.bindx.chat.tools.PictureTools
import org.bindx.chat.tools.PlatformToolManager
import org.bindx.chat.tools.PrefsSpokeSettingsPort
import org.bindx.client.PlatformToolDescriptor
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.RememberedFacts
import org.bindx.chat.tools.SafWorkspace
import org.bindx.chat.tools.SpokeSettingsPort
import org.bindx.chat.tools.SpokeSettingsSnapshot
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolSupport
import org.bindx.chat.tools.ToolTokenEstimator
import org.bindx.chat.tools.WebChallengePrompt
import org.bindx.chat.tools.WebChallengeResult
import org.bindx.chat.tools.mcp.McpManager
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.chat.ui.components.ContextTokenBreakdown
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.computeContextBreakdown
import org.bindx.chat.ui.components.formatContextGrewNotice
import org.bindx.chat.ui.components.resolveSpokeGaugeMaxContext
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.chat.ui.statuschrome.applyStreamHubPhase
import org.bindx.chat.ui.statuschrome.applyVoiceHubStatus
import org.bindx.chat.ui.statuschrome.filterWebApiModalities
import org.bindx.chat.ui.statuschrome.modelModalities
import org.bindx.core.InferenceStatus
import org.bindx.chat.viewmodel.coordinators.*
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.client.ModelContextTuning
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

private const val TRANSCRIPT_VERBOSE = "transcript_verbose"
private const val THINKING_EXPANDED = "thinking_expanded"
private const val COMPACTION_PROMPT = "compaction_prompt"
private const val PRESERVED_STEPS = "preserved_steps"

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val TAG: String = "ChatViewModel"

    // Core lazy dependencies - explicit types
    private val sessionManager: ChatSessionManager by lazy { ChatSessionManager(application) }
    private val prefs: SharedPreferences by lazy {
        application.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
    }

    // Sub-coordinators - kept as public for UI compatibility - no deps, safe to init first
    val voiceCoordinator: VoiceCoordinator = VoiceCoordinator(application)
    val inferenceCoordinator: InferenceCoordinator = InferenceCoordinator(application)

    // Prompt - depends only on prefs + voiceCoordinator (already init)
    private val promptCoordinator: PromptCoordinator = PromptCoordinator(prefs) { voiceCoordinator.showVoiceOverlay }

    // Hub - early, does NOT capture ChatViewModel's own mutable states during construction
    // It owns its own hubClient internally
    private val hubCoordinator: HubConnectionCoordinator = HubConnectionCoordinator(
        application = application,
        scopeProvider = { viewModelScope },
        onHubClientReady = { client: BindXClient ->
            // Sync will happen via explicit method, not via capturing other coordinators here
            onHubClientReadyInternal(client)
        },
        onHubClientError = {
            syncExposedHubState()
        },
    )

    // Privacy - depends on hub state via lambda, safe after hubCoordinator
    private val privacyCoordinator: PrivacyCoordinator = PrivacyCoordinator(prefs) { isCloudAudioDegraded }

    // Session - independent
    private val sessionCoordinator: SessionCoordinator = SessionCoordinator(application, sessionManager) { viewModelScope }
    private val displayRefreshCoalescer = StreamRefreshCoalescer(
        scope = viewModelScope,
        minIntervalMs = 24L,
    ) {
        sessionCoordinator.refreshDisplayMessages()
    }

    // Lazy coordinators to break circular init - explicit types via lazy
    private val attachmentCoordinator: AttachmentCoordinator by lazy {
        AttachmentCoordinator(
            context = application,
            pendingAttachments = sessionCoordinator.pendingAttachments,
        )
    }

    private val voicePlaybackCoordinator: VoicePlaybackCoordinator by lazy {
        VoicePlaybackCoordinator(voiceCoordinator) { hubCoordinator.preferredTtsVoice }
    }

    private val inferenceOrchestrator: InferenceOrchestrator by lazy {
        InferenceOrchestrator(
            context = application,
            scope = viewModelScope,
            inferenceCoordinator = inferenceCoordinator,
            voiceCoordinator = voiceCoordinator,
            promptProvider = { promptCoordinator.effectiveSystemPromptForRequest() },
            currentModelNameProvider = {
                hubCoordinator.selectedTextModelId ?: hubCoordinator.currentModelName
            },
            availableModelsProvider = { hubCoordinator.availableModels },
            hasLocalTtsProvider = { hasLocalTts },
            ttsStreamOverrideReader = { sp: SharedPreferences ->
                InferenceOrchestrator.readTtsStreamOverrideStatic(application, sp)
            },
            prefs = prefs,
            onDisplayRefresh = { onInferenceDisplayRefresh() },
            onSessionSave = {
                sessionCoordinator.saveCurrentSession()
                refreshCanvasRevisions()
                requestSuffixCount()
            },
            onGenerationStateChanged = { generating: Boolean ->
                onInferenceGenerationStateChanged(generating)
            },
            onActiveInferenceModality = { modality: String? -> activeInferenceModality = modality },
            onHubParkingStatus = { status -> applyStreamParking(status) },
            onContextTokens = { count -> publishRuntimeContext(count) },
            selectedImageGenModelIdProvider = { hubCoordinator.selectedImageGenModelId },
            visionLinkedProvider = { hubCoordinator.visionLinked },
            selectedVisionModelIdProvider = { hubCoordinator.selectedVisionModelId },
            onModelsRefresh = { hubCoordinator.refreshAvailableModels() },
            onCompleteStats = { stats -> handleCompletedStats(stats) },
        )
    }

    // Exposed hub state - direct getters to hubCoordinator to avoid async sync issues
    // This fixes "connecting..." stuck - first model auto-selected
    var hubClient: BindXClient?
        get() = hubCoordinator.hubClient
        private set(value) { /* hubClient is owned by hubCoordinator */ }
    var isHubInstalled: Boolean
        get() = hubCoordinator.isHubInstalled
        private set(value) { /* owned by hubCoordinator */ }
    var isLoadingModels: Boolean
        get() = hubCoordinator.isLoadingModels
        private set(value) { /* owned by hubCoordinator */ }
    val availableModels: SnapshotStateList<ModelOption>
        get() = hubCoordinator.availableModels
    val hasWebApiEndpoints: Boolean
        get() = hubCoordinator.availableModels.any { it.isCloud }
    var currentModelName: String
        get() = hubCoordinator.currentModelName
        private set(value) { /* owned by hubCoordinator, use selectTextModel */ }
    val selectedTextModelId: String?
        get() = hubCoordinator.selectedTextModelId
    val engineDropdownLabel: String
        get() {
            val model = selectedTextModel
            return if (model == null) currentModelName else ConversationEngine.dropdownLabel(model)
        }
    var preferredTtsVoice: String?
        get() = hubCoordinator.preferredTtsVoice
        private set(value) { /* owned by hubCoordinator */ }
    val selectedVisionModelId: String?
        get() = hubCoordinator.selectedVisionModelId
    val selectedSttModelId: String?
        get() = hubCoordinator.selectedSttModelId
    val selectedImageGenModelId: String?
        get() = hubCoordinator.selectedImageGenModelId
    val visionLinked: Boolean
        get() = hubCoordinator.visionLinked
    val sttLinked: Boolean
        get() = hubCoordinator.sttLinked
    val ttsLinked: Boolean
        get() = hubCoordinator.ttsLinked

    val selectedTextModel: ModelOption?
        get() = TextModelPick.resolve(hubCoordinator.availableModels, hubCoordinator.selectedTextModelId)
    val selectedVisionModel: ModelOption?
        get() = hubCoordinator.availableModels.find { it.id == hubCoordinator.selectedVisionModelId }
            ?: hubCoordinator.availableModels.find {
                it.modality == Modality.VISION ||
                    it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.VISION) ||
                    it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains("MULTIMODAL")
            }
    val selectedSttModel: ModelOption?
        get() = if (hubCoordinator.selectedSttModelId == SpeechInCatalog.PLATFORM_STT_ID) {
            SpeechInCatalog.platformSttOption()
        } else {
            hubCoordinator.availableModels.find { it.id == hubCoordinator.selectedSttModelId }
                ?: hubCoordinator.availableModels.find { ConversationEngine.canHear(it) }
        }
    val selectedImageGenModel: ModelOption?
        get() = hubCoordinator.availableModels.find { it.id == hubCoordinator.selectedImageGenModelId }
            ?: hubCoordinator.availableModels.find {
                it.modality == Modality.TEXT_TO_IMAGE ||
                    it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_TO_IMAGE)
            }

    val hasLocalVision: Boolean
        get() = hubCoordinator.availableModels.any {
            it.modality == Modality.VISION ||
                it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.VISION) ||
                it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains("MULTIMODAL")
        }

    /** True when the chat model reads video (LFM3-VL, LFM3-Omni): its catalog row carries the VIDEO tag. */
    val hasVideoModel: Boolean
        get() = selectedTextModel?.modalitiesCsv.orEmpty().split(',', ';', '|').any { it.trim().equals("VIDEO", ignoreCase = true) }
    val hasLocalImageGen: Boolean
        get() = hubCoordinator.availableModels.any {
            it.modality == Modality.TEXT_TO_IMAGE ||
                it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_TO_IMAGE)
        }

    // Conversation state - delegate to sessionCoordinator via getters
    val conversationTree: ConversationTree
        get() = sessionCoordinator.conversationTree
    val displayMessages: SnapshotStateList<DisplayMessage>
        get() = sessionCoordinator.displayMessages
    val sessionsList: SnapshotStateList<SessionSummary>
        get() = sessionCoordinator.sessionsList
    val pendingAttachments: SnapshotStateList<AttachmentItem>
        get() = sessionCoordinator.pendingAttachments

    var isGenerating: Boolean by mutableStateOf(false)
        private set

    /**
     * Runtime context occupancy for the speedometer.
     * Comes from the engine's context count, or from a suffix tokenize after compress.
     */
    var liveContextTokens: Int by mutableStateOf(0)
        private set

    /** Active context window backing the resident session (`ENG-16.3.5`). */
    var activeLoadedContextTokens: Int by mutableStateOf(0)
        private set

    private var cachedContextWindow: Int by mutableStateOf(0)

    var showContextCapacityDialog: Boolean by mutableStateOf(false)
        private set

    var contextTuningSnapshot: ModelContextTuning? by mutableStateOf(null)
        private set

    var isLoadingContextTuning: Boolean by mutableStateOf(false)
        private set

    var isSavingContextTuning: Boolean by mutableStateOf(false)
        private set

    var growNoticeMessage: String? by mutableStateOf(null)
        private set

    private var lastNotifiedGrowWindow: Int = 0

    /** Context window displayed in the speedometer gauge and Context Capacity modal. */
    val effectiveContextWindow: Int
        get() {
            val model = selectedTextModel ?: return cachedContextWindow.takeIf { it > 0 } ?: 2048
            return resolveSpokeGaugeMaxContext(
                model = model,
                activeLoadedWindow = activeLoadedContextTokens,
                tuning = contextTuningSnapshot,
            )
        }

    private var suffixCountJob: Job? = null

    /** Hub modality code for the in-flight turn (TEXT_LLM / TEXT_TO_IMAGE / VISION); drives parking chrome. */
    var activeInferenceModality: String? by mutableStateOf(null)
        private set

    /** IPC-01.2 phases while turns are in flight. Empty: the strip shows worker residency only. */
    private var hubParkingState by mutableStateOf<List<HubParkingStatus>>(emptyList())

    /** Modality last published by the text, vision, or image stream. Speech phases are separate. */
    private var streamParkingModality: String? = null

    /**
     * In-flight Hub phases, one per modality. A phase change re-reads worker residency at once,
     * so a model the Hub evicted to stage this turn (ENG-07.3) leaves the strip when it goes.
     */
    var hubParkingPhases: List<HubParkingStatus>
        get() = hubParkingState
        private set(value) {
            val due = hubParkingState.map { it.modality to it.code } != value.map { it.modality to it.code }
            hubParkingState = value
            if (due) viewModelScope.launch { refreshResidentModalities() }
        }

    private fun applyStreamParking(status: HubParkingStatus?) {
        val (phases, modality) = applyStreamHubPhase(hubParkingPhases, streamParkingModality, status)
        streamParkingModality = modality
        hubParkingPhases = phases
    }

    private val modelPreload = ModelPreloadRunner(
        scope = { viewModelScope },
        client = { hubCoordinator.hubClient },
        busy = {
            isGenerating ||
                inferenceCoordinator.awaitingUser ||
                voiceCoordinator.ttsPlaybackState != TtsPlaybackState.IDLE ||
                voiceCoordinator.isListening ||
                voiceCoordinator.isTranscribingDictation
        },
        onStatus = { code, detail ->
            hubParkingPhases = applyVoiceHubStatus(
                hubParkingPhases,
                code,
                detail,
                ttsPaused = voiceCoordinator.ttsPlaybackState == TtsPlaybackState.PAUSED,
            )
        },
    )

    private var modalityPipelineOpen = false
    private var preloadDeferred = false
    private var inForeground = false

    /**
     * The modality pipeline is the model picker. While it is open, a selection is saved and
     * no load starts. Closing it loads the selection that was left on screen.
     */
    fun setModalityPipelineOpen(open: Boolean) {
        modalityPipelineOpen = open
        if (open || !preloadDeferred) return
        preloadDeferred = false
        scheduleModelPreload(force = true)
    }

    /**
     * Loads the selected text model, then its coupled speech-in, then an auto-speak voice.
     * [force] reruns a plan that already finished. Open, resume, and leaving the modality
     * pipeline pass true, because keep-warm may have dropped the weights. The end of a chat
     * turn passes false. A change while the pipeline is open waits until it closes.
     */
    fun scheduleModelPreload(force: Boolean = false) {
        val text = selectedTextModel ?: return
        val ttsId = preferredTtsVoice
        val opts = ttsId?.let { TtsOptionsPrefs.load(getApplication(), it) }
        val auto = opts?.autoSpeak ?: TtsRuleOptions.AUTO_SPEAK_OFF
        val voice = Lfm3Voices.promptFor(ttsId, opts?.voicePrompt)
        val steps = ModelPreload.plan(text, auto, ttsId)
        if (steps.isEmpty()) return
        val key = ModelPreload.key(steps, auto)
        when (gatePreload(modalityPipelineOpen, modelPreload.covers(key), inForeground = inForeground)) {
            PreloadGate.DeferCancel -> {
                modelPreload.cancel()
                preloadDeferred = true
            }

            PreloadGate.Keep -> preloadDeferred = false

            PreloadGate.Start -> {
                preloadDeferred = false
                modelPreload.start(steps, voice, auto, force)
            }
        }
    }

    /** Modalities with an engine loaded in a live Hub inference worker (parking strip). */
    var residentModalities: Set<ParkingModality> by mutableStateOf(emptySet())
        private set

    /** Modalities served via Web API (virtual residency, drawn with blue outline). */
    var webApiModalities: Set<ParkingModality> by mutableStateOf(emptySet())
        private set

    /** Raw coupled modalities reported by Hub worker residency for the multimodal model. */
    private var rawCoupledModalities: Set<ParkingModality> by mutableStateOf(emptySet())

    /**
     * Modalities that should sit inside the white border in the parking lot.
     * Only actively coupled modalities sit inside the white border. When a modality
     * (STT, TTS, Vision) is decoupled, it is excluded from the border group.
     * If fewer than 2 modalities remain coupled, no border is drawn (emptySet).
     */
    val coupledModalities: Set<ParkingModality>
        get() {
            val selected = selectedTextModel
            if (selected != null && selected.isCloud && selected.isAvailable && selected.classificationError == null) {
                val cloudMods = modelModalities(
                    modality = selected.modality,
                    modalitiesCsv = selected.modalitiesCsv,
                    visionLinked = hubCoordinator.visionLinked,
                    sttLinked = hubCoordinator.sttLinked,
                    ttsLinked = hubCoordinator.ttsLinked,
                )
                if (cloudMods.size > 1) return cloudMods
            }
            val raw = rawCoupledModalities
            if (raw.isNotEmpty()) {
                val filtered = raw.filter { modality ->
                    when (modality) {
                        ParkingModality.STT -> hubCoordinator.sttLinked
                        ParkingModality.TTS -> hubCoordinator.ttsLinked
                        ParkingModality.VISION -> hubCoordinator.visionLinked
                        else -> true
                    }
                }.toSet()
                return if (filtered.size > 1) filtered else emptySet()
            }
            val loadingCoupled = selected != null &&
                !selected.isCloud &&
                hubParkingPhases.any {
                    it.code == InferenceStatus.LOADING_WEIGHTS ||
                        it.code == InferenceStatus.COMPILING_SHADERS ||
                        it.code == InferenceStatus.WARMING_UP
                }
            if (!loadingCoupled) return emptySet()
            val candidate = modelModalities(
                modality = selected!!.modality,
                modalitiesCsv = selected.modalitiesCsv,
                visionLinked = hubCoordinator.visionLinked,
                sttLinked = hubCoordinator.sttLinked,
                ttsLinked = hubCoordinator.ttsLinked,
            )
            return if (candidate.size > 1) candidate else emptySet()
        }

    /** Ready Web API modalities, including all ready modalities of a selected multimodal cloud model. */
    val effectiveWebApiModalities: Set<ParkingModality>
        get() {
            val selected = selectedTextModel
            val textIsCloud = selected?.isCloud == true
            val selectedCloud = if (selected != null && textIsCloud && selected.isAvailable && selected.classificationError == null) {
                modelModalities(
                    modality = selected.modality,
                    modalitiesCsv = selected.modalitiesCsv,
                    visionLinked = hubCoordinator.visionLinked,
                    sttLinked = hubCoordinator.sttLinked,
                    ttsLinked = hubCoordinator.ttsLinked,
                )
            } else {
                emptySet()
            }
            val visionIsCloud = if (hubCoordinator.visionLinked) textIsCloud else (selectedVisionModel?.isCloud == true)
            val sttIsCloud = if (hubCoordinator.sttLinked) textIsCloud else (selectedSttModel?.isCloud == true)
            val ttsModel = availableModels.find { v ->
                val id = preferredTtsVoice
                id != null && (v.id.equals(id, ignoreCase = true) || v.name.equals(id, ignoreCase = true))
            }
            val ttsIsCloud = if (hubCoordinator.ttsLinked) textIsCloud else (ttsModel?.isCloud == true)
            val imageIsCloud = selectedImageGenModel?.isCloud == true
            return filterWebApiModalities(
                webApi = webApiModalities + selectedCloud,
                textIsCloud = textIsCloud,
                visionIsCloud = visionIsCloud,
                sttIsCloud = sttIsCloud,
                ttsIsCloud = ttsIsCloud,
                imageIsCloud = imageIsCloud,
            )
        }

    val effectiveResidentModalities: Set<ParkingModality>
        get() = residentModalities + effectiveWebApiModalities

    /**
     * Reads Hub worker residency. A failed read is logged and shows no icons: an unknown
     * residency is never drawn as loaded.
     */
    suspend fun refreshResidentModalities() {
        val read = readResidentModalities(hubCoordinator.hubClient)
        residentModalities = read.residents
        rawCoupledModalities = read.coupled
        webApiModalities = read.webApi
    }

    // Settings - explicit types
    var showSettingsSheet: Boolean by mutableStateOf(false)
    var settingsInitialTab: Int by mutableStateOf(0)
    var highlightChooseWorkspace: Boolean by mutableStateOf(false)
    var showMetrics: Boolean by mutableStateOf(false)
    var backgroundAnimations: Boolean by mutableStateOf(true)
    var selectedThemeId: String? by mutableStateOf(null)
        private set
    private val themeStore by lazy { ChatThemeStore(getApplication()) }
    var compactCodeBlocks: Boolean by mutableStateOf(true)
    var codeBlockThemeMode: org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode by mutableStateOf(
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.BACKGROUND,
    )
    var allowWebInCodePreview: Boolean by mutableStateOf(false)
    private val canvasStorage by lazy {
        org.bindx.chat.tools.CanvasStorage(File(getApplication<Application>().filesDir, "canvases"))
    }
    var canvasRevisions: List<org.bindx.chat.tools.CanvasRevision> by mutableStateOf(emptyList())
        private set
    var trustedPreviewHosts: Set<String> by mutableStateOf(emptySet())
        private set
    var autoCompress: Boolean by mutableStateOf(true)
    var compactionPrompt: String by mutableStateOf("")
    var preservedSteps: Int by mutableStateOf(0)
    var visionLocalTokenBudget: Int by mutableStateOf(0)
    var visionCloudMaxEdge: Int by mutableStateOf(2048)
    var includeTime: Boolean by mutableStateOf(true)
    var autoNameChats: Boolean by mutableStateOf(true)
    var finishInBackground: Boolean by mutableStateOf(false)
    var preservePriorThinkingMode: org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode by mutableStateOf(
        org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode.AUTO,
    )
    var verboseTranscript: LocalScopeToggle by mutableStateOf(LocalScopeToggle.OFF)
    var expandThinking: LocalScopeToggle by mutableStateOf(LocalScopeToggle.OFF)
    var customSystemPrompt: String by mutableStateOf("")
    var personaPresets: List<org.bindx.chat.viewmodel.coordinators.PersonaPreset> by mutableStateOf(emptyList())
        private set
    var warnCloudSpeechFallback: Boolean by mutableStateOf(false)
    var toolSettings: SpokeToolSettings by mutableStateOf(SpokeToolSettings())
    var skills: List<SpokeSkill> by mutableStateOf(emptyList())
        private set
    var skillsMasterMode: ApiScopeToggle by mutableStateOf(ApiScopeToggle.ON)
        private set

    val skillsMaster: Boolean
        get() = skillsMasterMode.isEnabled()
    var mcpServers: List<McpServerConfig> by mutableStateOf(emptyList())
        private set
    var mcpStates: Map<String, McpServerState> by mutableStateOf(emptyMap())
        private set

    var platformTools: List<PlatformToolDescriptor> by mutableStateOf(emptyList())
        private set
    var platformToolModes: Map<String, ApiScopeToggle> by mutableStateOf(emptyMap())
        private set
    var platformToolOptions: Map<String, Map<String, String>> by mutableStateOf(emptyMap())
        private set

    private val platformToolManager: PlatformToolManager by lazy {
        PlatformToolManager(
            prefs = prefs,
            onChange = ::syncPlatformToolSnapshot,
        )
    }

    private val mcpManager: McpManager by lazy {
        McpManager(
            prefs = prefs,
            extraReservedFunctions = { skills.mapTo(HashSet()) { it.functionName } },
            onChange = ::syncMcpSnapshot,
        )
    }

    val skillTitles: Map<String, String>
        get() = skills.associate { it.functionName to it.name }

    val extraToolTitles: Map<String, String>
        get() = skillTitles + McpManager.toolTitles(mcpStates) + platformToolManager.toolTitles()

    /** Resident GGUF template caps: 1 able, 0 unable, -1 unknown. Does not load weights. */
    var ggufToolResident: Int by mutableStateOf(-1)
        private set

    /** Draft image-generation parameter overrides (`IMG-02.4`). */
    var draftImageParams: ImageGenerationParams? by mutableStateOf(null)
        private set
    var showImageSlashHelpDialog: Boolean by mutableStateOf(false)
    var treeViewerTree: ConversationTree? by mutableStateOf(null)
        private set
    var treeViewerRefreshTick: Int by mutableIntStateOf(0)
        private set

    val toolCallInFlight: Boolean
        get() = pendingApproval != null ||
            pendingAsk != null ||
            pendingWebChallenge != null ||
            pendingWebAccessExplainer ||
            locationPermissionDecision != null ||
            workspacePickDecision != null ||
            inferenceCoordinator.awaitingUser ||
            sessionCoordinator.hasLiveToolCall

    val toolsWarningText: String?
        get() {
            val isLocalModel = selectedTextModel?.isCloud != true
            val masterActive = SpokeTools.isMasterActive(toolSettings, isLocalModel)
            val webAccessActive = SpokeTools.isWebAccessActive(toolSettings, isLocalModel)
            val mcpTools = McpManager.offeredTools(
                servers = mcpServers,
                states = mcpStates,
                masterEnabled = masterActive,
                webAccess = webAccessActive,
                localModel = isLocalModel,
            )
            val platformOffered = platformToolManager.offeredTools(
                masterEnabled = masterActive,
                webAccess = webAccessActive,
                localModel = isLocalModel,
            )
            return ToolCallCapability.warning(
                selectedToolFact(),
                SpokeTools.anyToolEnabled(
                    toolSettings,
                    SpokeSkills.offeredTools(
                        skills = skills,
                        masterEnabled = masterActive && skillsMasterMode.isActive(isLocalModel),
                        localModel = isLocalModel,
                    ) + mcpTools + platformOffered,
                    localModel = isLocalModel,
                ),
            )
        }

    val showParkingToolsIcon: Boolean
        get() = ToolCallCapability.showParkingToolsIcon(
            ToolCallCapability.asNullable(selectedToolFact()),
            toolCallInFlight = toolCallInFlight,
        )

    private fun selectedToolFact() = ToolSupport.resolvedFact(selectedTextModel, ggufToolResident)
    internal var pendingApproval: ApprovalPrompt? by mutableStateOf(null)
        private set
    private var approvalDecision: CompletableDeferred<ApprovalChoice>? = null
        private set

    /** Bumps when a memory chip is undone so the open bubble redraws. */
    var memoryUndoTick: Int by mutableStateOf(0)
        private set

    /** Trusted paths and hosts for the open chat. Cleared on a chat switch. Not saved. */
    internal val toolTrust = ChatToolTrust()
    internal var pendingAsk: AskUserPrompt? by mutableStateOf(null)
        private set
    private var askDecision: CompletableDeferred<String?>? = null
        private set
    internal var pendingWebChallenge: WebChallengePrompt? by mutableStateOf(null)
        private set
    private var webChallengeDecision: CompletableDeferred<WebChallengeResult>? = null
        private set
    var pendingWebAccessExplainer: Boolean by mutableStateOf(false)
        private set
    var pendingLocationPermissionNonce: Long by mutableStateOf(0L)
        private set
    var pendingWorkspacePickNonce: Long by mutableStateOf(0L)
        private set
    private var nextSkillGateNonce: Long = 0L
    private var webAccessExplainerDecision: CompletableDeferred<Boolean>? = null
    private var locationPermissionDecision: CompletableDeferred<Boolean>? = null
    private var workspacePickDecision: CompletableDeferred<String?>? = null
    private val settingsPort: SpokeSettingsPort by lazy {
        PrefsSpokeSettingsPort(
            prefs = prefs,
            onApplied = ::applySkillSettingsSnapshot,
            confirmWebAccess = ::confirmWebAccessExplainerFromSkill,
            requestLocation = ::requestLocationPermissionFromSkill,
            pickWorkspace = ::pickWorkspaceFolderFromSkill,
            clearWorkspace = ::clearWorkspace,
        )
    }

    /** False only when the selected on-device model cannot call tools. Cloud and LiteRT stay enabled. */
    var toolsSupported: Boolean by mutableStateOf(true)
        private set

    /** Shown under the Tools switch when [toolsSupported] is false. */
    var toolsUnsupportedReason: String? by mutableStateOf(null)
        private set

    /** True when the saved fact list is short enough to sit in the system prompt. */
    var factsInPrompt: Boolean by mutableStateOf(false)
        private set

    // Capability Dialog - explicit types
    var missingCapabilityModality: String? by mutableStateOf<String?>(null)
    var missingCapabilityReason: String? by mutableStateOf<String?>(null)

    // Privacy - explicit types
    var showPrivacyDegradationDialog: Boolean by mutableStateOf(false)
    var showLowTierBanner: Boolean by mutableStateOf(false)
        private set
    var lowTierBannerMessage: String by mutableStateOf("")
        private set

    /** Composer draft (Gboard-style dictation stages here; Send posts the turn). */
    var composerField by mutableStateOf(TextFieldValue(""))
    val composerText: String get() = composerField.text
    var pendingQuotes by mutableStateOf<List<org.bindx.chat.data.ComposerQuote>>(emptyList())
        private set

    /** Non-null while editing an earlier user prompt inline in the composer. */
    var editingPromptNodeId by mutableStateOf<String?>(null)
        private set
    private var editSavedDraftField: TextFieldValue? = null
    private var editSavedDraftAttachments: List<AttachmentItem> = emptyList()
    private var editSavedDraftQuotes: List<org.bindx.chat.data.ComposerQuote> = emptyList()

    /** Attach the raw dictation recording to the chat turn (separate from integrated speech-in transcription). */
    var includeDictationAudio by mutableStateOf(prefs.getBoolean("include_dictation_audio", true))
        private set

    /** Active dictation anchor: captures composer prefix/suffix when dictation begins so live partials stream in place. */
    private var dictationAnchor: DictationComposer.Anchor? = null

    /** Composer text snapshot when dictation begins for rolling back on cancel/error. */
    private var dictationBaseField: TextFieldValue? = null

    // Voice state pass-through - getters, safe
    val showVoiceOverlay: Boolean get() = voiceCoordinator.showVoiceOverlay
    val voiceState: LiveVoiceState get() = voiceCoordinator.voiceState
    val rmsLevel: Float get() = voiceCoordinator.rmsLevel
    val userVoiceTranscript: String get() = voiceCoordinator.userVoiceTranscript
    val aiVoiceTranscript: String get() = voiceCoordinator.aiVoiceTranscript
    val voiceWorkingHint: String get() = voiceCoordinator.workingHint
    val isListening: Boolean get() = voiceCoordinator.isListening
    val isDictating: Boolean get() = voiceCoordinator.isDictating
    val sttInitializing: Boolean get() = voiceCoordinator.sttInitializing
    val isTranscribingDictation: Boolean get() = voiceCoordinator.isTranscribingDictation
    val dictationElapsedMs: Long get() = voiceCoordinator.dictationElapsedMs
    val audioAssistant get() = voiceCoordinator.audioAssistant
    val ttsPlaybackState get() = voiceCoordinator.ttsPlaybackState
    var ttsPlayingNodeId: String? by mutableStateOf<String?>(null)
        private set
    var savedTtsSpeed: Float by mutableFloatStateOf(TtsRuleOptions.DEFAULT_SPEED)
        private set
    val activeTtsSpeed: Float
        get() = if (ttsPlaybackState != TtsPlaybackState.IDLE) voiceCoordinator.activePlaybackSpeed else savedTtsSpeed
    val isAutoSpeakSpeedCapped: Boolean get() = voiceCoordinator.isAutoSpeakSpeedCapped
    val isAutoSpeakStreaming: Boolean get() = voiceCoordinator.isAutoSpeakStreaming
    val hasLocalTts: Boolean
        get() = hubCoordinator.availableModels.any {
            ConversationEngine.canSpeak(it) && !SpeechInCatalog.isPlatformRow(it)
        }
    var forcePlatformStt: Boolean
        get() = privacyCoordinator.forcePlatformStt
        private set(value) { /* setter via privacyCoordinator */ }
    val hubSttMode: HubSttMode
        get() {
            if (privacyCoordinator.forcePlatformStt) return HubSttMode.NONE
            // Linked used to mean one thing: the center model ingests audio tensors as a whole clip, the 30s
            // batch turn. A linked pack whose own files declare a streaming encoder recognises on Lane 4
            // instead, with nothing unloaded and its own key-value slot (SPEC STT-05.1); Gemma publishes no
            // mode, so it keeps the batch turn it has always had.
            if (hubCoordinator.sttLinked) {
                return if (SpeechInCatalog.streamsFromCatalog(selectedTextModel)) {
                    HubSttMode.STREAMING
                } else {
                    HubSttMode.NONE
                }
            }
            return SpeechInCatalog.hubModeForSelection(selectedSttModel)
        }
    val usesHubStt: Boolean get() = hubSttMode != HubSttMode.NONE

    /** True when speech-in streams partial tokens directly into the composer (Sherpa ONNX or Platform SpeechRecognizer). */
    val isStreamingStt: Boolean
        get() = (hubSttMode == HubSttMode.STREAMING) || (hubSttMode == HubSttMode.NONE && !hubCoordinator.sttLinked)

    /** True when speech-in is a batch job (Whisper or Linked center model throwaway turn) capped at 30s. */
    val isBatchStt: Boolean
        get() = (hubSttMode == HubSttMode.BATCH) ||
            (hubCoordinator.sttLinked && hubSttMode != HubSttMode.STREAMING)

    /** Local speech-in: Hub STT pack OR linked multimodal (Gemma) audio tensor path — not Sys/platform. */
    val hasLocalStt: Boolean get() = usesHubStt || hubCoordinator.sttLinked
    val isCloudAudioDegraded: Boolean get() = !hasLocalTts || !hasLocalStt

    init {
        inferenceCoordinator.sessionTrust = toolTrust
        inferenceCoordinator.confirmAction = { prompt -> awaitApproval(prompt) }
        inferenceCoordinator.onAlwaysApproveTool = { functionName ->
            updateToolSettings(SpokeTools.withAlwaysApproved(toolSettings, functionName, approved = true))
        }
        inferenceCoordinator.askUser = { prompt -> awaitAskUser(prompt) }
        inferenceCoordinator.onAskSettled = { pendingAsk = null }
        inferenceCoordinator.challengeTakeover = { prompt -> awaitWebChallenge(prompt) }
        inferenceCoordinator.settingsPort = settingsPort
        inferenceCoordinator.mcpManager = mcpManager
        inferenceCoordinator.platformToolManager = platformToolManager
        voiceCoordinator.bindSelectedTtsVoice { hubCoordinator.preferredTtsVoice }
        showMetrics = prefs.getBoolean("show_metrics", false)
        backgroundAnimations = prefs.getBoolean("background_animations", true)
        viewModelScope.launch {
            runCatching {
                themeStore.selectedThemeIdFlow.collect { id ->
                    selectedThemeId = id
                }
            }
        }
        compactCodeBlocks = prefs.getBoolean("compact_code_blocks", true)
        codeBlockThemeMode = org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.fromId(
            prefs.getString("code_block_theme", null),
        )
        allowWebInCodePreview = prefs.getBoolean(org.bindx.chat.tools.CanvasSmokePolicy.PREF_ALLOW_WEB_PREVIEW, false)
        refreshCanvasRevisions()
        autoNameChats = prefs.getBoolean("auto_name_chats", true)
        inferenceCoordinator.autoNameChats = autoNameChats
        finishInBackground = prefs.getBoolean("finish_in_background", false)
        inferenceCoordinator.finishInBackground = finishInBackground
        preservePriorThinkingMode = org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode.fromPref(
            prefs.getString("preserve_prior_thinking", null),
        )
        inferenceCoordinator.preservePriorThinkingMode = preservePriorThinkingMode
        autoCompress = prefs.getBoolean("auto_compress", true)
        compactionPrompt = prefs.getString(COMPACTION_PROMPT, "") ?: ""
        val storedSteps = prefs.getInt(PRESERVED_STEPS, 0)
        preservedSteps = CompactionSplit.clampPreserved(storedSteps)
        if (storedSteps != preservedSteps) {
            prefs.edit().putInt(PRESERVED_STEPS, preservedSteps).apply()
        }
        visionLocalTokenBudget = prefs.getInt("vision_local_token_budget", 0).coerceIn(0, 1024)
        visionCloudMaxEdge = prefs.getInt("vision_cloud_max_edge", 2048).coerceIn(512, 4096)
        includeTime = PromptCoordinator.includeTime(prefs)
        verboseTranscript = EndpointTogglePrefs.readLocalScope(prefs, TRANSCRIPT_VERBOSE, false)
        expandThinking = EndpointTogglePrefs.readLocalScope(prefs, THINKING_EXPANDED, false)
        customSystemPrompt = promptCoordinator.customSystemPrompt
        personaPresets = org.bindx.chat.viewmodel.coordinators.PersonaPresets.load(prefs)
        warnCloudSpeechFallback = privacyCoordinator.warnCloudSpeechFallback
        toolSettings = dropStaleWorkspace(SpokeTools.read(prefs))
        skills = SpokeSkills.read(prefs)
        skillsMasterMode = SpokeSkills.readMasterMode(prefs)
        syncMcpSnapshot()
        reconnectSavedMcpServers()
        cachedContextWindow = selectedTextModelId?.let { prefs.getInt(contextWindowPrefKey(it), 0) } ?: 0
        // preferredTtsVoice is now getter to hubCoordinator, which reads from prefs in checkHubInstallationAndConnect

        voiceCoordinator.initialize(
            hubClientProvider = { hubCoordinator.hubClient },
            sessionIdProvider = { sessionCoordinator.conversationTree.sessionId },
            hubSttEnabled = { usesHubStt },
            hubSttMode = { hubSttMode },
            preferredSttModelId = {
                if (hubCoordinator.sttLinked) {
                    selectedTextModel?.id ?: selectedSttModelId
                } else {
                    selectedSttModelId
                }
            },
            preferCaptureOnly = { hubCoordinator.sttLinked },
        ) { capturedText: String ->
            sendMessage(capturedText)
        }
        wireDictationStaging()
        voiceCoordinator.onHubStatusUpdate = { code, detailMsg ->
            hubParkingPhases = applyVoiceHubStatus(
                hubParkingPhases,
                code,
                detailMsg,
                ttsPaused = voiceCoordinator.ttsPlaybackState == TtsPlaybackState.PAUSED,
            )
        }
        voiceCoordinator.onBargeIn = {
            voicePlaybackCoordinator.stop()
            ttsPlayingNodeId = null
            stopGeneration()
        }
        hubCoordinator.onModelsReady = {
            refreshSelectedModelContextTuning()
            scheduleModelPreload(force = true)
        }
        checkHubInstallationAndConnect()
    }

    private fun onHubClientReadyInternal(client: BindXClient) {
        syncExposedHubState()
        refreshPlatformTools()
        // Re-initialize voice coordinator with new client
        voiceCoordinator.initialize(
            hubClientProvider = { hubCoordinator.hubClient },
            sessionIdProvider = { sessionCoordinator.conversationTree.sessionId },
            hubSttEnabled = { usesHubStt },
            hubSttMode = { hubSttMode },
            preferredSttModelId = {
                if (hubCoordinator.sttLinked) {
                    selectedTextModel?.id ?: selectedSttModelId
                } else {
                    selectedSttModelId
                }
            },
            preferCaptureOnly = { hubCoordinator.sttLinked },
        ) { capturedText: String ->
            sendMessage(capturedText)
        }
        wireDictationStaging()
        requestSuffixCount()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.ensureReady(org.bindx.chat.SpokeChatRecipe.RECIPE) }
        }
    }

    fun onResume() {
        inForeground = true
        org.bindx.chat.notifications.BackgroundTurnNotifier.cancelForSession(
            getApplication(),
            sessionCoordinator.conversationTree.sessionId,
        )
        hubCoordinator.onResume()
        syncExposedHubState()
        voiceCoordinator.resumeAfterCapture()
        if (preloadDeferred && !modalityPipelineOpen) {
            preloadDeferred = false
            scheduleModelPreload(force = true)
        }
    }

    fun onPause() {
        voiceCoordinator.onPause()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }

    fun onStop() {
        inForeground = false
        modelPreload.cancel()
        voiceCoordinator.onStop()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }

    fun checkHubInstallationAndConnect() {
        hubCoordinator.checkHubInstallationAndConnect(prefs)
        syncExposedHubState()
    }

    fun connectToHub() {
        hubCoordinator.connectToHub()
        syncExposedHubState()
    }

    private fun syncExposedHubState() {
        // Hub state is now direct getters to hubCoordinator, no need to copy
        // This fixes auto-selection - Compose observes hubCoordinator's mutableState directly
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
        warnCloudSpeechFallback = privacyCoordinator.warnCloudSpeechFallback
    }

    fun refreshAvailableModels() {
        hubCoordinator.refreshAvailableModels()
        syncExposedHubState()
    }

    fun selectTextModel(model: ModelOption) {
        activeLoadedContextTokens = model.loadedContextWindow
        contextTuningSnapshot = null
        growNoticeMessage = null
        lastNotifiedGrowWindow = 0
        showSplitNotice(hubCoordinator.selectTextModel(model, prefs))
        refreshSelectedModelContextTuning(model)
        scheduleModelPreload(force = true)
    }

    fun selectVisionModel(model: ModelOption) {
        showSplitNotice(hubCoordinator.selectVisionModel(model, prefs))
    }

    fun setVisionLinked(linked: Boolean) {
        showSplitNotice(hubCoordinator.setVisionLinked(linked, prefs))
    }

    fun setSttLinked(linked: Boolean) {
        hubCoordinator.setSttLinked(linked, prefs)
        scheduleModelPreload(force = false)
    }

    fun setTtsLinked(linked: Boolean) {
        hubCoordinator.setTtsLinked(linked, prefs)
        scheduleModelPreload(force = true)
    }

    private fun showSplitNotice(notice: String?) {
        if (notice.isNullOrBlank()) return
        Toast.makeText(getApplication(), notice, Toast.LENGTH_LONG).show()
    }

    fun selectSttModel(model: ModelOption) {
        hubCoordinator.selectSttModel(model, prefs)
        scheduleModelPreload(force = false)
    }

    fun selectImageGenModel(model: ModelOption) {
        hubCoordinator.selectImageGenModel(model, prefs)
    }

    fun dismissLowTierBanner() {
        showLowTierBanner = false
    }

    // Session delegation
    fun startNewChat() {
        clearSearchFocus()
        clearPendingNodeScroll()
        leaveChat()
        clearEditPromptForSessionChange()
        sessionCoordinator.startNewChat()
        refreshCanvasRevisions()
        suffixCountJob?.cancel()
        liveContextTokens = 0
        growNoticeMessage = null
        lastNotifiedGrowWindow = 0
    }
    fun loadSession(sessionId: String) {
        clearSearchFocus()
        clearPendingNodeScroll()
        if (sessionId != sessionCoordinator.conversationTree.sessionId) leaveChat()
        if (editingPromptNodeId != null) {
            if (sessionId != sessionCoordinator.conversationTree.sessionId) {
                clearEditPromptForSessionChange()
            } else {
                cancelEditPrompt()
            }
        }
        sessionCoordinator.loadSession(sessionId)
        refreshCanvasRevisions()
        liveContextTokens = 0
        growNoticeMessage = null
        lastNotifiedGrowWindow = 0
        InferenceTurnText.syncUserPrefill(sessionCoordinator.conversationTree)
        requestSuffixCount()
    }

    /** Drops this chat's trust. An in-flight turn cannot add hosts to the next chat. */
    private fun leaveChat() {
        val busy = pendingApproval != null ||
            pendingWebAccessExplainer ||
            locationPermissionDecision != null ||
            workspacePickDecision != null ||
            isGenerating
        if (pendingApproval != null) {
            pendingApproval = null
            approvalDecision?.cancel()
        }
        cancelPendingSkillGates()
        if (busy) stopGeneration()
        toolTrust.clear()
        trustedPreviewHosts = emptySet()
    }
    fun renameSession(sessionId: String, newTitle: String) = sessionCoordinator.renameSession(sessionId, newTitle)
    fun deleteSession(sessionId: String) {
        canvasStorage.delete(sessionId)
        sessionCoordinator.deleteSession(sessionId) { startNewChat() }
    }
    fun deleteSessions(sessionIds: Set<String>) {
        sessionIds.forEach { canvasStorage.delete(it) }
        sessionCoordinator.deleteSessions(sessionIds) { startNewChat() }
    }

    fun removePendingAttachment(id: String) = sessionCoordinator.removePendingAttachment(id)

    /** True when this chat has a cached document the Documents switch can offer. */
    fun chatHasCachedDocument(): Boolean {
        val ids = DocumentPrompt.idsIn(conversationTree, pendingAttachments)
        if (ids.isEmpty()) return false
        val store = DocumentStore(getApplication<Application>().filesDir)
        return ids.any { store.exists(it) }
    }
    fun copySessionText(sessionId: String, context: Context) = sessionCoordinator.copySessionText(sessionId)
    fun selectBranch(parentId: String?, branchIndex: Int) {
        if (editingPromptNodeId != null) cancelEditPrompt()
        sessionCoordinator.selectBranch(parentId, branchIndex)
        refreshCanvasRevisions()
        InferenceTurnText.syncUserPrefill(sessionCoordinator.conversationTree)
        liveContextTokens = 0
        requestSuffixCount()
    }
    fun refreshDisplayMessages() = displayRefreshCoalescer.flushNow()

    fun updateDraftImageParams(params: ImageGenerationParams?) {
        draftImageParams = params
        inferenceCoordinator.draftImageParams = params
    }

    fun openTreeViewer(sessionId: String) {
        val current = sessionCoordinator.conversationTree
        treeViewerTree = if (sessionId == current.sessionId) {
            current
        } else {
            sessionManager.loadSessionTree(sessionId)
        }
        treeViewerRefreshTick++
    }

    fun closeTreeViewer() {
        treeViewerTree = null
    }

    data class NodeScrollTarget(val nodeId: String, val nonce: Long)

    var pendingNodeScroll by mutableStateOf<NodeScrollTarget?>(null)
        private set
    private var nodeScrollNonce = 0L

    fun consumeNodeScroll(nonce: Long) {
        if (pendingNodeScroll?.nonce == nonce) {
            pendingNodeScroll = null
        }
    }

    private fun clearPendingNodeScroll() {
        pendingNodeScroll = null
    }

    fun switchTreeNode(nodeId: String) {
        val tree = treeViewerTree ?: return
        clearSearchFocus()
        clearPendingNodeScroll()
        if (editingPromptNodeId != null) cancelEditPrompt()
        if (tree.sessionId != sessionCoordinator.conversationTree.sessionId) {
            loadSession(tree.sessionId)
        }
        sessionCoordinator.conversationTree.activateNode(nodeId)
        sessionCoordinator.saveCurrentSession()
        sessionCoordinator.refreshDisplayMessages()
        InferenceTurnText.syncUserPrefill(sessionCoordinator.conversationTree)
        liveContextTokens = 0
        requestSuffixCount()
        treeViewerTree = null
        pendingNodeScroll = NodeScrollTarget(nodeId = nodeId, nonce = ++nodeScrollNonce)
    }

    fun renameTreeBranch(nodeId: String, name: String?) {
        val tree = treeViewerTree ?: return
        if (!tree.renameBranch(nodeId, name)) return
        sessionManager.saveSession(tree)
        if (tree.sessionId == sessionCoordinator.conversationTree.sessionId) {
            sessionCoordinator.refreshDisplayMessages()
        }
        treeViewerRefreshTick++
    }

    fun togglePinTreeBranch(nodeId: String) {
        val tree = treeViewerTree ?: return
        tree.togglePinBranch(nodeId)
        sessionManager.saveSession(tree)
        if (tree.sessionId == sessionCoordinator.conversationTree.sessionId) {
            sessionCoordinator.refreshDisplayMessages()
        }
        treeViewerRefreshTick++
    }

    fun unpinBranch(sessionId: String, nodeId: String) {
        val current = sessionCoordinator.conversationTree
        val tree = if (sessionId == current.sessionId) {
            current
        } else {
            sessionManager.loadSessionTree(sessionId) ?: return
        }
        if (!tree.unpinBranch(nodeId)) return
        sessionManager.saveSession(tree)
        if (treeViewerTree?.sessionId == sessionId && treeViewerTree !== tree) {
            treeViewerTree?.unpinBranch(nodeId)
        }
        if (sessionId == current.sessionId) {
            sessionCoordinator.refreshDisplayMessages()
        }
        treeViewerRefreshTick++
    }

    fun pruneTreeChildren(nodeId: String) {
        val tree = treeViewerTree ?: return
        if (tree.pruneChildren(nodeId) <= 0) return
        sessionManager.saveSession(tree)
        if (tree.sessionId == sessionCoordinator.conversationTree.sessionId) {
            sessionCoordinator.refreshDisplayMessages()
        }
        treeViewerRefreshTick++
    }

    fun deleteTreeBranch(nodeId: String) {
        val tree = treeViewerTree ?: return
        if (tree.deleteBranch(nodeId) <= 0) return
        sessionManager.saveSession(tree)
        if (tree.sessionId == sessionCoordinator.conversationTree.sessionId) {
            sessionCoordinator.refreshDisplayMessages()
        }
        treeViewerRefreshTick++
    }

    var activeSearchFocus by mutableStateOf<SearchHitFocus?>(null)
        private set
    private var searchHighlightClearJob: Job? = null

    private fun clearSearchFocus() {
        searchHighlightClearJob?.cancel()
        searchHighlightClearJob = null
        activeSearchFocus = null
    }

    suspend fun searchConversationsAsync(
        query: String,
        options: ConversationSearchOptions = ConversationSearchOptions(),
    ): List<ConversationSearchHit> {
        if (query.isBlank()) return emptyList()
        val sessions = sessionsList.toList()
        val currentId = sessionCoordinator.conversationTree.sessionId
        val currentJson = sessionCoordinator.conversationTree.toJson()
        return withContext(Dispatchers.Default) {
            ConversationSearch.search(query, sessions, options) { id ->
                coroutineContext.ensureActive()
                if (id == currentId) ConversationTree.fromJson(currentJson) else sessionManager.loadSessionTree(id)
            }
        }
    }

    suspend fun loadPinnedBranchesAsync(): List<PinnedBranchEntry> {
        val sessions = sessionsList.toList()
        val currentId = sessionCoordinator.conversationTree.sessionId
        val currentJson = sessionCoordinator.conversationTree.toJson()
        return withContext(Dispatchers.Default) {
            val out = mutableListOf<PinnedBranchEntry>()
            for (s in sessions) {
                coroutineContext.ensureActive()
                val tree = if (s.id == currentId) ConversationTree.fromJson(currentJson) else sessionManager.loadSessionTree(s.id)
                if (tree != null) {
                    for (node in tree.pinnedNodes()) {
                        val label = node.branchName?.takeIf { it.isNotBlank() }
                            ?: node.text.replace(Regex("\\s+"), " ").trim().take(48).ifBlank { "Pinned branch" }
                        out += PinnedBranchEntry(s.id, s.title, node.id, label)
                    }
                }
            }
            out
        }
    }

    fun openSearchHit(hit: ConversationSearchHit) {
        clearSearchFocus()
        clearPendingNodeScroll()
        if (hit.sessionId != sessionCoordinator.conversationTree.sessionId) {
            loadSession(hit.sessionId)
        }
        val nodeId = hit.nodeId
        if (nodeId != null) {
            sessionCoordinator.conversationTree.activateNode(nodeId)
            sessionCoordinator.saveCurrentSession()
            sessionCoordinator.refreshDisplayMessages()
            InferenceTurnText.syncUserPrefill(sessionCoordinator.conversationTree)
            liveContextTokens = 0
            requestSuffixCount()
            val focus = SearchHitFocus(
                sessionId = hit.sessionId,
                nodeId = nodeId,
                query = hit.matchedQuery,
                matchKind = hit.matchKind,
                toolRoundId = hit.toolRoundId,
                toolRoundIndex = hit.toolRoundIndex,
            )
            activeSearchFocus = focus
            searchHighlightClearJob = viewModelScope.launch {
                delay(5_000L)
                if (activeSearchFocus?.nonce == focus.nonce) {
                    activeSearchFocus = null
                }
            }
        }
    }

    fun openSearchHit(sessionId: String, nodeId: String?) {
        clearSearchFocus()
        clearPendingNodeScroll()
        if (sessionId != sessionCoordinator.conversationTree.sessionId) {
            loadSession(sessionId)
        }
        if (nodeId != null) {
            sessionCoordinator.conversationTree.activateNode(nodeId)
            sessionCoordinator.saveCurrentSession()
            sessionCoordinator.refreshDisplayMessages()
            InferenceTurnText.syncUserPrefill(sessionCoordinator.conversationTree)
            liveContextTokens = 0
            requestSuffixCount()
            val focus = SearchHitFocus(
                sessionId = sessionId,
                nodeId = nodeId,
                query = "",
                matchKind = SearchMatchKind.BRANCH_NAME,
            )
            activeSearchFocus = focus
            searchHighlightClearJob = viewModelScope.launch {
                delay(1_500L)
                if (activeSearchFocus?.nonce == focus.nonce) {
                    activeSearchFocus = null
                }
            }
        }
    }
    fun compressActiveContext() {
        if (isGenerating) return
        val tree = sessionCoordinator.conversationTree
        if (tree.foldAnchorRootsIntoThread()) {
            sessionCoordinator.saveCurrentSession()
            sessionCoordinator.refreshDisplayMessages()
        }
        val plan = CompactionSplit.plan(
            messages = tree.getActiveDisplayThread().map { item ->
                CompactionMessage(item.node.id, item.node.sender, item.node.text, item.node.route)
            },
            preservedSteps = preservedSteps,
            savedPrompt = compactionPrompt,
        )
        if (!plan.sendsToModel) return
        val model = selectedTextModel
        val client = hubCoordinator.hubClient
        if (model == null || client == null) {
            Toast.makeText(getApplication(), "Connect a text model before compacting.", Toast.LENGTH_SHORT).show()
            return
        }
        val sessionId = tree.sessionId
        val request = CompactionTurn.request(plan.requestText, model, tree)
        Log.i(
            TAG,
            "TEST_SPOKE_COMPACT model=${model.id} cloud=${model.isCloud} " +
                "summarized=${plan.summarized.size} preserved=${plan.preserved.size} " +
                "trailing=${plan.trailingUnanswered != null}",
        )
        modelPreload.yieldToChat()
        onInferenceGenerationStateChanged(true)
        activeInferenceModality = Modality.TEXT_LLM
        inferenceCoordinator.launchTurn(viewModelScope) {
            val job = coroutineContext[Job]
            try {
                val summary = inferenceCoordinator.runCompaction(client, request, ::applyStreamParking)
                if (sessionCoordinator.conversationTree.sessionId != sessionId) return@launchTurn
                if (summary.isBlank()) {
                    Toast.makeText(getApplication(), "Compaction failed.", Toast.LENGTH_SHORT).show()
                } else {
                    val inserted = sessionCoordinator.conversationTree.insertCompactionAnchor(summary, plan.moveUnderId)
                    if (inserted == null) {
                        Toast.makeText(getApplication(), "Compaction failed.", Toast.LENGTH_SHORT).show()
                    } else {
                        sessionCoordinator.saveCurrentSession()
                        sessionCoordinator.refreshDisplayMessages()
                        Toast.makeText(getApplication(), "Context compressed into memory anchor", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: TimeoutCancellationException) {
                Toast.makeText(getApplication(), "Compaction failed.", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "TEST_SPOKE_COMPACT_FAIL ${e.message}")
                Toast.makeText(getApplication(), "Compaction failed.", Toast.LENGTH_SHORT).show()
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (inferenceCoordinator.activeJob === job) {
                        onInferenceGenerationStateChanged(false)
                    }
                }
            }
            if (sessionCoordinator.conversationTree.sessionId == sessionId) requestSuffixCount()
        }
    }

    /** Display refresh during inference. The gauge follows runtime context counts. */
    private fun onInferenceDisplayRefresh() {
        displayRefreshCoalescer.request()
    }

    private fun onInferenceGenerationStateChanged(generating: Boolean) {
        isGenerating = generating
        if (generating) suffixCountJob?.cancel()
        if (!generating) {
            displayRefreshCoalescer.flushNow()
            activeInferenceModality = null
            applyStreamParking(null)
            scheduleModelPreload(force = false)
            if (org.bindx.chat.notifications.shouldNotifyBackgroundEvent(
                    finishInBackground = finishInBackground,
                    inForeground = inForeground,
                    kind = org.bindx.chat.notifications.BackgroundNotificationKind.REPLY_FINISHED,
                )
            ) {
                val tree = sessionCoordinator.conversationTree
                val lastAi = tree.findLastNode()?.takeIf { it.sender == "AI" }
                val preview = lastAi?.text?.takeIf { it.isNotBlank() }
                    ?: if (lastAi?.generatedImageUri != null) "Generated image ready." else "Reply finished."
                org.bindx.chat.notifications.BackgroundTurnNotifier.notifyReplyFinished(
                    context = getApplication(),
                    sessionId = tree.sessionId,
                    chatTitle = tree.title,
                    preview = preview,
                )
            }
        }
    }

    fun publishRuntimeContext(count: Int) {
        if (count < 0) return
        suffixCountJob?.cancel()
        liveContextTokens = count
        logGauge("engine_publish", "count=$count")
    }

    internal fun handleCompletedStats(stats: InferenceStats) {
        if (stats.loadedContextTokens > 0) {
            activeLoadedContextTokens = stats.loadedContextTokens
            selectedTextModel?.id?.let { persistContextWindow(it, effectiveContextWindow) }
        }
        if (stats.contextGrew && stats.loadedContextTokens > 0 && lastNotifiedGrowWindow != stats.loadedContextTokens) {
            lastNotifiedGrowWindow = stats.loadedContextTokens
            growNoticeMessage = formatContextGrewNotice(stats.loadedContextTokens)
        }
    }

    private fun refreshSelectedModelContextTuning(targetModel: ModelOption? = selectedTextModel) {
        val model = targetModel ?: return
        if (!model.isCloud && model.loadedContextWindow > 0 && activeLoadedContextTokens <= 0) {
            activeLoadedContextTokens = model.loadedContextWindow
        }
        persistContextWindow(model.id, effectiveContextWindow)
        val client = hubCoordinator.hubClient ?: return
        val requestedId = model.id
        viewModelScope.launch {
            val snapshot = client.getModelContextTuning(requestedId) ?: return@launch
            if (selectedTextModel?.id == requestedId) {
                contextTuningSnapshot = snapshot
                if (!snapshot.isCloud && snapshot.loadedContextTokens > 0) {
                    activeLoadedContextTokens = snapshot.loadedContextTokens
                }
                persistContextWindow(requestedId, effectiveContextWindow)
            }
        }
    }

    private fun persistContextWindow(modelId: String, window: Int) {
        if (window <= 0) return
        cachedContextWindow = window
        prefs.edit().putInt(contextWindowPrefKey(modelId), window).apply()
    }

    private fun contextWindowPrefKey(modelId: String): String = "last_context_window_$modelId"

    fun consumeGrowNotice() {
        growNoticeMessage = null
    }

    fun openContextCapacityDialog() {
        showContextCapacityDialog = true
        val model = selectedTextModel ?: return
        val client = hubCoordinator.hubClient ?: return
        val requestedId = model.id
        isLoadingContextTuning = true
        viewModelScope.launch {
            try {
                val snapshot = client.getModelContextTuning(requestedId)
                if (selectedTextModel?.id == requestedId && snapshot != null) {
                    contextTuningSnapshot = snapshot
                    if (!snapshot.isCloud && snapshot.loadedContextTokens > 0) {
                        activeLoadedContextTokens = snapshot.loadedContextTokens
                    }
                }
            } finally {
                if (selectedTextModel?.id == requestedId || !showContextCapacityDialog) {
                    isLoadingContextTuning = false
                }
            }
        }
    }

    fun dismissContextCapacityDialog() {
        showContextCapacityDialog = false
    }

    /** Computes the four-category context breakdown for [SpokeContextCapacityDialog] (`SPOKE-21`). */
    fun contextBreakdown(): ContextTokenBreakdown {
        val branch = sessionCoordinator.conversationTree.getActiveDisplayThread().map { it.node }
        val textModel = selectedTextModel
        val isLocalModel = textModel?.isCloud != true
        val offeredToolsChars = if (!toolsSupported || !SpokeTools.isMasterActive(toolSettings, isLocalModel)) {
            0
        } else {
            val builtIns = SpokeTools.offered(
                settings = toolSettings,
                templateSupportsTools = true,
                pictures = PictureTools.availability(availableModels, textModel, selectedVisionModelId),
                factsInPrompt = factsInPrompt,
                contextTokens = effectiveContextWindow,
                localModel = isLocalModel,
                documentsInChat = chatHasCachedDocument(),
            )
            val seen = builtIns.mapTo(HashSet()) { it.functionName }
            val extraSkills = SpokeSkills.offeredTools(
                skills = skills,
                masterMode = skillsMasterMode,
                localModel = isLocalModel,
            )
            val extraMcp = McpManager.offeredTools(
                servers = mcpServers,
                states = mcpStates,
                masterEnabled = true,
                webAccess = SpokeTools.isWebAccessActive(toolSettings, isLocalModel),
                localModel = isLocalModel,
            )
            val extraPlatform = platformToolManager.offeredTools(
                masterEnabled = true,
                webAccess = SpokeTools.isWebAccessActive(toolSettings, isLocalModel),
                localModel = isLocalModel,
            )
            val extras = (extraSkills + extraMcp + extraPlatform).filter { seen.add(it.functionName) }
            (builtIns + extras).sumOf { ToolTokenEstimator.offeredToolCost(it).chars }
        }
        val withFacts = RememberedFacts(
            File(getApplication<Application>().filesDir, RememberedFacts.FILE_NAME),
        ).appendPrompt(customSystemPrompt, includeDates = includeTime)
        val baseSystem = if (includeTime) {
            val chatStartedAt = branch.firstOrNull()?.timestamp ?: sessionCoordinator.conversationTree.createdAt
            ClockTool.appendDateToSystem(withFacts, System.currentTimeMillis(), chatStartedAt)
        } else {
            withFacts
        }
        val settingsSkillOffered = SpokeTools.isMasterActive(toolSettings, isLocalModel) &&
            skillsMasterMode.isActive(isLocalModel) &&
            SpokeSkills.findEnabledSkill(SpokeSkills.SETTINGS_FUNCTION_NAME, skills, localModel = isLocalModel) != null
        val effectiveSystem = if (toolsSupported) {
            ApiOnlyToolsPrompt.appendPrompt(
                baseSystemPrompt = baseSystem,
                settings = toolSettings,
                mcpServers = mcpServers,
                mcpStates = mcpStates,
                localModel = isLocalModel,
                settingsSkillOffered = settingsSkillOffered,
            )
        } else {
            baseSystem
        }
        return computeContextBreakdown(
            activeBranch = branch,
            systemPrompt = effectiveSystem,
            offeredToolsChars = offeredToolsChars,
            usedTokens = liveContextTokens,
            windowTokens = effectiveContextWindow,
            includePriorThinking = preservePriorThinkingMode.isEnabledFor(isCloudModel = !isLocalModel),
        )
    }

    fun saveContextCapacity(contextTokens: Int, growToCeiling: Boolean) {
        val model = selectedTextModel ?: return
        val client = hubCoordinator.hubClient ?: return
        val requestedId = model.id
        isSavingContextTuning = true
        viewModelScope.launch {
            try {
                val updated = client.setModelContextTuning(requestedId, contextTokens, growToCeiling)
                if (updated != null && selectedTextModel?.id == requestedId) {
                    contextTuningSnapshot = updated
                    if (!updated.isCloud && updated.loadedContextTokens > 0) {
                        activeLoadedContextTokens = updated.loadedContextTokens
                    } else if (updated.loadedContextTokens == 0) {
                        activeLoadedContextTokens = 0
                    }
                    persistContextWindow(requestedId, effectiveContextWindow)
                    hubCoordinator.refreshAvailableModels()
                    showContextCapacityDialog = false
                }
            } finally {
                isSavingContextTuning = false
            }
        }
    }

    /** One line each time the gauge value is set from somewhere other than a live beat. */
    private fun logGauge(source: String, detail: String) {
        Log.i(
            TAG,
            "TEST_SPOKE_CTX_GAUGE source=$source tokens=$liveContextTokens " +
                "max=${selectedTextModel?.contextWindow} model=${selectedTextModel?.name} $detail " +
                InferenceTurnText.describeStoredContext(sessionCoordinator.conversationTree),
        )
    }

    private fun requestSuffixCount() {
        suffixCountJob?.cancel()
        if (isGenerating || sessionCoordinator.conversationTree.nodes.values.any { it.isGenerating }) return
        // The engine's own total for the last reply wins. The text count is only the estimate before one exists.
        val stored = InferenceTurnText.storedContextTokens(sessionCoordinator.conversationTree)
        if (stored > 0) {
            liveContextTokens = stored
            logGauge("stored", "")
            return
        }
        val text = InferenceTurnText.contextSuffixForCount(
            sessionCoordinator.conversationTree,
            promptCoordinator.effectiveSystemPromptForRequest(),
        )
        if (text.isBlank()) {
            liveContextTokens = 0
            logGauge("none_blank_thread", "")
            return
        }
        logGauge("estimate_pending", "storedWas0 suffixChars=${text.length}")
        val client = hubCoordinator.hubClient
        suffixCountJob = viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                client?.countContextSuffix(text) ?: -1
            }
            if (count >= 0) liveContextTokens = count
            logGauge(if (count >= 0) "estimate" else "estimate_failed", "count=$count")
        }
    }

    // Attachments - force lazy init
    val videoPromptRequest: AttachmentCoordinator.VideoPromptRequest?
        get() = attachmentCoordinator.videoPromptRequest

    fun clearVideoPrompt() = attachmentCoordinator.clearVideoPrompt()

    fun applyVideoConfig(uri: android.net.Uri, name: String, config: org.bindx.runtime.common.attachment.VideoSamplingConfig) {
        attachmentCoordinator.clearVideoPrompt()
        attachmentCoordinator.handleVideoUri(uri, name, config)
    }

    fun handlePickedUri(uri: android.net.Uri) {
        viewModelScope.launch { attachmentCoordinator.handlePickedUri(uri) }
    }

    fun handleDocumentUri(uri: android.net.Uri) {
        viewModelScope.launch { attachmentCoordinator.handleDocumentUri(uri) }
    }
    fun handleImageUri(uri: android.net.Uri, fromCamera: Boolean = false) = attachmentCoordinator.handleImageUri(uri, fromCamera)
    fun handleImageUris(uris: List<android.net.Uri>) {
        viewModelScope.launch { attachmentCoordinator.handleImageUris(uris) }
    }
    fun noteLeavingForCapture() = voiceCoordinator.noteLeavingForCapture()
    fun cancelLeavingForCapture() = voiceCoordinator.cancelLeavingForCapture()

    // Capability dialogs
    fun showMissingCapabilityDialog(modality: String, reason: String) {
        missingCapabilityModality = modality
        missingCapabilityReason = reason
    }
    fun dismissMissingCapabilityDialog() {
        missingCapabilityModality = null
        missingCapabilityReason = null
    }

    fun isManagerInstalled(context: Context = getApplication()): Boolean = org.bindx.client.BindXClient.isManagerInstalled(context)

    fun downloadModelFromManager(modality: String, context: Context = getApplication()) {
        val success = org.bindx.client.BindXClient.openModelDownload(
            context = context,
            modality = modality,
            callingAppName = "Spoke Chat",
        )
        if (!success) {
            requestModalityFromHub(modality, context)
        }
    }

    fun requestModalityFromHub(modality: String, context: Context = getApplication()) {
        val intent = Intent("org.bindx.runtime.action.REQUEST_CAPABILITY").apply {
            setPackage("org.bindx.runtime")
            putExtra("EXTRA_MODALITY", modality)
            putExtra("EXTRA_CALLING_APP", "Spoke Chat")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.packageManager.getLaunchIntentForPackage("org.bindx.runtime")?.let { context.startActivity(it) }
        }
    }

    private fun wireDictationStaging() {
        voiceCoordinator.onDictationStaged = { staged, wav ->
            finalizeComposerDictation(staged)
            // Sprint 24 Task 5: with "Attach recording" off the clip is never staged, so neither the composer
            // nor the sent bubble shows an audio card; the transcript alone goes into the message.
            if (wav != null && includeDictationAudio) {
                attachmentCoordinator.attachDictationWav(wav)
            } else if (wav != null) {
                Log.i("SpokeChat", "TEST_DICTATION_WAV_NOT_ATTACHED bytes=${wav.size}")
            }
        }
        voiceCoordinator.onDictationFailed = { message ->
            // Recording or transcription failed: rollback composer if live streaming was active.
            dictationBaseField?.let { composerField = it }
            dictationAnchor = null
            dictationBaseField = null
            Log.w("SpokeChat", "TEST_DICTATION_FAILED $message")
            Toast.makeText(getApplication(), "Dictation: $message", Toast.LENGTH_LONG).show()
        }
        voiceCoordinator.onDictationPartial = { partial ->
            if (isStreamingStt) {
                applyDictationPartial(partial)
            }
        }
        voiceCoordinator.onVoiceSpeechInFailed = { message ->
            // Fail fast: say why speech-in failed (e.g. model not installed) instead of switching models.
            Log.w("SpokeChat", "TEST_VOICE_STT_FAILED $message")
            Toast.makeText(getApplication(), "Speech-in: $message", Toast.LENGTH_LONG).show()
        }
        voiceCoordinator.onReadAloudFailed = { message ->
            // Fail fast: the read-aloud stopped; say why instead of speaking with Android's voice.
            Log.w("SpokeChat", "TEST_READ_ALOUD_FAILED $message")
            Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show()
        }
    }

    // Voice delegation with privacy
    fun toggleVoiceListening(hasMicPermission: Boolean, requestPermission: () -> Unit) {
        privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay) {
            voiceCoordinator.toggleVoiceListening(isHubInstalled, hasMicPermission, requestPermission)
        }
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
    }

    /** Composer mic: Gboard-style hold-for-review (stages text + clip; no auto-send). */
    fun toggleDictation(hasMicPermission: Boolean, requestPermission: () -> Unit) {
        if (!isDictating && !isTranscribingDictation) {
            dictationBaseField = composerField
            dictationAnchor = DictationComposer.createAnchor(
                composerField.text,
                composerField.selection.start,
                composerField.selection.end,
            )
        }
        privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay) {
            voiceCoordinator.toggleDictation(isHubInstalled, hasMicPermission, requestPermission)
        }
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
    }

    /** Cancel the dictation transcription (the composer status line); the same as tapping the pulsing mic. */
    fun cancelDictationTranscription() {
        dictationBaseField?.let { composerField = it }
        dictationAnchor = null
        dictationBaseField = null
        voiceCoordinator.cancelDictationTranscription()
    }

    private fun applyDictationPartial(partial: String) {
        val anchor = dictationAnchor ?: return
        val inserted = anchor.apply(partial) ?: return
        dictationAnchor = anchor.advanced(partial, inserted)
        composerField = TextFieldValue(inserted.text, selection = TextRange(inserted.cursor))
    }

    private fun finalizeComposerDictation(staged: String) {
        val anchor = dictationAnchor
        if (anchor != null) {
            val inserted = anchor.apply(staged)
            if (inserted != null) {
                composerField = TextFieldValue(inserted.text, selection = TextRange(inserted.cursor))
            } else {
                dictationBaseField?.let { composerField = it }
            }
            dictationAnchor = null
            dictationBaseField = null
        } else {
            insertComposerDictation(staged)
        }
    }

    /** [text] inserted at the composer's caret, or over its selection; the caret goes after it. */
    fun insertComposerDictation(text: String) {
        val field = composerField
        val inserted = DictationComposer.insert(field.text, field.selection.start, field.selection.end, text) ?: return
        composerField = TextFieldValue(inserted.text, selection = TextRange(inserted.cursor))
        Log.i("SpokeChat", "TEST_DICTATION_INSERTED chars=${text.trim().length} at=${field.selection.min}")
    }

    fun updateComposerText(value: String) {
        // Preserve caret when the user is typing; only replace text.
        val sel = composerField.selection
        val clamped = TextRange(
            sel.start.coerceIn(0, value.length),
            sel.end.coerceIn(0, value.length),
        )
        composerField = TextFieldValue(value, selection = clamped)
        pendingQuotes = org.bindx.chat.data.InlineQuoteCodec.reconcileQuotes(value, pendingQuotes)
    }

    fun updateComposerField(value: TextFieldValue) {
        composerField = value
        pendingQuotes = org.bindx.chat.data.InlineQuoteCodec.reconcileQuotes(value.text, pendingQuotes)
        // A keystroke during dictation must not treat the live transcript as text the user typed.
        // Characters outside that span stay put. The next partial still replaces only the spoken words.
        val anchor = dictationAnchor
        if ((isDictating || isTranscribingDictation) && anchor != null) {
            dictationBaseField = value
            dictationAnchor = anchor.afterUserEdit(value.text, value.selection.start, value.selection.end)
        }
    }

    fun insertQuoteAtCursor(quotedText: String, sourceNodeId: String? = null) {
        val (updatedField, updatedQuotes) = org.bindx.chat.data.InlineQuoteCodec.insertQuote(
            field = composerField,
            existing = pendingQuotes,
            quotedText = quotedText,
            sourceNodeId = sourceNodeId,
        )
        composerField = updatedField
        pendingQuotes = updatedQuotes
    }

    fun removePendingQuote(quoteId: String) {
        val (updatedField, updatedQuotes) = org.bindx.chat.data.InlineQuoteCodec.removeQuote(
            field = composerField,
            existing = pendingQuotes,
            quoteId = quoteId,
        )
        composerField = updatedField
        pendingQuotes = updatedQuotes
    }

    fun beginEditPrompt(nodeId: String) {
        val target = sessionCoordinator.conversationTree.nodes[nodeId] ?: return
        if (isGenerating) stopGeneration()
        if (isDictating || isTranscribingDictation) cancelDictationTranscription()
        if (editingPromptNodeId == null) {
            editSavedDraftField = composerField
            editSavedDraftAttachments = sessionCoordinator.pendingAttachments.toList()
            editSavedDraftQuotes = pendingQuotes
        } else {
            val savedDocIds = editSavedDraftAttachments.mapNotNull { it.docId }.toSet()
            val abandonedDocIds = sessionCoordinator.pendingAttachments
                .mapNotNull { it.docId }
                .filter { it !in savedDocIds }
            sessionCoordinator.pendingAttachments.clear()
            sessionCoordinator.releaseUnreferencedDocuments(abandonedDocIds)
        }
        editingPromptNodeId = nodeId
        val (draftText, draftQuotes) = org.bindx.chat.data.InlineQuoteCodec.toComposerDraft(target.text, target.quotes)
        composerField = TextFieldValue(draftText, selection = TextRange(draftText.length))
        pendingQuotes = draftQuotes
        sessionCoordinator.pendingAttachments.clear()
        sessionCoordinator.pendingAttachments.addAll(target.attachments)
    }

    fun cancelEditPrompt() {
        if (editingPromptNodeId == null) return
        if (isDictating || isTranscribingDictation) cancelDictationTranscription()
        val abandonedDocIds = sessionCoordinator.pendingAttachments.mapNotNull { it.docId }
        val savedAttachments = editSavedDraftAttachments
        composerField = editSavedDraftField ?: TextFieldValue("")
        pendingQuotes = editSavedDraftQuotes
        sessionCoordinator.pendingAttachments.clear()
        sessionCoordinator.pendingAttachments.addAll(savedAttachments)
        editingPromptNodeId = null
        editSavedDraftField = null
        editSavedDraftAttachments = emptyList()
        editSavedDraftQuotes = emptyList()
        sessionCoordinator.releaseUnreferencedDocuments(abandonedDocIds)
    }

    private fun clearEditPromptForSessionChange() {
        if (editingPromptNodeId == null) return
        if (isDictating || isTranscribingDictation) cancelDictationTranscription()
        val savedDocIds = editSavedDraftAttachments.mapNotNull { it.docId }
        editingPromptNodeId = null
        editSavedDraftField = null
        editSavedDraftAttachments = emptyList()
        editSavedDraftQuotes = emptyList()
        composerField = TextFieldValue("")
        pendingQuotes = emptyList()
        sessionCoordinator.releaseUnreferencedDocuments(savedDocIds)
    }

    fun updateIncludeDictationAudio(enabled: Boolean) {
        includeDictationAudio = enabled
        prefs.edit().putBoolean("include_dictation_audio", enabled).apply()
    }
    fun acceptPrivacyDegradation(dontAskAgain: Boolean) {
        privacyCoordinator.acceptPrivacyDegradation(dontAskAgain) {
            showPrivacyDegradationDialog = false
        }
        warnCloudSpeechFallback = privacyCoordinator.warnCloudSpeechFallback
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
    }
    fun dismissPrivacyDegradation() {
        privacyCoordinator.dismissPrivacyDegradation()
        showPrivacyDegradationDialog = false
    }
    fun openBindXForAudioUpgrade() {
        privacyCoordinator.clearPending()
        showPrivacyDegradationDialog = false
        val modality: String = when {
            !hasLocalTts -> Modality.TTS
            !usesHubStt -> Modality.STT
            else -> Modality.TTS
        }
        requestModalityFromHub(modality)
    }
    fun setWarnCloudSpeechFallbackSetting(enabled: Boolean) {
        privacyCoordinator.setWarnCloudSpeechFallbackSetting(enabled)
        warnCloudSpeechFallback = privacyCoordinator.warnCloudSpeechFallback
    }
    fun startVoiceMode() = voiceCoordinator.startVoiceMode(isHubInstalled)
    fun stopVoiceMode() {
        voiceCoordinator.stopVoiceMode()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }
    fun interruptVoicePlayback() {
        voiceCoordinator.interruptPlayback()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }
    fun toggleVoiceMic() = voiceCoordinator.toggleMic()
    fun injectStreamingSpeechFixture(wavPath: String? = null) = voiceCoordinator.injectStreamingSpeechFixture(wavPath)
    fun injectSpeechInFixture(wavPath: String, modelId: String?) = voiceCoordinator.injectSpeechInFixture(wavPath, modelId)
    fun simulateVoiceTurn(prompt: String) = voiceCoordinator.simulateVoiceTurn(prompt, isHubInstalled)

    fun testVisionTurn(imagePath: String, prompt: String, newChat: Boolean = true) {
        stopGeneration()
        if (newChat) startNewChat()
        viewModelScope.launch {
            val file = java.io.File(imagePath)
            if (!file.exists()) {
                Log.w(TAG, "TEST_VISION_TURN_ERROR code=404 msg=Image not found: $imagePath")
                return@launch
            }
            Log.i(TAG, "TEST_VISION_TURN_START path=$imagePath prompt=${prompt.replace('\n', ' ').take(120)}")
            withContext(Dispatchers.IO) {
                attachmentCoordinator.handleImageUri(android.net.Uri.fromFile(file))
            }
            sendMessage(prompt)
        }
    }
    fun testHubSttTurn(phrase: String) {
        stopGeneration()
        voiceCoordinator.testHubSttTurn(phrase, isHubInstalled, preferredTtsVoice)
    }
    fun testPlatformSttFallback(phrase: String) {
        stopGeneration()
        voiceCoordinator.stopVoiceMode()
        privacyCoordinator.enablePlatformSttTestMode()
        Log.i(TAG, "TEST_PRIVACY_SHOWN: hasLocalStt=$hasLocalStt hasLocalTts=$hasLocalTts usesHubStt=$usesHubStt degraded=$isCloudAudioDegraded")
        privacyCoordinator.requestVoiceActionWithPrivacyCheck(false) {
            simulateVoiceTurn(phrase)
        }
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
        viewModelScope.launch {
            delay(500)
            if (showPrivacyDegradationDialog) acceptPrivacyDegradation(false)
        }
    }
    fun setTtsVoice(voiceId: String?) {
        hubCoordinator.setTtsVoice(voiceId, prefs)
        refreshSavedTtsSpeed()
        scheduleModelPreload(force = true)
    }

    fun refreshSavedTtsSpeed() {
        val voiceId = preferredTtsVoice ?: SpeechInCatalog.PLATFORM_TTS_ID
        val loaded = runCatching { TtsOptionsPrefs.load(getApplication(), voiceId).speed }.getOrNull()
        val clamped = TtsRuleOptions.clampSpeed(loaded ?: TtsRuleOptions.DEFAULT_SPEED)
        savedTtsSpeed = clamped
        voiceCoordinator.setLivePlaybackSpeed(clamped)
    }

    fun updateTtsSpeed(speed: Float) {
        val clamped = TtsRuleOptions.quantizeSpeed(speed)
        val voiceId = preferredTtsVoice ?: SpeechInCatalog.PLATFORM_TTS_ID
        val current = TtsOptionsPrefs.load(getApplication(), voiceId)
        TtsOptionsPrefs.save(getApplication(), voiceId, current.copy(speed = clamped))
        savedTtsSpeed = clamped
        voiceCoordinator.setLivePlaybackSpeed(clamped)
    }
    fun speak(text: String, voice: String? = null, onDone: (() -> Unit)? = null) = voicePlaybackCoordinator.speak(text, voice, onDone)
    fun toggleSpeakMessage(nodeId: String, text: String) {
        runSpeakAction {
            if (isGeneratingReply(nodeId)) {
                toggleLiveReplySpeak(nodeId, text)
            } else {
                voicePlaybackCoordinator.toggleSpeakMessage(nodeId, text)
                ttsPlayingNodeId = voicePlaybackCoordinator.ttsPlayingNodeId
            }
        }
    }
    fun speakSelectedPassage(nodeId: String?, sanitizedText: String) {
        if (sanitizedText.isBlank()) return
        runSpeakAction {
            val targetId = nodeId ?: "selection"
            voicePlaybackCoordinator.restartSpeakMessage(targetId, sanitizedText)
            ttsPlayingNodeId = targetId
        }
    }

    fun restartSpeakMessage(nodeId: String, text: String) {
        runSpeakAction {
            if (isGeneratingReply(nodeId)) {
                inferenceOrchestrator.armLiveReplySpeak(nodeId, liveReplySeed(nodeId, text), restart = true) { id ->
                    voicePlaybackCoordinator.setPlayingNode(id)
                    ttsPlayingNodeId = id
                }
            } else {
                voicePlaybackCoordinator.restartSpeakMessage(nodeId, text)
                ttsPlayingNodeId = nodeId
            }
        }
    }

    private fun runSpeakAction(action: () -> Unit) {
        if (!hasLocalTts && warnCloudSpeechFallback) {
            privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay, action)
            showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
        } else {
            action()
        }
    }

    private fun isGeneratingReply(nodeId: String): Boolean = sessionCoordinator.conversationTree.nodes[nodeId]?.isGenerating == true

    /** Button text, plus any answer tokens that landed after that text was composed. */
    private fun liveReplySeed(nodeId: String, buttonText: String): String {
        val latest = sessionCoordinator.conversationTree.nodes[nodeId]?.text.orEmpty()
        return if (buttonText.contains(latest)) buttonText else latest
    }

    private fun toggleLiveReplySpeak(nodeId: String, text: String) {
        val playingThis = voicePlaybackCoordinator.ttsPlayingNodeId == nodeId
        when (speakerTap(voiceCoordinator.ttsPlaybackState, playingThis)) {
            SpeakerTap.PAUSE -> {
                voiceCoordinator.audioAssistant?.pauseSpeaking()
                return
            }

            SpeakerTap.RESUME -> {
                voiceCoordinator.audioAssistant?.resumeSpeaking()
                return
            }

            SpeakerTap.KEEP -> return

            SpeakerTap.SPEAK -> Unit
        }
        inferenceOrchestrator.armLiveReplySpeak(nodeId, liveReplySeed(nodeId, text), restart = false) { id ->
            voicePlaybackCoordinator.setPlayingNode(id)
            ttsPlayingNodeId = id
        }
    }
    fun postAssistantSpeech(text: String, userPrompt: String? = null, voice: String? = null) {
        voicePlaybackCoordinator.postAssistantSpeech(sessionCoordinator.conversationTree, text, userPrompt, voice, { sessionCoordinator.refreshDisplayMessages() }, { sessionCoordinator.saveCurrentSession() })
    }

    fun stopGeneration() {
        cancelPendingSkillGates()
        inferenceOrchestrator.cancel()
        isGenerating = false
        activeInferenceModality = null
        // Fix: finalize any nodes still marked as generating
        // This prevents spinner/thinking stuck when reloading from history
        val tree = sessionCoordinator.conversationTree
        var needsSave = false
        tree.nodes.values.filter { it.isGenerating }.forEach { node ->
            node.isGenerating = false
            node.isError = false
            node.text = textAfterUserStop(node.text)
            needsSave = true
        }
        if (needsSave) {
            sessionCoordinator.refreshDisplayMessages()
            sessionCoordinator.saveCurrentSession()
        } else {
            // Even if no generating nodes, ensure we save partial response
            // This fixes inspector not logging stopped generations
            sessionCoordinator.saveCurrentSession()
        }
        // Also stop voice if active
        voiceCoordinator.voiceState.let {
            if (it == LiveVoiceState.THINKING || it == LiveVoiceState.SPEAKING) {
                voiceCoordinator.stopVoiceMode()
            }
        }
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }

    fun updateMetrics(enabled: Boolean) {
        showMetrics = enabled
        prefs.edit().putBoolean("show_metrics", enabled).apply()
    }
    fun updateBackgroundAnimations(enabled: Boolean) {
        backgroundAnimations = enabled
        prefs.edit().putBoolean("background_animations", enabled).apply()
    }
    fun selectChatTheme(theme: ChatTheme) {
        selectedThemeId = theme.id
        viewModelScope.launch {
            runCatching { themeStore.setSelectedThemeId(theme.id) }
        }
    }
    fun shuffleChatTheme(current: ChatTheme): ChatTheme {
        val next = ChatThemes.shuffle(current)
        selectChatTheme(next)
        return next
    }
    fun updateCompactCodeBlocks(compact: Boolean) {
        compactCodeBlocks = compact
        prefs.edit().putBoolean("compact_code_blocks", compact).apply()
    }
    fun updateCodeBlockThemeMode(mode: org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode) {
        codeBlockThemeMode = mode
        prefs.edit().putString("code_block_theme", mode.id).apply()
    }
    fun updateAllowWebInCodePreview(enabled: Boolean) {
        allowWebInCodePreview = enabled
        prefs.edit().putBoolean(org.bindx.chat.tools.CanvasSmokePolicy.PREF_ALLOW_WEB_PREVIEW, enabled).apply()
    }
    fun refreshCanvasRevisions() {
        val chatId = sessionCoordinator.conversationTree.sessionId
        val branchIds = sessionCoordinator.displayMessages.map { it.node.id }.toSet()
        canvasRevisions = canvasStorage.sessionFor(chatId).revisionsForBranch(branchIds)
        trustedPreviewHosts = toolTrust.trustedCanvasHosts.toSet()
    }
    fun trustPreviewHosts(hosts: List<String>) {
        val normalized = hosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (normalized.isEmpty()) return
        toolTrust.trustedCanvasHosts.addAll(normalized)
        trustedPreviewHosts = toolTrust.trustedCanvasHosts.toSet()
    }
    fun openCodeBlockInCanvas(html: String, messageId: String) {
        val tree = sessionCoordinator.conversationTree
        val session = canvasStorage.sessionFor(tree.sessionId)
        val rev = session.seedFromCodeBlock(
            html = html,
            messageId = messageId,
            branchMessageIds = tree.ancestorNodeIds(messageId),
        )
        canvasStorage.save(session)
        tree.nodes[messageId]?.let { node ->
            node.canvasVersions = (node.canvasVersions + rev.version).distinct()
            node.canvasSmokeClean = true
        }
        sessionCoordinator.saveCurrentSession()
        refreshCanvasRevisions()
        sessionCoordinator.refreshDisplayMessages()
    }
    fun updateAutoCompress(enabled: Boolean) {
        autoCompress = enabled
        prefs.edit().putBoolean("auto_compress", enabled).apply()
    }
    fun updateCompactionPrompt(prompt: String) {
        compactionPrompt = prompt
        prefs.edit().putString(COMPACTION_PROMPT, prompt).apply()
    }
    fun updatePreservedSteps(count: Int) {
        val clamped = CompactionSplit.clampPreserved(count)
        preservedSteps = clamped
        prefs.edit().putInt(PRESERVED_STEPS, clamped).apply()
    }
    fun updateVisionLocalTokenBudget(budget: Int) {
        val clamped = budget.coerceIn(0, 1024)
        visionLocalTokenBudget = clamped
        prefs.edit().putInt("vision_local_token_budget", clamped).apply()
    }
    fun updateVisionCloudMaxEdge(maxEdge: Int) {
        val clamped = maxEdge.coerceIn(512, 4096)
        visionCloudMaxEdge = clamped
        prefs.edit().putInt("vision_cloud_max_edge", clamped).apply()
    }
    fun updateIncludeTime(enabled: Boolean) {
        includeTime = enabled
        prefs.edit().putBoolean(PromptCoordinator.INCLUDE_TIME, enabled).apply()
    }
    fun updateVerboseTranscript(mode: LocalScopeToggle) {
        verboseTranscript = mode
        EndpointTogglePrefs.writeLocalScope(prefs.edit(), TRANSCRIPT_VERBOSE, mode).apply()
    }
    fun updateExpandThinking(mode: LocalScopeToggle) {
        expandThinking = mode
        EndpointTogglePrefs.writeLocalScope(prefs.edit(), THINKING_EXPANDED, mode).apply()
    }
    fun updateCustomSystemPrompt(prompt: String) {
        promptCoordinator.updateCustomSystemPrompt(prompt)
        customSystemPrompt = prompt
    }

    fun addPersonaPreset(name: String, prompt: String) {
        personaPresets = org.bindx.chat.viewmodel.coordinators.PersonaPresets.add(prefs, name, prompt)
        updateCustomSystemPrompt(prompt.trim())
    }

    fun updatePersonaPreset(id: String, name: String, prompt: String) {
        val previous = personaPresets.firstOrNull { it.id == id }
        personaPresets = org.bindx.chat.viewmodel.coordinators.PersonaPresets.update(prefs, id, name, prompt)
        if (previous != null && customSystemPrompt.trim() == previous.prompt.trim()) {
            updateCustomSystemPrompt(prompt.trim())
        }
    }

    fun deletePersonaPreset(id: String) {
        personaPresets = org.bindx.chat.viewmodel.coordinators.PersonaPresets.delete(prefs, id)
    }

    fun updateToolSettings(settings: SpokeToolSettings) {
        val next = SpokeTools.normalize(settings)
        toolSettings = next
        SpokeTools.write(prefs, next)
        mcpManager.onWebAccessChanged(next.webAccess)
    }

    fun addMcpServer(
        name: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        allowSelfSignedTls: Boolean = false,
    ): Result<Unit> = mcpManager.addServer(name, url, headers, allowSelfSignedTls).map { }

    fun updateMcpServer(
        id: String,
        name: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        allowSelfSignedTls: Boolean = false,
    ): Result<Unit> = mcpManager.updateServer(id, name, url, headers, allowSelfSignedTls).map { }

    fun removeMcpServer(id: String) {
        mcpManager.removeServer(id)
    }

    fun connectMcpServer(id: String) {
        viewModelScope.launch {
            mcpManager.connect(id, toolSettings.webAccess)
        }
    }

    fun disconnectMcpServer(id: String) {
        mcpManager.disconnect(id)
    }

    fun toggleMcpTool(serverId: String, remoteName: String, enabled: Boolean) {
        mcpManager.toggleTool(serverId, remoteName, enabled)
    }

    fun toggleMcpToolMode(serverId: String, remoteName: String, mode: ApiScopeToggle) {
        mcpManager.toggleToolMode(serverId, remoteName, mode)
    }

    fun toggleAllMcpTools(serverId: String, enabled: Boolean) {
        mcpManager.toggleAllTools(serverId, enabled)
    }

    fun toggleAllMcpToolsMode(serverId: String, mode: ApiScopeToggle) {
        mcpManager.toggleAllToolsMode(serverId, mode)
    }

    private fun syncMcpSnapshot() {
        mcpServers = mcpManager.servers()
        mcpStates = mcpManager.states()
    }

    fun refreshPlatformTools() {
        viewModelScope.launch {
            platformToolManager.refresh(hubCoordinator.hubClient)
        }
    }

    fun togglePlatformToolMode(toolName: String, mode: ApiScopeToggle) {
        platformToolManager.toggleToolMode(toolName, mode)
    }

    fun setPlatformToolOption(toolName: String, key: String, value: String) {
        platformToolManager.setToolOption(toolName, key, value)
    }

    private fun syncPlatformToolSnapshot() {
        platformTools = platformToolManager.tools()
        platformToolModes = platformToolManager.modes()
        platformToolOptions = platformToolManager.options()
    }

    private fun reconnectSavedMcpServers() {
        val ids = mcpManager.autoConnectServerIds(toolSettings.webAccess)
        for (id in ids) {
            viewModelScope.launch {
                mcpManager.connect(id, toolSettings.webAccess)
            }
        }
    }

    fun updateSkillsMasterMode(mode: ApiScopeToggle) {
        skillsMasterMode = mode
        SpokeSkills.writeMasterMode(prefs, mode)
    }

    fun updateSkillsMaster(enabled: Boolean) {
        updateSkillsMasterMode(ApiScopeToggle.fromBoolean(enabled))
    }

    fun toggleSkillMode(id: String, mode: ApiScopeToggle) {
        val next = SpokeSkills.toggleSkillMode(skills, id, mode)
        SpokeSkills.write(prefs, next)
        skills = next
    }

    fun toggleSkill(id: String, enabled: Boolean) {
        toggleSkillMode(id, ApiScopeToggle.fromBoolean(enabled))
    }

    fun addSkill(
        name: String,
        description: String,
        body: String,
        enabled: Boolean = true,
        folderFileName: String? = null,
    ): Result<SpokeSkill> =
        SpokeSkills.addCustomSkill(skills, name, description, body, enabled, folderFileName).map { next ->
            SpokeSkills.write(prefs, next)
            skills = next
            next.last()
        }

    fun editSkill(
        id: String,
        name: String,
        description: String,
        body: String,
        folderFileName: String? = null,
    ): Result<SpokeSkill> =
        SpokeSkills.updateSkill(skills, id, name, description, body, folderFileName).map { next ->
            SpokeSkills.write(prefs, next)
            skills = next
            next.first { it.id == id }
        }

    internal fun importFolderSkills(files: List<SpokeSkills.FolderSkillFile>): List<SpokeSkill> {
        val next = SpokeSkills.importFolderSkills(skills, files)
        SpokeSkills.write(prefs, next)
        skills = next
        return next
    }

    fun removeSkill(id: String) {
        val next = SpokeSkills.removeSkill(skills, id)
        SpokeSkills.write(prefs, next)
        skills = next
    }

    /** Keeps the picked tree and drops the previous grant when the folder changes. */
    fun keepWorkspace(uri: Uri) {
        val app = getApplication<Application>()
        if (!SafWorkspace.take(app, uri)) {
            Toast.makeText(app, "Could not keep that folder.", Toast.LENGTH_SHORT).show()
            resolveWorkspacePick(null)
            return
        }
        val previous = toolSettings.workspaceUri
        val next = uri.toString()
        if (previous.isNotBlank() && previous != next) SafWorkspace.release(app, previous)
        val displayName = SafWorkspace.displayName(app, uri)
        updateToolSettings(
            toolSettings.copy(
                workspaceUri = next,
                workspaceName = displayName,
            ),
        )
        highlightChooseWorkspace = false
        resolveWorkspacePick(displayName)
    }

    fun clearWorkspace() {
        SafWorkspace.release(getApplication(), toolSettings.workspaceUri)
        updateToolSettings(toolSettings.copy(workspaceUri = "", workspaceName = ""))
    }

    private fun applySkillSettingsSnapshot(snapshot: SpokeSettingsSnapshot) {
        showMetrics = snapshot.showMetrics
        backgroundAnimations = snapshot.backgroundAnimations
        compactCodeBlocks = snapshot.compactCodeBlocks
        setWarnCloudSpeechFallbackSetting(snapshot.warnCloudSpeechFallback)
        autoCompress = snapshot.autoCompress
        compactionPrompt = snapshot.compactionPrompt
        preservedSteps = snapshot.preservedSteps
        visionLocalTokenBudget = snapshot.visionLocalTokenBudget
        visionCloudMaxEdge = snapshot.visionCloudMaxEdge
        includeTime = snapshot.includeTime
        verboseTranscript = snapshot.verboseTranscriptMode
        expandThinking = snapshot.expandThinkingMode
        updateCustomSystemPrompt(snapshot.systemPrompt)
        toolSettings = SpokeTools.read(prefs)
        mcpManager.onWebAccessChanged(toolSettings.webAccess)
    }

    internal suspend fun confirmWebAccessExplainerFromSkill(): Boolean = awaitSkillGate(
        onOpen = { gate ->
            webAccessExplainerDecision?.complete(false)
            webAccessExplainerDecision = gate
            pendingWebAccessExplainer = true
        },
        onClose = { gate ->
            if (webAccessExplainerDecision === gate) {
                webAccessExplainerDecision = null
                pendingWebAccessExplainer = false
            }
        },
    )

    fun resolveWebAccessExplainer(approved: Boolean) {
        pendingWebAccessExplainer = false
        webAccessExplainerDecision?.complete(approved)
    }

    internal suspend fun requestLocationPermissionFromSkill(): Boolean = awaitSkillGate(
        onOpen = { gate ->
            locationPermissionDecision?.complete(false)
            locationPermissionDecision = gate
            pendingLocationPermissionNonce = ++nextSkillGateNonce
        },
        onClose = { gate ->
            if (locationPermissionDecision === gate) {
                locationPermissionDecision = null
                pendingLocationPermissionNonce = 0L
            }
        },
    )

    fun resolveLocationPermission(granted: Boolean) {
        pendingLocationPermissionNonce = 0L
        locationPermissionDecision?.complete(granted)
    }

    internal suspend fun pickWorkspaceFolderFromSkill(): String? = awaitSkillGate(
        onOpen = { gate ->
            workspacePickDecision?.complete(null)
            workspacePickDecision = gate
            pendingWorkspacePickNonce = ++nextSkillGateNonce
        },
        onClose = { gate ->
            if (workspacePickDecision === gate) {
                workspacePickDecision = null
                pendingWorkspacePickNonce = 0L
            }
        },
    )

    fun resolveWorkspacePick(name: String?) {
        pendingWorkspacePickNonce = 0L
        workspacePickDecision?.complete(name)
    }

    private suspend fun <T> awaitSkillGate(
        onOpen: (CompletableDeferred<T>) -> Unit,
        onClose: (CompletableDeferred<T>) -> Unit,
    ): T {
        val gate = CompletableDeferred<T>()
        withContext(Dispatchers.Main) { onOpen(gate) }
        return try {
            gate.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { onClose(gate) }
        }
    }

    private fun cancelPendingSkillGates() {
        pendingWebAccessExplainer = false
        webAccessExplainerDecision?.complete(false)
        webAccessExplainerDecision = null
        pendingLocationPermissionNonce = 0L
        locationPermissionDecision?.complete(false)
        locationPermissionDecision = null
        pendingWorkspacePickNonce = 0L
        workspacePickDecision?.complete(null)
        workspacePickDecision = null
    }

    fun allowPending(forChat: Boolean) {
        approvalDecision?.complete(if (forChat) ApprovalChoice.AllowForChat else ApprovalChoice.Allow)
    }

    fun allowPendingAlways() {
        approvalDecision?.complete(ApprovalChoice.AllowAlways)
    }

    fun denyPending(feedback: String) {
        approvalDecision?.complete(ApprovalChoice.Deny(feedback))
    }

    /** Restores the fact snapshot on this chip. Does not start a model turn. */
    fun undoMemory(nodeId: String, roundId: String) {
        val node = sessionCoordinator.conversationTree.nodes[nodeId] ?: return
        val index = node.toolRounds.indexOfFirst { it.id == roundId }
        if (index < 0) return
        val round = node.toolRounds[index]
        val next = MemoryUndo.restore(rememberedFacts(), round.memoryUndo) ?: return
        val rounds = node.toolRounds.toMutableList()
        rounds[index] = round.copy(memoryUndo = next)
        node.toolRounds = rounds
        memoryUndoTick++
        refreshFactsInPrompt()
        sessionCoordinator.refreshDisplayMessages()
        sessionCoordinator.saveCurrentSession()
    }

    fun dismissThinkingWarning(nodeId: String) {
        val node = sessionCoordinator.conversationTree.nodes[nodeId] ?: return
        if (!node.thinkingExpectedButEmpty) return
        node.thinkingExpectedButEmpty = false
        sessionCoordinator.refreshDisplayMessages()
    }

    fun suppressThinkingWarningForModel(nodeId: String, modelId: String?) {
        if (!modelId.isNullOrBlank()) {
            ThinkingWarningGuard.dismissWarningForModel(prefs, modelId)
        }
        var changed = false
        sessionCoordinator.conversationTree.nodes[nodeId]?.let { node ->
            if (node.thinkingExpectedButEmpty) {
                node.thinkingExpectedButEmpty = false
                changed = true
            }
        }
        for (node in sessionCoordinator.conversationTree.nodes.values) {
            if (node.thinkingExpectedButEmpty) {
                node.thinkingExpectedButEmpty = false
                changed = true
            }
        }
        if (changed) {
            sessionCoordinator.refreshDisplayMessages()
        }
    }

    fun chooseAsk(label: String) {
        askDecision?.complete(label)
    }

    fun completeWebChallenge(finalUrl: String, html: String) {
        webChallengeDecision?.complete(WebChallengeResult.Completed(finalUrl = finalUrl, html = html))
    }

    fun cancelWebChallenge() {
        webChallengeDecision?.complete(WebChallengeResult.Cancelled)
    }

    internal suspend fun awaitWebChallenge(prompt: WebChallengePrompt): WebChallengeResult {
        val gate = CompletableDeferred<WebChallengeResult>()
        withContext(Dispatchers.Main) {
            webChallengeDecision = gate
            pendingWebChallenge = prompt
        }
        return try {
            gate.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                if (webChallengeDecision === gate) {
                    webChallengeDecision = null
                    pendingWebChallenge = null
                }
            }
        }
    }

    internal suspend fun awaitAskUser(prompt: AskUserPrompt): String? {
        val gate = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) {
            askDecision = gate
            pendingAsk = prompt
            if (org.bindx.chat.notifications.shouldNotifyBackgroundEvent(
                    finishInBackground = finishInBackground,
                    inForeground = inForeground,
                    kind = org.bindx.chat.notifications.BackgroundNotificationKind.INPUT_REQUIRED,
                )
            ) {
                val tree = sessionCoordinator.conversationTree
                org.bindx.chat.notifications.BackgroundTurnNotifier.notifyInputRequired(
                    context = getApplication(),
                    sessionId = tree.sessionId,
                    chatTitle = tree.title,
                    reason = prompt.question,
                )
            }
        }
        return try {
            gate.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                if (askDecision === gate) {
                    askDecision = null
                    // A real choice stays on the card until the user message is on the thread.
                    if (!gate.isCompleted) pendingAsk = null
                }
            }
        }
    }

    internal suspend fun awaitApproval(prompt: ApprovalPrompt): ApprovalChoice {
        val gate = CompletableDeferred<ApprovalChoice>()
        withContext(Dispatchers.Main) {
            approvalDecision = gate
            pendingApproval = prompt
            if (org.bindx.chat.notifications.shouldNotifyBackgroundEvent(
                    finishInBackground = finishInBackground,
                    inForeground = inForeground,
                    kind = org.bindx.chat.notifications.BackgroundNotificationKind.INPUT_REQUIRED,
                )
            ) {
                val tree = sessionCoordinator.conversationTree
                val reason = when (prompt) {
                    is ApprovalPrompt.File -> prompt.proposal.title
                    is ApprovalPrompt.Network -> "${prompt.title}: ${prompt.host}"
                    is ApprovalPrompt.PhoneData -> "${prompt.title}: ${prompt.summary}"
                }
                org.bindx.chat.notifications.BackgroundTurnNotifier.notifyInputRequired(
                    context = getApplication(),
                    sessionId = tree.sessionId,
                    chatTitle = tree.title,
                    reason = reason,
                )
            }
        }
        return try {
            gate.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                if (approvalDecision === gate) {
                    approvalDecision = null
                    pendingApproval = null
                }
            }
        }
    }

    fun updateAutoNameChats(enabled: Boolean) {
        autoNameChats = enabled
        inferenceCoordinator.autoNameChats = enabled
        prefs.edit().putBoolean("auto_name_chats", enabled).apply()
    }

    fun updateFinishInBackground(enabled: Boolean) {
        finishInBackground = enabled
        inferenceCoordinator.finishInBackground = enabled
        prefs.edit().putBoolean("finish_in_background", enabled).apply()
    }

    fun updatePreservePriorThinkingMode(mode: org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode) {
        preservePriorThinkingMode = mode
        inferenceCoordinator.preservePriorThinkingMode = mode
        prefs.edit().putString("preserve_prior_thinking", mode.prefValue).apply()
    }

    suspend fun exportChatBackup(uri: android.net.Uri): Result<org.bindx.chat.data.BackupExportResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val app = getApplication<android.app.Application>()
                val mgr = ChatSessionManager(app)
                val pairs = mgr.getSessions().mapNotNull { summary ->
                    val tree = if (summary.id == sessionCoordinator.conversationTree.sessionId) {
                        sessionCoordinator.conversationTree
                    } else {
                        mgr.loadSessionTree(summary.id)
                    } ?: return@mapNotNull null
                    summary to tree
                }
                val out = app.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Could not open backup destination.")
                out.use { stream ->
                    org.bindx.chat.data.ChatBackupManager.exportToStream(pairs, stream)
                }
            }
        }

    suspend fun restoreChatBackup(uri: android.net.Uri): Result<org.bindx.chat.data.BackupRestoreResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val app = getApplication<android.app.Application>()
                val mgr = ChatSessionManager(app)
                val existingIds = mgr.getSessions().map { it.id }.toSet()
                val attachmentsDir = File(app.filesDir, "restored_attachments")
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not open backup file.")
                val result = input.use { stream ->
                    org.bindx.chat.data.ChatBackupManager.importFromStream(
                        input = stream,
                        existingSessionIds = existingIds,
                        attachmentsDir = attachmentsDir,
                    ) { summary, tree ->
                        mgr.saveSessionSnapshot(summary.id, summary.title, tree.toJson())
                    }
                }
                withContext(Dispatchers.Main) {
                    sessionCoordinator.refreshSessionsFromStore()
                }
                result
            }
        }

    private fun dropStaleWorkspace(saved: SpokeToolSettings): SpokeToolSettings {
        if (saved.workspaceUri.isBlank()) return saved
        if (SafWorkspace.held(getApplication(), saved.workspaceUri)) return saved
        val cleared = saved.copy(workspaceUri = "", workspaceName = "")
        SpokeTools.write(prefs, cleared)
        return cleared
    }

    internal fun readRememberedFacts(): List<RememberedFact> = rememberedFacts().readRows()

    internal fun writeRememberedFacts(drafts: List<RememberedFactDraft>) {
        rememberedFacts().replaceAll(drafts, LocalDate.now().toString())
        refreshFactsInPrompt()
    }

    private fun rememberedFacts(): RememberedFacts = RememberedFacts(File(getApplication<Application>().filesDir, RememberedFacts.FILE_NAME))

    fun openSettings() {
        refreshToolsSupported()
        refreshFactsInPrompt()
        skills = SpokeSkills.read(prefs)
        skillsMasterMode = SpokeSkills.readMasterMode(prefs)
        syncMcpSnapshot()
        showSettingsSheet = true
    }

    fun openWorkspaceFolderSettings() {
        settingsInitialTab = 2
        highlightChooseWorkspace = true
        openSettings()
    }

    fun clearWorkspaceHighlight() {
        highlightChooseWorkspace = false
    }

    fun closeSettings() {
        showSettingsSheet = false
        settingsInitialTab = 0
        highlightChooseWorkspace = false
    }

    private fun refreshFactsInPrompt() {
        factsInPrompt = rememberedFacts().promptBlock() != null
    }

    /** The Tools rows disable when a resident GGUF template, or a format other than LiteRT, cannot call tools. */
    fun refreshToolsSupported() {
        val model = selectedTextModel
        val resident = if (model == null || model.isCloud || !ToolSupport.isGguf(model)) {
            -1
        } else {
            runCatching { hubCoordinator.hubClient?.templateSupportsTools() ?: -1 }.getOrDefault(-1)
        }
        ggufToolResident = resident
        toolsUnsupportedReason = ToolSupport.unsupportedReason(model, resident)
        toolsSupported = toolsUnsupportedReason == null
    }

    fun sendMessage(
        rawPrompt: String,
        quotes: List<org.bindx.chat.data.InlineQuote> = emptyList(),
    ): Boolean {
        if (ImageGenTurn.isSlashCommand(rawPrompt) && ImageGenTurn.parseSlashCommand(rawPrompt).showHelp) {
            showImageSlashHelpDialog = true
            return false
        }
        refreshToolsSupported()
        modelPreload.yieldToChat()
        voiceCoordinator.audioAssistant?.stopPlayback()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
        // The toggle only decides whether the raw recording rides on the chat turn. With integrated speech-in the
        // recording was already transcribed into the composer by the linked model (SpeechInTranscription).
        sessionCoordinator.pendingAttachments.removeAll {
            org.bindx.chat.audio.SpeechInClips.strippedOnSend(it, includeDictationAudio)
        }
        val branchTargetId = editingPromptNodeId
        val dispatched = inferenceOrchestrator.sendMessage(
            rawPrompt = rawPrompt,
            pendingAttachments = sessionCoordinator.pendingAttachments,
            conversationTree = sessionCoordinator.conversationTree,
            hubClient = hubCoordinator.hubClient,
            isHubInstalled = hubCoordinator.isHubInstalled,
            branchFromNodeId = branchTargetId,
            quotes = quotes,
            onMissingCapability = { mod: String, reason: String -> showMissingCapabilityDialog(mod, reason) },
            onRequireHub = { connectToHub() },
            onRequireModels = {},
            onTtsPlayingNodeChanged = { id: String? -> ttsPlayingNodeId = id },
        )
        if (dispatched && branchTargetId != null) {
            val discardedDraftDocs = editSavedDraftAttachments.mapNotNull { it.docId }
            editingPromptNodeId = null
            editSavedDraftField = null
            editSavedDraftAttachments = emptyList()
            editSavedDraftQuotes = emptyList()
            sessionCoordinator.releaseUnreferencedDocuments(discardedDraftDocs)
        }
        return dispatched
    }

    /** A closed mermaid block in [aiNodeId] failed to render; ask the model to fix it (max [MermaidRepair.MAX_ATTEMPTS]). */
    fun onMermaidRenderError(aiNodeId: String, error: String) {
        val tree = sessionCoordinator.conversationTree
        val last = tree.findLastNode() ?: return
        if (last.id != aiNodeId || last.isGenerating) return
        val userTexts = tree.getActiveDisplayThread().map { it.node }.filter { it.sender == "USER" }.map { it.text }
        if (!MermaidRepair.canRetry(userTexts)) return
        sendMessage(MermaidRepair.prompt(error))
    }

    fun branchAndExecute(
        targetUserNodeId: String,
        newText: String,
        attachments: List<AttachmentItem>? = null,
    ) {
        modelPreload.yieldToChat()
        voiceCoordinator.audioAssistant?.stopPlayback()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
        val client: BindXClient = hubCoordinator.hubClient ?: return
        val targetNode = sessionCoordinator.conversationTree.nodes[targetUserNodeId]
        val effectiveAttachments = attachments ?: targetNode?.attachments ?: emptyList()
        val newBranchNode = sessionCoordinator.conversationTree.branchMessage(
            nodeId = targetUserNodeId,
            newText = newText,
            attachments = effectiveAttachments,
        )
        sessionCoordinator.conversationTree.recordBranch(newBranchNode.id)
        val aiNode = sessionCoordinator.conversationTree.appendChild(newBranchNode.id, "AI", "")
        aiNode.isGenerating = true
        sessionCoordinator.refreshDisplayMessages()
        streamReply(client, aiNode.id, newText)
    }

    fun retryResponse(aiNodeId: String) {
        voiceCoordinator.audioAssistant?.stopPlayback()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
        val client: BindXClient = hubCoordinator.hubClient ?: return
        val aiNode = sessionCoordinator.conversationTree.nodes[aiNodeId] ?: return
        val parentUserNode = aiNode.parentId?.let { sessionCoordinator.conversationTree.nodes[it] }

        val targetNodeId: String
        val promptText: String
        if (parentUserNode != null) {
            val newAiNode = sessionCoordinator.conversationTree.appendChild(
                parentId = parentUserNode.id,
                sender = "AI",
                text = "",
                route = aiNode.route,
            )
            newAiNode.isGenerating = true
            newAiNode.bubbleGenerateStartedAtMs = System.currentTimeMillis()
            targetNodeId = newAiNode.id
            promptText = parentUserNode.text
        } else {
            aiNode.text = ""
            aiNode.thinkingText = null
            aiNode.isGenerating = true
            aiNode.bubbleGenerateStartedAtMs = System.currentTimeMillis()
            targetNodeId = aiNode.id
            promptText = aiNode.text
        }

        sessionCoordinator.refreshDisplayMessages()
        streamReply(client, targetNodeId, promptText)
    }

    /** Streams the reply into [aiNodeId] (edit-and-branch and retry share this). */
    private fun streamReply(client: BindXClient, aiNodeId: String, prompt: String) {
        inferenceOrchestrator.streamReply(
            hubClient = client,
            conversationTree = sessionCoordinator.conversationTree,
            aiNodeId = aiNodeId,
            prompt = prompt,
            onTtsPlayingNodeChanged = { id ->
                voicePlaybackCoordinator.setPlayingNode(id)
                ttsPlayingNodeId = id
            },
        )
    }

    override fun onCleared() {
        super.onCleared()
        cancelPendingSkillGates()
        voiceCoordinator.release()
        hubCoordinator.unbind()
    }
}
