package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptProgressTest {
    @Test
    fun theLiveHeaderIsTheLatestFinishedSentence() {
        assertEquals(
            "Gamma follows.",
            liveThinkingLead("Alpha sentence.\n\nBeta starts now. Gamma follows."),
        )
        assertEquals("Then stop.", liveThinkingLead("Use 3.14 as pi. Then stop."))
        assertEquals("Yes.", liveThinkingLead("Is this right? Yes."))
        assertEquals("First.", liveThinkingLead("First.\n\nStill writing the point"))
        assertEquals("**Search the web**", liveThinkingLead("**Search the web**\nI will look up headlines"))
        assertEquals("", liveThinkingLead("Still writing the point"))
        assertEquals("", liveThinkingLead("  "))
    }

    @Test
    fun aFinishedThoughtIsThinkingAndTheSeconds() {
        assertEquals("Thinking", finishedThinkingLabel(0L))
        assertEquals("Thinking 1.50s", finishedThinkingLabel(1_500L))
        assertEquals("Thinking", thinkingHeader("A long sentence that keeps going.", stillThinking = false, durationMs = 0L))
        assertEquals(
            "A long sentence that keeps going.",
            thinkingHeader("A long sentence that keeps going.", stillThinking = true, durationMs = 0L),
        )
        assertEquals("Thinking", thinkingHeader("A long sentence that keeps going", stillThinking = true, durationMs = 0L))
        assertEquals("First.", thinkingHeader("First. Still writing the point", stillThinking = true, durationMs = 0L))
    }

    @Test
    fun theWorkingWindowKeepsTheNewestThreeLines() {
        val rounds = listOf(
            round("list_folder", """{"path":"notes/2026"}""", thinking = "Look there.", genMs = 1_200L),
            round("open_page", """{"url":"https://example.com/a"}"""),
            round("read_file", """{"path":"notes/today.txt"}"""),
        )
        val lines = workingProgressLines(
            rounds = rounds,
            liveThinking = "The folder has three files.\n\nThe newest note is short.",
            thinkingMs = 800L,
            stillThinking = true,
            liveToolName = null,
            liveToolArguments = null,
            livePreface = null,
            includeThinking = true,
        )
        assertEquals(
            listOf(
                "Thinking 1.20s",
                "Listing files in: notes/2026",
                "Opening web page: https://example.com/a",
                "Reading file: notes/today.txt",
                "The folder has three files.",
                "The newest note is short.",
            ),
            lines,
        )
        assertEquals(lines.takeLast(3), visibleWorkLines(lines))
    }

    @Test
    fun openThoughtsLeaveTheWindowToTheToolLines() {
        val lines = workingProgressLines(
            rounds = listOf(round("web_search", """{"query":"tide table"}""", thinking = "Check the tide.")),
            liveThinking = null,
            thinkingMs = 0L,
            stillThinking = false,
            liveToolName = "list_folder",
            liveToolArguments = """{"path":"notes"}""",
            livePreface = null,
            includeThinking = false,
        )
        assertEquals(
            listOf(
                "Searching the web: tide table",
                "Listing files in: notes",
            ),
            lines,
        )
    }

    @Test
    fun aLiveToolShowsTheActionWhileItRuns() {
        val lines = workingProgressLines(
            rounds = emptyList(),
            liveThinking = "I should open the page.",
            thinkingMs = 2_000L,
            stillThinking = false,
            liveToolName = "open_page",
            liveToolArguments = """{"url":"https://example.com/a"}""",
            livePreface = "Opening it now.",
            includeThinking = true,
        )
        assertEquals(
            listOf(
                "Thinking 2.00s",
                "Opening it now.",
                "Opening web page: https://example.com/a",
            ),
            lines,
        )
    }

    @Test
    fun stepLinesNameTheActionAndTheTarget() {
        assertEquals("Listing files in: notes/2026", ToolRoundText.stepLine("list_folder", """{"path":"notes/2026"}"""))
        assertEquals("Listing files in: workspace", ToolRoundText.stepLine("list_folder", "{}"))
        assertEquals("Opening web page: https://example.com/a", ToolRoundText.stepLine("open_page", """{"url":"https://example.com/a"}"""))
        assertEquals("Checking the time", ToolRoundText.stepLine("clock", "{}"))
        assertEquals("Calculating: 2 + 2", ToolRoundText.stepLine("calculator", """{"expression":"2 + 2"}"""))
        assertEquals("Sending POST to: https://example.com/v1", ToolRoundText.stepLine("web_request", """{"method":"POST","url":"https://example.com/v1"}"""))
    }

    @Test
    fun anUnfinishedSentenceStaysOutOfTheWorkingWindow() {
        val lines = workingProgressLines(
            rounds = listOf(
                round("list_folder", """{"path":"notes"}"""),
                round("open_page", """{"url":"https://example.com/a"}"""),
            ),
            liveThinking = "Alpha starts. Beta is done. Gamma is still",
            thinkingMs = 0L,
            stillThinking = true,
            liveToolName = null,
            liveToolArguments = null,
            livePreface = null,
            includeThinking = true,
        )
        assertEquals(
            listOf(
                "Listing files in: notes",
                "Opening web page: https://example.com/a",
                "Alpha starts.",
                "Beta is done.",
            ),
            lines,
        )
        assertFalse(lines.any { it.contains("Gamma") })
    }

    @Test
    fun aFinishedSentenceSlidesAllThreeLines() {
        val held = advanceProgress(
            HeldProgress(),
            listOf(
                ProgressLine("Listing files in: notes", pinned = true),
                ProgressLine("Alpha starts.", pinned = false),
                ProgressLine("Beta is done.", pinned = false),
            ),
            nowMs = 1_000L,
            holdMs = 800L,
        )
        assertEquals(listOf("Listing files in: notes", "Alpha starts.", "Beta is done."), held.lines)
        val waiting = advanceProgress(
            held,
            listOf(
                ProgressLine("Listing files in: notes", pinned = true),
                ProgressLine("Alpha starts.", pinned = false),
                ProgressLine("Beta is done.", pinned = false),
                ProgressLine("Gamma follows.", pinned = false),
            ),
            nowMs = 1_200L,
            holdMs = 800L,
        )
        assertEquals(held.lines, waiting.lines)
        val slid = advanceProgress(
            waiting,
            listOf(
                ProgressLine("Listing files in: notes", pinned = true),
                ProgressLine("Alpha starts.", pinned = false),
                ProgressLine("Beta is done.", pinned = false),
                ProgressLine("Gamma follows.", pinned = false),
            ),
            nowMs = 1_900L,
            holdMs = 800L,
        )
        assertEquals(listOf("Alpha starts.", "Beta is done.", "Gamma follows."), slid.lines)
        val withTool = advanceProgress(
            slid,
            listOf(
                ProgressLine("Alpha starts.", pinned = false),
                ProgressLine("Beta is done.", pinned = false),
                ProgressLine("Gamma follows.", pinned = false),
                ProgressLine("Opening web page: https://example.com/a", pinned = true),
            ),
            nowMs = 2_000L,
            holdMs = 800L,
        )
        assertEquals(
            listOf("Beta is done.", "Gamma follows.", "Opening web page: https://example.com/a"),
            withTool.lines,
        )
    }

    @Test
    fun theClosedHeaderHoldsAGrowingSentence() {
        assertEquals("Thinking", thinkingHeader("Alpha starts", stillThinking = true, durationMs = 0L))
        val first = advanceThinkingHeader("", 0L, "Alpha starts.", nowMs = 1_000L)
        assertEquals("Alpha starts.", first.first)
        val held = advanceThinkingHeader(first.first, first.second, "Beta is done.", nowMs = 1_200L)
        assertEquals("Alpha starts.", held.first)
        val jumped = advanceThinkingHeader(held.first, held.second, "Beta is done.", nowMs = 1_900L)
        assertEquals("Beta is done.", jumped.first)
        val settled = advanceThinkingHeader(jumped.first, jumped.second, "Thinking 1.50s", nowMs = 1_900L)
        assertEquals("Thinking 1.50s", settled.first)
        assertTrue(isSettledThinkingHeader("Thinking 1.50s"))
        assertEquals(false, isSettledThinkingHeader("Thinking about the tide"))
    }

    @Test
    fun aSavedThoughtKeepsItsSeconds() {
        val node = MessageNode(sender = "AI", text = "ok", thinkingText = "Because.", thinkingMs = 2_500L)
        val restored = MessageNode.fromJson(org.json.JSONObject(node.toJson().toString()))
        assertEquals(2_500L, restored.thinkingMs)
        assertEquals(null, restored.liveToolName)
    }

    private fun round(
        name: String,
        arguments: String,
        thinking: String = "",
        genMs: Long = 0L,
    ) = ToolRound(
        id = name,
        name = name,
        arguments = arguments,
        result = "ok",
        error = false,
        preface = "",
        thinking = thinking,
        genMs = genMs,
    )
}
