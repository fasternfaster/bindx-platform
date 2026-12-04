package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginCycleTest {
    private fun row(name: String, web: Boolean, connected: Boolean) = ModelListKeys(
        tags = listOf("TEXT_LLM"),
        name = name,
        isWebApi = web,
        webApiConnected = connected,
    )

    @Test
    fun nextStateCyclesAllLocalApiApiUp() {
        var cycle = ModelOriginCycle.ALL
        assertEquals("Local/API", cycle.label)
        cycle = cycle.next()
        assertEquals(ModelOriginCycle.LOCAL, cycle)
        assertEquals("Local", cycle.label)
        cycle = cycle.next()
        assertEquals(ModelOriginCycle.API, cycle)
        assertEquals("API", cycle.label)
        cycle = cycle.next()
        assertEquals(ModelOriginCycle.API_UP, cycle)
        assertEquals("API up", cycle.label)
        cycle = cycle.next()
        assertEquals(ModelOriginCycle.ALL, cycle)
        assertEquals("Local/API", cycle.label)
    }

    @Test
    fun eachStepKeepsOnlyItsRows() {
        val checking = webApiLivenessSucceeded(isAvailable = true, error = "Connectivity check in progress")
        assertFalse(checking)
        assertFalse(webApiLivenessSucceeded(isAvailable = false, error = null))
        assertFalse(webApiLivenessSucceeded(isAvailable = true, error = "timeout"))
        assertFalse(webApiLivenessSucceeded(isAvailable = false, error = "Connectivity check"))
        assertTrue(webApiLivenessSucceeded(isAvailable = true, error = null))
        assertTrue(webApiLivenessSucceeded(isAvailable = true, error = "  "))

        val rows = listOf(
            row("Local", web = false, connected = false),
            row("Up", web = true, connected = true),
            row("Down", web = true, connected = false),
            row("Checking", web = true, connected = checking),
        )
        val state = ModalityListState(sort = ModelSort.NAME)
        fun shown(): List<String> {
            val filtered = filterAndSortModels(items = rows, state = state, keys = { row -> row })
            return filtered.map { it.name }
        }

        assertEquals(listOf("Checking", "Down", "Local", "Up"), shown())
        state.cycleOrigin()
        assertEquals(listOf("Local"), shown())
        state.cycleOrigin()
        assertEquals(listOf("Checking", "Down", "Up"), shown())
        state.cycleOrigin()
        assertEquals(listOf("Up"), shown())
        state.cycleOrigin()
        assertEquals(listOf("Checking", "Down", "Local", "Up"), shown())
    }

    @Test
    fun buttonIsHiddenUntilTheListHasAWebApiRow() {
        assertFalse(showsOriginCycleButton(emptyList()))
        assertFalse(showsOriginCycleButton(listOf(false, false)))
        assertTrue(showsOriginCycleButton(listOf(false, true)))
        assertTrue(showsOriginCycleButton(listOf(true)))
    }

    @Test
    fun buttonStaysVisibleWhenOriginNarrowedWithoutWebApiRows() {
        assertTrue(showsOriginCycleButton(listOf(false, false), originNarrowed = true))
        assertTrue(showsOriginCycleButton(emptyList(), originNarrowed = true))

        val localOnlyFlags = listOf(false, false)
        val state = ModalityListState(origin = ModelOriginCycle.API)
        assertTrue(showsOriginCycleButton(localOnlyFlags, state.isOriginNarrowed()))

        state.cycleOrigin()
        assertEquals(ModelOriginCycle.API_UP, state.origin)
        assertTrue(showsOriginCycleButton(localOnlyFlags, state.isOriginNarrowed()))

        state.cycleOrigin()
        assertEquals(ModelOriginCycle.ALL, state.origin)
        assertFalse(showsOriginCycleButton(localOnlyFlags, state.isOriginNarrowed()))
    }

    @Test
    fun resetClearsChipsAndLeavesCycleAndName() {
        val state = ModalityListState()
        state.nameQuery = "qwen"
        state.toggleChip(ModelFilterChip.fromModality(ModalityFilter.TEXT))
        state.cycleOrigin()
        state.cycleOrigin()
        assertEquals(ModelOriginCycle.API, state.origin)
        assertTrue(state.hasNarrowingChip())
        state.resetFilters()
        assertEquals("qwen", state.nameQuery)
        assertEquals(ModelOriginCycle.API, state.origin)
        assertFalse(state.hasNarrowingChip())
    }

    @Test
    fun originNotAllWritesShownOfPreOriginTotal() {
        val rows = listOf(
            row("Local A", web = false, connected = false),
            row("Local B", web = false, connected = false),
            row("Up", web = true, connected = true),
            row("Down", web = true, connected = false),
        )
        val state = ModalityListState(sort = ModelSort.NAME)
        state.origin = ModelOriginCycle.LOCAL
        val shown = filterAndSortModels(items = rows, state = state, keys = { row -> row })
        val total = rows.size
        assertEquals(2, shown.size)
        assertEquals(4, total)
        assertTrue(state.isOriginNarrowed())
        assertEquals(
            "Text engine(2 of 4)",
            formatModelListCount("Text engine", total, shown.size, originNarrowed = state.isOriginNarrowed()),
        )
        assertEquals(
            "2 of 4",
            formatFilterButtonSummary(total, shown.size, originNarrowed = state.isOriginNarrowed()),
        )
        assertEquals("API Models(1 of 3)", formatModelListCount("API Models", 3, 1, originNarrowed = true))
        assertEquals("1 of 3", formatFilterButtonSummary(3, 1, originNarrowed = true))
    }

    @Test
    fun apiOnlyCyclesBetweenApiAndApiUp() {
        val state = ModalityListState(sort = ModelSort.NAME, apiOnly = true)
        assertEquals(ModelOriginCycle.API, state.origin)
        assertFalse(state.isOriginNarrowed())

        val rows = listOf(
            row("Up", web = true, connected = true),
            row("Down", web = true, connected = false),
        )
        assertEquals(listOf("Down", "Up"), filterAndSortModels(items = rows, state = state, keys = { it }).map { it.name })

        state.cycleOrigin()
        assertEquals(ModelOriginCycle.API_UP, state.origin)
        assertTrue(state.isOriginNarrowed())
        assertEquals(listOf("Up"), filterAndSortModels(items = rows, state = state, keys = { it }).map { it.name })

        state.cycleOrigin()
        assertEquals(ModelOriginCycle.API, state.origin)
        assertFalse(state.isOriginNarrowed())
    }

    @Test
    fun originCyclePrefsNormalizeAndSeparateKeys() {
        assertFalse(ModelOriginCyclePrefs.keyFor(false) == ModelOriginCyclePrefs.keyFor(true))

        assertEquals(ModelOriginCycle.ALL, ModelOriginCyclePrefs.normalize(null, apiOnly = false))
        assertEquals(ModelOriginCycle.ALL, ModelOriginCyclePrefs.normalize("INVALID", apiOnly = false))
        assertEquals(ModelOriginCycle.LOCAL, ModelOriginCyclePrefs.normalize("LOCAL", apiOnly = false))
        assertEquals(ModelOriginCycle.API, ModelOriginCyclePrefs.normalize("API", apiOnly = false))
        assertEquals(ModelOriginCycle.API_UP, ModelOriginCyclePrefs.normalize("API_UP", apiOnly = false))

        assertEquals(ModelOriginCycle.API, ModelOriginCyclePrefs.normalize(null, apiOnly = true))
        assertEquals(ModelOriginCycle.API, ModelOriginCyclePrefs.normalize("LOCAL", apiOnly = true))
        assertEquals(ModelOriginCycle.API, ModelOriginCyclePrefs.normalize("ALL", apiOnly = true))
        assertEquals(ModelOriginCycle.API_UP, ModelOriginCyclePrefs.normalize("API_UP", apiOnly = true))
    }
}
