package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkModalityGate
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.PlatformTts
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.ModalityFilter
import org.bindx.runtime.common.ui.ModalityTags
import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkCandidateFilterTest {
    private val qwen = PlaygroundModel(id = "qwen", displayName = "Qwen", modality = Modality.TEXT_LLM)
    private val gemmaVision = PlaygroundModel(id = "gemma", displayName = "Gemma", modality = Modality.TEXT_LLM, modalitiesCsv = "TEXT_LLM,VISION")
    private val piper = PlaygroundModel(id = "piper", displayName = "Piper", modality = Modality.TTS)
    private val platformTts = PlaygroundModel(id = PlatformTts.MODEL_ID, displayName = "Android TTS", modality = Modality.TTS, format = "PLATFORM")
    private val whisper = PlaygroundModel(id = "whisper", displayName = "Whisper", modality = Modality.STT)
    private val omni = PlaygroundModel(id = "lfm3-omni", displayName = "LFM3 Omni", modality = Modality.TEXT_LLM, modalitiesCsv = "TEXT_LLM,VISION,VIDEO,STT,TTS")
    private val all = listOf(qwen, gemmaVision, piper, platformTts, whisper, omni)
    private val tags = { m: PlaygroundModel -> ModalityTags.of(m.modality, m.modalitiesCsv) }

    private fun capable(task: BenchmarkTask, images: Int = 0) =
        BenchmarkModalityGate.capable(all, tags, BenchmarkModalityGate.requirements(task, images)).map { it.id }

    @Test
    fun pickerListsOnlyModelsWithTheBenchmarkModality() {
        assertEquals(listOf("qwen", "gemma", "lfm3-omni"), capable(BenchmarkTask.TEXT))
        assertEquals(listOf("gemma", "lfm3-omni"), capable(BenchmarkTask.TEXT, images = 1))
        assertEquals(listOf("piper", PlatformTts.MODEL_ID, "lfm3-omni"), capable(BenchmarkTask.TTS))
        assertEquals(listOf("whisper", "lfm3-omni"), capable(BenchmarkTask.STT))
    }

    @Test
    fun benchmarkModalityChipIsLocked() {
        assertEquals(setOf(ModalityFilter.TEXT), BenchmarkModalityGate.requiredFilters(BenchmarkTask.TEXT, 0))
        assertEquals(setOf(ModalityFilter.TEXT, ModalityFilter.VISION), BenchmarkModalityGate.requiredFilters(BenchmarkTask.TEXT, 2))
        assertEquals(setOf(ModalityFilter.TTS), BenchmarkModalityGate.requiredFilters(BenchmarkTask.TTS, 0))
        assertEquals(setOf(ModalityFilter.STT), BenchmarkModalityGate.requiredFilters(BenchmarkTask.STT, 0))
    }
}
