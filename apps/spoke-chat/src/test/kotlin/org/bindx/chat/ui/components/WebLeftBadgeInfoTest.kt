package org.bindx.chat.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLeftBadgeInfoTest {

    @Test
    fun localTurnWithToolLabelsListsToolsAndOmitsCloudNote() {
        val text = webLeftBadgeInfoText(
            isCloudTurn = false,
            webToolLabels = listOf("Web search", "Open page"),
        )

        assertTrue(text.contains("Web search, Open page"))
        assertFalse(text.contains("☁️"))
        assertFalse(text.contains("Web API"))
    }

    @Test
    fun cloudTurnWithToolLabelsIncludesCloudIconDistinction() {
        val text = webLeftBadgeInfoText(
            isCloudTurn = true,
            webToolLabels = listOf("Web search"),
        )

        assertTrue(text.contains("Web search"))
        assertTrue(text.contains("☁️"))
        assertTrue(text.contains("Web API"))
    }

    @Test
    fun emptyToolLabelsFallsBackToGenericNetworkToolWording() {
        val text = webLeftBadgeInfoText(
            isCloudTurn = false,
            webToolLabels = emptyList(),
        )

        assertTrue(text.contains("web or remote MCP tool"))
        assertFalse(text.contains("☁️"))
    }
}
