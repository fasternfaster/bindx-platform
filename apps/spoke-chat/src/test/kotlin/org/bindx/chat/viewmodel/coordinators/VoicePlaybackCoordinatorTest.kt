package org.bindx.chat.viewmodel.coordinators

import android.app.Activity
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
}
