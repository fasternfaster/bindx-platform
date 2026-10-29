package org.bindx.chat.ui.components

import org.bindx.runtime.common.ui.ModalityFilter
import org.bindx.runtime.common.ui.ModelSort
import org.junit.Assert.assertEquals
import org.junit.Test

class PickListFilterTest {
    private fun opt(name: String, modality: String, csv: String = "", size: Long = 0) =
        ModelOption(id = name, name = name, tier = "T1", sizeText = "", modality = modality, modalitiesCsv = csv, sizeBytes = size)

    private val omni = opt("Omni", "TEXT_LLM", "TEXT_LLM,VISION,STT,TTS", 1000)
    private val voice = opt("Voice", "TTS", size = 60)
    private val text = opt("Text", "TEXT_LLM", size = 500)
    private val all = listOf(text, voice, omni)

    @Test
    fun multimodalMatchesEachOfItsModalities() {
        assertEquals(listOf(omni, voice), filterPickList(all, ModalityFilter.TTS, ModelSort.MODALITY))
        assertEquals(listOf(omni), filterPickList(all, ModalityFilter.VISION, ModelSort.NAME))
        assertEquals(listOf(omni), filterPickList(all, ModalityFilter.MULTIMODAL, ModelSort.NAME))
    }

    @Test
    fun sortsLikeTheHub() {
        assertEquals(listOf(omni, text, voice), filterPickList(all, ModalityFilter.ALL, ModelSort.MODALITY))
        assertEquals(listOf(voice, text, omni), filterPickList(all, ModalityFilter.ALL, ModelSort.SIZE))
    }
}
