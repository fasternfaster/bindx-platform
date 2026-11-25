package org.bindx.manager.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebApiEntitiesTest {

    @Test
    fun legacySupportsReasoningFalseMigratesToNullWhileTrueStaysTrue() {
        val legacyFalse = baseJson().put("supportsReasoning", false)
        assertNull(RegisteredApiModel.fromJson(legacyFalse).supportsReasoning)

        val legacyTrue = baseJson().put("supportsReasoning", true)
        assertEquals(true, RegisteredApiModel.fromJson(legacyTrue).supportsReasoning)

        val legacyMissing = baseJson()
        assertNull(RegisteredApiModel.fromJson(legacyMissing).supportsReasoning)
    }

    @Test
    fun triStateRoundTripPreservesTrueFalseAndNull() {
        for (value in listOf(true, false, null)) {
            val model = RegisteredApiModel(
                endpointId = "ep-1",
                modelId = "LFM3-VL-2B-Q8_0",
                displayName = "LFM3-VL-2B-Q8_0",
                author = "llama native",
                supportedModalities = setOf("TEXT_LLM", "VISION"),
                modalitySource = ModalitySource.DEFAULT_TEXT,
                contextWindow = 128000,
                maxOutputTokens = null,
                supportsReasoning = value,
                supportsTopK = false,
            )
            val roundTripped = RegisteredApiModel.fromJson(model.toJson())
            assertEquals(value, roundTripped.supportsReasoning)
        }
    }

    private fun baseJson(): JSONObject = JSONObject().apply {
        put("endpointId", "ep-1")
        put("modelId", "LFM3-VL-2B-Q8_0")
        put("displayName", "LFM3-VL-2B-Q8_0")
        put("author", "llama native")
    }
}
