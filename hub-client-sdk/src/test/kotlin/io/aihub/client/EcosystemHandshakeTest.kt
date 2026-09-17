package io.aihub.client

import android.content.Context
import android.content.Intent
import com.aihub.core.IHubAiService
import com.aihub.core.Modality
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EcosystemHandshakeTest {

    private val mockContext = mockk<Context>(relaxed = true)
    private val mockService = mockk<IHubAiService>(relaxed = true)

    private fun createClient(): HubClient {
        val clientConstructor = HubClient::class.java.getDeclaredConstructor(Context::class.java, IHubAiService::class.java)
        clientConstructor.isAccessible = true
        return clientConstructor.newInstance(mockContext, mockService)
    }

    @Test
    fun `hasCapability returns false when no models installed in AI Hub`() {
        every { mockService.hasCapability(Modality.TEXT_LLM, any()) } returns false

        val client = createClient()
        val result = client.hasCapability(Modality.TEXT_LLM)

        assertFalse("Expected capability to be false when 0 models are installed", result)
    }

    @Test
    fun `hasCapability returns true when model is installed and resident in AI Hub`() {
        every { mockService.hasCapability(Modality.TEXT_LLM, any()) } returns true

        val client = createClient()
        val result = client.hasCapability(Modality.TEXT_LLM)

        assertTrue("Expected capability to be true when model exists", result)
    }

    @Test
    fun `getAvailableModelsJson returns json array from service`() {
        val jsonPayload = """[{"id":"smollm2-360m-instruct","tier":"NANO"}]"""
        every { mockService.getAvailableModelsJson(Modality.TEXT_LLM) } returns jsonPayload

        val client = createClient()
        val result = client.getAvailableModelsJson(Modality.TEXT_LLM)

        assertEquals(jsonPayload, result)
    }

    @Test
    fun `AiRecipe default values match expected starter model and modality`() {
        val recipe = AiRecipe(
            callingAppName = "Spoke Chat",
            purpose = "Private on-device chat & summarization"
        )

        assertEquals(Modality.TEXT_LLM, recipe.requiredModality)
        assertEquals("smollm2-360m-instruct", recipe.suggestedModelId)
        assertEquals("Spoke Chat", recipe.callingAppName)
        assertEquals("Private on-device chat & summarization", recipe.purpose)
    }
}
