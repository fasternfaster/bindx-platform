package org.bindx.manager.cloud

import okhttp3.OkHttpClient
import org.bindx.core.InferenceRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiToolsTest {
    private val messages = """
        [{"role":"system","content":"Be brief."},
         {"role":"user","content":"What time is it?"},
         {"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"clock","arguments":"{}"}}]},
         {"role":"tool","tool_call_id":"c1","name":"clock","content":"15:04"}]
    """.trimIndent()

    private val tools = """
        [{"type":"function","function":{"name":"clock","description":"Clock","parameters":{"type":"object","properties":{}}}}]
    """.trimIndent()

    private fun payload(protocol: ApiProtocol): JSONObject {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        return CloudStreamer(OkHttpClient(), vault).buildPayload(
            protocol = protocol,
            modelId = "remote",
            prompt = "User: flattened",
            systemPrompt = "Be brief.",
            maxTokens = 32,
            temperature = null,
            topP = null,
            topK = null,
            messagesJson = messages,
            toolsJson = tools,
        )
    }

    @Test
    fun messagesRideInThePromptWhenTheParcelCannotHoldThem() {
        val body = WebApiTools.messagesBody(InferenceRequest.CHAT_MESSAGES_IN_PROMPT, messages)
        assertEquals(messages, body)
        assertEquals(null, WebApiTools.messagesBody(null, messages))
    }

    @Test
    fun openAiPayloadKeepsToolCallsForTheServerTemplate() {
        val payload = payload(ApiProtocol.OPENAI_CHAT)
        val sent = payload.getJSONArray("messages")
        assertEquals(4, sent.length())
        assertEquals("tool", sent.getJSONObject(3).getString("role"))
        assertEquals("c1", sent.getJSONObject(3).getString("tool_call_id"))
        assertEquals("15:04", sent.getJSONObject(3).getString("content"))
        val call = sent.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("clock", call.getJSONObject("function").getString("name"))
        val tool = payload.getJSONArray("tools").getJSONObject(0)
        assertEquals("clock", tool.getJSONObject("function").getString("name"))
        assertEquals("auto", payload.getString("tool_choice"))
        assertFalse(payload.getBoolean("parallel_tool_calls"))
        assertEquals(1, sent.length().let { count ->
            (0 until count).count { sent.getJSONObject(it).optString("role") == "system" }
        })
    }

    @Test
    fun anthropicPayloadMapsToolUseAndTheResult() {
        val payload = payload(ApiProtocol.ANTHROPIC_MESSAGES)
        assertEquals("Be brief.", payload.getString("system"))
        val sent = payload.getJSONArray("messages")
        assertEquals("user", sent.getJSONObject(0).getString("role"))
        val use = sent.getJSONObject(1).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_use", use.getString("type"))
        assertEquals("c1", use.getString("id"))
        assertEquals("clock", use.getString("name"))
        val result = sent.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("c1", result.getString("tool_use_id"))
        assertEquals("15:04", result.getString("content"))
        val tool = payload.getJSONArray("tools").getJSONObject(0)
        assertEquals("clock", tool.getString("name"))
        assertEquals("object", tool.getJSONObject("input_schema").getString("type"))
        assertTrue(payload.getJSONObject("tool_choice").getBoolean("disable_parallel_tool_use"))
    }

    @Test
    fun geminiPayloadMapsFunctionDeclarationsAndTheResult() {
        val payload = payload(ApiProtocol.GEMINI)
        val declaration = payload.getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations").getJSONObject(0)
        assertEquals("clock", declaration.getString("name"))
        val contents = payload.getJSONArray("contents")
        val call = contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getJSONObject("functionCall")
        assertEquals("clock", call.getString("name"))
        assertEquals(0, call.getJSONObject("args").length())
        val response = contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("clock", response.getString("name"))
        assertEquals("15:04", response.getJSONObject("response").getString("result"))
        assertEquals("Be brief.", payload.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test
    fun responsesPayloadMapsFunctionCalls() {
        val payload = payload(ApiProtocol.OPENAI_RESPONSES)
        assertEquals("Be brief.", payload.getString("instructions"))
        assertEquals("clock", payload.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertFalse(payload.getJSONArray("tools").getJSONObject(0).has("function"))
        val input = payload.getJSONArray("input")
        assertEquals("function_call", input.getJSONObject(1).getString("type"))
        assertEquals("c1", input.getJSONObject(1).getString("call_id"))
        assertEquals("function_call_output", input.getJSONObject(2).getString("type"))
        assertEquals("15:04", input.getJSONObject(2).getString("output"))
    }

    @Test
    fun aFlatPromptWithoutToolsLeavesTheTemplateAlone() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val payload = CloudStreamer(OkHttpClient(), vault).buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "remote",
            prompt = "User: hello",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
        )
        assertFalse(payload.has("tools"))
        assertEquals("user", payload.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    @Test
    fun streamedToolCallsAssembleOneCall() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)
        val calls = WebApiToolCalls()
        calls.add(
            streamer.parseSseData(
                ApiProtocol.OPENAI_CHAT,
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"clock","arguments":""}}]}}]}""",
            ).toolFragments,
        )
        calls.add(
            streamer.parseSseData(
                ApiProtocol.OPENAI_CHAT,
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
            ).toolFragments,
        )
        val call = JSONArray(calls.toJson()).getJSONObject(0)
        assertEquals("c1", call.getString("id"))
        assertEquals("clock", call.getString("name"))
        assertEquals("{}", call.getString("arguments"))

        val anthropic = WebApiToolCalls()
        anthropic.add(
            streamer.parseSseData(
                ApiProtocol.ANTHROPIC_MESSAGES,
                """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"t1","name":"calculator"}}""",
            ).toolFragments,
        )
        anthropic.add(
            streamer.parseSseData(
                ApiProtocol.ANTHROPIC_MESSAGES,
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"expression\":\"2+2\"}"}}""",
            ).toolFragments,
        )
        val math = JSONArray(anthropic.toJson()).getJSONObject(0)
        assertEquals("calculator", math.getString("name"))
        assertEquals("""{"expression":"2+2"}""", math.getString("arguments"))

        val gemini = WebApiToolCalls()
        gemini.add(
            streamer.parseSseData(
                ApiProtocol.GEMINI,
                """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"clock","args":{}}}]}}]}""",
            ).toolFragments,
        )
        assertEquals("clock", JSONArray(gemini.toJson()).getJSONObject(0).getString("name"))
        assertEquals("{}", JSONArray(gemini.toJson()).getJSONObject(0).getString("arguments"))
    }

    @Test
    fun geminiToolStripsAdditionalPropertiesAndUnsupportedSchemaKeys() {
        val rawTools = JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "web_request")
                        .put("description", "Make an HTTP request")
                        .put(
                            "parameters",
                            JSONObject(
                                """
                                {
                                  "type": "object",
                                  "additionalProperties": false,
                                  "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
                                  "properties": {
                                    "method": {"type": "string", "enum": ["GET", "POST"], "description": "HTTP method"},
                                    "headers": {"type": "object", "description": "Headers", "additionalProperties": {"type": "string"}},
                                    "tags": {"type": "array", "minItems": 1, "maxItems": 4, "items": {"type": "string", "additionalProperties": false}},
                                    "choice": {"anyOf": [{"type": "string", "additionalProperties": false}, {"type": "integer"}]}
                                  },
                                  "required": ["method"]
                                }
                                """.trimIndent(),
                            ),
                        ),
                ),
        )

        val geminiTool = WebApiTools.geminiTool(rawTools)
        val decl = geminiTool.getJSONArray("functionDeclarations").getJSONObject(0)
        val params = decl.getJSONObject("parameters")
        assertFalse(params.has("additionalProperties"))
        assertFalse(params.has("\$schema"))
        assertEquals("object", params.getString("type"))
        assertEquals("method", params.getJSONArray("required").getString(0))

        val props = params.getJSONObject("properties")
        val headers = props.getJSONObject("headers")
        assertEquals("object", headers.getString("type"))
        assertEquals("Headers", headers.getString("description"))
        assertFalse(headers.has("additionalProperties"))

        val tags = props.getJSONObject("tags")
        assertEquals(1, tags.getInt("minItems"))
        assertEquals(4, tags.getInt("maxItems"))
        assertFalse(tags.getJSONObject("items").has("additionalProperties"))
        assertEquals("string", tags.getJSONObject("items").getString("type"))

        val anyOf = props.getJSONObject("choice").getJSONArray("anyOf")
        assertFalse(anyOf.getJSONObject(0).has("additionalProperties"))
        assertEquals("string", anyOf.getJSONObject(0).getString("type"))
        assertEquals("integer", anyOf.getJSONObject(1).getString("type"))
    }

    @Test
    fun geminiThoughtSignatureRoundTripsAndStripsForOpenAi() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val calls = WebApiToolCalls()
        calls.add(
            streamer.parseSseData(
                ApiProtocol.GEMINI,
                """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"web_search","args":{"query":"bindx"}},"thoughtSignature":"sig-abc-123"}]}}]}""",
            ).toolFragments,
        )
        val emitted = JSONArray(calls.toJson())
        assertEquals("sig-abc-123", emitted.getJSONObject(0).getString("thought_signature"))

        val withSigMessages = """
            [{"role":"user","content":"Search bindx"},
             {"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","thought_signature":"sig-abc-123","function":{"name":"web_search","arguments":"{\"query\":\"bindx\"}"}}]},
             {"role":"tool","tool_call_id":"c1","name":"web_search","content":"ok"}]
        """.trimIndent()
        val geminiWithSig = WebApiTools.gemini(withSigMessages, null)
        val modelPartWithSig = geminiWithSig.contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0)
        assertEquals("sig-abc-123", modelPartWithSig.getString("thoughtSignature"))
        assertEquals("web_search", modelPartWithSig.getJSONObject("functionCall").getString("name"))

        val withoutSigMessages = """
            [{"role":"user","content":"Search bindx"},
             {"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"web_search","arguments":"{\"query\":\"bindx\"}"}}]},
             {"role":"tool","tool_call_id":"c1","name":"web_search","content":"ok"}]
        """.trimIndent()
        val geminiWithoutSig = WebApiTools.gemini(withoutSigMessages, null)
        val modelPartFallback = geminiWithoutSig.contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0)
        assertEquals("skip_thought_signature_validator", modelPartFallback.getString("thoughtSignature"))

        val openAiPayload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "gpt-4o",
            prompt = "User: hi",
            systemPrompt = null,
            maxTokens = 64,
            temperature = null,
            topP = null,
            topK = null,
            messagesJson = withSigMessages,
        )
        val openAiCall = openAiPayload.getJSONArray("messages").getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0)
        assertFalse(openAiCall.has("thought_signature"))
        assertFalse(openAiCall.has("thoughtSignature"))
    }

    @Test
    fun reasoningContentMapsToGeminiThoughtAndAnthropicResponsesThinkBlocks() {
        val messagesJson = """
            [{"role":"user","content":"2+2?"},
             {"role":"assistant","content":"4","reasoning_content":"Add 2 and 2."},
             {"role":"user","content":"And +1?"}]
        """.trimIndent()

        val gemini = WebApiTools.gemini(messagesJson, null)
        val modelParts = gemini.contents.getJSONObject(1).getJSONArray("parts")
        assertEquals(2, modelParts.length())
        assertTrue(modelParts.getJSONObject(0).getBoolean("thought"))
        assertEquals("Add 2 and 2.", modelParts.getJSONObject(0).getString("text"))
        assertEquals("4", modelParts.getJSONObject(1).getString("text"))

        val anthropic = WebApiTools.anthropic(messagesJson, null)
        val anthropicAssistantText = anthropic.messages.getJSONObject(1).getString("content")
        assertEquals("<think>\nAdd 2 and 2.\n</think>\n4", anthropicAssistantText)

        val responses = WebApiTools.responsesInput(messagesJson)
        val responsesAssistantText = responses.getJSONObject(1).getString("content")
        assertEquals("<think>\nAdd 2 and 2.\n</think>\n4", responsesAssistantText)
    }
}
