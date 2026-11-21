package org.bindx.manager.cloud

import io.mockk.mockk
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudStreamerToolImageTest {

    private fun toolLoopMessagesJson(): String {
        val call = JSONObject()
            .put("id", "call_1")
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", "view_page")
                    .put("arguments", """{"url":"https://example.com"}"""),
            )
        return JSONArray()
            .put(JSONObject().put("role", "user").put("content", "Look at example.com"))
            .put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", "")
                    .put("tool_calls", JSONArray().put(call)),
            )
            .put(
                JSONObject()
                    .put("role", "tool")
                    .put("name", "view_page")
                    .put("tool_call_id", "call_1")
                    .put("content", "url: https://example.com\ncan_scroll_down: true"),
            )
            .toString()
    }

    private fun sampleImage() = listOf(ImagePayload(mimeType = "image/jpeg", base64Data = "AQID"))

    @Test
    fun openAiChatAppendsUserMessageForToolImageInsteadOfMutatingToolRole() {
        val streamer = CloudStreamer(OkHttpClient(), mockk(relaxed = true))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "gpt-4o",
            prompt = "Look at example.com",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
            images = sampleImage(),
            messagesJson = toolLoopMessagesJson(),
        )
        val messages = payload.getJSONArray("messages")
        assertEquals(4, messages.length())
        val toolMsg = messages.getJSONObject(2)
        assertEquals("tool", toolMsg.getString("role"))
        assertTrue(toolMsg.get("content") is String)

        val imageUserMsg = messages.getJSONObject(3)
        assertEquals("user", imageUserMsg.getString("role"))
        val parts = imageUserMsg.getJSONArray("content")
        assertEquals("image_url", parts.getJSONObject(0).getString("type"))
    }

    @Test
    fun openAiResponsesAppendsInputImageAfterToolOutput() {
        val streamer = CloudStreamer(OkHttpClient(), mockk(relaxed = true))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_RESPONSES,
            modelId = "gpt-4o",
            prompt = "Look at example.com",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
            images = sampleImage(),
            messagesJson = toolLoopMessagesJson(),
        )
        val input = payload.getJSONArray("input")
        val last = input.getJSONObject(input.length() - 1)
        assertEquals("user", last.getString("role"))
        val content = last.getJSONArray("content")
        assertEquals("input_image", content.getJSONObject(0).getString("type"))
        assertEquals("data:image/jpeg;base64,AQID", content.getJSONObject(0).getString("image_url"))
    }

    @Test
    fun anthropicPreservesToolResultBlockAndAppendsImageBlock() {
        val streamer = CloudStreamer(OkHttpClient(), mockk(relaxed = true))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.ANTHROPIC_MESSAGES,
            modelId = "claude-sonnet-4-5",
            prompt = "Look at example.com",
            systemPrompt = null,
            maxTokens = 1024,
            temperature = null,
            topP = null,
            topK = null,
            images = sampleImage(),
            messagesJson = toolLoopMessagesJson(),
        )
        val messages = payload.getJSONArray("messages")
        val last = messages.getJSONObject(messages.length() - 1)
        assertEquals("user", last.getString("role"))
        val content = last.getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("tool_result", content.getJSONObject(0).getString("type"))
        assertEquals("image", content.getJSONObject(1).getString("type"))
    }

    @Test
    fun geminiPreservesFunctionResponseAndAppendsInlineData() {
        val streamer = CloudStreamer(OkHttpClient(), mockk(relaxed = true))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.GEMINI,
            modelId = "gemini-2.5-flash",
            prompt = "Look at example.com",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
            images = sampleImage(),
            messagesJson = toolLoopMessagesJson(),
        )
        val contents = payload.getJSONArray("contents")
        val last = contents.getJSONObject(contents.length() - 1)
        assertEquals("user", last.getString("role"))
        val parts = last.getJSONArray("parts")
        assertEquals(2, parts.length())
        assertTrue(parts.getJSONObject(0).has("functionResponse"))
        assertTrue(parts.getJSONObject(1).has("inline_data"))
    }
}
