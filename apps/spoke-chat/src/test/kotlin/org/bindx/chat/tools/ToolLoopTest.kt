package org.bindx.chat.tools

import java.time.ZoneId
import java.time.ZonedDateTime
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceTurnText
import org.bindx.core.Modality
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoopTest {
    @Test
    fun noCallFinishesTheTurn() {
        assertTrue(ToolLoop.decide("", 0, 8) is ToolLoopDecision.Answer)
        assertTrue(ToolLoop.decide("[]", 0, 8) is ToolLoopDecision.Answer)
    }

    @Test
    fun theFirstCallContinuesUntilTheCap() {
        val json = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val first = ToolLoop.decide(json, 0, 2)
        assertEquals("clock", (first as ToolLoopDecision.Run).call.name)
        val last = ToolLoop.decide(json, 1, 2)
        assertEquals("clock", (last as ToolLoopDecision.Run).call.name)
        assertTrue(ToolLoop.decide(json, 2, 2) is ToolLoopDecision.Cap)
    }

    @Test
    fun unlimitedRoundsNeverCaps() {
        val json = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        assertTrue(ToolLoop.decide(json, 100, SpokeTools.UNLIMITED_ROUNDS) is ToolLoopDecision.Run)
    }

    @Test
    fun theAnswerPassKeepsTheLastResultAndForbidsAnotherCall() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What time is it?")
        val reply = tree.appendChild(user.id, "AI", "")
        reply.toolRounds = listOf(
            ToolRound(
                id = "c1",
                name = "clock",
                arguments = "{}",
                result = "Date: 2026-11-16. Time: 15:04:02. Time zone: America/New_York.",
                error = false,
                preface = "Checking.",
            ),
        )
        val messages = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply.id, "What time is it?", "", ToolLoop.ANSWER_ONLY_LINE),
        )
        val tool = messages.getJSONObject(messages.length() - 2)
        assertEquals("tool", tool.getString("role"))
        assertTrue(tool.getString("content").contains("15:04:02"))
        val close = messages.getJSONObject(messages.length() - 1)
        assertEquals("user", close.getString("role"))
        assertEquals(ToolLoop.ANSWER_ONLY_LINE, close.getString("content"))
        assertEquals("What time is it?", user.text)
    }

    @Test
    fun aBlankAnswerPassUsesTheLastToolResult() {
        val round = ToolRound("c1", "clock", "{}", "Date: 2026-11-16.", false, "")
        val text = ToolLoop.cappedAnswer(listOf(round))
        assertTrue(text.startsWith(ToolLoop.CAP_NOTICE))
        assertTrue(text.contains("Date: 2026-11-16."))
        assertEquals(ToolLoop.CAP_NOTICE, ToolLoop.cappedAnswer(emptyList()))
        val failed = ToolRound("c2", "clock", "{}", "Clock failed.", true, "")
        assertTrue(ToolLoop.cappedAnswer(listOf(failed)).contains("Clock failed."))
    }

    @Test
    fun onlyTheFirstCallIsTaken() {
        val json = """[{"id":"a","name":"clock","arguments":"{}"},{"id":"b","name":"calculator","arguments":"{\"expression\":\"1+1\"}"}]"""
        val call = (ToolLoop.decide(json, 0, 8) as ToolLoopDecision.Run).call
        assertEquals("clock", call.name)
        assertEquals("a", call.id)
    }

    @Test
    fun calculatorReadsTheExpressionField() {
        assertEquals("2+2", SpokeToolRunner.expressionOf("""{"expression":"2+2"}"""))
        assertEquals("2+2", SpokeToolRunner.expressionOf("2+2"))
        val ran = SpokeToolRunner.run("calculator", """{"expression":"2+2"}""")
        assertFalse(ran.error)
        assertEquals("4", ran.text)
    }

    @Test
    fun clockUsesTheGivenTime() {
        val now = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 0, ZoneId.of("America/New_York"))
        val ran = SpokeToolRunner.run("clock", "{}", ToolTurnContext(now = now))
        assertFalse(ran.error)
        assertEquals(
            "Date: 2026-11-16. Time: 15:04:02. Time zone: America/New_York.",
            ran.text,
        )
    }

    @Test
    fun anUnknownToolIsAnErrorTheModelCanRead() {
        val ran = SpokeToolRunner.run("web", "{}")
        assertTrue(ran.error)
        assertEquals("Error: Unknown tool: web", ran.text)
    }

    @Test
    fun aBubbleSummaryIsOneLine() {
        assertEquals("date, time, and time zone", ToolRoundText.summary("clock", "{}"))
        assertEquals("2 + 2", ToolRoundText.summary("calculator", """{"expression":"2 + 2"}"""))
        val long = "x".repeat(90)
        assertEquals(80, ToolRoundText.oneLine(long).length)
        assertTrue(ToolRoundText.oneLine(long).endsWith("…"))
        assertEquals("Clock", ToolRoundText.title("clock"))
        assertEquals("Search this chat", ToolRoundText.title("search_chat"))
        assertEquals("Remember", ToolRoundText.title("remember"))
        assertEquals("Recall all", ToolRoundText.title("recall_all"))
        assertEquals("Recall item", ToolRoundText.title("recall_item"))
        assertEquals("other", ToolRoundText.title("other"))
        assertEquals("blue heron", ToolRoundText.summary("search_chat", """{"query":"blue heron"}"""))
        assertEquals(
            "cat: The cat is named Miso",
            ToolRoundText.summary("remember", """{"name":"cat","text":"The cat is named Miso"}"""),
        )
        assertEquals("every saved fact", ToolRoundText.summary("recall_all", "{}"))
        assertEquals("cat", ToolRoundText.summary("recall_item", """{"name":"cat"}"""))
        assertEquals("Web search", ToolRoundText.title("web_search"))
        assertEquals("tide table", ToolRoundText.summary("web_search", """{"query":"tide table"}"""))
        assertEquals("https://example.com/a", ToolRoundText.summary("open_page", """{"url":"https://example.com/a"}"""))
        assertEquals(
            "POST https://example.com/v1/items",
            ToolRoundText.summary("web_request", """{"method":"POST","url":"https://example.com/v1/items"}"""),
        )
        assertEquals(
            "a red barn",
            ToolRoundText.summary("generate_image", """{"prompt":"create an image of a red barn"}"""),
        )
    }

    @Test
    fun messagesCarryTheToolRoundOnThatBranch() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What time is it?")
        val ai = tree.appendChild(user.id, "AI", "It is afternoon.")
        ai.toolRounds = listOf(
            ToolRound(
                id = "c1",
                name = "clock",
                arguments = "{}",
                result = "Date: 2026-11-16. Time: 15:04:02. Time zone: America/New_York.",
                error = false,
                preface = "Checking.",
            ),
        )
        val follow = tree.appendChild(ai.id, "USER", "And tomorrow?")
        val reply = tree.appendChild(follow.id, "AI", "")
        val messages = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply.id, "And tomorrow?", "Be brief."),
        )
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("Be brief.", messages.getJSONObject(0).getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("What time is it?", messages.getJSONObject(1).getString("content"))
        val call = messages.getJSONObject(2)
        assertEquals("assistant", call.getString("role"))
        assertEquals("Checking.", call.getString("content"))
        assertEquals("clock", call.getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("name"))
        val tool = messages.getJSONObject(3)
        assertEquals("tool", tool.getString("role"))
        assertEquals("c1", tool.getString("tool_call_id"))
        assertTrue(tool.getString("content").contains("15:04:02"))
        assertEquals("assistant", messages.getJSONObject(4).getString("role"))
        assertEquals("It is afternoon.", messages.getJSONObject(4).getString("content"))
        assertEquals("user", messages.getJSONObject(5).getString("role"))
        assertEquals("And tomorrow?", messages.getJSONObject(5).getString("content"))
    }

    @Test
    fun toolsOffKeepsTheResultInTheAssistantTranscript() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What time is it?")
        val ai = tree.appendChild(user.id, "AI", "It is afternoon.")
        ai.toolRounds = listOf(
            ToolRound("c1", "clock", "{}", "Date: 2026-11-16.", false, "Checking."),
        )
        val follow = tree.appendChild(ai.id, "USER", "And tomorrow?")
        val reply = tree.appendChild(follow.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(tree, reply.id, "And tomorrow?", "")
        assertTrue(prompt.contains("Assistant: Checking."))
        assertTrue(prompt.contains("Assistant: clock: Date: 2026-11-16."))
        assertTrue(prompt.contains("Assistant: It is afternoon."))
    }

    @Test
    fun aSavedRoundRoundTripsAndAnOldMessageHasNone() {
        val node = MessageNode(sender = "AI", text = "ok")
        node.workDurationMs = 1_500L
        node.toolRounds = listOf(
            ToolRound(
                id = "c1",
                name = "calculator",
                arguments = """{"expression":"1+1"}""",
                result = "2",
                error = false,
                preface = "",
                thinking = "first",
                genMs = 300L,
                tokensPerSec = 13.3f,
                completionTokens = 4,
                prefillMs = 40L,
                promptTokens = 11,
                loadMs = 100L,
            ),
        )
        val restored = MessageNode.fromJson(JSONObject(node.toJson().toString()))
        assertEquals("calculator", restored.toolRounds.single().name)
        assertEquals("2", restored.toolRounds.single().result)
        assertEquals("first", restored.toolRounds.single().thinking)
        assertEquals(300L, restored.toolRounds.single().genMs)
        assertEquals(13.3f, restored.toolRounds.single().tokensPerSec, 0.01f)
        assertEquals(1_500L, restored.workDurationMs)
        assertEquals(0L, restored.workStartedAtMs)
        val olderRound = ToolRound.fromJson(JSONObject().put("id", "old").put("name", "clock"))
        assertEquals("", olderRound.thinking)
        assertEquals(0L, olderRound.genMs)
        val older = MessageNode.fromJson(JSONObject().put("sender", "AI").put("text", "hi"))
        assertTrue(older.toolRounds.isEmpty())
        assertEquals(0L, older.workDurationMs)
    }

    @Test
    fun cloudSendsSchemasAndAGgufThatCannotCallToolsDisablesTheSheet() {
        val cloud = ModelOption(
            id = "cloud",
            name = "Cloud",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            note = "",
            isCloud = true,
            canCallTools = true,
        )
        val gguf = cloud.copy(id = "local", name = "Local", isCloud = false, format = "GGUF", canCallTools = null)
        val litert = gguf.copy(format = "LiteRT")
        val settings = SpokeToolSettings(master = true)
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            ToolSupport.toolsForTurn(cloud, settings, resident = 0).map { it.functionName },
        )
        assertTrue(ToolSupport.toolsForTurn(cloud, SpokeToolSettings(master = false), resident = 1).isEmpty())
        assertTrue(ToolSupport.sheetEnabled(cloud, resident = 0))
        assertTrue(ToolSupport.toolsForTurn(gguf, settings, resident = 0).isEmpty())
        assertFalse(ToolSupport.sheetEnabled(gguf, resident = 0))
        assertTrue(ToolSupport.toolsForTurn(gguf, settings, resident = -1).isEmpty())
        assertTrue(settings.clock)
        assertTrue(settings.master)
        val unable = gguf.copy(canCallTools = false)
        assertTrue(ToolSupport.toolsForTurn(unable, settings, resident = 1).isEmpty())
        assertTrue(unable.canCallTools == false)
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            ToolSupport.toolsForTurn(litert, settings, resident = -1).map { it.functionName },
        )
        assertTrue(ToolSupport.sheetEnabled(litert, resident = -1))
        assertNull(ToolSupport.unsupportedReason(litert, resident = -1))
        val tensorFold = litert.copy(format = "TensorFold", canCallTools = true)
        assertTrue(ToolSupport.sheetEnabled(tensorFold, resident = -1))
        assertNull(ToolSupport.unsupportedReason(tensorFold, resident = -1))
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            ToolSupport.toolsForTurn(tensorFold, settings, resident = -1).map { it.functionName },
        )
        val onnx = litert.copy(format = "ONNX")
        assertTrue(ToolSupport.toolsForTurn(onnx, settings, resident = -1).isEmpty())
        assertFalse(ToolSupport.sheetEnabled(onnx, resident = -1))
        assertEquals(SpokeTools.FORMAT_REASON, ToolSupport.unsupportedReason(onnx, resident = -1))
        assertEquals(SpokeTools.TEMPLATE_REASON, ToolSupport.unsupportedReason(gguf, resident = 0))
        assertNull(ToolLoop.firstCall("not-json"))
    }

    @Test
    fun thoughtSignaturePreservedThroughToolLoopAndTranscript() {
        val json = """[{"id":"call-0","name":"web_search","arguments":"{\"query\":\"bindx\"}","thought_signature":"sig-xyz"}]"""
        val call = ToolLoop.firstCall(json)
        assertTrue(call != null)
        assertEquals("sig-xyz", call!!.thoughtSignature)

        val round = ToolRound(
            id = call.id,
            name = call.name,
            arguments = call.arguments,
            result = "ok",
            error = false,
            preface = "",
            thoughtSignature = call.thoughtSignature,
        )
        val restored = ToolRound.fromJson(round.toJson())
        assertEquals("sig-xyz", restored.thoughtSignature)

        val tree = org.bindx.chat.data.ConversationTree()
        val user = org.bindx.chat.data.MessageNode(id = "u1", parentId = null, sender = "USER", text = "Search")
        val ai = org.bindx.chat.data.MessageNode(
            id = "a1",
            parentId = "u1",
            sender = "AI",
            text = "",
            toolRounds = listOf(restored),
        )
        tree.nodes["u1"] = user
        tree.nodes["a1"] = ai

        val messages = org.json.JSONArray(
            ChatToolTranscript.messagesJson(
                tree = tree,
                aiNodeId = "a1",
                currentPrompt = "Search",
                customSystemPrompt = "",
            ),
        )
        val assistantMsg = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .first { it.optString("role") == "assistant" }
        val toolCall = assistantMsg.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("sig-xyz", toolCall.getString("thought_signature"))
    }

    @Test
    fun parallelToolCallsBatchIntoSingleAssistantTurnAndRespectRoundCap() {
        val multiJson = """
            [
              {"id":"c1","name":"web_search","arguments":"{\"query\":\"TSLA\"}"},
              {"id":"c2","name":"web_search","arguments":"{\"query\":\"NVDA\"}"},
              {"id":"c3","name":"clock","arguments":"{}"}
            ]
        """.trimIndent()
        val fullDecision = ToolLoop.decide(multiJson, roundsAlreadyRun = 0, maxRounds = 8) as ToolLoopDecision.Run
        assertEquals(3, fullDecision.calls.size)
        assertEquals(listOf("web_search", "web_search", "clock"), fullDecision.calls.map { it.name })

        val cappedDecision = ToolLoop.decide(multiJson, roundsAlreadyRun = 6, maxRounds = 8) as ToolLoopDecision.Run
        assertEquals(2, cappedDecision.calls.size)
        assertEquals(listOf("c1", "c2"), cappedDecision.calls.map { it.id })

        val r1 = ToolRound(
            id = "c1",
            name = "web_search",
            arguments = "{\"query\":\"TSLA\"}",
            result = "TSLA 410",
            error = false,
            preface = "Checking both.",
            batchId = "batch-0",
        )
        val r2 = ToolRound(
            id = "c2",
            name = "web_search",
            arguments = "{\"query\":\"NVDA\"}",
            result = "NVDA 140",
            error = false,
            preface = "",
            batchId = "batch-0",
        )
        val r3 = ToolRound(
            id = "c3",
            name = "clock",
            arguments = "{}",
            result = "10:45",
            error = false,
            preface = "",
            batchId = "",
        )
        val restored1 = ToolRound.fromJson(r1.toJson())
        assertEquals("batch-0", restored1.batchId)

        val tree = org.bindx.chat.data.ConversationTree()
        tree.nodes["u1"] = org.bindx.chat.data.MessageNode(id = "u1", parentId = null, sender = "USER", text = "Compare")
        tree.nodes["a1"] = org.bindx.chat.data.MessageNode(
            id = "a1",
            parentId = "u1",
            sender = "AI",
            text = "",
            toolRounds = listOf(r1, r2, r3),
        )
        val messages = org.json.JSONArray(
            ChatToolTranscript.messagesJson(
                tree = tree,
                aiNodeId = "a1",
                currentPrompt = "Compare",
                customSystemPrompt = "",
            ),
        )
        val roles = (0 until messages.length()).map { messages.getJSONObject(it).getString("role") }
        assertEquals(listOf("user", "assistant", "tool", "tool", "assistant", "tool"), roles)
        val batchedAssistant = messages.getJSONObject(1)
        assertEquals("Checking both.", batchedAssistant.getString("content"))
        assertEquals(2, batchedAssistant.getJSONArray("tool_calls").length())
    }

    @Test
    fun effectiveWebSearchResultsReflectsContextWindowCap() {
        assertEquals(1, ResultCaps.effectiveWebSearchResults(5, 4096))
        assertEquals(2, ResultCaps.effectiveWebSearchResults(5, 8192))
        assertEquals(5, ResultCaps.effectiveWebSearchResults(5, 16384))
        assertEquals(5, ResultCaps.effectiveWebSearchResults(5, 0))
    }
}
