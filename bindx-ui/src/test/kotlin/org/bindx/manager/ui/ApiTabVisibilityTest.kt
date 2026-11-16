package org.bindx.manager.ui

import org.bindx.manager.cloud.ModalitySource
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.manager.ui.model.ManagerTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTabVisibilityTest {

    @Test
    fun testVisibleTabsWithoutApiModelsHidesApiTab() {
        val endpoints = emptyList<WebApiEndpoint>()
        val models = emptyList<RegisteredApiModel>()
        val hasApiModels = endpoints.isNotEmpty() || models.isNotEmpty()

        val visibleTabs = if (hasApiModels) {
            ManagerTab.entries
        } else {
            ManagerTab.entries.filter { it != ManagerTab.API }
        }

        assertEquals(4, visibleTabs.size)
        assertFalse(visibleTabs.contains(ManagerTab.API))
        assertEquals(listOf(ManagerTab.CATALOG, ManagerTab.TEST_WORKSPACE, ManagerTab.BENCHMARK, ManagerTab.SETTINGS), visibleTabs)
    }

    @Test
    fun testVisibleTabsWithApiModelsIncludesApiTabInPositionTwo() {
        val endpoints = listOf(
            WebApiEndpoint(
                id = "ep-1",
                name = "OpenAI",
                baseUrl = "https://api.openai.com",
                protocol = org.bindx.manager.cloud.ApiProtocol.OPENAI_CHAT,
            ),
        )
        val models = listOf(
            RegisteredApiModel(
                endpointId = "ep-1",
                modelId = "gpt-4o",
                displayName = "GPT-4o",
                author = "OpenAI",
                supportedModalities = setOf("TEXT", "VISION"),
                modalitySource = ModalitySource.KNOWN_REGISTRY,
                contextWindow = 128000,
                maxOutputTokens = 16384,
                supportsReasoning = false,
                supportsTopK = false,
                extraMetadata = mapOf("owned_by" to "openai", "pricing" to "$5 / $15 per 1M"),
            ),
        )
        val hasApiModels = endpoints.isNotEmpty() || models.isNotEmpty()

        val visibleTabs = if (hasApiModels) {
            ManagerTab.entries
        } else {
            ManagerTab.entries.filter { it != ManagerTab.API }
        }

        assertEquals(5, visibleTabs.size)
        assertTrue(visibleTabs.contains(ManagerTab.API))
        assertEquals(ManagerTab.CATALOG, visibleTabs[0])
        assertEquals(ManagerTab.API, visibleTabs[1])
        assertEquals(ManagerTab.TEST_WORKSPACE, visibleTabs[2])
        assertEquals(ManagerTab.BENCHMARK, visibleTabs[3])
        assertEquals(ManagerTab.SETTINGS, visibleTabs[4])
    }
}
