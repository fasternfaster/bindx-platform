package org.bindx.runtime.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorUtilsTest {
    @Test
    fun `extractAudioPathHints skips space after file colon`() {
        val hint = "[WAV Audio: 57388 bytes, file: /data/user/0/org.bindx.runtime/cache/stt_audio/stt_test.wav]"
        val paths = extractAudioPathHints(hint)
        assertEquals(1, paths.size)
        assertEquals("/data/user/0/org.bindx.runtime/cache/stt_audio/stt_test.wav", paths[0])
    }

    @Test
    fun `extractAudioPathHints empty when no file marker`() {
        assertTrue(extractAudioPathHints("Hello from BindX.").isEmpty())
        assertTrue(extractAudioPathHints(null).isEmpty())
    }

    @Test
    fun `groupAuditLogs on pure TTS logs creates session with TTS preview`() {
        val ttsLog = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "req-1",
            sessionId = "session-tts-1",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TTS",
            promptText = "Good afternoon, how can I help you today?",
            responseText = "[WAV Audio: 12345 bytes]",
            promptTokens = 12,
            completionTokens = 0,
            routeUsed = "Local Piper",
            durationMs = 250L,
            timestamp = 1000L,
        )

        val rollups = groupAuditLogs(listOf(ttsLog))
        assertEquals(1, rollups.size)
        val appRollup = rollups[0]
        assertEquals("org.bindx.chat", appRollup.packageName)
        assertEquals(1, appRollup.sessions.size)

        val session = appRollup.sessions[0]
        assertEquals("session-tts-1", session.sessionId)
        assertEquals("Good afternoon, how can I help you today?", session.sessionTitle)
        assertEquals("Good afternoon, how can I help you today?", session.promptPreview)
        assertEquals(1, session.messageCount)
    }

    @Test
    fun `coalesceSessionLogsForChat keeps standalone TTS as VoiceTurn`() {
        val ttsLog = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "req-2",
            sessionId = "session-tts-2",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TTS",
            promptText = "Standalone audio response.",
            responseText = null,
            promptTokens = 5,
            completionTokens = 0,
            routeUsed = "Local Piper",
            durationMs = 120L,
            timestamp = 2000L,
        )

        val turns = coalesceSessionLogsForChat(listOf(ttsLog), hideVoiceChrome = false)
        assertEquals(1, turns.size)
        assertTrue(turns[0] is ChatDisplayTurn.VoiceTurn)
        val voiceTurn = turns[0] as ChatDisplayTurn.VoiceTurn
        assertEquals(1, voiceTurn.chunks.size)
        assertEquals("Standalone audio response.", voiceTurn.chunks[0].promptText)

        val transcript = formatInspectorTranscript(listOf(ttsLog), sessionId = "session-tts-2")
        assertTrue(transcript.contains("Piper:\nStandalone audio response."))
    }
}
