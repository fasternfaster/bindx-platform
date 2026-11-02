package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityFilterRequiredTest {
    private data class M(val name: String, val primary: String, val csv: String)

    private val omni = M("LFM3 Omni", "TEXT_LLM", "TEXT_LLM,VISION,VIDEO,STT,TTS")
    private val audio = M("LFM3 Audio", "TEXT_LLM", "TEXT_LLM,STT,TTS")
    private val piper = M("Piper Amy", "TTS", "")
    private val platform = M("Android Platform TextToSpeech", "TTS", "")
    private val all = listOf(piper, omni, audio, platform)
    private fun keys(m: M) = ModelListKeys(ModalityTags.of(m.primary, m.csv), m.name)

    @Test
    fun lockedBarHasNoAllAndAlwaysShowsRequiredChips() {
        val available = availableModalityFilters(all.map { keys(it).tags })
        val chips = lockedBarChips(available, setOf(ModalityFilter.TTS))
        assertFalse(ModalityFilter.ALL in chips)
        assertTrue(ModalityFilter.TTS in chips && ModalityFilter.VISION in chips)
        // A required chip shows even when no model has it.
        assertTrue(ModalityFilter.EMBEDDINGS in lockedBarChips(available, setOf(ModalityFilter.EMBEDDINGS)))
    }

    @Test
    fun requiredChipCannotBeToggledOffAndExtrasAreAnded() {
        val state = ModalityListState(ModalityFilter.ALL, ModelSort.NAME)
        val required = setOf(ModalityFilter.TTS)
        val available = availableModalityFilters(all.map { keys(it).tags })
        state.toggleExtra(ModalityFilter.TTS, required)
        state.toggleExtra(ModalityFilter.ALL, required)
        assertEquals(emptySet<ModalityFilter>(), state.extraIn(available, required))
        state.toggleExtra(ModalityFilter.VISION, required)
        assertEquals(setOf(ModalityFilter.VISION), state.extraIn(available, required))
        assertEquals(listOf(omni), filterAndSortModels(all, required + state.extraIn(available, required), ModelSort.NAME, ::keys))
        state.toggleExtra(ModalityFilter.VISION, required)
        assertEquals(listOf(platform, audio, omni, piper), filterAndSortModels(all, required, ModelSort.NAME, ::keys))
        // Extras no longer offered by the list are ignored.
        state.toggleExtra(ModalityFilter.EMBEDDINGS, required)
        assertEquals(emptySet<ModalityFilter>(), state.extraIn(available, required))
    }

    @Test
    fun emptyFilterSetKeepsEveryModel() {
        assertEquals(4, filterAndSortModels(all, emptySet(), ModelSort.NAME, ::keys).size)
    }
}
