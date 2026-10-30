package org.bindx.chat.viewmodel.coordinators

import android.app.Activity
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.viewmodel.VoiceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoicePlaybackCoordinatorTest {

    @Test
    fun testVoiceCoordinatorSyncAuditSessionId() {
        val coordinator = VoiceCoordinator(Activity())
        var currentSessionId = "test-session-1"

        coordinator.initialize(
            sessionIdProvider = { currentSessionId },
            onPromptCaptured = {},
        )

        val assistant = coordinator.audioAssistant
        org.junit.Assert.assertNotNull("AudioAssistant should be created upon initialize", assistant)
        coordinator.syncAuditSessionId()
        assertEquals("test-session-1", assistant!!.auditSessionId)

        currentSessionId = "test-session-2"
        val playbackCoordinator = VoicePlaybackCoordinator(coordinator) { null }
        playbackCoordinator.toggleSpeakMessage("node-1", "Hello")
        assertEquals("test-session-2", assistant.auditSessionId)

        currentSessionId = "test-session-3"
        playbackCoordinator.restartSpeakMessage("node-1", "Hello again")
        assertEquals("test-session-3", assistant.auditSessionId)
    }

    @Test
    fun testImmediatePlaybackCancellationOnStop() {
        val coordinator = VoiceCoordinator(Activity())
        coordinator.initialize(
            sessionIdProvider = { "session-test" },
            onPromptCaptured = {},
        )
        val assistant = coordinator.audioAssistant
        org.junit.Assert.assertNotNull(assistant)

        val playbackCoordinator = VoicePlaybackCoordinator(coordinator) { null }
        playbackCoordinator.setPlayingNode("node-ai-1")
        assertEquals("node-ai-1", playbackCoordinator.ttsPlayingNodeId)

        // Calling stop halts active TTS playback and resets playing node (VOICE-04.1)
        playbackCoordinator.stop()
        assertNull(playbackCoordinator.ttsPlayingNodeId)
        assertEquals(org.bindx.chat.audio.TtsPlaybackState.IDLE, assistant!!.playbackState)

        // Directly invoking stopPlayback resets state and flushes queue
        assistant.stopPlayback()
        assertEquals(org.bindx.chat.audio.TtsPlaybackState.IDLE, assistant.playbackState)
    }

    @Test
    fun secondTapWhileLoadingKeepsTheRequest() {
        assertEquals(SpeakerTap.KEEP, speakerTap(TtsPlaybackState.LOADING, sameNode = true))
        assertEquals(SpeakerTap.PAUSE, speakerTap(TtsPlaybackState.PLAYING, sameNode = true))
        assertEquals(SpeakerTap.RESUME, speakerTap(TtsPlaybackState.PAUSED, sameNode = true))
        assertEquals(SpeakerTap.SPEAK, speakerTap(TtsPlaybackState.IDLE, sameNode = true))
        assertEquals(SpeakerTap.SPEAK, speakerTap(TtsPlaybackState.LOADING, sameNode = false))
    }
}
