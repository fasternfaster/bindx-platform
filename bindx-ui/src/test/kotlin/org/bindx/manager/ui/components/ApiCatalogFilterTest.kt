package org.bindx.manager.ui.components

import org.bindx.manager.cloud.EndpointLiveness
import org.bindx.manager.cloud.ModalitySource
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.runtime.common.ui.ModalityFilter
import org.bindx.runtime.common.ui.ModalityListState
import org.bindx.runtime.common.ui.ModelFilterChip
import org.bindx.runtime.common.ui.ModelOriginCycle
import org.bindx.runtime.common.ui.ModelSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiCatalogFilterTest {
    private fun model(
        endpointId: String,
        modelId: String,
        displayName: String,
        modalities: Set<String> = setOf("TEXT_LLM"),
    ) = RegisteredApiModel(
        endpointId = endpointId,
        modelId = modelId,
        displayName = displayName,
        author = endpointId,
        supportedModalities = modalities,
        modalitySource = ModalitySource.API_SCHEMA,
        contextWindow = 8192,
        maxOutputTokens = null,
        supportsReasoning = false,
        supportsTopK = false,
    )

    private val live = EndpointLiveness(isAccessible = true)
    private val down = EndpointLiveness(isAccessible = false, error = "timeout")
    private val gpt = model("openai", "gpt-4o-mini", "GPT-4o mini")
    private val claude = model("anthropic", "claude-3", "Claude", setOf("TEXT_LLM", "VISION"))
    private val local = model("lan", "llama-3", "Llama 3")
    private val all = listOf(claude, gpt, local)

    private fun liveness(id: String): EndpointLiveness? = when (id) {
        "openai" -> live
        "anthropic" -> down
        else -> null
    }

    private fun names(models: List<RegisteredApiModel>) = models.map { it.displayName }

    @Test
    fun apiUpDropsDisconnectedAndUncheckedProviders() {
        assertFalse(apiEndpointIsLive(null))
        assertFalse(apiEndpointIsLive(down))
        assertFalse(apiEndpointIsLive(EndpointLiveness(isAccessible = true, error = "Connectivity check in progress")))
        assertTrue(apiEndpointIsLive(live))
        val state = ModalityListState(sort = ModelSort.NAME)
        assertEquals(
            listOf("Claude", "GPT-4o mini", "Llama 3"),
            names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })),
        )
        state.origin = ModelOriginCycle.LOCAL
        assertEquals(emptyList<String>(), names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })))
        state.origin = ModelOriginCycle.API
        assertEquals(
            listOf("Claude", "GPT-4o mini", "Llama 3"),
            names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })),
        )
        state.origin = ModelOriginCycle.API_UP
        assertEquals(listOf("GPT-4o mini"), names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })))
    }

    @Test
    fun nameAndModalityApplyWithTheOriginCycle() {
        val state = ModalityListState(sort = ModelSort.NAME)
        state.origin = ModelOriginCycle.API
        state.nameQuery = "gpt-4o"
        assertEquals(listOf("GPT-4o mini"), names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })))
        state.nameQuery = "claude"
        state.toggleChip(ModelFilterChip.fromModality(ModalityFilter.VISION))
        assertEquals(listOf("Claude"), names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })))
        state.origin = ModelOriginCycle.API_UP
        assertEquals(emptyList<String>(), names(filterApiCatalog(all, state, ::liveness, endpointNameOf = { it })))
        state.resetFilters()
        assertEquals("claude", state.nameQuery)
        assertEquals(ModelOriginCycle.API_UP, state.origin)
        assertFalse(state.hasNarrowingChip())
    }
}
