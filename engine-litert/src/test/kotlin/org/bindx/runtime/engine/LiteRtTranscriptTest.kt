package org.bindx.runtime.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtTranscriptTest {
    @Test
    fun aToolRoundKeepsTheCallAndTheResult() {
        val messages = """
            [
              {"role":"system","content":"Be brief."},
              {"role":"user","content":"What is 2+2?"},
              {"role":"assistant","content":"","tool_calls":[
                {"id":"call-0","type":"function","function":{"name":"calculator","arguments":"{\"expression\":\"2+2\"}"}}
              ]},
              {"role":"tool","name":"calculator","tool_call_id":"call-0","content":"4"}
            ]
        """.trimIndent()
        val tools = """[{"type":"function","function":{"name":"calculator","description":"Math.","parameters":{"type":"object"}}}]"""
        val plan = LiteRtTranscript.plan(messages, tools, extraSystem = "Be brief.")
        assertEquals("Be brief.", plan.system)
        assertEquals(1, plan.toolSpecs.size)
        assertTrue(plan.toolSpecs[0].descriptionJson.contains("\"name\":\"calculator\""))
        assertEquals(2, plan.history.size)
        val call = (plan.history[1] as LiteRtTranscript.Turn.Model).calls.single()
        assertEquals("calculator", call.name)
        assertEquals("2+2", call.arguments["expression"])
        val result = plan.outgoing as LiteRtTranscript.Turn.Tool
        assertEquals("calculator", result.name)
        assertEquals("4", result.result)
    }

    @Test
    fun aPlainUserTurnUsesTheExtraSystemOnce() {
        val plan = LiteRtTranscript.plan(
            """[{"role":"user","content":"hi"}]""",
            null,
            extraSystem = "Hello",
        )
        assertEquals("Hello", plan.system)
        assertTrue(plan.toolSpecs.isEmpty())
        assertTrue(plan.history.isEmpty())
        assertEquals("hi", (plan.outgoing as LiteRtTranscript.Turn.User).text)
    }

    @Test
    fun callsJsonMatchesTheSpokeLoop() {
        val json = LiteRtTranscript.callsJson(
            listOf(LiteRtTranscript.Call("calculator", mapOf("expression" to "2+2"))),
        )
        val call = JSONArray(json).getJSONObject(0)
        assertEquals("call-0", call.getString("id"))
        assertEquals("calculator", call.getString("name"))
        assertEquals("2+2", JSONObject(call.getString("arguments")).getString("expression"))
        assertEquals("", LiteRtTranscript.callsJson(emptyList()))
    }
}
