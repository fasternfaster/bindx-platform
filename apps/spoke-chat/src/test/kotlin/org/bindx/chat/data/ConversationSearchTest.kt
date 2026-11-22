package org.bindx.chat.data

import org.bindx.chat.tools.ToolRound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSearchTest {
    @Test
    fun searchFindsSessionTitlesAndInactiveBranchMessages() {
        val tree = ConversationTree(sessionId = "s1", title = "Vulkan Notes")
        val u1 = tree.addRootMessage("USER", "How do shaders compile?")
        val a1 = tree.appendChild(u1.id, "AI", "SPIR-V pipeline cache warms up.")
        tree.branchMessage(a1.id, "Alternative branch without match")

        val sessions = listOf(
            SessionSummary("s1", "Vulkan Notes", 100L),
            SessionSummary("s2", "Grocery List", 90L),
        )
        val hits = ConversationSearch.search("SPIR-V", sessions) { id -> if (id == "s1") tree else null }
        assertEquals(1, hits.size)
        assertEquals("s1", hits.first().sessionId)
        assertEquals(a1.id, hits.first().nodeId)
        assertEquals(SearchMatchKind.MESSAGE_TEXT, hits.first().matchKind)
        assertTrue(hits.first().snippet.contains("SPIR-V"))

        val titleHits = ConversationSearch.search("Grocery", sessions) { null }
        assertEquals(1, titleHits.size)
        assertEquals("s2", titleHits.first().sessionId)
        assertEquals(null, titleHits.first().nodeId)
        assertEquals(SearchMatchKind.SESSION_TITLE, titleHits.first().matchKind)
    }

    @Test
    fun defaultOptionsExcludeThinkingAndToolResults() {
        val tree = ConversationTree(sessionId = "s1", title = "Debug Session")
        val u1 = tree.addRootMessage("USER", "Check status")
        val a1 = tree.appendChild(u1.id, "AI", "Everything looks fine.")
        a1.thinkingText = "Inspecting secret_thought_token carefully"
        a1.toolRounds = listOf(
            ToolRound(
                id = "r1",
                name = "read_file",
                arguments = "{\"path\":\"config_arg_token.txt\"}",
                result = "secret_tool_result_token",
                error = false,
                preface = "Let me check secret_preface_token first.",
                thinking = "secret_round_thinking_token",
            ),
        )

        val sessions = listOf(SessionSummary("s1", "Debug Session", 100L))
        assertTrue(ConversationSearch.search("secret_thought_token", sessions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("secret_round_thinking_token", sessions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("secret_tool_result_token", sessions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("config_arg_token", sessions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("secret_preface_token", sessions) { tree }.isEmpty())
    }

    @Test
    fun includeThinkingFindsFinalAndToolRoundThinking() {
        val tree = ConversationTree(sessionId = "s1", title = "Thinking Session")
        val u1 = tree.addRootMessage("USER", "Analyze")
        val a1 = tree.appendChild(u1.id, "AI", "Done.")
        a1.thinkingText = "Final thought contains alpha_trace"
        a1.toolRounds = listOf(
            ToolRound(
                id = "r0",
                name = "search",
                arguments = "{}",
                result = "ok",
                error = false,
                preface = "",
                thinking = "First round beta_trace",
            ),
            ToolRound(
                id = "r1",
                name = "fetch",
                arguments = "{}",
                result = "ok",
                error = false,
                preface = "",
                thinking = "Second round gamma_trace",
            ),
        )

        val sessions = listOf(SessionSummary("s1", "Thinking Session", 100L))
        val options = ConversationSearchOptions(includeThinking = true)

        val finalHits = ConversationSearch.search("alpha_trace", sessions, options) { tree }
        assertEquals(1, finalHits.size)
        assertEquals(SearchMatchKind.FINAL_THINKING, finalHits.first().matchKind)
        assertEquals("alpha_trace", finalHits.first().matchedQuery)

        val roundHits = ConversationSearch.search("gamma_trace", sessions, options) { tree }
        assertEquals(1, roundHits.size)
        assertEquals(SearchMatchKind.TOOL_ROUND_THINKING, roundHits.first().matchKind)
        assertEquals("r1", roundHits.first().toolRoundId)
        assertEquals(1, roundHits.first().toolRoundIndex)
    }

    @Test
    fun includeToolResultsFindsPrefaceArgumentsResultAndToolName() {
        val tree = ConversationTree(sessionId = "s1", title = "Tools Session")
        val u1 = tree.addRootMessage("USER", "Run")
        val a1 = tree.appendChild(u1.id, "AI", "Finished.")
        a1.toolRounds = listOf(
            ToolRound(
                id = "round-a",
                name = "custom_diag_tool",
                arguments = "{\"target\":\"foo_arg\"}",
                result = "bar_result_value",
                error = false,
                preface = "Checking preface_marker",
            ),
        )

        val sessions = listOf(SessionSummary("s1", "Tools Session", 100L))
        val options = ConversationSearchOptions(includeToolResults = true)

        val prefaceHit = ConversationSearch.search("preface_marker", sessions, options) { tree }.single()
        assertEquals(SearchMatchKind.TOOL_ROUND_PREFACE, prefaceHit.matchKind)
        assertEquals("round-a", prefaceHit.toolRoundId)
        assertEquals(0, prefaceHit.toolRoundIndex)

        val resultHit = ConversationSearch.search("bar_result_value", sessions, options) { tree }.single()
        assertEquals(SearchMatchKind.TOOL_ROUND_DETAIL, resultHit.matchKind)
        assertEquals("round-a", resultHit.toolRoundId)

        val argHit = ConversationSearch.search("foo_arg", sessions, options) { tree }.single()
        assertEquals(SearchMatchKind.TOOL_ROUND_DETAIL, argHit.matchKind)

        val nameHit = ConversationSearch.search("custom_diag_tool", sessions, options) { tree }.single()
        assertEquals(SearchMatchKind.TOOL_ROUND_DETAIL, nameHit.matchKind)
    }

    @Test
    fun messageTextMatchTakesPriorityAndEmitsSingleHitPerNode() {
        val tree = ConversationTree(sessionId = "s1", title = "Priority")
        val u1 = tree.addRootMessage("USER", "Hello")
        val a1 = tree.appendChild(u1.id, "AI", "Answer mentions shared_kw")
        a1.thinkingText = "Thinking also mentions shared_kw"

        val sessions = listOf(SessionSummary("s1", "Priority", 100L))
        val hits = ConversationSearch.search(
            "shared_kw",
            sessions,
            ConversationSearchOptions(includeThinking = true, includeToolResults = true),
        ) { tree }

        assertEquals(1, hits.size)
        assertEquals(SearchMatchKind.MESSAGE_TEXT, hits.first().matchKind)
    }

    @Test
    fun excludesBase64PayloadsAndImageUrlsWhileMatchingImageDescription() {
        val tree = ConversationTree(sessionId = "s1", title = "Images")
        val u1 = tree.addRootMessage("USER", "Show me a picture")
        val a1 = tree.appendChild(
            u1.id,
            "AI",
            "Here it is:\n![sunset over mountains](data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAUAsecretPayloadToken)\n![ocean wave](file:///storage/emulated/0/img_secretUrlToken.png)",
        )
        a1.toolRounds = listOf(
            ToolRound(
                id = "r1",
                name = "render",
                arguments = "{}",
                result = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQEASABIAADtoolSecretToken",
                error = false,
                preface = "",
            ),
        )

        val sessions = listOf(SessionSummary("s1", "Images", 100L))
        val allOptions = ConversationSearchOptions(includeThinking = true, includeToolResults = true)

        assertTrue(ConversationSearch.search("secretPayloadToken", sessions, allOptions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("iVBORw0KGgo", sessions, allOptions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("base64", sessions, allOptions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("secretUrlToken", sessions, allOptions) { tree }.isEmpty())
        assertTrue(ConversationSearch.search("toolSecretToken", sessions, allOptions) { tree }.isEmpty())

        val descHit = ConversationSearch.search("sunset over mountains", sessions, allOptions) { tree }.single()
        assertEquals(a1.id, descHit.nodeId)
        assertTrue(descHit.snippet.contains("sunset over mountains"))
        assertTrue(!descHit.snippet.contains("data:image/"))
        assertTrue(!descHit.snippet.contains("iVBORw0KGgo"))

        val secondDescHit = ConversationSearch.search("ocean wave", sessions, allOptions) { tree }.single()
        assertEquals(a1.id, secondDescHit.nodeId)
        assertTrue(secondDescHit.snippet.contains("ocean wave"))
        assertTrue(!secondDescHit.snippet.contains("file:///"))
    }
}
