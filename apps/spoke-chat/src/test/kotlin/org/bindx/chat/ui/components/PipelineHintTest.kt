package org.bindx.chat.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineHintTest {
    private fun opt(id: String, modality: String = "TEXT_LLM", csv: String = "") =
        ModelOption(id = id, name = id, tier = "T1", sizeText = "1 GB", modality = modality, modalitiesCsv = csv)

    @Test
    fun alwaysExplainsCoupling() {
        val hint = pipelineHint(opt("qwen3-1.7b"), opt("piper-amy", "TTS"))
        assertTrue(hint.contains("switch faster"))
        assertFalse(hint.contains("LFM3"))
    }

    @Test
    fun lfm3AddsTheSpeechQualityCaveat() {
        val hint = pipelineHint(opt("LFM3-Omni-2B-Q4_K_M", csv = "TEXT_LLM,VISION,VIDEO,STT,TTS"), null)
        assertTrue(hint.contains("Phonon or Piper"))
        assertTrue(pipelineHint(null, opt("LFM3-Audio-2B-Q4_K_M", "TTS")).contains("slower and less accurate"))
    }
}
