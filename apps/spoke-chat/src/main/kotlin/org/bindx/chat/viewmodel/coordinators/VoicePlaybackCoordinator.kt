package org.bindx.chat.viewmodel.coordinators

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.viewmodel.VoiceCoordinator

/** What a speaker tap does for the bubble that is already the active utterance. */
internal enum class SpeakerTap { SPEAK, PAUSE, RESUME, KEEP }

/**
 * LOADING has not played audio yet. A second tap must leave that request running.
 * Cancelling it is what made the first tap after a voice change silent.
 */
internal fun speakerTap(state: TtsPlaybackState, sameNode: Boolean): SpeakerTap = when {
    sameNode && state == TtsPlaybackState.PLAYING -> SpeakerTap.PAUSE
    sameNode && state == TtsPlaybackState.LOADING -> SpeakerTap.KEEP
    sameNode && state == TtsPlaybackState.PAUSED -> SpeakerTap.RESUME
    else -> SpeakerTap.SPEAK
}

class VoicePlaybackCoordinator(
    private val voiceCoordinator: VoiceCoordinator,
    private val preferredVoiceProvider: () -> String?,
) {
    var ttsPlayingNodeId: String? by mutableStateOf<String?>(null)
        private set

    /** Bumps on each speak or restart so a stopped utterance cannot clear the new one. */
    private var playbackAttempt = 0

    fun toggleSpeakMessage(
        nodeId: String,
        text: String,
    ) {
        val assistant = voiceCoordinator.audioAssistant ?: return
        when (speakerTap(voiceCoordinator.ttsPlaybackState, ttsPlayingNodeId == nodeId)) {
            SpeakerTap.PAUSE -> assistant.pauseSpeaking()
            SpeakerTap.RESUME -> assistant.resumeSpeaking()
            SpeakerTap.KEEP -> Unit
            SpeakerTap.SPEAK -> speakTracked(nodeId, text)
        }
    }

    fun restartSpeakMessage(
        nodeId: String,
        text: String,
    ) {
        val assistant = voiceCoordinator.audioAssistant ?: return
        val onDone = trackPlayback(nodeId)
        assistant.speak(text, preferredVoiceProvider(), onDone)
    }

    private fun speakTracked(nodeId: String, text: String) {
        val assistant = voiceCoordinator.audioAssistant ?: return
        val onDone = trackPlayback(nodeId)
        assistant.speak(text, preferredVoiceProvider(), onDone)
    }

    private fun trackPlayback(nodeId: String): () -> Unit {
        val attempt = ++playbackAttempt
        ttsPlayingNodeId = nodeId
        voiceCoordinator.syncAuditSessionId()
        return {
            if (playbackAttempt == attempt && ttsPlayingNodeId == nodeId) {
                ttsPlayingNodeId = null
            }
        }
    }

    fun speak(
        text: String,
        voice: String? = null,
        onDone: (() -> Unit)? = null,
    ) {
        voiceCoordinator.speak(text, voice ?: preferredVoiceProvider(), onDone)
    }

    fun postAssistantSpeech(
        conversationTree: ConversationTree,
        text: String,
        userPrompt: String?,
        voice: String?,
        onRefresh: () -> Unit,
        onSave: () -> Unit,
    ) {
        if (!userPrompt.isNullOrBlank()) {
            val lastNode = conversationTree.findLastNode()
            if (lastNode == null) {
                conversationTree.addRootMessage("USER", userPrompt)
            } else {
                conversationTree.appendChild(lastNode.id, "USER", userPrompt)
            }
        }
        val lastNode = conversationTree.findLastNode()
        if (lastNode == null) {
            conversationTree.addRootMessage("AI", text)
        } else {
            conversationTree.appendChild(lastNode.id, "AI", text)
        }
        onRefresh()
        onSave()
        voiceCoordinator.speak(text, voice ?: preferredVoiceProvider())
    }

    fun stop() {
        voiceCoordinator.audioAssistant?.stopPlayback()
        ttsPlayingNodeId = null
    }

    fun stopPlayback() = stop()

    fun setPlayingNode(id: String?) {
        ttsPlayingNodeId = id
    }
}
