package org.bindx.manager.cloud

import kotlinx.coroutines.runBlocking
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiModelMetadataParserTest {

    @Test
    fun testOpenAiChatCompletionsEnvelope() = runBlocking {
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
                        "id": "my-custom-private-model-xyz",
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
        assertTrue(gpt4o.supportedModalities.contains(Modality.TEXT_LLM))
        assertTrue(gpt4o.supportedModalities.contains("VISION"))
        assertEquals(128_000, gpt4o.contextWindow)
        assertEquals("system", gpt4o.extraMetadata["owned_by"])

        val custom = models.find { it.id == "my-custom-private-model-xyz" }!!
        assertEquals(setOf(Modality.TEXT_LLM), custom.supportedModalities)
        assertEquals(ModalitySource.DEFAULT_TEXT, custom.modalitySource)
        assertEquals(8_192, custom.contextWindow)
    }

    @Test
    fun testGeminiEnvelope() = runBlocking {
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

        val gemini = models.find { it.id == "gemini-2.5-flash" }!!
        assertEquals("gemini-2.5-flash", gemini.id)
        assertEquals("Gemini 2.5 Flash", gemini.displayName)
        assertTrue(gemini.supportedModalities.contains("VISION"))
        assertEquals(1048576, gemini.contextWindow)
        assertEquals(8192, gemini.maxOutputTokens)
        assertEquals("Fast and versatile multimodal model.", gemini.extraMetadata["description"])
    }

    @Test
    fun testOpenRouterTier1SchemaAndPricing() = runBlocking {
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
        assertTrue(claude.supportedModalities.contains("VISION"))
        assertEquals(true, claude.supportsReasoning)
        assertEquals(200_000, claude.contextWindow)
        assertEquals("\$0.000003 / \$0.000015 per 1M", claude.extraMetadata["pricing"])
        assertTrue(claude.extraMetadata["audio_stream"] == null)
    }

    @Test
    fun audioStreamIsTheArchitectureBit() = runBlocking {
        val json = """
            {
                "data": [
                    {"id": "live", "architecture": {"input_modalities": ["text", "audio"], "audio_stream": true}},
                    {"id": "clip", "architecture": {"input_modalities": ["text", "audio"], "audio_stream": false}},
                    {"id": "text", "architecture": {"input_modalities": ["text"]}}
                ]
            }
        """.trimIndent()
        val models = ApiModelMetadataParser.parseModelsResponse(json, "llama", ApiProtocol.OPENAI_CHAT)
        assertEquals("true", models.first { it.id == "live" }.extraMetadata["audio_stream"])
        assertTrue(models.first { it.id == "clip" }.extraMetadata["audio_stream"] == null)
        assertTrue(models.first { it.id == "text" }.extraMetadata["audio_stream"] == null)
    }

    @Test
    fun reasoningIsTriStateFromAuthoritativeMetadataWithoutNameHeuristic() = runBlocking {
        val openRouterJson = """
            {
                "data": [
                    {"id": "non-reasoning", "supported_parameters": ["max_tokens", "temperature"]},
                    {"id": "o3-mini"}
                ]
            }
        """.trimIndent()
        val openAiModels = ApiModelMetadataParser.parseModelsResponse(openRouterJson, "ep", ApiProtocol.OPENAI_CHAT)
        assertEquals(false, openAiModels.first { it.id == "non-reasoning" }.supportsReasoning)
        assertNull(openAiModels.first { it.id == "o3-mini" }.supportsReasoning)

        val geminiJson = """
            {
                "models": [
                    {"name": "models/gemini-2.5-flash", "thinking": true},
                    {"name": "models/gemini-2.0-flash", "thinking": false}
                ]
            }
        """.trimIndent()
        val geminiModels = ApiModelMetadataParser.parseModelsResponse(geminiJson, "Google", ApiProtocol.GEMINI)
        assertEquals(true, geminiModels.first { it.id == "gemini-2.5-flash" }.supportsReasoning)
        assertEquals(false, geminiModels.first { it.id == "gemini-2.0-flash" }.supportsReasoning)
    }

    @Test
    fun testDynamicSearchQueryExtractionWithoutHardcodedNames() {
        val bonsaiQueries = HuggingFaceModalityResolver.extractSearchQueries("Ternary-Bonsai-2-2B-Q2_0.gguf")
        assertTrue(bonsaiQueries.contains("Ternary-Bonsai-2-2B"))

        val alpieQueries = HuggingFaceModalityResolver.extractSearchQueries("alpie_seed-grpo-Q2_K.gguf")
        assertTrue(alpieQueries.contains("alpie_seed") || alpieQueries.contains("alpie seed"))
        assertTrue(alpieQueries.contains("alpie_seed-grpo"))

        val ptqQueries = HuggingFaceModalityResolver.extractSearchQueries("Ternary-Bonsai-2-9B-PTQ1_0")
        assertTrue(ptqQueries.contains("Ternary-Bonsai-2-9B"))
    }

    @Test
    fun testGemmaAndAlpieResolution() = runBlocking {
        val json = """
            {
                "data": [
                    { "id": "Gemma-4-E2B-it-GGUF" },
                    { "id": "Alpie_Seed" }
                ]
            }
        """.trimIndent()
        val models = ApiModelMetadataParser.parseModelsResponse(json, "unsloth", ApiProtocol.OPENAI_CHAT)
        assertEquals(2, models.size)

        val gemma = models.find { it.id == "Gemma-4-E2B-it-GGUF" }!!
        assertTrue(gemma.supportedModalities.contains(Modality.TEXT_LLM))
        // Gemma 4 Omni model must have vision and audio/stt capability (marked unconfirmed '?' awaiting probe)
        assertTrue(
            gemma.supportedModalities.contains("VISION?") || gemma.supportedModalities.contains("VISION"),
        )
        assertTrue(
            gemma.supportedModalities.contains("STT?") || gemma.supportedModalities.contains("STT"),
        )
        // Must NEVER be falsely classified as Image Generation (diffusion)
        assertFalse(gemma.supportedModalities.contains("IMAGE_GEN"))
        assertFalse(gemma.supportedModalities.contains("TEXT_TO_IMAGE"))

        val alpie = models.find { it.id == "Alpie_Seed" }!!
        assertTrue(alpie.supportedModalities.contains(Modality.TEXT_LLM))
        // Alpie Seed from Unsloth is a text model without loaded mmproj; must not have confirmed VISION
        assertFalse(alpie.supportedModalities.contains("VISION"))
        assertFalse(alpie.supportedModalities.contains("IMAGE_GEN"))
        assertFalse(alpie.supportedModalities.contains("TEXT_TO_IMAGE"))
    }

    @Test
    fun testLfmAudioAndOmniResolution() = runBlocking {
        val json = """
            {
                "data": [
                    { "id": "LFM3-Audio" },
                    { "id": "LFM3-Omni" }
                ]
            }
        """.trimIndent()
        val models = ApiModelMetadataParser.parseModelsResponse(json, "Liquid", ApiProtocol.OPENAI_CHAT)
        val audio = models.find { it.id == "LFM3-Audio" }!!
        val omni = models.find { it.id == "LFM3-Omni" }!!
        assertTrue(audio.supportedModalities.contains(Modality.TEXT_LLM))
        assertTrue(audio.supportedModalities.contains("STT?"))
        assertTrue(audio.supportedModalities.contains("TTS?"))
        assertFalse(audio.supportedModalities.contains("VISION"))
        assertTrue(omni.supportedModalities.contains(Modality.TEXT_LLM))
        assertTrue(omni.supportedModalities.contains("VISION?"))
        assertTrue(omni.supportedModalities.contains("STT?"))
        assertTrue(omni.supportedModalities.contains("TTS?"))
    }

    @Test
    fun llamaServerRouterContextPrefersRuntimeAndConfiguredCtxSizeOverTrainedContextLength() = runBlocking {
        val json = """
            {
                "data": [
                    {
                        "id": "Qwen4-loaded",
                        "context_length": 1048576,
                        "status": {
                            "value": "loaded",
                            "args": ["llama-server.exe", "--ctx-size", "65536"]
                        },
                        "meta": {
                            "n_ctx": 65536,
                            "n_ctx_train": 1048576
                        }
                    },
                    {
                        "id": "Qwen4-unloaded-args",
                        "context_length": 1048576,
                        "status": {
                            "value": "unloaded",
                            "args": ["llama-server.exe", "--ctx-size", "65536"]
                        }
                    },
                    {
                        "id": "Qwen4-unloaded-preset",
                        "context_length": 1048576,
                        "status": {
                            "value": "unloaded",
                            "args": ["llama-server.exe"],
                            "preset": "[Qwen4]\nctx-size = 65536\nparallel = 1\n"
                        }
                    },
                    {
                        "id": "qwen2.5-fallback",
                        "context_length": 32768,
                        "status": {
                            "value": "unloaded",
                            "args": ["llama-server.exe"]
                        }
                    }
                ]
            }
        """.trimIndent()

        val models = ApiModelMetadataParser.parseModelsResponse(json, "llama", ApiProtocol.OPENAI_CHAT)
        assertEquals(65536, models.first { it.id == "Qwen4-loaded" }.contextWindow)
        assertEquals(65536, models.first { it.id == "Qwen4-unloaded-args" }.contextWindow)
        assertEquals(65536, models.first { it.id == "Qwen4-unloaded-preset" }.contextWindow)
        assertEquals(32768, models.first { it.id == "qwen2.5-fallback" }.contextWindow)
    }

    @Test
    fun testMossImageClassifiedAsTextToImage() = runBlocking {
        val json = """
            {
                "object": "list",
                "data": [
                    {
                        "id": "MOSS-Image-SFT",
                        "object": "model",
                        "owned_by": "local"
                    }
                ]
            }
        """.trimIndent()

        val models = ApiModelMetadataParser.parseModelsResponse(json, "llama-swap", ApiProtocol.OPENAI_CHAT)
        assertEquals(1, models.size)
        assertEquals(setOf(Modality.TEXT_TO_IMAGE), models[0].supportedModalities)
        assertTrue(
            models[0].modalitySource == ModalitySource.HF_HUB ||
                models[0].modalitySource == ModalitySource.KNOWN_REGISTRY,
        )
    }
}
