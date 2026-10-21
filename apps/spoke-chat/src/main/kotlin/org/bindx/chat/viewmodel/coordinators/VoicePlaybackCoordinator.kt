package org.bindx.chat.viewmodel.coordinators

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.viewmodel.VoiceCoordinator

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
        if (ttsPlayingNodeId == nodeId) {
            when (voiceCoordinator.ttsPlaybackState) {
                TtsPlaybackState.PLAYING, TtsPlaybackState.LOADING -> {
                    assistant.pauseSpeaking()
                }

                TtsPlaybackState.PAUSED -> {
                    assistant.resumeSpeaking()
                }

                TtsPlaybackState.IDLE -> speakTracked(nodeId, text)
            }
        } else {
            speakTracked(nodeId, text)
        }
    }

    fun restartSpeakMessage(
        nodeId: String,
        text: String,
    ) {
        val assistant = voiceCoordinator.audioAssistant ?: return
        val onDone = trackPlayback(nodeId)
        if (assistant.cachedUtteranceMatches(text)) {
            assistant.restartSpeaking(onDone)
        } else {
            assistant.speak(text, preferredVoiceProvider(), onDone)
        }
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
