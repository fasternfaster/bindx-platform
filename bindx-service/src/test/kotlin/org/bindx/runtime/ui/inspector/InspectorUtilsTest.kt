package org.bindx.runtime.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.bindx.runtime.data.db.InferenceAuditLog

class InspectorUtilsTest {
    @Test
    fun `auditAudioFile resolves typed file uri`() {
        val wav = java.io.File.createTempFile("tts_", ".wav").apply {
            writeBytes(ByteArray(64))
            deleteOnExit()
        }
        assertEquals(wav.absolutePath, auditAudioFile("file://${wav.absolutePath}")?.absolutePath)
    }

    @Test
    fun `auditAudioFile is null for missing, relative, or absent uri`() {
        assertNull(auditAudioFile(null))
        assertNull(auditAudioFile(""))
        assertNull(auditAudioFile("file:///does/not/exist.wav"))
        assertNull(auditAudioFile("file://relative/a.wav"))
        assertNull(auditAudioFile("[WAV Audio: 8 bytes, file: /tmp/a.wav]"))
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
            responseText = null,
            audioUri = "file:///data/user/0/org.bindx.runtime/cache/tts_audio/a.wav",
            audioBytes = 12345L,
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

    @Test
    fun `formatInspectorTranscript with rawTokens false cleans thinking tags`() {
        val chatLog = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "req-raw-1",
            sessionId = "session-raw-1",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TEXT_LLM",
            promptText = "Calculate 2+2",
            responseText = "<think>Calculating 2 plus 2 equals 4.</think>\n\nThe answer is **4**.",
            promptTokens = 10,
            completionTokens = 20,
            routeUsed = "Local Qwen-2.5-Coder",
            durationMs = 500L,
            timestamp = 3000L,
        )

        val formattedTranscript = formatInspectorTranscript(listOf(chatLog), rawTokens = false)
        assertTrue(formattedTranscript.contains("The answer is **4**."))
        org.junit.Assert.assertFalse(formattedTranscript.contains("<think>"))
        org.junit.Assert.assertFalse(formattedTranscript.contains("Calculating 2 plus 2"))
    }

    @Test
    fun `formatInspectorTranscript with rawTokens true retains verbatim token stream`() {
        val rawResponseString = "<thought>Deep thinking with *syntax* & \$\$ math</thought>\n\nRaw answer with **markdown** and \$c=299792458\$."
        val chatLog = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "req-raw-2",
            sessionId = "session-raw-2",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TEXT_LLM",
            promptText = "What is the speed of light?",
            responseText = rawResponseString,
            promptTokens = 15,
            completionTokens = 35,
            routeUsed = "Local Qwen-2.5-Coder",
            durationMs = 600L,
            timestamp = 4000L,
        )

        val rawTranscript = formatInspectorTranscript(listOf(chatLog), rawTokens = true)
        assertTrue(rawTranscript.contains(rawResponseString))
        assertTrue(rawTranscript.contains("<thought>Deep thinking with *syntax* & \$\$ math</thought>"))
        assertTrue(rawTranscript.contains("\$c=299792458\$"))
    }

    @Test
    fun `describe-image paragraph stays in system scaffold`() {
        val raw = "System: You are a helpful, concise AI assistant.\n\nA picture is attached. In the thinking section, describe it. After thinking, answer only the user's question.\n\nWhat is this?"
        val (sys, user) = splitSystemScaffold(raw)
        assertTrue(sys!!.contains("A picture is attached."))
        assertEquals("What is this?", user)
    }

    @Test
    fun `system scaffold after attached image is split from user prompt`() {
        val raw = "![Attached Image](file:///a.jpg)\n\nSystem: You are a helpful, concise AI assistant.\n\nWhat is this?\nSecond line."
        val (sys, user) = splitSystemScaffold(raw)
        assertEquals("You are a helpful, concise AI assistant.", sys)
        assertEquals("![Attached Image](file:///a.jpg)\n\nWhat is this?\nSecond line.", user)
        val log = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "r", sessionId = "s-2", packageName = "p", appName = "a", modality = "TEXT_LLM",
            promptText = raw, responseText = "x", promptTokens = 1, completionTokens = 1,
            routeUsed = "L", durationMs = 1L, timestamp = 1L,
        )
        assertEquals("What is this?", groupAuditLogs(listOf(log))[0].sessions[0].sessionTitle)
    }

    @Test
    fun `session title strips attached image markdown and keeps first sentence`() {
        val log = org.bindx.runtime.data.db.InferenceAuditLog(
            requestId = "req-img-1",
            sessionId = "session-img-1",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TEXT_LLM",
            promptText = "![Attached Image](file:///data/user/0/org.bindx.runtime/cache/a.jpg)\n\nWhat is in this photo? Be brief.",
            responseText = "A cat.",
            promptTokens = 5,
            completionTokens = 3,
            routeUsed = "Local",
            durationMs = 100L,
            timestamp = 5000L,
        )
        val session = groupAuditLogs(listOf(log))[0].sessions[0]
        assertEquals("What is in this photo?", session.sessionTitle)
        assertTrue(formatInspectorTranscript(listOf(log)).startsWith("Session: What is in this photo? (ID"))
    }

    @Test
    fun `a tool round is its own turn and the question stops before Assistant`() {
        val question = "User: what time is it?\nAssistant: Checking.\n\nAssistant: clock: Date: 2026-11-16."
        assertEquals("what time is it?", inspectorCurrentUser(question))

        val first = auditLog(
            requestId = "req-q",
            prompt = "what time is it?",
            response = "<think>first</think>\nChecking",
            route = "Local Qwen",
            timestamp = 1L,
        )
        val tool = auditLog(
            requestId = "req-tool",
            prompt = "clock\n{}",
            response = "Date: 2026-11-16.",
            route = "Tool / clock",
            timestamp = 2L,
        )
        val second = auditLog(
            requestId = "req-a",
            prompt = question,
            response = "<think>second</think>\nIt is today.",
            route = "Local Qwen",
            timestamp = 3L,
        )
        val sameQuestionAgain = auditLog(
            requestId = "req-again",
            prompt = "what time is it?",
            response = "Again.",
            route = "Local Qwen",
            timestamp = 4L,
        )

        val turns = coalesceSessionLogsForChat(listOf(first, tool, second, sameQuestionAgain))
        assertEquals(4, turns.size)
        assertTrue(turns[0] is ChatDisplayTurn.TextTurn)
        assertTrue(turns[1] is ChatDisplayTurn.ToolTurn)
        assertEquals("clock\n{}", (turns[1] as ChatDisplayTurn.ToolTurn).log.promptText)
        assertTrue(turns[2] is ChatDisplayTurn.TextTurn)
        assertTrue(hidesContinuationUser(first.promptText, second.promptText))
        assertFalse(hidesContinuationUser(second.promptText, sameQuestionAgain.promptText))

        val hidden = coalesceSessionLogsForChat(listOf(first, tool, second), hideToolCalls = true)
        assertEquals(2, hidden.size)
        assertTrue(hidden.none { it is ChatDisplayTurn.ToolTurn })

        val copied = formatInspectorTranscript(listOf(first, tool, second))
        assertTrue(copied.contains("User:\nwhat time is it?"))
        assertFalse(copied.contains("User:\nwhat time is it?\nAssistant:"))
        assertTrue(copied.contains("Tool: clock"))
        assertTrue(copied.contains("Date: 2026-11-16."))
        assertTrue(copied.contains("It is today."))
        assertEquals(1, Regex("User:").findAll(copied).count())
    }

    private fun auditLog(
        requestId: String,
        prompt: String,
        response: String,
        route: String,
        timestamp: Long,
    ) = InferenceAuditLog(
        requestId = requestId,
        sessionId = "session-tools",
        packageName = "org.bindx.chat",
        appName = "Spoke Chat",
        modality = "TEXT_LLM",
        promptText = prompt,
        responseText = response,
        promptTokens = 1,
        completionTokens = 1,
        routeUsed = route,
        durationMs = 10L,
        timestamp = timestamp,
    )

    @Test
    fun `stripLeadingThinkingHeader strips redundant thinking process header and blank lines`() {
        val inputWithBlank = "Thinking Process:\n\n1. Analyze user request.\n2. Formulate response."
        assertEquals("1. Analyze user request.\n2. Formulate response.", stripLeadingThinkingHeader(inputWithBlank))

        val inputWithBold = "**Thinking Process:**\n\nLet's understand the problem first."
        assertEquals("Let's understand the problem first.", stripLeadingThinkingHeader(inputWithBold))

        val inputSingleNewline = "Thinking Process:\nFirst step."
        assertEquals("First step.", stripLeadingThinkingHeader(inputSingleNewline))

        val inputHashHeader = "## Thinking Process\n\nStep by step solution."
        assertEquals("Step by step solution.", stripLeadingThinkingHeader(inputHashHeader))

        val inputInline = "Thinking Process: The user is asking about gravity."
        assertEquals("The user is asking about gravity.", stripLeadingThinkingHeader(inputInline))

        val inputNormal = "Direct reasoning without redundant header."
        assertEquals(inputNormal, stripLeadingThinkingHeader(inputNormal))
    }

    @Test
    fun `MarkdownParser parses thinking trace blocks and bullet points`() {
        val thinking = """
            Thinking Process:

            1. First step in reasoning.
            2. Second step with `inline code`.

            ```python
            def compute():
                return 42
            ```
        """.trimIndent()

        val cleanThinking = stripLeadingThinkingHeader(thinking)
        val blocks = org.bindx.runtime.common.ui.markdown.MarkdownParser.parseMarkdownBlocks(cleanThinking)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is org.bindx.runtime.common.ui.markdown.MarkdownBlock.BulletItem)
        assertTrue(blocks[1] is org.bindx.runtime.common.ui.markdown.MarkdownBlock.BulletItem)
        assertTrue(blocks[2] is org.bindx.runtime.common.ui.markdown.MarkdownBlock.CodeBlock)
        val code = blocks[2] as org.bindx.runtime.common.ui.markdown.MarkdownBlock.CodeBlock
        assertEquals("python", code.language)
        assertTrue(code.code.contains("def compute():"))
    }

    @Test
    fun `sortAppRollups orders by latest alphabetic messages and tokens`() {
        val a = AppAuditRollup(
            packageName = "org.b",
            appName = "Bravo",
            lastUsedTimestamp = 100L,
            sessionCount = 1,
            messageCount = 10,
            totalTokens = 50L,
            sessions = emptyList(),
        )
        val b = AppAuditRollup(
            packageName = "org.a",
            appName = "Alpha",
            lastUsedTimestamp = 200L,
            sessionCount = 2,
            messageCount = 3,
            totalTokens = 900L,
            sessions = emptyList(),
        )
        val c = AppAuditRollup(
            packageName = "org.c",
            appName = "Charlie",
            lastUsedTimestamp = 150L,
            sessionCount = 1,
            messageCount = 30,
            totalTokens = 10L,
            sessions = emptyList(),
        )
        val input = listOf(a, b, c)
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), sortAppRollups(input, AppSessionsSort.Alphabetic).map { it.appName })
        assertEquals(listOf("Alpha", "Charlie", "Bravo"), sortAppRollups(input, AppSessionsSort.Latest).map { it.appName })
        assertEquals(listOf("Charlie", "Bravo", "Alpha"), sortAppRollups(input, AppSessionsSort.MessageCount).map { it.appName })
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), sortAppRollups(input, AppSessionsSort.TokenCount).map { it.appName })
    }

    @Test
    fun `turnFocusKey distinguishes TextTurn and VoiceTurn`() {
        val textLog = org.bindx.runtime.data.db.InferenceAuditLog(
            id = 42L,
            requestId = "req-focus-t",
            sessionId = "s-focus",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TEXT_LLM",
            promptText = "hi",
            responseText = "hello",
            promptTokens = 1,
            completionTokens = 2,
            routeUsed = "Local Qwen",
            durationMs = 100L,
            timestamp = 1L,
        )
        val ttsLog = org.bindx.runtime.data.db.InferenceAuditLog(
            id = 99L,
            requestId = "req-focus-v",
            sessionId = "s-focus",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TTS",
            promptText = "BindX neural speech synthesis is operational",
            responseText = null,
            promptTokens = 8,
            completionTokens = 8,
            routeUsed = "Local Piper",
            durationMs = 320L,
            timestamp = 2L,
        )
        val textTurn = ChatDisplayTurn.TextTurn(textLog)
        val voiceTurn = ChatDisplayTurn.VoiceTurn(listOf(ttsLog))
        assertEquals("t-42", turnFocusKey(textTurn, 0))
        assertEquals("v-99", turnFocusKey(voiceTurn, 1))
    }

    @Test
    fun `formatDisplayTurnDockMetrics binds VoiceTurn gen time and throughput`() {
        val ttsLog = org.bindx.runtime.data.db.InferenceAuditLog(
            id = 7L,
            requestId = "req-dock-v",
            sessionId = "s-dock",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TTS",
            promptText = "BindX neural speech synthesis is operational",
            responseText = null,
            promptTokens = 8,
            completionTokens = 16,
            routeUsed = "Local Piper",
            durationMs = 400L,
            timestamp = 5L,
        )
        val voiceTurn = ChatDisplayTurn.VoiceTurn(listOf(ttsLog))
        val metrics = formatDisplayTurnDockMetrics(voiceTurn)
        assertTrue(metrics.contains("Gen 400ms"))
        assertTrue(metrics.contains("40.0 t/s"))
        assertTrue(metrics.contains("8 in / 16 out"))
    }

    @Test
    fun `formatVoiceTurnDockMetrics aggregates multi-chunk TTS`() {
        fun chunk(id: Long, ms: Long, outTok: Int) = org.bindx.runtime.data.db.InferenceAuditLog(
            id = id,
            requestId = "req-c-$id",
            sessionId = "s-chunks",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TTS",
            promptText = "chunk $id",
            responseText = null,
            promptTokens = 3,
            completionTokens = outTok,
            routeUsed = "Local Piper",
            durationMs = ms,
            timestamp = id,
        )
        val metrics = formatVoiceTurnDockMetrics(listOf(chunk(1, 100, 10), chunk(2, 300, 30)))
        assertTrue(metrics.contains("Gen 400ms"))
        assertTrue(metrics.contains("100.0 t/s"))
        assertTrue(metrics.contains("2 chunks"))
        assertTrue(metrics.contains("6 in / 40 out"))
    }

    @Test
    fun `inspectorNavBackStep walks Transcript to Sessions to Apps`() {
        val transcript = InspectorNav.Transcript("org.bindx.chat", "Spoke Chat", "sess-1")
        val sessions = inspectorNavBackStep(transcript)
        assertTrue(sessions is InspectorNav.Sessions)
        sessions as InspectorNav.Sessions
        assertEquals("org.bindx.chat", sessions.packageName)
        assertEquals("Spoke Chat", sessions.appName)
        assertEquals(InspectorNav.Apps, inspectorNavBackStep(sessions))
        assertNull(inspectorNavBackStep(InspectorNav.Apps))
    }
}
