package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkingOptionsDialogTest {

    @Test
    fun thinkingOptionsForModelFiltersToServerSupportedLevels() {
        val options = thinkingOptionsForModel(
            supportsXHigh = false,
            supportedReasoningEfforts = listOf("low", "high", "xhigh"),
        )
        assertEquals(
            listOf(null, "low", "high", "xhigh"),
            options.map { it.id },
        )
        assertEquals(
            listOf("Default (Hub)", "Low", "High", "XHigh"),
            options.map { it.label },
        )
    }
}
