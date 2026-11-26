package org.bindx.manager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiProviderUrlTest {

    @Test
    fun metadataProviderOrModelUrlTakesPriorityOverBaseUrl() {
        assertEquals(
            "https://example.com/provider",
            resolveProviderWebUrl(
                extraMetadata = mapOf("provider_url" to " https://example.com/provider "),
                baseUrl = "https://generativelanguage.googleapis.com",
                modelId = "gemini-2.5-flash",
            ),
        )
        assertEquals(
            "https://example.com/model",
            resolveProviderWebUrl(
                extraMetadata = mapOf("model_url" to "https://example.com/model"),
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4o",
            ),
        )
    }

    @Test
    fun knownApiHostsMapToDocsOrModelPages() {
        assertEquals(
            "https://ai.google.dev/gemini-api/docs/models",
            resolveProviderWebUrl(emptyMap(), "https://generativelanguage.googleapis.com", "gemini-2.5-flash"),
        )
        assertEquals(
            "https://platform.openai.com/docs/models",
            resolveProviderWebUrl(emptyMap(), "https://api.openai.com/v1", "gpt-4o"),
        )
        assertEquals(
            "https://docs.anthropic.com/en/docs/about-claude/models/overview",
            resolveProviderWebUrl(emptyMap(), "https://api.anthropic.com", "claude-3-5-sonnet"),
        )
        assertEquals(
            "https://openrouter.ai/google/gemini-2.5-pro",
            resolveProviderWebUrl(emptyMap(), "https://openrouter.ai/api/v1", "google/gemini-2.5-pro"),
        )
        assertEquals(
            "https://openrouter.ai/models",
            resolveProviderWebUrl(emptyMap(), "https://openrouter.ai/api/v1", ""),
        )
        assertEquals(
            "https://console.groq.com/docs/models",
            resolveProviderWebUrl(emptyMap(), "https://api.groq.com/openai/v1"),
        )
        assertEquals(
            "https://docs.mistral.ai/getting-started/models/",
            resolveProviderWebUrl(emptyMap(), "https://api.mistral.ai/v1"),
        )
        assertEquals(
            "https://api-docs.deepseek.com/",
            resolveProviderWebUrl(emptyMap(), "https://api.deepseek.com"),
        )
        assertEquals(
            "https://docs.x.ai/docs/models",
            resolveProviderWebUrl(emptyMap(), "https://api.x.ai/v1"),
        )
    }

    @Test
    fun unknownHeadlessApiAndLanHostsReturnNull() {
        assertNull(resolveProviderWebUrl(emptyMap(), "https://api.custom-llm.example/v1"))
        assertNull(resolveProviderWebUrl(emptyMap(), "https://us-central1-aiplatform.googleapis.com"))
        assertNull(resolveProviderWebUrl(emptyMap(), "http://127.0.0.1:8000/v1"))
        assertNull(resolveProviderWebUrl(emptyMap(), "http://192.168.1.50:11434"))
        assertNull(resolveProviderWebUrl(emptyMap(), "http://mybox.local:8080"))
        assertNull(resolveProviderWebUrl(emptyMap(), null))
    }

    @Test
    fun nonApiCommercialHostStripsPath() {
        assertEquals(
            "https://ollama.com",
            resolveProviderWebUrl(emptyMap(), "https://ollama.com/v1"),
        )
    }
}
