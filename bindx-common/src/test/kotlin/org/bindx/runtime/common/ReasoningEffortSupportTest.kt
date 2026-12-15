package org.bindx.runtime.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReasoningEffortSupportTest {

    @Test
    fun parsesExactLlamaServerChatTemplateError() {
        val error =
            """BindX error [400]: HTTP 400: reasoning_effort "medium" is not supported by the chat template, supported levels: low, high, xhigh"""
        assertEquals(
            listOf("low", "high", "xhigh"),
            ReasoningEffortSupport.parseSupportedLevelsFromError(error),
        )
    }

    @Test
    fun parsesVariationsWithNoneMediumAndAllowedValues() {
        val error =
            """HTTP 400: Invalid parameter reasoning.effort: allowed values: "none", "low", "medium", or "high"."""
        assertEquals(
            listOf("off", "low", "med", "high"),
            ReasoningEffortSupport.parseSupportedLevelsFromError(error),
        )
    }

    @Test
    fun ignoresUnrelated400Errors() {
        assertNull(
            ReasoningEffortSupport.parseSupportedLevelsFromError(
                "HTTP 400: temperature must be between 0.0 and 2.0, allowed values: 0.0, 1.0",
            ),
        )
        assertNull(ReasoningEffortSupport.parseSupportedLevelsFromError(null))
        assertNull(ReasoningEffortSupport.parseSupportedLevelsFromError(""))
    }

    @Test
    fun csvRoundTripAndCoerceTier() {
        val encoded = ReasoningEffortSupport.encodeCsv(listOf("low", "high", "xhigh", "low"))
        assertEquals("low,high,xhigh", encoded)
        val parsed = ReasoningEffortSupport.parseCsv(encoded)
        assertEquals(listOf("low", "high", "xhigh"), parsed)

        assertEquals("low", ReasoningEffortSupport.coerceTier("med", parsed))
        assertEquals("low", ReasoningEffortSupport.coerceTier("off", parsed))
        assertEquals("low", ReasoningEffortSupport.coerceTier(null, parsed))
        assertEquals("high", ReasoningEffortSupport.coerceTier("high", parsed))
        assertEquals("med", ReasoningEffortSupport.coerceTier("med", emptyList()))
    }
}
