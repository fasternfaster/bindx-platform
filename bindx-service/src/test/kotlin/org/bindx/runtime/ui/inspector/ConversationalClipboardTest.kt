package org.bindx.runtime.ui.inspector

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.bindx.runtime.data.db.InferenceAuditLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationalClipboardTest {
    private class MockClipboardManager : ClipboardManager {
        var storedText: AnnotatedString? = null

        override fun getText(): AnnotatedString? = storedText

        override fun hasText(): Boolean = storedText != null

        override fun setText(annotatedString: AnnotatedString) {
            storedText = annotatedString
        }
    }

    @Test
    fun `single bubble copy retains raw text without prepended labels`() {
        val mock = MockClipboardManager()
        val manager = ConversationalClipboardManager(mock)

        val text =
            ConversationalClipboardManager.tagBubbleText(
                bubbleId = "user_1",
                speakerLabel = "User",
                text = "Hello world",
            )

        manager.setText(text)
        assertEquals("Hello world", mock.storedText?.text)
    }

    @Test
    fun `multi bubble copy injects user and model attribution`() {
        val mock = MockClipboardManager()
        val manager = ConversationalClipboardManager(mock)

        val builder = AnnotatedString.Builder()
        builder.pushStringAnnotation(ConversationalClipboardManager.TAG_BUBBLE_INFO, "user_1||User")
        builder.append("What is 2+2?")
        builder.pop()

        builder.append("\n\n")

        builder.pushStringAnnotation(ConversationalClipboardManager.TAG_BUBBLE_INFO, "ai_1||Qwen-2.5-Coder")
        builder.append("4")
        builder.pop()

        manager.setText(builder.toAnnotatedString())

        val expected = "User:\nWhat is 2+2?\n\nQwen-2.5-Coder:\n4"
        assertEquals(expected, mock.storedText?.text)
    }

    @Test
    fun `formatInspectorTranscript formats text turn with User and Model without thinking tags`() {
        val log =
            InferenceAuditLog(
                id = 100L,
                requestId = "req-1",
                sessionId = "sess-1",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "TEXT_LLM",
                promptText = "Tell me a joke",
                responseText = "<think>Pondering a funny joke</think>Why did the chicken cross the road?",
                routeUsed = "Local Qwen-2.5-Coder (Local NPU)",
                durationMs = 250L,
                promptTokens = 10,
                completionTokens = 20,
                timestamp = 1000L,
            )

        val result = formatInspectorTranscript(listOf(log))
        assertTrue(result.startsWith("Session: Tell me a joke (ID: sess-1,"))
        assertTrue(result.contains("User:\nTell me a joke\n\nQwen-2.5-Coder:\nWhy did the chicken cross the road?"))
    }

    @Test
    fun `formatInspectorTranscript uses provided session metadata in header`() {
        val log =
            InferenceAuditLog(
                id = 100L,
                requestId = "req-1",
                sessionId = "sess-123456789",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "TEXT_LLM",
                promptText = "Hello",
                responseText = "World",
                routeUsed = "Local Qwen-2.5-Coder (Local NPU)",
                durationMs = 250L,
                promptTokens = 5,
                completionTokens = 5,
                timestamp = 1000L,
            )

        val result =
            formatInspectorTranscript(
                logs = listOf(log),
                sessionTitle = "Custom Chat Title",
                sessionId = "sess-custom-id",
                startTimestamp = 1000L,
            )
        assertTrue(result.startsWith("Session: Custom Chat Title (ID: sess-cus,"))
        assertTrue(result.contains("User:\nHello\n\nQwen-2.5-Coder:\nWorld"))
    }

    @Test
    fun `formatInspectorTranscript keeps long session title untruncated in header`() {
        val longPrompt = "How can I organize my daily task notes efficiently and quickly across projects?"
        val log =
            InferenceAuditLog(
                id = 100L,
                requestId = "req-1",
                sessionId = "4962fa53-xxxx",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "TEXT_LLM",
                promptText = longPrompt,
                responseText = "Here are 3 tips...",
                routeUsed = "Local Qwen-2.5-Coder (Local NPU)",
                durationMs = 250L,
                promptTokens = 20,
                completionTokens = 10,
                timestamp = 1000L,
            )

        val result = formatInspectorTranscript(listOf(log))
        assertTrue(
            result.startsWith("Session: How can I organize my daily task notes efficiently and quickly across projects? (ID: 4962fa53,"),
        )
    }

    @Test
    fun `groupAuditLogs preserves full sessionTitle and truncates promptPreview`() {
        val longPrompt = "How can I organize my daily task notes efficiently and quickly across projects?"
        val log =
            InferenceAuditLog(
                id = 100L,
                requestId = "req-1",
                sessionId = "4962fa53-xxxx",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "TEXT_LLM",
                promptText = longPrompt,
                responseText = "Here are 3 tips...",
                routeUsed = "Local Qwen-2.5-Coder (Local NPU)",
                durationMs = 250L,
                promptTokens = 20,
                completionTokens = 10,
                timestamp = 1000L,
            )

        val appRollups = groupAuditLogs(listOf(log))
        val session = appRollups.first().sessions.first()
        assertEquals(longPrompt, session.sessionTitle)
        assertTrue(session.promptPreview.endsWith("..."))
        assertTrue(session.promptPreview.length <= 45)
    }

    @Test
    fun `formatInspectorTranscript formats voice turns properly`() {
        val sttLog =
            InferenceAuditLog(
                id = 101L,
                requestId = "req-stt",
                sessionId = "sess-voice",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "STT",
                promptText = "Voice prompt text",
                responseText = "Voice prompt text",
                routeUsed = "Local Whisper",
                durationMs = 120L,
                promptTokens = 0,
                completionTokens = 5,
                timestamp = 1000L,
            )

        val ttsLog =
            InferenceAuditLog(
                id = 102L,
                requestId = "req-tts",
                sessionId = "sess-voice",
                packageName = "org.bindx.chat",
                appName = "Spoke Chat",
                modality = "TTS",
                promptText = "Spoken synthesis text",
                responseText = null,
                audioUri = "file:///cache/audio.wav",
                routeUsed = "Local Piper",
                durationMs = 150L,
                promptTokens = 5,
                completionTokens = 10,
                timestamp = 1500L,
            )

        val result = formatInspectorTranscript(listOf(sttLog, ttsLog))
        assertTrue(result.contains("User Voice:\nVoice prompt text"))
        assertTrue(result.contains("Piper:\nSpoken synthesis text"))
    }

    @Test
    fun `formatInspectorTranscript returns empty string when logs are empty`() {
        assertEquals("", formatInspectorTranscript(emptyList()))
    }

    @Test
    fun `multi bubble within single session does not include session header`() {
        val mock = MockClipboardManager()
        val manager = ConversationalClipboardManager(mock)

        val text1 =
            ConversationalClipboardManager.tagBubbleText(
                bubbleId = "user_1",
                speakerLabel = "User",
                sessionId = "sess_alpha",
                sessionHeader = "Session: Chat 1 (ID: sess_alp, 10:00:00)",
                text = "Hello from session 1",
            )
        val text2 =
            ConversationalClipboardManager.tagBubbleText(
                bubbleId = "ai_1",
                speakerLabel = "Qwen",
                sessionId = "sess_alpha",
                sessionHeader = "Session: Chat 1 (ID: sess_alp, 10:00:00)",
                text = "Welcome!",
            )

        val builder = AnnotatedString.Builder()
        builder.append(text1)
        builder.append("\n\n")
        builder.append(text2)

        manager.setText(builder.toAnnotatedString())

        val expected = "User:\nHello from session 1\n\nQwen:\nWelcome!"
        assertEquals(expected, mock.storedText?.text)
    }

    @Test
    fun `multi bubble across multiple sessions injects session headers`() {
        val mock = MockClipboardManager()
        val manager = ConversationalClipboardManager(mock)

        val text1 =
            ConversationalClipboardManager.tagBubbleText(
                bubbleId = "user_1",
                speakerLabel = "User",
                sessionId = "sess_alpha",
                sessionHeader = "Session: Chat 1 (ID: sess_alp, 10:00:00)",
                text = "Hello from session 1",
            )
        val text2 =
            ConversationalClipboardManager.tagBubbleText(
                bubbleId = "user_2",
                speakerLabel = "User",
                sessionId = "sess_beta",
                sessionHeader = "Session: Chat 2 (ID: sess_bet, 10:05:00)",
                text = "Hello from session 2",
            )

        val builder = AnnotatedString.Builder()
        builder.append(text1)
        builder.append("\n\n")
        builder.append(text2)

        manager.setText(builder.toAnnotatedString())

        val text = mock.storedText?.text ?: ""
        assertTrue(text.contains("Session: Chat 1 (ID: sess_alp, 10:00:00):"))
        assertTrue(text.contains("User:\nHello from session 1"))
        assertTrue(text.contains("Session: Chat 2 (ID: sess_bet, 10:05:00):"))
        assertTrue(text.contains("User:\nHello from session 2"))
    }
}
