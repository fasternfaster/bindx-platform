package org.bindx.chat.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ChatSessionManager
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.data.SessionSummary
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.chat.viewmodel.coordinators.*
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality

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
    private val sessionCoordinator: SessionCoordinator = SessionCoordinator(application, sessionManager)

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
            currentModelNameProvider = { hubCoordinator.currentModelName },
            availableModelsProvider = { hubCoordinator.availableModels },
            hasLocalTtsProvider = { hasLocalTts },
            ttsStreamOverrideReader = { sp: SharedPreferences ->
                InferenceOrchestrator.readTtsStreamOverrideStatic(application, sp)
            },
            prefs = prefs,
            onDisplayRefresh = { onInferenceDisplayRefresh() },
            onSessionSave = {
                sessionCoordinator.saveCurrentSession()
                requestSuffixCount()
            },
            onGenerationStateChanged = { generating: Boolean ->
                onInferenceGenerationStateChanged(generating)
            },
            onActiveInferenceModality = { modality: String? -> activeInferenceModality = modality },
            onHubParkingStatus = { status -> hubParkingStatus = status },
            onContextTokens = { count -> publishRuntimeContext(count) },
            selectedImageGenModelIdProvider = { hubCoordinator.selectedImageGenModelId },
            visionLinkedProvider = { hubCoordinator.visionLinked },
            selectedVisionModelIdProvider = { hubCoordinator.selectedVisionModelId },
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
    var currentModelName: String
        get() = hubCoordinator.currentModelName
        private set(value) { /* owned by hubCoordinator, use selectTextModel */ }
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

    val selectedTextModel: ModelOption?
        get() = hubCoordinator.availableModels.find { it.name == hubCoordinator.currentModelName || it.id == hubCoordinator.currentModelName }
    val selectedVisionModel: ModelOption?
        get() = hubCoordinator.availableModels.find { it.id == hubCoordinator.selectedVisionModelId }
            ?: hubCoordinator.availableModels.find {
                it.modality == Modality.VISION ||
                    it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.VISION) ||
                    it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains("MULTIMODAL")
            }
    val selectedSttModel: ModelOption?
        get() = hubCoordinator.availableModels.find { it.id == hubCoordinator.selectedSttModelId }
            ?: hubCoordinator.availableModels.find { it.modality == Modality.STT }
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

    private var suffixCountJob: Job? = null

    /** Hub modality code for the in-flight turn (TEXT_LLM / TEXT_TO_IMAGE / VISION); drives parking chrome. */
    var activeInferenceModality: String? by mutableStateOf(null)
        private set

    /** IPC-01.2 phase while a turn is in flight. Null uses the client parking derivation. */
    var hubParkingStatus: HubParkingStatus? by mutableStateOf(null)
        private set

    // Settings - explicit types
    var showSettingsSheet: Boolean by mutableStateOf(false)
    var showMetrics: Boolean by mutableStateOf(false)
    var backgroundAnimations: Boolean by mutableStateOf(true)
    var autoCompress: Boolean by mutableStateOf(false)
    var customSystemPrompt: String by mutableStateOf("")
    var warnCloudSpeechFallback: Boolean by mutableStateOf(false)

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

    /** Snapshot of composer text when the current dictation press started (for live partials). */
    private var dictationBaseText: String? = null
        private set

    /** Include dictation audio with Send when the center model reports audio support. */
    var includeDictationAudio by mutableStateOf(prefs.getBoolean("include_dictation_audio", true))
        private set

    // Voice state pass-through - getters, safe
    val showVoiceOverlay: Boolean get() = voiceCoordinator.showVoiceOverlay
    val voiceState: LiveVoiceState get() = voiceCoordinator.voiceState
    val rmsLevel: Float get() = voiceCoordinator.rmsLevel
    val userVoiceTranscript: String get() = voiceCoordinator.userVoiceTranscript
    val aiVoiceTranscript: String get() = voiceCoordinator.aiVoiceTranscript
    val voiceWorkingHint: String get() = voiceCoordinator.workingHint
    val isListening: Boolean get() = voiceCoordinator.isListening
    val isDictating: Boolean get() = voiceCoordinator.isDictating
    val isTranscribingDictation: Boolean get() = voiceCoordinator.isTranscribingDictation
    val dictationElapsedMs: Long get() = voiceCoordinator.dictationElapsedMs
    val audioAssistant get() = voiceCoordinator.audioAssistant
    val ttsPlaybackState get() = voiceCoordinator.ttsPlaybackState
    var ttsPlayingNodeId: String? by mutableStateOf<String?>(null)
        private set
    val hasLocalTts: Boolean get() = hubCoordinator.hubClient?.hasCapability(Modality.TTS) == true
    var forcePlatformStt: Boolean
        get() = privacyCoordinator.forcePlatformStt
        private set(value) { /* setter via privacyCoordinator */ }
    val hubSttMode: HubSttMode
        get() {
            if (privacyCoordinator.forcePlatformStt) return HubSttMode.NONE
            // Linked multimodal speech-in uses the center model as audio tensor ingestion, not Hub STT.
            if (hubCoordinator.sttLinked) return HubSttMode.NONE
            return SpeechInCatalog.hubModeForSelection(selectedSttModel)
        }
    val usesHubStt: Boolean get() = hubSttMode != HubSttMode.NONE

    /** Local speech-in: Hub STT pack OR linked multimodal (Gemma) audio tensor path — not Sys/platform. */
    val hasLocalStt: Boolean get() = usesHubStt || hubCoordinator.sttLinked
    val hubHasSttCapability: Boolean get() = hubCoordinator.hubClient?.hasCapability(Modality.STT) == true
    val isCloudAudioDegraded: Boolean get() = !hasLocalTts || !hasLocalStt

    init {
        showMetrics = prefs.getBoolean("show_metrics", false)
        backgroundAnimations = prefs.getBoolean("background_animations", true)
        autoCompress = prefs.getBoolean("auto_compress", false)
        customSystemPrompt = promptCoordinator.customSystemPrompt
        warnCloudSpeechFallback = privacyCoordinator.warnCloudSpeechFallback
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
            if (code == InferenceStatus.IDLE) {
                hubParkingStatus = null
            } else {
                val detail = detailMsg?.let { InferenceStatusDetail.decode(it) }
                    ?: InferenceStatusDetail(Modality.STT, "", "", "")
                hubParkingStatus = reduceHubParkingStatus(hubParkingStatus, code, detail)
            }
        }
        voiceCoordinator.onBargeIn = {
            voicePlaybackCoordinator.stop()
            ttsPlayingNodeId = null
            stopGeneration()
        }
        checkHubInstallationAndConnect()
    }

    private fun onHubClientReadyInternal(client: BindXClient) {
        syncExposedHubState()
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
    }

    fun onResume() {
        hubCoordinator.onResume()
        syncExposedHubState()
        voiceCoordinator.resumeAfterCapture()
    }

    fun onPause() {
        voiceCoordinator.onPause()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
    }

    fun onStop() {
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
        showSplitNotice(hubCoordinator.selectTextModel(model, prefs))
    }

    fun selectVisionModel(model: ModelOption) {
        showSplitNotice(hubCoordinator.selectVisionModel(model, prefs))
    }

    fun setVisionLinked(linked: Boolean) {
        showSplitNotice(hubCoordinator.setVisionLinked(linked, prefs))
    }

    fun setSttLinked(linked: Boolean) {
        hubCoordinator.setSttLinked(linked, prefs)
    }

    private fun showSplitNotice(notice: String?) {
        if (notice.isNullOrBlank()) return
        Toast.makeText(getApplication(), notice, Toast.LENGTH_LONG).show()
    }

    fun selectSttModel(model: ModelOption) {
        hubCoordinator.selectSttModel(model, prefs)
    }

    fun selectImageGenModel(model: ModelOption) {
        hubCoordinator.selectImageGenModel(model, prefs)
    }

    fun dismissLowTierBanner() {
        showLowTierBanner = false
    }

    // Session delegation
    fun startNewChat() {
        sessionCoordinator.startNewChat()
        suffixCountJob?.cancel()
        liveContextTokens = 0
    }
    fun loadSession(sessionId: String) {
        sessionCoordinator.loadSession(sessionId)
        liveContextTokens = 0
        InferenceCoordinator.syncUserPrefill(sessionCoordinator.conversationTree)
        requestSuffixCount()
    }
    fun renameSession(sessionId: String, newTitle: String) = sessionCoordinator.renameSession(sessionId, newTitle)
    fun deleteSession(sessionId: String) = sessionCoordinator.deleteSession(sessionId) { startNewChat() }
    fun copySessionText(sessionId: String, context: Context) = sessionCoordinator.copySessionText(sessionId)
    fun selectBranch(parentId: String?, branchIndex: Int) {
        sessionCoordinator.selectBranch(parentId, branchIndex)
        InferenceCoordinator.syncUserPrefill(sessionCoordinator.conversationTree)
        liveContextTokens = 0
        requestSuffixCount()
    }
    fun refreshDisplayMessages() = sessionCoordinator.refreshDisplayMessages()
    fun compressActiveContext() {
        sessionCoordinator.compressActiveContext()
        requestSuffixCount()
    }

    /** Display refresh during inference. The gauge follows runtime context counts. */
    private fun onInferenceDisplayRefresh() {
        sessionCoordinator.refreshDisplayMessages()
    }

    private fun onInferenceGenerationStateChanged(generating: Boolean) {
        isGenerating = generating
        if (generating) suffixCountJob?.cancel()
        if (!generating) {
            activeInferenceModality = null
            hubParkingStatus = null
        }
    }

    fun publishRuntimeContext(count: Int) {
        if (count < 0) return
        suffixCountJob?.cancel()
        liveContextTokens = count
    }

    private fun requestSuffixCount() {
        suffixCountJob?.cancel()
        val text = InferenceCoordinator.contextSuffixForCount(
            sessionCoordinator.conversationTree,
            promptCoordinator.effectiveSystemPromptForRequest(),
        )
        if (text.isBlank()) {
            liveContextTokens = 0
            return
        }
        val client = hubCoordinator.hubClient
        suffixCountJob = viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                client?.countContextSuffix(text) ?: -1
            }
            if (count >= 0) liveContextTokens = count
        }
    }

    // Attachments - force lazy init
    fun handlePickedUri(uri: android.net.Uri) = attachmentCoordinator.handlePickedUri(uri)
    fun handleDocumentUri(uri: android.net.Uri) = attachmentCoordinator.handleDocumentUri(uri)
    fun handleImageUri(uri: android.net.Uri, fromCamera: Boolean = false) = attachmentCoordinator.handleImageUri(uri, fromCamera)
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
            // Uses dictationBaseText so live partials are replaced (not double-appended).
            if (staged.isNotBlank()) {
                appendComposerDictation(staged)
            } else {
                dictationBaseText = null
            }
            if (wav != null) {
                attachmentCoordinator.attachDictationWav(wav)
            }
        }
        voiceCoordinator.onDictationPartial = { partial ->
            val base = dictationBaseText ?: composerText.also { dictationBaseText = it }
            setComposerAtEnd(mergeDictation(base, partial))
        }
    }

    private fun mergeDictation(base: String, addition: String): String {
        val trimmed = addition.trim()
        if (trimmed.isEmpty()) return base
        return when {
            base.isBlank() -> trimmed
            base.isNotEmpty() && base.last().isWhitespace() -> base + trimmed
            else -> base + " " + trimmed
        }
    }

    private fun setComposerAtEnd(text: String) {
        composerField = TextFieldValue(text, selection = TextRange(text.length))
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
            dictationBaseText = composerText
        }
        privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay) {
            voiceCoordinator.toggleDictation(isHubInstalled, hasMicPermission, requestPermission)
        }
        showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
    }

    fun appendComposerDictation(text: String) {
        val base = dictationBaseText ?: composerText
        dictationBaseText = null
        val merged = mergeDictation(base, text)
        if (merged != composerText) {
            setComposerAtEnd(merged)
        } else {
            setComposerAtEnd(composerText) // still move cursor to end of transcribed region
        }
    }

    fun updateComposerText(value: String) {
        // Preserve caret when the user is typing; only replace text.
        val sel = composerField.selection
        val clamped = TextRange(
            sel.start.coerceIn(0, value.length),
            sel.end.coerceIn(0, value.length),
        )
        composerField = TextFieldValue(value, selection = clamped)
    }

    fun updateComposerField(value: TextFieldValue) {
        composerField = value
        // User edited mid-dictation — re-base live partials on the new draft.
        if (isDictating || isTranscribingDictation) {
            dictationBaseText = value.text
        }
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
    fun simulateVoiceTurn(prompt: String) = voiceCoordinator.simulateVoiceTurn(prompt, isHubInstalled)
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
        // preferredTtsVoice is getter
    }
    fun speak(text: String, voice: String? = null, onDone: (() -> Unit)? = null) = voicePlaybackCoordinator.speak(text, voice, onDone)
    fun toggleSpeakMessage(nodeId: String, text: String) {
        if (!hasLocalTts && warnCloudSpeechFallback) {
            privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay) {
                voicePlaybackCoordinator.toggleSpeakMessage(nodeId, text)
                ttsPlayingNodeId = voicePlaybackCoordinator.ttsPlayingNodeId
            }
            showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
        } else {
            voicePlaybackCoordinator.toggleSpeakMessage(nodeId, text)
            ttsPlayingNodeId = voicePlaybackCoordinator.ttsPlayingNodeId
        }
    }
    fun restartSpeakMessage(nodeId: String, text: String) {
        if (!hasLocalTts && warnCloudSpeechFallback) {
            privacyCoordinator.requestVoiceActionWithPrivacyCheck(showVoiceOverlay) {
                voicePlaybackCoordinator.restartSpeakMessage(nodeId, text)
                ttsPlayingNodeId = nodeId
            }
            showPrivacyDegradationDialog = privacyCoordinator.showPrivacyDegradationDialog
        } else {
            voicePlaybackCoordinator.restartSpeakMessage(nodeId, text)
            ttsPlayingNodeId = nodeId
        }
    }
    fun postAssistantSpeech(text: String, userPrompt: String? = null, voice: String? = null) {
        voicePlaybackCoordinator.postAssistantSpeech(sessionCoordinator.conversationTree, text, userPrompt, voice, { sessionCoordinator.refreshDisplayMessages() }, { sessionCoordinator.saveCurrentSession() })
    }

    fun stopGeneration() {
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
    fun updateAutoCompress(enabled: Boolean) {
        autoCompress = enabled
        prefs.edit().putBoolean("auto_compress", enabled).apply()
    }
    fun updateCustomSystemPrompt(prompt: String) {
        promptCoordinator.updateCustomSystemPrompt(prompt)
        customSystemPrompt = prompt
    }

    fun sendMessage(rawPrompt: String) {
        voiceCoordinator.audioAssistant?.stopPlayback()
        voicePlaybackCoordinator.stop()
        ttsPlayingNodeId = null
        if (!includeDictationAudio) {
            sessionCoordinator.pendingAttachments.removeAll {
                it.sourceKind == "dictation" || it.mimeType.startsWith("audio/")
            }
        }
        inferenceOrchestrator.sendMessage(
            rawPrompt = rawPrompt,
            pendingAttachments = sessionCoordinator.pendingAttachments,
            conversationTree = sessionCoordinator.conversationTree,
            hubClient = hubCoordinator.hubClient,
            isHubInstalled = hubCoordinator.isHubInstalled,
            onMissingCapability = { mod: String, reason: String -> showMissingCapabilityDialog(mod, reason) },
            onRequireHub = { connectToHub() },
            onRequireModels = {},
            onTtsPlayingNodeChanged = { id: String? -> ttsPlayingNodeId = id },
        )
    }

    fun branchAndExecute(
        targetUserNodeId: String,
        newText: String,
        attachments: List<AttachmentItem>? = null,
    ) {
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
        inferenceCoordinator.streamInference(
            scope = viewModelScope,
            client = client,
            conversationTree = sessionCoordinator.conversationTree,
            aiNodeId = aiNode.id,
            prompt = newText,
            currentModelName = hubCoordinator.currentModelName,
            availableModels = hubCoordinator.availableModels,
            customSystemPrompt = promptCoordinator.effectiveSystemPromptForRequest(),
            onDisplayRefresh = { onInferenceDisplayRefresh() },
            onVoiceTranscriptUpdated = { text: String -> if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.aiVoiceTranscript = text },
            onInferenceCompleted = { _, _: String ->
                sessionCoordinator.saveCurrentSession()
                requestSuffixCount()
            },
            onInferenceRetrying = { _, _, message: String ->
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                }
            },
            onInferenceFailed = { _, message: String ->
                sessionCoordinator.saveCurrentSession()
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.onBindXInferenceFailed(message)
            },
            onGenerationStateChanged = { generating: Boolean ->
                onInferenceGenerationStateChanged(generating)
            },
            onActiveInferenceModality = { modality: String? -> activeInferenceModality = modality },
            onHubParkingStatus = { status -> hubParkingStatus = status },
            onContextTokens = { count -> publishRuntimeContext(count) },
            selectedImageGenModelId = hubCoordinator.selectedImageGenModelId,
            visionLinked = hubCoordinator.visionLinked,
            selectedVisionModelId = hubCoordinator.selectedVisionModelId,
        )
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
        inferenceCoordinator.streamInference(
            scope = viewModelScope,
            client = client,
            conversationTree = sessionCoordinator.conversationTree,
            aiNodeId = targetNodeId,
            prompt = promptText,
            currentModelName = hubCoordinator.currentModelName,
            availableModels = hubCoordinator.availableModels,
            customSystemPrompt = promptCoordinator.effectiveSystemPromptForRequest(),
            onDisplayRefresh = { onInferenceDisplayRefresh() },
            onVoiceTranscriptUpdated = { text: String -> if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.aiVoiceTranscript = text },
            onInferenceCompleted = { _, _: String ->
                sessionCoordinator.saveCurrentSession()
                requestSuffixCount()
            },
            onInferenceRetrying = { _, _, message: String ->
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                }
            },
            onInferenceFailed = { _, message: String ->
                sessionCoordinator.saveCurrentSession()
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.onBindXInferenceFailed(message)
            },
            onGenerationStateChanged = { generating: Boolean ->
                onInferenceGenerationStateChanged(generating)
            },
            onActiveInferenceModality = { modality: String? -> activeInferenceModality = modality },
            onHubParkingStatus = { status -> hubParkingStatus = status },
            onContextTokens = { count -> publishRuntimeContext(count) },
            selectedImageGenModelId = hubCoordinator.selectedImageGenModelId,
            visionLinked = hubCoordinator.visionLinked,
            selectedVisionModelId = hubCoordinator.selectedVisionModelId,
        )
    }

    override fun onCleared() {
        super.onCleared()
        voiceCoordinator.release()
        hubCoordinator.unbind()
    }
}
