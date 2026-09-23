package org.bindx.chat.viewmodel

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.bindx.core.Modality
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.chat.audio.AudioAssistant
import org.bindx.chat.audio.StreamingSentenceBuffer
import org.bindx.chat.audio.StreamingTtsBudget
import org.bindx.chat.audio.StreamingTtsMode
import org.bindx.chat.audio.StreamingTtsSnapshot
import org.bindx.chat.audio.VoiceAnswerGate
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.*
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.routing.RoutingDecision
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.chat.ui.components.ModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val TAG = "ChatViewModel"
    private val sessionManager by lazy { ChatSessionManager(application) }
    private val prefs by lazy { application.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE) }

    // Sub-coordinators
    val voiceCoordinator = VoiceCoordinator(application)
    val inferenceCoordinator = InferenceCoordinator()

    // Service & Model State
    var hubClient by mutableStateOf<BindXClient?>(null)
        private set
    private var serviceConnection: ServiceConnection? = null
    var isHubInstalled by mutableStateOf(false)
        private set
    var isLoadingModels by mutableStateOf(true)
        private set
    val availableModels = mutableStateListOf<ModelOption>()
    var currentModelName by mutableStateOf("No AI Engine")

    // Conversation State
    var conversationTree by mutableStateOf(ConversationTree())
        private set
    val displayMessages = mutableStateListOf<DisplayMessage>()
    val sessionsList = mutableStateListOf<SessionSummary>()
    val pendingAttachments = mutableStateListOf<AttachmentItem>()

    var isGenerating by mutableStateOf(false)
        private set

    // Settings State
    var showSettingsSheet by mutableStateOf(false)
    var showMetrics by mutableStateOf(false)
    var autoCompress by mutableStateOf(false)
    var customSystemPrompt by mutableStateOf("")
    var thinkingExpandedByDefault by mutableStateOf(true)
    var warnCloudSpeechFallback by mutableStateOf(true)
    var preferredTtsVoice by mutableStateOf<String?>(null)


    companion object {
        /**
         * Injected when Live Voice overlay is active. Keep short and spoken-only —
         * never mention think/reasoning tags (some models otherwise enter endless CoT).
         * Salvage/sanitizer still strips tags if emitted. Prefer this over messy custom
         * prompts in voice mode; think-related custom lines are stripped first.
         */
        const val VOICE_MODE_SYSTEM_HINT =
            "You are in a live voice conversation. Reply in 1-3 short spoken sentences and stop. " +
            "Natural spoken prose only — no markdown, lists, code, or role labels like Assistant:."

        /** @deprecated Sample Chat no longer shows a low-tier banner; Nano is fine. */
        @Deprecated("Low-tier banner removed; Sample Chat accepts Nano")
        val PREFERRED_MIN_TEXT_TIER: String = org.bindx.core.ModelTier.MEDIUM

        private val THINK_PROMPT_LINE = Regex(
            """(?i).*\b(think(?:ing)?\s*tags?|reasoning\s*tags?|chain[- ]of[- ]thought|<\s*/?\s*think|<\s*/?\s*redacted_reasoning|show\s+your\s+(?:work|reasoning)|private\s+reasoning)\b.*"""
        )
    }

    private fun stripThinkRelatedPromptLines(prompt: String): String {
        if (prompt.isBlank()) return ""
        return prompt.lineSequence()
            .filterNot { THINK_PROMPT_LINE.matches(it.trim()) || it.contains("<think", ignoreCase = true) }
            .joinToString("\n")
            .trim()
    }

    private fun effectiveSystemPromptForRequest(): String {
        if (!voiceCoordinator.showVoiceOverlay) {
            val custom = customSystemPrompt.trim()
            return if (custom.isNotBlank()) custom else "You are a helpful, concise AI assistant."
        }
        // Voice: drop think-related custom lines (or replace blank) so models answer in normal text.
        val cleaned = stripThinkRelatedPromptLines(customSystemPrompt)
        return if (cleaned.isBlank()) VOICE_MODE_SYSTEM_HINT
        else "$cleaned\n\n$VOICE_MODE_SYSTEM_HINT"
    }


    // Capability Dialog State
    var missingCapabilityModality by mutableStateOf<String?>(null)
    var missingCapabilityReason by mutableStateOf<String?>(null)

    // Privacy Degradation Dialog State
    var showPrivacyDegradationDialog by mutableStateOf(false)
    private var pendingAudioAction: (() -> Unit)? = null

    // Low-tier / Nano banner removed — Sample Chat works fine on Nano.
    // Kept as no-ops so any stale UI bindings compile cleanly if referenced.
    var showLowTierBanner by mutableStateOf(false)
        private set
    var lowTierBannerMessage by mutableStateOf("")
        private set

    // Expose voice coordinator state for Compose
    val showVoiceOverlay: Boolean get() = voiceCoordinator.showVoiceOverlay
    val voiceState: LiveVoiceState get() = voiceCoordinator.voiceState
    val rmsLevel: Float get() = voiceCoordinator.rmsLevel
    val userVoiceTranscript: String get() = voiceCoordinator.userVoiceTranscript
    val aiVoiceTranscript: String get() = voiceCoordinator.aiVoiceTranscript
    val voiceWorkingHint: String get() = voiceCoordinator.workingHint
    val isListening: Boolean get() = voiceCoordinator.isListening
    val audioAssistant: AudioAssistant? get() = voiceCoordinator.audioAssistant
    val ttsPlaybackState: TtsPlaybackState get() = voiceCoordinator.ttsPlaybackState
    var ttsPlayingNodeId by mutableStateOf<String?>(null)
        private set
    /** True when Chat TTS actually routes through Hub (Piper). */
    val hasLocalTts: Boolean get() = hubClient?.hasCapability(Modality.TTS) == true

    /**
     * Force platform SpeechRecognizer (privacy / degraded tests). Does not delete Hub STT paths.
     */
    var forcePlatformStt: Boolean = false
        private set

    /** Installed Hub STT flavor: streaming Sherpa preferred over batch Whisper. */
    val hubSttMode: HubSttMode
        get() {
            if (forcePlatformStt) return HubSttMode.NONE
            return hubClient?.preferredSttMode() ?: HubSttMode.NONE
        }

    /** True when Chat routes live voice STT through Hub (streaming or batch Whisper fallback). */
    val usesHubStt: Boolean get() = hubSttMode != HubSttMode.NONE

    /** Alias for privacy / badge consumers: on-device STT only if Chat uses Hub STT. */
    val hasLocalStt: Boolean get() = usesHubStt

    /** Hub reports any STT model (may include Whisper while Chat prefers Sherpa). */
    val hubHasSttCapability: Boolean get() = hubClient?.hasCapability(Modality.STT) == true

    val isCloudAudioDegraded: Boolean get() = !hasLocalTts || !hasLocalStt

    init {
        showMetrics = prefs.getBoolean("show_metrics", false)
        autoCompress = prefs.getBoolean("auto_compress", false)
        customSystemPrompt = prefs.getString("system_prompt", "") ?: ""
        thinkingExpandedByDefault = prefs.getBoolean("thinking_expanded", true)
        warnCloudSpeechFallback = !prefs.getBoolean("privacy_audio_cloud_accepted", false)
        preferredTtsVoice = prefs.getString("preferred_tts_voice", null)

        voiceCoordinator.initialize(
            hubClientProvider = { hubClient },
            sessionIdProvider = { conversationTree.sessionId },
            hubSttEnabled = { usesHubStt },
            hubSttMode = { hubSttMode }
        ) { capturedText ->
            sendMessage(capturedText)
        }
        voiceCoordinator.onBargeIn = {
            ttsPlayingNodeId = null
            stopGeneration()
        }

        sessionsList.addAll(sessionManager.getSessions())
        checkHubInstallationAndConnect()
    }

    fun onResume() {
        val installed = BindXClient.isInstalled(getApplication())
        if (installed != isHubInstalled) {
            isHubInstalled = installed
            if (isHubInstalled) {
                connectToHub()
            } else {
                hubClient = null
                currentModelName = "No AI Engine"
                availableModels.clear()
            }
        } else if (isHubInstalled && hubClient == null) {
            connectToHub()
        } else if (isHubInstalled && hubClient != null) {
            refreshAvailableModels()
        }
    }

    fun onPause() {
        voiceCoordinator.onPause()
        ttsPlayingNodeId = null
    }

    fun onStop() {
        voiceCoordinator.onStop()
        ttsPlayingNodeId = null
    }

    fun checkHubInstallationAndConnect() {
        isHubInstalled = BindXClient.isInstalled(getApplication())
        if (isHubInstalled) {
            isLoadingModels = true
            connectToHub()
        } else {
            isLoadingModels = false
            currentModelName = "No AI Engine"
            availableModels.clear()
        }
    }

    fun connectToHub() {
        if (!BindXClient.isInstalled(getApplication())) {
            isHubInstalled = false
            isLoadingModels = false
            hubClient = null
            currentModelName = "No AI Engine"
            availableModels.clear()
            return
        }
        isHubInstalled = true
        isLoadingModels = true
        serviceConnection = BindXClient.connect(
            context = getApplication(),
            onReady = { client ->
                hubClient = client
                refreshAvailableModels()
            },
            onError = {
                hubClient = null
                isLoadingModels = false
                currentModelName = "BindX Disconnected"
                viewModelScope.launch {
                    delay(2500)
                    if (hubClient == null && isHubInstalled) {
                        connectToHub()
                    }
                }
            }
        )
    }

    fun refreshAvailableModels() {
        val client = hubClient ?: run {
            isLoadingModels = false
            return
        }
        isLoadingModels = true
        viewModelScope.launch(Dispatchers.IO) {
            val textModels = client.getAvailableModels(Modality.TEXT_LLM)
            val imageModels = client.getAvailableModels(Modality.TEXT_TO_IMAGE)
            val ttsModels = client.getAvailableModels(Modality.TTS)
            val sttModels = client.getAvailableModels(Modality.STT)
            val all = textModels + imageModels + ttsModels + sttModels
            withContext(Dispatchers.Main) {
                availableModels.clear()
                for (m in all) {
                    availableModels.add(
                        ModelOption(
                            id = m.id,
                            name = m.displayName,
                            modality = m.modality,
                            tier = m.tier,
                            sizeText = formatBytes(m.sizeBytes),
                            isCurrent = false,
                            isCloud = false,
                            note = when (m.modality) {
                                Modality.TEXT_TO_IMAGE -> "Text-to-Image Diffusion • 512x512"
                                Modality.TTS -> "Neural Voice • 22.05 kHz American English"
                                Modality.STT -> "Neural Speech-to-Text • On-device Whisper"
                                else -> if (m.isResident) "Active in RAM • Zero Latency" else "100% On-Device • Private & Offline"
                            },
                            sizeBytes = m.sizeBytes
                        )
                    )
                }
                val chatModels = availableModels.filter { it.modality == Modality.TEXT_LLM }
                if (chatModels.isNotEmpty()) {
                    val matching = chatModels.find { it.name == currentModelName || it.id == currentModelName }
                    if (matching != null) {
                        currentModelName = matching.name
                    } else {
                        val resident = chatModels.find { it.note.contains("Active in RAM") }
                        currentModelName = resident?.name ?: chatModels.first().name
                    }
                } else {
                    currentModelName = "No Models Installed"
                }
                if (preferredTtsVoice == null && ttsModels.isNotEmpty()) {
                    preferredTtsVoice = ttsModels.find { it.id.contains("ryan", ignoreCase = true) }?.id ?: ttsModels.first().id
                }
                isLoadingModels = false
            }
        }
    }

    fun selectTextModel(model: ModelOption) {
        currentModelName = model.name
    }

    fun dismissLowTierBanner() {
        showLowTierBanner = false
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb = bytes / (1024 * 1024)
        return if (mb >= 1024) {
            String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)
        } else {
            "$mb MB"
        }
    }

    fun startNewChat() {
        conversationTree = ConversationTree()
        pendingAttachments.clear()
        refreshDisplayMessages()
    }

    fun loadSession(sessionId: String) {
        val loaded = sessionManager.loadSessionTree(sessionId)
        conversationTree = loaded ?: ConversationTree(sessionId = sessionId, title = "Conversation")
        refreshDisplayMessages()
    }

    fun renameSession(sessionId: String, newTitle: String) {
        sessionManager.renameSession(sessionId, newTitle)
        if (conversationTree.sessionId == sessionId) {
            conversationTree.title = newTitle
        }
        sessionsList.clear()
        sessionsList.addAll(sessionManager.getSessions())
    }

    fun deleteSession(sessionId: String) {
        sessionManager.deleteSession(sessionId)
        sessionsList.removeAll { it.id == sessionId }
        if (conversationTree.sessionId == sessionId) {
            startNewChat()
        }
    }

    fun copySessionText(sessionId: String, context: Context) {
        val tree = if (conversationTree.sessionId == sessionId) {
            conversationTree
        } else {
            sessionManager.loadSessionTree(sessionId)
        } ?: return

        val displayThread = tree.getActiveDisplayThread()
        if (displayThread.isEmpty()) {
            Toast.makeText(context, "No messages in conversation", Toast.LENGTH_SHORT).show()
            return
        }

        val formatted = buildString {
            for ((index, item) in displayThread.withIndex()) {
                val node = item.node
                val speaker = if (node.sender == "USER") {
                    "User"
                } else {
                    val rawRoute = node.route ?: "Assistant"
                    rawRoute
                        .replace("(Local CPU)", "")
                        .replace("(Local NPU)", "")
                        .replace("(Local)", "")
                        .replace("Local ", "")
                        .trim()
                        .ifBlank { "Assistant" }
                }
                if (index > 0) append("\n\n")
                append("$speaker:\n${node.text.trim()}")
            }
        }

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = ClipData.newPlainText(tree.title.ifBlank { "Conversation" }, formatted)
        clipboard?.setPrimaryClip(clip)
        Toast.makeText(context, "Full conversation copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    fun selectBranch(parentId: String?, branchIndex: Int) {
        conversationTree.selectBranch(parentId, branchIndex)
        refreshDisplayMessages()
    }

    fun refreshDisplayMessages() {
        displayMessages.clear()
        displayMessages.addAll(conversationTree.getActiveDisplayThread())
    }

    fun compressActiveContext() {
        conversationTree.compressContext()
        sessionManager.saveSession(conversationTree)
        refreshDisplayMessages()
    }

    fun handleDocumentUri(uri: Uri) {
        try {
            var fileName = "document.txt"
            var fileSize = 0L
            val contentResolver = getApplication<Application>().contentResolver
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
                }
            }

            val textBuilder = StringBuilder()
            contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream)).use { reader ->
                    var line: String? = reader.readLine()
                    var linesCount = 0
                    while (line != null && linesCount < 500) {
                        textBuilder.append(line).append("\n")
                        line = reader.readLine()
                        linesCount++
                    }
                }
            }

            pendingAttachments.add(
                AttachmentItem(
                    name = fileName,
                    mimeType = "text/plain",
                    uriString = uri.toString(),
                    extractedText = textBuilder.toString(),
                    sizeBytes = fileSize
                )
            )
            Toast.makeText(getApplication(), "Attached $fileName (${fileSize / 1024} KB)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(getApplication(), "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun handleImageUri(uri: Uri) {
        val decision = ModalityIntentRouter.analyze("", hasImageAttachment = true, hubClient = hubClient)
        when (decision) {
            is RoutingDecision.MissingCapability -> {
                showMissingCapabilityDialog(decision.requiredModality, decision.reason)
            }
            else -> {
                pendingAttachments.add(
                    AttachmentItem(
                        name = "Photo_${System.currentTimeMillis()}.jpg",
                        mimeType = "image/jpeg",
                        uriString = uri.toString()
                    )
                )
            }
        }
    }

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
            val fallback = context.packageManager.getLaunchIntentForPackage("org.bindx.runtime")
            if (fallback != null) context.startActivity(fallback)
        }
    }

    // Voice Delegation with Graceful Degradation Privacy Disclosure
    fun toggleVoiceListening(hasMicPermission: Boolean, requestPermission: () -> Unit) {
        // Use routing-aware hasLocalStt/hasLocalTts (not raw Hub capability for STT).
        val isDegraded = isCloudAudioDegraded
        val privacyAccepted = prefs.getBoolean("privacy_audio_cloud_accepted", false)

        if (isDegraded && !privacyAccepted && !voiceCoordinator.showVoiceOverlay) {
            showPrivacyDegradationDialog = true
            pendingAudioAction = {
                voiceCoordinator.toggleVoiceListening(isHubInstalled, hasMicPermission, requestPermission)
            }
            return
        }

        voiceCoordinator.toggleVoiceListening(isHubInstalled, hasMicPermission, requestPermission)
    }

    fun acceptPrivacyDegradation(dontAskAgain: Boolean) {
        if (dontAskAgain) {
            prefs.edit().putBoolean("privacy_audio_cloud_accepted", true).apply()
            warnCloudSpeechFallback = false
        }
        showPrivacyDegradationDialog = false
        val action = pendingAudioAction
        pendingAudioAction = null
        action?.invoke()
    }

    fun dismissPrivacyDegradation() {
        showPrivacyDegradationDialog = false
        pendingAudioAction = null
    }

    fun openBindXForAudioUpgrade() {
        showPrivacyDegradationDialog = false
        pendingAudioAction = null
        // Prefer the modality Chat is actually missing on the voice path.
        val modality = when {
            !hasLocalTts -> Modality.TTS
            !usesHubStt -> Modality.STT
            else -> Modality.TTS
        }
        requestModalityFromHub(modality)
    }

    fun setWarnCloudSpeechFallbackSetting(enabled: Boolean) {
        warnCloudSpeechFallback = enabled
        prefs.edit().putBoolean("privacy_audio_cloud_accepted", !enabled).apply()
    }

    fun startVoiceMode() {
        voiceCoordinator.startVoiceMode(isHubInstalled)
    }

    fun stopVoiceMode() {
        voiceCoordinator.stopVoiceMode()
        ttsPlayingNodeId = null
    }

    fun interruptVoicePlayback() {
        voiceCoordinator.interruptPlayback()
        ttsPlayingNodeId = null
    }

    fun toggleVoiceMic() {
        voiceCoordinator.toggleMic()
    }

    fun injectStreamingSpeechFixture(wavPath: String? = null) {
        voiceCoordinator.injectStreamingSpeechFixture(wavPath)
    }

    fun simulateVoiceTurn(prompt: String) {
        voiceCoordinator.simulateVoiceTurn(prompt, isHubInstalled)
    }

    fun testHubSttTurn(phrase: String) {
        // Drop leftover LLM/TTS so Hub single-flight Piper does not cancel the fixture.
        stopGeneration()
        voiceCoordinator.testHubSttTurn(phrase, isHubInstalled, preferredTtsVoice)
    }

    /**
     * Sprint 1 harness: Hub STT unavailable → privacy notice → platform STT audit path.
     * Does not open AudioRecord / SpeechRecognizer (no leftover mic).
     */
    fun testPlatformSttFallback(phrase: String) {
        stopGeneration()
        voiceCoordinator.stopVoiceMode()
        forcePlatformStt = true
        prefs.edit().putBoolean("privacy_audio_cloud_accepted", false).apply()
        warnCloudSpeechFallback = true
        Log.i(
            TAG,
            "TEST_PRIVACY_SHOWN: hasLocalStt=$hasLocalStt hasLocalTts=$hasLocalTts " +
                "usesHubStt=$usesHubStt degraded=$isCloudAudioDegraded"
        )
        showPrivacyDegradationDialog = true
        pendingAudioAction = {
            voiceCoordinator.syncAuditSessionForTest()
            audioAssistant?.simulateVoiceTurn(phrase.ifBlank { "Platform speech fallback." })
            viewModelScope.launch {
                delay(800)
                stopGeneration()
                forcePlatformStt = false
                voiceCoordinator.stopVoiceMode()
            }
        }
        viewModelScope.launch {
            delay(500)
            if (showPrivacyDegradationDialog) {
                acceptPrivacyDegradation(dontAskAgain = false)
            }
        }
    }

    fun setTtsVoice(voiceId: String?) {
        preferredTtsVoice = voiceId
        prefs.edit().putString("preferred_tts_voice", voiceId).apply()
    }

    fun speak(text: String, voice: String? = null, onDone: (() -> Unit)? = null) {
        voiceCoordinator.speak(text, voice ?: preferredTtsVoice, onDone)
    }

    fun toggleSpeakMessage(nodeId: String, text: String) {
        val assistant = audioAssistant ?: return
        if (ttsPlayingNodeId == nodeId) {
            when (ttsPlaybackState) {
                // pauseSpeaking freezes the player. resumeSpeaking continues that same pause.
                TtsPlaybackState.PLAYING, TtsPlaybackState.LOADING -> assistant.pauseSpeaking()
                TtsPlaybackState.PAUSED -> assistant.resumeSpeaking()
                TtsPlaybackState.IDLE -> {
                    ttsPlayingNodeId = nodeId
                    assistant.speak(text, preferredTtsVoice) {
                        if (ttsPlayingNodeId == nodeId) ttsPlayingNodeId = null
                    }
                }
            }
        } else {
            ttsPlayingNodeId = nodeId
            assistant.speak(text, preferredTtsVoice) {
                if (ttsPlayingNodeId == nodeId) ttsPlayingNodeId = null
            }
        }
    }

    fun restartSpeakMessage(nodeId: String, text: String) {
        val assistant = audioAssistant ?: return
        ttsPlayingNodeId = nodeId
        if (assistant.cachedUtteranceMatches(text)) {
            // Replay the cached WAV from the start. This is not resumeSpeaking.
            assistant.restartSpeaking()
        } else {
            assistant.speak(text, preferredTtsVoice) {
                if (ttsPlayingNodeId == nodeId) ttsPlayingNodeId = null
            }
        }
    }

    fun postAssistantSpeech(text: String, userPrompt: String? = null, voice: String? = null) {
        if (!userPrompt.isNullOrBlank()) {
            val lastNode = conversationTree.findLastNode()
            if (lastNode == null) {
                conversationTree.addRootMessage("USER", userPrompt)
            } else {
                conversationTree.appendChild(lastNode.id, "USER", userPrompt)
            }
        }
        val lastNode = conversationTree.findLastNode()
        val aiNode = if (lastNode == null) {
            conversationTree.addRootMessage("AI", text)
        } else {
            conversationTree.appendChild(lastNode.id, "AI", text)
        }
        refreshDisplayMessages()
        sessionManager.saveSession(conversationTree)
        voiceCoordinator.speak(text, voice ?: preferredTtsVoice)
    }

    fun stopGeneration() {
        inferenceCoordinator.cancelActiveJob()
        isGenerating = false
    }

    fun updateMetrics(enabled: Boolean) {
        showMetrics = enabled
        prefs.edit().putBoolean("show_metrics", enabled).apply()
    }

    fun updateAutoCompress(enabled: Boolean) {
        autoCompress = enabled
        prefs.edit().putBoolean("auto_compress", enabled).apply()
    }

    fun updateCustomSystemPrompt(prompt: String) {
        customSystemPrompt = prompt
        prefs.edit().putString("system_prompt", prompt).apply()
    }

    fun updateThinkingExpanded(expanded: Boolean) {
        thinkingExpandedByDefault = expanded
        prefs.edit().putBoolean("thinking_expanded", expanded).apply()
    }

    fun sendMessage(rawPrompt: String) {
        if (!isHubInstalled) {
            Toast.makeText(getApplication(), "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(getApplication())
            return
        }
        val client = hubClient
        if (client == null) {
            Toast.makeText(getApplication(), "Connecting to BindX daemon...", Toast.LENGTH_SHORT).show()
            connectToHub()
            return
        }
        if (availableModels.isEmpty()) {
            Toast.makeText(getApplication(), "No models installed in BindX. Opening BindX...", Toast.LENGTH_LONG).show()
            BindXClient.openBindX(getApplication())
            return
        }

        // Analyze intent
        val decision = ModalityIntentRouter.analyze(rawPrompt, pendingAttachments.any { it.mimeType.startsWith("image/") }, client)
        if (decision is RoutingDecision.MissingCapability) {
            showMissingCapabilityDialog(decision.requiredModality, decision.reason)
            return
        }

        // Build composite prompt with document attachments if any
        val promptBuilder = StringBuilder()
        for (att in pendingAttachments) {
            if (!att.extractedText.isNullOrBlank()) {
                promptBuilder.append("[Attached Document: ${att.name}]\n")
                promptBuilder.append(att.extractedText).append("\n\n")
            }
        }
        promptBuilder.append(rawPrompt)
        val finalPrompt = promptBuilder.toString()

        val attachmentsList = pendingAttachments.toList()
        pendingAttachments.clear()

        Log.i(
            TAG,
            "TEST_CHAT_USER_MSG: session=${conversationTree.sessionId} text='${rawPrompt.take(80)}'"
        )

        // Append user message node to conversation tree
        val lastNode = conversationTree.findLastNode()
        val userNode = if (lastNode == null) {
            conversationTree.addRootMessage("USER", rawPrompt)
        } else {
            conversationTree.appendChild(lastNode.id, "USER", rawPrompt, attachmentsList)
        }

        // Update session title if first message
        if (conversationTree.title == "New Chat" && rawPrompt.isNotBlank()) {
            conversationTree.title = rawPrompt.take(28)
        }

        // Create AI placeholder node
        val aiNode = conversationTree.appendChild(userNode.id, "AI", "")
        aiNode.isGenerating = true

        // Persist user prompt immediately (voice and text) so history is not lost if LLM fails.
        sessionManager.saveSession(conversationTree)
        sessionsList.clear()
        sessionsList.addAll(sessionManager.getSessions())

        refreshDisplayMessages()

        // Stream neural inference via InferenceCoordinator
        streamingSentenceBuffer.reset()
        voiceAnswerGate.reset()
        val voiceMode = voiceCoordinator.showVoiceOverlay
        val ttsDecision = StreamingTtsBudget.decide(currentTtsSnapshot())
        activeStreamingMode = if (hasLocalTts) ttsDecision.mode else StreamingTtsMode.SERIAL
        // Voice: speak answer sentences ASAP (even under SERIAL budget) so thinking is not dead air.
        // Non-voice keeps budgeted OVERLAP vs post-complete SERIAL.
        val voiceAnswerStream = voiceMode
        Log.i(
            StreamingTtsBudget.TAG,
            "mode=$activeStreamingMode reason=${ttsDecision.reason} hasLocalTts=$hasLocalTts voiceAnswerStream=$voiceAnswerStream"
        )
        if (voiceMode && voiceCoordinator.voiceState != LiveVoiceState.THINKING) {
            // Text-entered prompt while overlay open (no STT path) — still avoid silence.
            voiceCoordinator.enterThinkingWithAck()
        }
        inferenceCoordinator.streamInference(
            scope = viewModelScope,
            client = client,
            conversationTree = conversationTree,
            aiNodeId = aiNode.id,
            prompt = finalPrompt,
            currentModelName = currentModelName,
            availableModels = availableModels,
            customSystemPrompt = effectiveSystemPromptForRequest(),
            onDisplayRefresh = { refreshDisplayMessages() },
            onVoiceTranscriptUpdated = { text ->
                if (voiceCoordinator.showVoiceOverlay) {
                    // Answer text only (CoT stays in node.thinkingText, collapsed in overlay).
                    voiceCoordinator.aiVoiceTranscript = text
                }
            },
            onVisibleTextDelta = { delta, _ ->
                val streamNow = voiceAnswerStream ||
                    (activeStreamingMode == StreamingTtsMode.OVERLAP && voiceCoordinator.showVoiceOverlay)
                if (!streamNow) return@streamInference
                val sentences = streamingSentenceBuffer.append(delta)
                for (raw in sentences) {
                    val toSpeak = if (voiceMode) voiceAnswerGate.accept(raw) else listOf(raw)
                    for (s in toSpeak) {
                        enqueueVoiceAnswerSentence(aiNode.id, s)
                    }
                    if (voiceMode && toSpeak.isEmpty() && !voiceAnswerGate.answerStarted) {
                        voiceCoordinator.updateWorkingHint("Working on your answer…")
                    }
                }
            },
            onThinkingActiveChanged = { active ->
                if (!voiceCoordinator.showVoiceOverlay) return@streamInference
                if (active) {
                    voiceAnswerGate.markersHandledThinking = true
                    voiceCoordinator.updateWorkingHint("Thinking… (answer next)")
                } else {
                    voiceAnswerGate.markersHandledThinking = true
                    voiceCoordinator.updateWorkingHint("Almost ready…")
                }
            },
            onInferenceCompleted = { completedAiNode, fullText ->
                Log.i(
                    TAG,
                    "TEST_CHAT_LLM_SUCCESS: session=${conversationTree.sessionId} " +
                        "chars=${fullText.length} preview='${fullText.take(80).replace("\n", " ")}'"
                )
                sessionManager.saveSession(conversationTree)
                sessionsList.clear()
                sessionsList.addAll(sessionManager.getSessions())

                if (autoCompress && conversationTree.calculateActiveTokens() > 1600) {
                    conversationTree.compressContext()
                    sessionManager.saveSession(conversationTree)
                    refreshDisplayMessages()
                }

                if (voiceCoordinator.showVoiceOverlay && fullText.isNotBlank()) {
                    val tail = streamingSentenceBuffer.flush()
                    val gatedTail = when {
                        tail.isBlank() -> ""
                        voiceAnswerGate.answerStarted || voiceAnswerGate.markersHandledThinking -> tail
                        VoiceAnswerGate.looksLikeThinkingPreamble(tail) -> ""
                        else -> tail
                    }
                    if (voiceCoordinator.isStreamingSpeak || gatedTail.isNotBlank() || voiceAnswerGate.answerStarted) {
                        ttsPlayingNodeId = completedAiNode.id
                        if (!voiceCoordinator.isStreamingSpeak) {
                            voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
                            voiceCoordinator.beginStreamingSpeak(preferredTtsVoice) {
                                if (ttsPlayingNodeId == completedAiNode.id) ttsPlayingNodeId = null
                                voiceCoordinator.onAnswerSpeakFinished()
                            }
                        }
                        if (gatedTail.isNotBlank()) voiceCoordinator.enqueueSpeak(gatedTail)
                        voiceCoordinator.endStreamingSpeak()
                    } else {
                        // No sentence boundaries mid-stream: speak sanitized full answer once.
                        voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
                        ttsPlayingNodeId = completedAiNode.id
                        voiceCoordinator.speak(fullText, preferredTtsVoice) {
                            if (ttsPlayingNodeId == completedAiNode.id) ttsPlayingNodeId = null
                            voiceCoordinator.onAnswerSpeakFinished()
                        }
                    }
                } else if (!voiceCoordinator.showVoiceOverlay && fullText.isNotBlank() &&
                    activeStreamingMode != StreamingTtsMode.OVERLAP
                ) {
                    // Text mode SERIAL unchanged — no auto-speak.
                }
            },
            onInferenceRetrying = { _, _, message ->
                Log.i(TAG, "TEST_CHAT_LLM_RETRY: $message")
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                    voiceCoordinator.aiVoiceTranscript = message
                }
            },            onInferenceFailed = { _, message ->
                Log.e(TAG, "TEST_CHAT_LLM_ERROR: $message")
                sessionManager.saveSession(conversationTree)
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.onBindXInferenceFailed(message)
                }
            },            onGenerationStateChanged = { generating ->
                isGenerating = generating
            }
        )
    }

    /** Start / continue answer TTS for a completed spoken sentence (voice ASAP path). */
    private fun enqueueVoiceAnswerSentence(aiNodeId: String, sentence: String) {
        if (sentence.isBlank()) return
        if (!voiceCoordinator.isStreamingSpeak) {
            ttsPlayingNodeId = aiNodeId
            voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
            voiceCoordinator.beginStreamingSpeak(preferredTtsVoice) {
                if (ttsPlayingNodeId == aiNodeId) ttsPlayingNodeId = null
                voiceCoordinator.onAnswerSpeakFinished()
            }
        }
        voiceCoordinator.enqueueSpeak(sentence)
    }

    fun branchAndExecute(targetUserNodeId: String, newText: String) {
        val client = hubClient ?: return
        val newBranchNode = conversationTree.branchMessage(targetUserNodeId, newText)

        val aiNode = conversationTree.appendChild(newBranchNode.id, "AI", "")
        aiNode.isGenerating = true

        refreshDisplayMessages()

        inferenceCoordinator.streamInference(
            scope = viewModelScope,
            client = client,
            conversationTree = conversationTree,
            aiNodeId = aiNode.id,
            prompt = newText,
            currentModelName = currentModelName,
            availableModels = availableModels,
            customSystemPrompt = effectiveSystemPromptForRequest(),
            onDisplayRefresh = { refreshDisplayMessages() },
            onVoiceTranscriptUpdated = { text ->
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.aiVoiceTranscript = text
                }
            },
            onInferenceCompleted = { _, _ ->
                sessionManager.saveSession(conversationTree)
                sessionsList.clear()
                sessionsList.addAll(sessionManager.getSessions())
            },
            onInferenceRetrying = { _, _, message ->
                Log.i(TAG, "TEST_CHAT_LLM_RETRY: $message")
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                    voiceCoordinator.aiVoiceTranscript = message
                }
            },            onInferenceFailed = { _, message ->
                Log.e(TAG, "TEST_CHAT_LLM_ERROR: $message")
                sessionManager.saveSession(conversationTree)
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.onBindXInferenceFailed(message)
                }
            },            onGenerationStateChanged = { generating ->
                isGenerating = generating
            }
        )
    }

    fun retryResponse(aiNodeId: String) {
        val client = hubClient ?: return
        val aiNode = conversationTree.nodes[aiNodeId] ?: return
        val parentUserNode = aiNode.parentId?.let { conversationTree.nodes[it] } ?: return
        aiNode.text = ""
        aiNode.thinkingText = null
        aiNode.isGenerating = true
        refreshDisplayMessages()

        inferenceCoordinator.streamInference(
            scope = viewModelScope,
            client = client,
            conversationTree = conversationTree,
            aiNodeId = aiNode.id,
            prompt = parentUserNode.text,
            currentModelName = currentModelName,
            availableModels = availableModels,
            customSystemPrompt = effectiveSystemPromptForRequest(),
            onDisplayRefresh = { refreshDisplayMessages() },
            onVoiceTranscriptUpdated = { text ->
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.aiVoiceTranscript = text
                }
            },
            onInferenceCompleted = { _, _ ->
                sessionManager.saveSession(conversationTree)
                sessionsList.clear()
                sessionsList.addAll(sessionManager.getSessions())
            },
            onInferenceRetrying = { _, _, message ->
                Log.i(TAG, "TEST_CHAT_LLM_RETRY: $message")
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                    voiceCoordinator.aiVoiceTranscript = message
                }
            },            onInferenceFailed = { _, message ->
                Log.e(TAG, "TEST_CHAT_LLM_ERROR: $message")
                sessionManager.saveSession(conversationTree)
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.onBindXInferenceFailed(message)
                }
            },            onGenerationStateChanged = { generating ->
                isGenerating = generating
            }
        )
    }

    private val streamingSentenceBuffer = StreamingSentenceBuffer()
    private val voiceAnswerGate = VoiceAnswerGate()
    private var activeStreamingMode: StreamingTtsMode = StreamingTtsMode.SERIAL

    private fun readTtsStreamOverride(): String? {
        val pref = prefs.getString("tts_stream_mode", null)?.trim()?.takeIf { it.isNotEmpty() && it != "auto" }
        if (pref != null) return pref
        return try {
            val f = File(getApplication<Application>().getExternalFilesDir(null), "tts_stream_mode")
            if (f.exists()) f.readText().trim().takeIf { it.isNotEmpty() && it != "auto" } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun currentTtsSnapshot(): StreamingTtsSnapshot {
        val am = getApplication<Application>().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val llm = availableModels.find { it.name == currentModelName || it.id == currentModelName }
        return StreamingTtsSnapshot(
            availMemBytes = mi.availMem,
            totalMemBytes = mi.totalMem,
            lowMemory = mi.lowMemory,
            loadedLlmSizeBytes = llm?.sizeBytes ?: 0L,
            override = readTtsStreamOverride()
        )
    }

    override fun onCleared() {
        super.onCleared()
        voiceCoordinator.release()
        serviceConnection?.let {
            try {
                getApplication<Application>().unbindService(it)
            } catch (e: Exception) {
                Log.w(TAG, "Error unbinding Hub service: ${e.message}")
            }
        }
    }
}
