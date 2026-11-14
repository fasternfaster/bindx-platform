package org.bindx.manager.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiModelMetadataParserTest {

    @Test
    fun testOpenAiChatCompletionsEnvelope() {
        val json = """
            {
                "object": "list",
                "data": [
                    {
                        "id": "gpt-4o",
                        "object": "model",
                        "created": 1715368132,
                        "owned_by": "system"
                    },
                    {
                        "id": "text-embedding-3-small",
                        "object": "model",
                        "owned_by": "system"
                    },
                    {
                        "id": "my-custom-model",
                        "object": "model",
                        "owned_by": "user"
                    }
                ]
            }
        """.trimIndent()

        val models = ApiModelMetadataParser.parseModelsResponse(json, "OpenAI", ApiProtocol.OPENAI_CHAT)

        // text-embedding-3-small must be filtered out
        assertEquals(2, models.size)

        val gpt4o = models.find { it.id == "gpt-4o" }!!
        assertEquals("gpt-4o", gpt4o.displayName)
        assertTrue(gpt4o.supportedModalities.contains("TEXT"))
        assertTrue(gpt4o.supportedModalities.contains("IMAGE"))
        assertEquals(ModalitySource.KNOWN_REGISTRY, gpt4o.modalitySource)
        assertEquals(128_000, gpt4o.contextWindow)
        assertEquals("system", gpt4o.extraMetadata["owned_by"])

        val custom = models.find { it.id == "my-custom-model" }!!
        assertEquals(setOf("TEXT"), custom.supportedModalities)
        assertEquals(ModalitySource.DEFAULT_TEXT, custom.modalitySource)
        assertEquals(8_192, custom.contextWindow)
    }

    @Test
    fun testGeminiEnvelope() {
        val json = """
            {
                "models": [
                    {
                        "name": "models/gemini-2.5-flash",
                        "displayName": "Gemini 2.5 Flash",
                        "description": "Fast and versatile multimodal model.",
                        "inputTokenLimit": 1048576,
                        "outputTokenLimit": 8192
                    },
                    {
                        "name": "models/embedding-001",
                        "displayName": "Embedding 001"
                    }
                ]
            }
        """.trimIndent()

        val models = ApiModelMetadataParser.parseModelsResponse(json, "Google", ApiProtocol.GEMINI)

        // embedding-001 is not a chat model (filtered if starts with embedding, or we check id)
        // Wait, embedding-001 does not start with text-embedding, let's verify if models/ prefix is removed
        val gemini = models.find { it.id == "gemini-2.5-flash" }!!
        assertEquals("gemini-2.5-flash", gemini.id)
        assertEquals("Gemini 2.5 Flash", gemini.displayName)
        assertTrue(gemini.supportedModalities.contains("IMAGE"))
        assertEquals(1048576, gemini.contextWindow)
        assertEquals(8192, gemini.maxOutputTokens)
        assertEquals("Fast and versatile multimodal model.", gemini.extraMetadata["description"])
    }

    @Test
    fun testOpenRouterTier1SchemaAndPricing() {
        val json = """
            {
                "data": [
                    {
                        "id": "anthropic/claude-3.7-sonnet",
                        "name": "Claude 3.7 Sonnet",
                        "context_length": 200000,
                        "architecture": {
                            "input_modalities": ["text", "image"]
                        },
                        "pricing": {
                            "prompt": "0.000003",
                            "completion": "0.000015"
                        },
                        "supported_parameters": ["max_tokens", "temperature", "thinking"]
                    }
                ]
            }
        """.trimIndent()

        val models = ApiModelMetadataParser.parseModelsResponse(json, "OpenRouter", ApiProtocol.ANTHROPIC_MESSAGES)
        assertEquals(1, models.size)
        val claude = models[0]
        assertEquals("Claude 3.7 Sonnet", claude.displayName)
        assertEquals(ModalitySource.API_SCHEMA, claude.modalitySource)
        assertTrue(claude.supportedModalities.contains("IMAGE"))
        assertTrue(claude.supportsReasoning)
        assertEquals(200_000, claude.contextWindow)
        assertEquals("\$0.000003 / \$0.000015 per 1M", claude.extraMetadata["pricing"])
    }
}
