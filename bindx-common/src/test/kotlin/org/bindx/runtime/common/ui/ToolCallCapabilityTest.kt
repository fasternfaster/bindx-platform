package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallCapabilityTest {
    @Test
    fun ggufLitertlmWebAndOtherFormats() {
        assertEquals(ToolCallFact.ABLE, fact("GGUF", "a.gguf", gguf = true))
        assertEquals(ToolCallFact.UNABLE, fact("GGUF", "a.gguf", gguf = false))
        assertEquals(ToolCallFact.UNKNOWN, fact("GGUF", "a.gguf", gguf = null))
        assertEquals(ToolCallFact.ABLE, fact("LiteRT", "gemma.litertlm", gguf = null))
        assertEquals(ToolCallFact.ABLE, fact("", "gemma.litertlm", gguf = null))
        assertEquals(ToolCallFact.ABLE, fact("LiteRT", "", gguf = null))
        assertEquals(ToolCallFact.UNABLE, fact("LiteRT", "old.tflite", gguf = null))
        assertEquals(ToolCallFact.ABLE, web("OPENAI_CHAT"))
        assertEquals(ToolCallFact.ABLE, web("OpenAI Chat Completions"))
        assertEquals(ToolCallFact.ABLE, web("OPENAI_RESPONSES"))
        assertEquals(ToolCallFact.ABLE, web("OpenAI Responses"))
        assertEquals(ToolCallFact.ABLE, web("ANTHROPIC_MESSAGES"))
        assertEquals(ToolCallFact.ABLE, web("Anthropic Messages"))
        assertEquals(ToolCallFact.ABLE, web("GEMINI"))
        assertEquals(ToolCallFact.ABLE, web("Google Gemini"))
        assertEquals(ToolCallFact.ABLE, web("Gemini"))
        assertEquals(ToolCallFact.UNABLE, web("OTHER"))
        assertEquals(ToolCallFact.UNABLE, web("ANTHROPIC"))
        assertEquals(ToolCallFact.UNKNOWN, web(""))
        assertEquals(ToolCallFact.UNABLE, fact("ONNX", "m.onnx", gguf = null))
        assertEquals(ToolCallFact.UNABLE, fact("GGML", "w.bin", gguf = null))
        assertEquals(ToolCallFact.UNABLE, fact("Safetensors", "m.safetensors", gguf = null))
        assertEquals(ToolCallFact.UNABLE, fact("QNN", "c.bin", gguf = null))
        assertEquals(ToolCallFact.UNABLE, fact("PLATFORM", "", gguf = null))
        assertEquals(ToolCallFact.UNKNOWN, fact("", "", gguf = null))
    }

    @Test
    fun iconFilterAndParkingUseTheSameFact() {
        assertTrue(ToolCallCapability.showsIcon(ToolCallFact.ABLE))
        assertFalse(ToolCallCapability.showsIcon(ToolCallFact.UNABLE))
        assertFalse(ToolCallCapability.showsIcon(ToolCallFact.UNKNOWN))
        assertTrue(ToolCallCapability.matchesToolsFilter(true))
        assertFalse(ToolCallCapability.matchesToolsFilter(false))
        assertFalse(ToolCallCapability.matchesToolsFilter(null))
        assertTrue(ToolCallCapability.showParkingToolsIcon(true, working = true, toolCallInFlight = false))
        assertTrue(ToolCallCapability.showParkingToolsIcon(true, working = false, toolCallInFlight = true))
        assertFalse(ToolCallCapability.showParkingToolsIcon(true, working = false, toolCallInFlight = false))
        assertFalse(ToolCallCapability.showParkingToolsIcon(false, working = true, toolCallInFlight = true))
        assertFalse(ToolCallCapability.showParkingToolsIcon(null, working = true, toolCallInFlight = true))
    }

    @Test
    fun schemaGateHidesUnknownAndStripsKnownUnable() {
        val unable = ToolCallCapability.schemaGate(ToolCallFact.UNABLE, toolsOn = true, todayWouldSend = true, todaySendsWheneverToolsOn = true)
        assertFalse(unable.sendSchemas)
        assertEquals(ToolCallCapability.CANNOT_USE_TOOLS, unable.warning)
        val off = ToolCallCapability.schemaGate(ToolCallFact.UNABLE, toolsOn = false, todayWouldSend = true, todaySendsWheneverToolsOn = true)
        assertFalse(off.sendSchemas)
        assertNull(off.warning)
        val unknown = ToolCallCapability.schemaGate(ToolCallFact.UNKNOWN, toolsOn = true, todayWouldSend = true, todaySendsWheneverToolsOn = true)
        assertFalse(unknown.sendSchemas)
        assertNull(unknown.warning)
        val unknownLeavesToday = ToolCallCapability.schemaGate(ToolCallFact.UNKNOWN, toolsOn = true, todayWouldSend = false, todaySendsWheneverToolsOn = false)
        assertFalse(unknownLeavesToday.sendSchemas)
        assertNull(unknownLeavesToday.warning)
        val able = ToolCallCapability.schemaGate(ToolCallFact.ABLE, toolsOn = true, todayWouldSend = true, todaySendsWheneverToolsOn = true)
        assertTrue(able.sendSchemas)
        assertNull(able.warning)
        assertEquals(ToolCallCapability.CANNOT_USE_TOOLS, ToolCallCapability.warning(ToolCallFact.UNABLE, toolsOn = true))
        assertNull(ToolCallCapability.warning(ToolCallFact.UNABLE, toolsOn = false))
        assertNull(ToolCallCapability.warning(ToolCallFact.ABLE, toolsOn = true))
        assertNull(ToolCallCapability.warning(ToolCallFact.UNKNOWN, toolsOn = true))
    }

    @Test
    fun toolsFilterKeepsOnlyKnownAbleRows() {
        val able = keys(true)
        val unable = keys(false)
        val unknown = keys(null)
        val rows = listOf(able, unable, unknown)
        assertTrue(ModalityFilter.TOOLS in availableModalityFiltersOf(rows))
        assertFalse(ModalityFilter.TOOLS in availableModalityFiltersOf(listOf(unable, unknown)))
        assertFalse(ModalityFilter.TOOLS in availableModalityFilters(rows.map { it.tags }))
        assertEquals(listOf(able), filterAndSortModels(rows, ModalityFilter.TOOLS, ModelSort.NAME, { it }))
        val state = ModalityListState()
        state.toggleChip(ModelFilterChip.fromModality(ModalityFilter.TOOLS))
        assertEquals(
            listOf(able),
            filterAndSortModels(rows, state, { it }, availableModalityFiltersOf(rows)),
        )
    }

    private fun fact(format: String, path: String, gguf: Boolean?): ToolCallFact =
        ToolCallCapability.fact(format, path, webApi = false, protocol = "", ggufSupportsTools = gguf)

    private fun web(protocol: String): ToolCallFact =
        ToolCallCapability.fact("API", "", webApi = true, protocol = protocol, ggufSupportsTools = null)

    private fun keys(canCallTools: Boolean?) = ModelListKeys(
        tags = listOf("TEXT_LLM"),
        name = "m-$canCallTools",
        format = "GGUF",
        canCallTools = canCallTools,
    )
}
