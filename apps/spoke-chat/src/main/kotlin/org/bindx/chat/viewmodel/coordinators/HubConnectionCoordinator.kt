package org.bindx.chat.viewmodel.coordinators

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.ModalityFirstPick
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.BindXClient
import org.bindx.client.BindXReconnectExhaustedException
import org.bindx.client.HubSttMode
import org.bindx.core.Modality
import org.bindx.runtime.common.ModalityFavorites

class HubConnectionCoordinator(
    private val application: Application,
    private val scopeProvider: () -> CoroutineScope,
    private val onHubClientReady: (BindXClient) -> Unit,
    private val onHubClientError: () -> Unit,
) {
    private val cloudSyncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "org.bindx.runtime.action.SYNC_CLOUD_MODELS") {
                Log.i("HubConnectionCoordinator", "SYNC_CLOUD_MODELS received; refreshing available models")
                refreshAvailableModels()
            }
        }
    }

    init {
        val syncFilter = IntentFilter("org.bindx.runtime.action.SYNC_CLOUD_MODELS")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            application.registerReceiver(cloudSyncReceiver, syncFilter, Context.RECEIVER_EXPORTED)
        } else {
            application.registerReceiver(cloudSyncReceiver, syncFilter)
        }
    }

    /** Main thread, after a model list has been applied and the text selection is settled. */
    var onModelsReady: (() -> Unit)? = null
    var hubClient: BindXClient? by mutableStateOf<BindXClient?>(null)
        private set
    var isHubInstalled: Boolean by mutableStateOf(false)
        private set
    var isLoadingModels: Boolean by mutableStateOf(true)
        private set
    val availableModels: SnapshotStateList<ModelOption> = mutableStateListOf()
    var currentModelName: String by mutableStateOf("No AI Engine")
        private set

    /** Catalog id of the text engine. A legacy value may still be a display name until the next refresh. */
    var selectedTextModelId: String? by mutableStateOf<String?>(null)
        private set

    var serviceConnection: ServiceConnection? = null
    var preferredTtsVoice: String? by mutableStateOf<String?>(null)
        private set
    var selectedVisionModelId: String? by mutableStateOf<String?>(null)
        private set
    var selectedSttModelId: String? by mutableStateOf<String?>(null)
        private set
    var selectedImageGenModelId: String? by mutableStateOf<String?>(null)
        private set
    var visionLinked: Boolean by mutableStateOf(true)
        private set
    var sttLinked: Boolean by mutableStateOf(false)
        private set
    var ttsLinked: Boolean by mutableStateOf(false)
        private set

    private var storedPrefs: SharedPreferences? = null
    private var isConnecting: Boolean = false

    fun checkHubInstallationAndConnect(prefs: SharedPreferences) {
        storedPrefs = prefs
        preferredTtsVoice = prefs.getString("preferred_tts_voice", null)
        selectedVisionModelId = prefs.getString("preferred_vision_model", null)
        selectedSttModelId = prefs.getString("preferred_stt_model", null)
        selectedImageGenModelId = prefs.getString("preferred_image_gen_model", null)
        visionLinked = prefs.getBoolean("vision_linked", true)
        sttLinked = prefs.getBoolean("stt_linked", false)
        ttsLinked = prefs.getBoolean("tts_linked", false)
        val savedTextModel = prefs.getString("preferred_text_model", null)
        selectedTextModelId = savedTextModel
        // A catalog URI is not a label. A legacy display name can show until the list resolves.
        if (!savedTextModel.isNullOrBlank() && !savedTextModel.startsWith("webapi://")) {
            currentModelName = savedTextModel
        }
        isHubInstalled = BindXClient.isInstalled(application)
        if (isHubInstalled) {
            isLoadingModels = true
            val cached = CatalogCache.load(application)
            if (cached.isNotEmpty()) {
                applyModelCatalog(cached, isFromCache = true)
            }
            connectToHub()
        } else {
            isLoadingModels = false
            currentModelName = "No AI Engine"
            availableModels.clear()
        }
    }

    fun onResume() {
        val installed: Boolean = BindXClient.isInstalled(application)
        if (installed != isHubInstalled) {
            isHubInstalled = installed
            if (isHubInstalled) {
                connectToHub()
            } else {
                hubClient = null
                currentModelName = "No AI Engine"
                availableModels.clear()
            }
        } else if (isHubInstalled && hubClient == null && !isConnecting) {
            connectToHub()
        } else if (isHubInstalled && hubClient != null) {
            refreshAvailableModels()
        }
    }

    fun connectToHub() {
        if (!BindXClient.isInstalled(application)) {
            isHubInstalled = false
            isLoadingModels = false
            isConnecting = false
            hubClient = null
            currentModelName = "No AI Engine"
            availableModels.clear()
            return
        }
        isHubInstalled = true
        isLoadingModels = true
        // One connection at a time: a new connect replaces the old one and its reconnect budget.
        disposeConnection()
        isConnecting = true
        val requested = buildSet {
            add(Modality.TEXT_LLM)
            add(Modality.VISION)
            add(Modality.TEXT_TO_IMAGE)
            add(Modality.TTS)
            add(Modality.STT)
            val savedId = selectedTextModelId
            if (!savedId.isNullOrBlank() && savedId.startsWith("webapi://")) {
                val endpointId = savedId.removePrefix("webapi://").substringBefore('/')
                if (endpointId.isNotBlank()) {
                    add("priority_endpoint:$endpointId")
                }
            }
        }
        serviceConnection =
            BindXClient.connect(
                context = application,
                requestedModalities = requested,
                onReady = { client: BindXClient ->
                    Log.i("HubConnectionCoordinator", "BindXClient.connect onReady; refreshing models")
                    isConnecting = false
                    hubClient = client
                    onHubClientReady(client)
                    if (availableModels.isNotEmpty() && !selectedTextModelId.isNullOrBlank()) {
                        onModelsReady?.invoke()
                    }
                    refreshAvailableModels()
                },
                // The SDK reconnects on its own, at most BindXRetry.MAX_RETRIES times (the same limit as the
                // 508 retry). Spoke does not start a second loop; onResume starts a fresh connection.
                onError = { error: Throwable ->
                    Log.w("HubConnectionCoordinator", "BindXClient.connect onError: ${error.message}")
                    isConnecting = false
                    hubClient = null
                    isLoadingModels = false
                    currentModelName =
                        if (error is BindXReconnectExhaustedException) "BindX Disconnected" else "Reconnecting to BindX..."
                    onHubClientError()
                },
            )
    }

    private var refreshJob: kotlinx.coroutines.Job? = null

    fun refreshAvailableModels() {
        val client: BindXClient =
            hubClient ?: run {
                isLoadingModels = false
                return
            }
        isLoadingModels = true
        refreshJob?.cancel()
        refreshJob = scopeProvider().launch(Dispatchers.IO) {
            Log.i("HubConnectionCoordinator", "refreshAvailableModels: fetching catalog")
            val fetched = kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                client.getAvailableModels("").distinctBy { it.id }
            }
            if (fetched == null) {
                Log.w("HubConnectionCoordinator", "refreshAvailableModels: timed out after 30s")
            }
            val all = fetched ?: emptyList()
            Log.i("HubConnectionCoordinator", "refreshAvailableModels: fetched ${all.size} models")
            val mapped = ArrayList<ModelOption>(all.size)
            for (m in all) {
                val resolvedStt = if (m.modality == Modality.STT) {
                    val mode = SpeechInCatalog.catalogMode(m.sttMode)
                    if (mode == null) {
                        Log.e("HubConnectionCoordinator", "STT model ${m.id} has no catalog sttMode; omitting it.")
                        continue
                    }
                    mode
                } else {
                    HubSttMode.NONE
                }
                mapped.add(
                    ModelOption(
                        id = m.id,
                        name = m.displayName,
                        modality = m.modality,
                        tier = m.tier,
                        sizeText = if (m.isCloud) "" else formatBytes(m.sizeBytes),
                        isCurrent = false,
                        isCloud = m.isCloud,
                        note =
                            when {
                                m.isCloud -> if (m.providerName.isNotBlank()) "☁️ ${m.providerName}" else "☁️ Web API"
                                m.modality == Modality.TEXT_TO_IMAGE -> "Text-to-Image Diffusion • 512x512"
                                m.modality == Modality.TTS -> "Neural Voice • 22.05 kHz American English"
                                m.modality == Modality.STT -> SpeechInCatalog.noteForMode(resolvedStt)
                                else -> if (m.isResident) "Active in RAM • Ready" else "On-Device • Offline"
                            },
                        sizeBytes = m.sizeBytes,
                        contextWindow = m.contextWindow,
                        format = m.format,
                        modalitiesCsv = m.modalitiesCsv,
                        maxImageEdge = m.maxImageEdge,
                        visionPatchPx = m.visionPatchPx,
                        visionMinTokens = m.visionMinTokens,
                        visionMaxTokens = m.visionMaxTokens,
                        visionTokenBudget = m.visionTokenBudget,
                        visionTokenBudgetImportant = m.visionTokenBudgetImportant,
                        visionMaxEdgeImportant = m.visionMaxEdgeImportant,
                        visionVideoTokenBudget = m.visionVideoTokenBudget,
                        sttMode = m.sttMode, // every row: an all-in-one TEXT_LLM row must be able to say it streams (STT-05.2)
                        voices = m.voices,
                        acceleration = m.acceleration,
                        isAvailable = m.isAvailable,
                        classificationError = m.classificationError,
                        providerName = m.providerName,
                        favoriteModalities = m.favoriteModalities,
                        canCallTools = m.canCallTools,
                        canThink = m.canThink,
                        hubThinkingEnabled = m.hubThinkingEnabled,
                        hubThinkingLockedOff = m.hubThinkingLockedOff,
                        loadedContextWindow = m.loadedContextWindow,
                        growContext = m.growContext,
                        supportedReasoningEfforts = m.supportedReasoningEfforts,
                    ),
                )
            }
            if (mapped.isNotEmpty()) {
                CatalogCache.save(application, mapped)
            } else if (fetched != null) {
                CatalogCache.clear(application)
            }
            withContext(Dispatchers.Main) {
                applyModelCatalog(mapped, isFromCache = false)
            }
        }
    }

    private fun applyModelCatalog(models: List<ModelOption>, isFromCache: Boolean) {
        availableModels.clear()
        availableModels.addAll(models)
                val chatModels: List<ModelOption> =
                    availableModels.filter {
                        it.modality == Modality.TEXT_LLM ||
                            it.modalitiesCsv
                                .split(',', ';', '|')
                                .map { c -> c.trim().uppercase() }
                                .contains(Modality.TEXT_LLM) ||
                            it.modalitiesCsv
                                .split(',', ';', '|')
                                .map { c -> c.trim().uppercase() }
                                .contains("MULTIMODAL")
                    }
                val visionModels: List<ModelOption> =
                    availableModels.filter {
                        it.modality == Modality.VISION ||
                            it.modalitiesCsv
                                .split(',', ';', '|')
                                .map { c -> c.trim().uppercase() }
                                .contains(Modality.VISION) ||
                            it.modalitiesCsv
                                .split(',', ';', '|')
                                .map { c -> c.trim().uppercase() }
                                .contains("MULTIMODAL")
                    }
                val imageModels: List<ModelOption> =
                    availableModels.filter {
                        it.modality == Modality.TEXT_TO_IMAGE ||
                            it.modalitiesCsv
                                .split(',', ';', '|')
                                .map { c -> c.trim().uppercase() }
                                .contains(Modality.TEXT_TO_IMAGE)
                    }
                val sttModels: List<ModelOption> = availableModels.filter { it.modality == Modality.STT }

                // 1. Text LLM selection. The saved key is the catalog id. A shared display name is not.
                val chosenChatModel: ModelOption?
                if (chatModels.isNotEmpty()) {
                    val savedKey = selectedTextModelId
                    val matching: ModelOption? = TextModelPick.resolve(chatModels, savedKey)
                    val orderedChat = ModalityFirstPick.ordered(chatModels, Modality.TEXT_LLM)
                    val favoriteChat = orderedChat.firstOrNull()?.takeIf { ModalityFirstPick.isFavorite(it, Modality.TEXT_LLM) }
                    val selected = matching ?: favoriteChat ?: (
                        chatModels.find {
                            it.note.contains("Active in RAM") &&
                                ModalityFavorites.pickable(it.isCloud, it.isAvailable, it.classificationError)
                        } ?: orderedChat.firstOrNull() ?: chatModels.first()
                        )
                    if (matching != null && savedKey != matching.id) {
                        storedPrefs?.edit()?.putString("preferred_text_model", matching.id)?.apply()
                    }
                    selectedTextModelId = selected.id
                    currentModelName = selected.name
                    chosenChatModel = selected
                } else {
                    selectedTextModelId = null
                    currentModelName = "No Models Installed"
                    chosenChatModel = null
                }

                // 2. Vision selection
                if (visionModels.isNotEmpty()) {
                    val matching = visionModels.find { it.id == selectedVisionModelId }
                    if (matching != null) {
                        selectedVisionModelId = matching.id
                    } else if (chosenChatModel != null && visionModels.any { it.id == chosenChatModel.id }) {
                        selectedVisionModelId = chosenChatModel.id
                    } else {
                        selectedVisionModelId = ModalityFirstPick.ordered(visionModels, Modality.VISION).firstOrNull()?.id
                            ?: visionModels.first().id
                    }
                } else {
                    selectedVisionModelId = null
                }

                // 3. TTS voice selection. A saved LFM3 id stays; a dedicated voice is the fallback.
                // Linking means the voice is the text model, so a refresh does not put Piper back.
                // The same model left in the voice slot after a non-speaking text model is the link.
                val center = chosenChatModel
                if (center != null && ConversationEngine.linksSpeechOut(center, preferredTtsVoice, ttsLinked)) {
                    val nextVoice = center.id
                    val changed = !ttsLinked || !nextVoice.equals(preferredTtsVoice, ignoreCase = true)
                    ttsLinked = true
                    preferredTtsVoice = nextVoice
                    if (changed) {
                        storedPrefs?.edit()
                            ?.putBoolean("tts_linked", true)
                            ?.putString("preferred_tts_voice", nextVoice)
                            ?.apply()
                    }
                } else {
                    if (center == null || !ConversationEngine.canLinkSpeechOut(center)) ttsLinked = false
                    val speakers = availableModels.filter { ConversationEngine.canSpeak(it) && !SpeechInCatalog.isPlatformRow(it) }
                    val dedicated = speakers.filter { it.modality == Modality.TTS }
                    when {
                        preferredTtsVoice == SpeechInCatalog.PLATFORM_TTS_ID -> Unit

                        speakers.any { it.id.equals(preferredTtsVoice, ignoreCase = true) } -> {
                            preferredTtsVoice = speakers.first { it.id.equals(preferredTtsVoice, ignoreCase = true) }.id
                        }

                        dedicated.isNotEmpty() -> {
                            val orderedTts = ModalityFirstPick.ordered(dedicated, Modality.TTS)
                            val favoriteTts = orderedTts.firstOrNull()?.takeIf { ModalityFirstPick.isFavorite(it, Modality.TTS) }
                            preferredTtsVoice = favoriteTts?.id
                                ?: dedicated.find { it.id.contains("ryan", ignoreCase = true) }?.id
                                ?: dedicated.first().id
                        }

                        speakers.isNotEmpty() -> {
                            preferredTtsVoice = speakers.first().id
                        }

                        else -> preferredTtsVoice = SpeechInCatalog.PLATFORM_TTS_ID
                    }
                }

                // 4. STT selection — preserve platform row; otherwise prefer installed BindX pack.
                when {
                    selectedSttModelId == SpeechInCatalog.PLATFORM_STT_ID -> {
                        // keep platform
                    }

                    sttModels.isNotEmpty() -> {
                        val matching = sttModels.find { it.id == selectedSttModelId }
                        selectedSttModelId = matching?.id
                            ?: ModalityFirstPick.ordered(sttModels, Modality.STT).firstOrNull()?.id
                            ?: sttModels.first().id
                    }

                    else -> {
                        selectedSttModelId = SpeechInCatalog.PLATFORM_STT_ID
                    }
                }

                // 5. Image Gen selection
                if (imageModels.isNotEmpty()) {
                    val matching = imageModels.find { it.id == selectedImageGenModelId }
                    selectedImageGenModelId = matching?.id
                        ?: ModalityFirstPick.ordered(imageModels, Modality.TEXT_TO_IMAGE).firstOrNull()?.id
                        ?: imageModels.first().id
                } else {
                    selectedImageGenModelId = null
                }

                val centerSees = chosenChatModel?.let { ConversationEngine.seesImages(it) } == true
                if (!centerSees) visionLinked = false
                if (chosenChatModel?.let { ConversationEngine.canLinkSpeechIn(it) } != true) sttLinked = false

        if (!isFromCache) {
            isLoadingModels = false
            onModelsReady?.invoke()
        }
    }

    fun selectTextModel(
        model: ModelOption,
        prefs: SharedPreferences? = null,
    ): String? {
        selectedTextModelId = model.id
        currentModelName = model.name
        val edit = prefs?.edit()?.putString("preferred_text_model", model.id)
        if (ConversationEngine.seesImages(model)) {
            selectedVisionModelId = model.id
            visionLinked = true
            edit?.putString("preferred_vision_model", model.id)?.putBoolean("vision_linked", true)
        } else {
            visionLinked = false
            if (selectedVisionModelId == null) {
                val capable = availableModels.filter { ConversationEngine.isVisionCapable(it) }
                ModalityFirstPick.ordered(capable, Modality.VISION).firstOrNull()?.let {
                    selectedVisionModelId = it.id
                    edit?.putString("preferred_vision_model", it.id)
                }
            }
            edit?.putBoolean("vision_linked", false)
        }
        if (!ConversationEngine.canLinkSpeechIn(model)) {
            sttLinked = false
            edit?.putBoolean("stt_linked", false)
        }
        if (ConversationEngine.linksSpeechOut(model, preferredTtsVoice, ttsLinked)) {
            ttsLinked = true
            preferredTtsVoice = model.id
            edit?.putBoolean("tts_linked", true)
            edit?.putString("preferred_tts_voice", model.id)
        } else if (ttsLinked) {
            ttsLinked = false
            edit?.putBoolean("tts_linked", false)
        }
        edit?.apply()
        if (visionLinked) return null
        val vision = availableModels.find { it.id == selectedVisionModelId } ?: return null
        return noticeIfNew(model, vision, prefs)
    }

    fun selectVisionModel(
        model: ModelOption,
        prefs: SharedPreferences? = null,
    ): String? {
        selectedVisionModelId = model.id
        prefs?.edit()?.putString("preferred_vision_model", model.id)?.apply()
        if (visionLinked) return null
        val text = selectedTextModel() ?: return null
        return noticeIfNew(text, model, prefs)
    }

    fun setVisionLinked(
        linked: Boolean,
        prefs: SharedPreferences? = null,
    ): String? {
        val center = selectedTextModel()
        if (linked) {
            if (center == null || !ConversationEngine.seesImages(center)) return null
            visionLinked = true
            selectedVisionModelId = center.id
            prefs?.edit()
                ?.putBoolean("vision_linked", true)
                ?.putString("preferred_vision_model", center.id)
                ?.apply()
            return null
        }
        visionLinked = false
        if (center != null && ConversationEngine.isVisionCapable(center)) {
            selectedVisionModelId = center.id
        }
        prefs?.edit()
            ?.putBoolean("vision_linked", false)
            ?.putString("preferred_vision_model", selectedVisionModelId)
            ?.apply()
        val vision = availableModels.find { it.id == selectedVisionModelId } ?: return null
        val text = center ?: return null
        return noticeIfNew(text, vision, prefs)
    }

    fun setSttLinked(linked: Boolean, prefs: SharedPreferences? = null) {
        val center = selectedTextModel()
        sttLinked = linked && center != null && ConversationEngine.canLinkSpeechIn(center)
        prefs?.edit()?.putBoolean("stt_linked", sttLinked)?.apply()
    }

    fun setTtsLinked(linked: Boolean, prefs: SharedPreferences? = null) {
        val center = selectedTextModel()
        ttsLinked = linked && center != null && ConversationEngine.canLinkSpeechOut(center)
        val edit = prefs?.edit()?.putBoolean("tts_linked", ttsLinked)
        if (ttsLinked && center != null) {
            preferredTtsVoice = center.id
            edit?.putString("preferred_tts_voice", center.id)
        }
        edit?.apply()
    }

    private fun noticeIfNew(
        text: ModelOption,
        vision: ModelOption,
        prefs: SharedPreferences?,
    ): String? {
        val notice = ConversationEngine.splitPairNotice(text, vision) ?: return null
        val key = "${text.id}|${vision.id}"
        val store = prefs ?: storedPrefs
        if (store?.getString("split_pair_notice", null) == key) return null
        store?.edit()?.putString("split_pair_notice", key)?.apply()
        return notice
    }

    fun selectSttModel(
        model: ModelOption,
        prefs: SharedPreferences? = null,
    ) {
        selectedSttModelId = model.id
        val center = selectedTextModel()
        // Selecting a decoupled STT model unlinks multimodal speech-in on the center card.
        if (model.id != center?.id && model.id != SpeechInCatalog.PLATFORM_STT_ID) {
            sttLinked = false
            prefs?.edit()
                ?.putString("preferred_stt_model", model.id)
                ?.putBoolean("stt_linked", false)
                ?.apply()
        } else {
            prefs?.edit()?.putString("preferred_stt_model", model.id)?.apply()
        }
    }

    fun selectImageGenModel(
        model: ModelOption,
        prefs: SharedPreferences? = null,
    ) {
        selectedImageGenModelId = model.id
        prefs?.edit()?.putString("preferred_image_gen_model", model.id)?.apply()
    }

    fun setTtsVoice(
        voiceId: String?,
        prefs: SharedPreferences,
    ) {
        preferredTtsVoice = voiceId
        val center = selectedTextModel()
        if (center == null || voiceId == null || !voiceId.equals(center.id, ignoreCase = true)) {
            ttsLinked = false
        }
        prefs.edit()
            .putString("preferred_tts_voice", voiceId)
            .putBoolean("tts_linked", ttsLinked)
            .apply()
    }

    fun unbind() {
        try {
            application.unregisterReceiver(cloudSyncReceiver)
        } catch (_: Exception) {}
        disposeConnection()
    }

    private fun disposeConnection() {
        isConnecting = false
        val connection = serviceConnection ?: return
        serviceConnection = null
        if (connection is BindXClient.Companion.ReconnectingServiceConnection) {
            connection.unbind()
        } else {
            try {
                application.unbindService(connection)
            } catch (_: Exception) {
            }
        }
    }

    private fun selectedTextModel(): ModelOption? = TextModelPick.resolve(availableModels, selectedTextModelId)

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb: Long = bytes / (1024 * 1024)
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else "$mb MB"
    }
}
