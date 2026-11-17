package org.bindx.chat.ui.components

import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.runtime.common.ui.FilterCategory
import org.bindx.runtime.common.ui.ModalityFilter
import org.bindx.runtime.common.ui.ModalityListState
import org.bindx.runtime.common.ui.ModelFilterChip
import org.bindx.runtime.common.ui.ModelSort
import org.junit.Assert.assertEquals
import org.junit.Test

class PickListFilterTest {
    private fun opt(
        name: String,
        modality: String,
        csv: String = "",
        size: Long = 0,
        tier: String = "T1",
        format: String = "GGUF",
        accel: String = "GPU",
    ) = ModelOption(
        id = name,
        name = name,
        tier = tier,
        sizeText = "",
        modality = modality,
        modalitiesCsv = csv,
        sizeBytes = size,
        format = format,
        acceleration = accel,
    )

    private val omni = opt("Omni", "TEXT_LLM", "TEXT_LLM,VISION,STT,TTS", 1000, tier = "MEDIUM", format = "LiteRT", accel = "NPU")
    private val voice = opt("Voice", "TTS", size = 60, tier = "NANO", format = "ONNX", accel = "CPU")
    private val text = opt("Text", "TEXT_LLM", size = 500, tier = "SMALL", format = "GGUF", accel = "GPU")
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

    @Test
    fun hierarchicalStateFiltersByTierFormatAndCurrentAccelAndReversesSort() {
        val state = ModalityListState(sort = ModelSort.NAME, sortAscending = false)
        assertEquals(listOf(voice, text, omni), filterPickList(all, state))

        state.toggleChip(ModelFilterChip(FilterCategory.CURRENT_ACCEL, "NPU", "NPU", ModalityFilter.ALL.color))
        assertEquals(listOf(omni), filterPickList(all, state))

        state.resetFilters()
        state.toggleChip(ModelFilterChip(FilterCategory.FORMAT, "ONNX", "ONNX", ModalityFilter.ALL.color))
        assertEquals(listOf(voice), filterPickList(all, state))
    }

    @Test
    fun nameQueryFiltersInstalledAndPlatformRows() {
        val platform = SpeechInCatalog.platformTtsOption()
        val models = listOf(platform, voice, text)
        val state = ModalityListState(sort = ModelSort.NAME)
        assertEquals(listOf(platform, text, voice), filterPickList(models, state))
        state.nameQuery = "voice"
        assertEquals(listOf(platform, voice), filterPickList(models, state))
        state.nameQuery = "text"
        assertEquals(listOf(text), filterPickList(models, state))
    }
}
