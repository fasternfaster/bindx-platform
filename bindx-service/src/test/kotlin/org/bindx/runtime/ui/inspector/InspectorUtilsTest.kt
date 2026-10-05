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
}


