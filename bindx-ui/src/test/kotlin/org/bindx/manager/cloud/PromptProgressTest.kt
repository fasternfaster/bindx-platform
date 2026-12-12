package org.bindx.manager.cloud

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptProgressTest {
    private val streamer = CloudStreamer(OkHttpClient(), io.mockk.mockk(relaxed = true))

    @Test
    fun llamaServerOnTheLanAsksForPromptProgress() {
        assertTrue(wantsPromptProgress(ApiProtocol.OPENAI_CHAT, "http://192.168.1.29:8080", null))
        assertTrue(wantsPromptProgress(ApiProtocol.OPENAI_CHAT, "http://100.78.38.52:8080", null))
        assertTrue(wantsPromptProgress(ApiProtocol.OPENAI_CHAT, "https://api.openai.com", "template"))
        assertFalse(wantsPromptProgress(ApiProtocol.OPENAI_CHAT, "https://api.openai.com", null))
        assertFalse(wantsPromptProgress(ApiProtocol.GEMINI, "http://127.0.0.1:8080", "template"))
    }

    @Test
    fun openAiPayloadCarriesReturnProgressOnlyWhenAsked() {
        val asked = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "lfm",
            prompt = "Hi",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
            returnPromptProgress = true,
        )
        assertTrue(asked.getBoolean("return_progress"))
        val plain = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "lfm",
            prompt = "Hi",
            systemPrompt = null,
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
        )
        assertFalse(plain.has("return_progress"))
    }

    @Test
    fun aProgressEventIsAPromptReadAndNotText() {
        val delta = streamer.parseSseData(
            ApiProtocol.OPENAI_CHAT,
            """{"choices":[{"index":0,"delta":{"role":"assistant","content":null}}],"prompt_progress":{"total":480,"cache":100,"processed":120,"time_ms":40}}""",
        )
        assertEquals("", delta.text)
        assertEquals(CloudStreamer.PromptRead(120, 480, 40L), delta.promptRead)
        val done = streamer.parseSseData(ApiProtocol.OPENAI_CHAT, """{"choices":[{"delta":{"content":"Hi"}}]}""")
        assertNull(done.promptRead)
        assertEquals("Hi", done.text)
    }
}
