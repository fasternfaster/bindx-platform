package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineHintTest {
    private fun opt(id: String, modality: String = "TEXT_LLM", csv: String = "") =
        ModelOption(id = id, name = id, tier = "T1", sizeText = "1 GB", modality = modality, modalitiesCsv = csv)

    private val speakingLlm = opt("Speaker 2B", csv = "TEXT_LLM,STT,TTS")
    private val dedicatedVoice = opt("Voice A", "TTS")

    @Test
    fun couplingFollowsModalityDataNotNames() {
        assertTrue(hasLlmCoupledSpeechOut(speakingLlm))
        assertFalse(hasLlmCoupledSpeechOut(dedicatedVoice))
        assertFalse(hasLlmCoupledSpeechOut(opt("Vision 2B", csv = "TEXT_LLM,VISION")))
        // A name alone never triggers the caveat.
        assertFalse(hasLlmCoupledSpeechOut(opt("LFM3-1.7B", csv = "TEXT_LLM")))
    }

    @Test
    fun dedicatedVoiceGetsOnlyTheCouplingTip() {
        val hint = pipelineHint(opt("Text 1B"), dedicatedVoice)
        assertTrue(hint.contains("switch faster"))
        assertFalse(hint.contains("dedicated voice model"))
    }

    @Test
    fun llmCoupledSpeechOutNamesTheModelGenerically() {
        assertEquals(
            "Tip: modalities on one model (white border) switch faster, with no reload between them. " +
                "Speaker 2B speech-out is typically slower and less accurate than a dedicated voice model.",
            pipelineHint(speakingLlm, null),
        )
        assertTrue(pipelineHint(opt("Text 1B"), speakingLlm).contains("Speaker 2B speech-out"))
    }
}
