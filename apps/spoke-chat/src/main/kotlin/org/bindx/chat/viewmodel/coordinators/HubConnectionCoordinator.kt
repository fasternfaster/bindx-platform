package org.bindx.chat.viewmodel.coordinators

import android.app.Application
import android.content.ServiceConnection
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.core.Modality
import org.bindx.chat.ui.components.ModelOption
import java.util.Locale

class HubConnectionCoordinator(
    private val application: Application,
    private val scopeProvider: () -> CoroutineScope,
    private val onHubClientReady: (BindXClient) -> Unit,
    private val onHubClientError: () -> Unit
) {
    var hubClient: BindXClient? by mutableStateOf<BindXClient?>(null)
        private set
    var isHubInstalled: Boolean by mutableStateOf(false)
        private set
    var isLoadingModels: Boolean by mutableStateOf(true)
        private set
    val availableModels: SnapshotStateList<ModelOption> = mutableStateListOf()
    var currentModelName: String by mutableStateOf("No AI Engine")
        private set

    private var serviceConnection: ServiceConnection? = null
    var preferredTtsVoice: String? by mutableStateOf<String?>(null)
        private set

    fun checkHubInstallationAndConnect(prefs: SharedPreferences) {
        preferredTtsVoice = prefs.getString("preferred_tts_voice", null)
        isHubInstalled = BindXClient.isInstalled(application)
        if (isHubInstalled) {
            isLoadingModels = true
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
            if (isHubInstalled) connectToHub() else {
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

    fun connectToHub() {
        if (!BindXClient.isInstalled(application)) {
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
            context = application,
            onReady = { client: BindXClient ->
                hubClient = client
                onHubClientReady(client)
                refreshAvailableModels()
            },
            onError = {
                hubClient = null
                isLoadingModels = false
                currentModelName = "BindX Disconnected"
                onHubClientError()
                scopeProvider().launch {
                    delay(2500)
                    if (hubClient == null && isHubInstalled) connectToHub()
                }
            }
        )
    }

    fun refreshAvailableModels() {
        val client: BindXClient = hubClient ?: run {
            isLoadingModels = false
            return
        }
        isLoadingModels = true
        scopeProvider().launch(Dispatchers.IO) {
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
                val chatModels: List<ModelOption> = availableModels.filter { it.modality == Modality.TEXT_LLM }
                if (chatModels.isNotEmpty()) {
                    val matching: ModelOption? = chatModels.find { it.name == currentModelName || it.id == currentModelName }
                    currentModelName = matching?.name ?: (chatModels.find { it.note.contains("Active in RAM") }?.name ?: chatModels.first().name)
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

    fun setTtsVoice(voiceId: String?, prefs: SharedPreferences) {
        preferredTtsVoice = voiceId
        prefs.edit().putString("preferred_tts_voice", voiceId).apply()
    }

    fun unbind() {
        serviceConnection?.let {
            try { application.unbindService(it) } catch (_: Exception) {}
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb: Long = bytes / (1024 * 1024)
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else "$mb MB"
    }
}
