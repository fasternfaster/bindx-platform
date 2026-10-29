package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityFilterTest {
    private data class M(val name: String, val primary: String, val csv: String, val size: Long)

    private val omni = M("LFM3 Omni", "TEXT_LLM", "TEXT_LLM,VISION,VIDEO,STT,TTS", 1048)
    private val audio = M("LFM3 Audio", "TEXT_LLM", "TEXT_LLM,STT,TTS", 1100)
    private val qwen = M("Qwen", "TEXT_LLM", "TEXT_LLM", 500)
    private val piper = M("Piper Amy", "TTS", "", 60)
    private val whisper = M("Whisper", "STT", "", 75)
    private val all = listOf(qwen, piper, omni, whisper, audio)
    private fun keys(m: M) = ModelListKeys(ModalityTags.of(m.primary, m.csv), m.name, m.size)

    @Test
    fun tagsAreCanonicalOrderedAndExpandMultimodal() {
        assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), ModalityTags.of("TEXT_LLM", "TTS,STT,VIDEO,VISION"))
        assertEquals(listOf("TEXT_LLM", "VISION"), ModalityTags.of("MULTIMODAL"))
        assertTrue(ModalityTags.isMultimodal("TEXT_LLM", "TEXT_LLM,STT,TTS"))
        assertFalse(ModalityTags.isMultimodal("TTS"))
    }

    @Test
    fun aMultimodalModelMatchesEachOfItsModalities() {
        assertEquals(setOf(omni, audio, piper), filterAndSortModels(all, ModalityFilter.TTS, ModelSort.NAME, ::keys).toSet())
        assertEquals(setOf(omni, audio), filterAndSortModels(all, ModalityFilter.MULTIMODAL, ModelSort.NAME, ::keys).toSet())
        assertEquals(listOf(omni), filterAndSortModels(all, ModalityFilter.VISION, ModelSort.NAME, ::keys))
    }

    @Test
    fun sorts() {
        assertEquals(listOf(audio, omni, qwen, whisper, piper), filterAndSortModels(all, ModalityFilter.ALL, ModelSort.MODALITY, ::keys))
        assertEquals(listOf(audio, omni, piper, qwen, whisper), filterAndSortModels(all, ModalityFilter.ALL, ModelSort.NAME, ::keys))
        assertEquals(listOf(piper, whisper, qwen, omni, audio), filterAndSortModels(all, ModalityFilter.ALL, ModelSort.SIZE, ::keys))
        assertEquals(ModelSort.NAME, ModelSort.MODALITY.next())
        assertEquals(ModelSort.MODALITY, ModelSort.SIZE.next())
    }

    @Test
    fun onlyFiltersWithModelsAreOffered() {
        assertEquals(
            listOf(ModalityFilter.ALL, ModalityFilter.MULTIMODAL, ModalityFilter.TEXT, ModalityFilter.VISION, ModalityFilter.VIDEO, ModalityFilter.STT, ModalityFilter.TTS),
            availableModalityFilters(all.map { keys(it).tags }),
        )
    }

    @Test
    fun sizeTextParses() {
        assertEquals(500L shl 20, sizeTextToBytes("500 MB"))
        assertEquals((1.5 * (1L shl 30)).toLong(), sizeTextToBytes("~1.5GB"))
        assertEquals(0L, sizeTextToBytes("unknown"))
    }

    @Test
    fun multimodalOutlineIsWhite() {
        assertEquals(MultimodalWhite, modalityOutlineColor("TEXT_LLM", "TEXT_LLM,STT,TTS"))
        assertEquals(MultimodalWhite, modalityOutlineColor("TEXT_LLM", "TEXT_LLM,VISION"))
    }
}
