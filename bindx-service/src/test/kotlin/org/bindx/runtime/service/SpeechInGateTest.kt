package org.bindx.runtime.service

import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInGateTest {
    @Test
    fun hearsOnlyWithTheSttTag() {
        assertTrue(SpeechInGate.hears("TEXT_LLM,VISION,STT"))
        assertTrue(SpeechInGate.hears("text_llm; stt"))
        assertTrue(SpeechInGate.hears("TEXT_LLM,STT?"))
        assertTrue(SpeechInGate.hears("TEXT_LLM,AUDIO"))
        assertTrue(SpeechInGate.hears("TEXT_LLM,AUDIO?"))
        assertFalse(SpeechInGate.hears("TEXT_LLM,VISION"))
        assertFalse(SpeechInGate.hears(""))
    }

    @Test
    fun audioRidesOnlyOnTextOrVisionTurns() {
        assertNull(SpeechInGate.modalityProblem(Modality.TEXT_LLM, 2))
        assertNull(SpeechInGate.modalityProblem(Modality.VISION, 1))
        assertNull(SpeechInGate.modalityProblem(Modality.TEXT_TO_IMAGE, 0))
        assertNotNull(SpeechInGate.modalityProblem(Modality.TEXT_TO_IMAGE, 1))
        assertNotNull(SpeechInGate.modalityProblem(Modality.STT, 1))
    }

    @Test
    fun modelMustBeATextModelThatHears() {
        assertNull(SpeechInGate.modelProblem(0, "Qwen", Modality.TEXT_LLM, "TEXT_LLM"))
        assertNull(SpeechInGate.modelProblem(3, "Gemma 4 E2B", Modality.TEXT_LLM, "TEXT_LLM,VISION,STT"))
        val deaf = SpeechInGate.modelProblem(3, "Gemma 3 4B", Modality.TEXT_LLM, "TEXT_LLM,VISION")
        assertNotNull(deaf)
        assertTrue(deaf!!.startsWith("Gemma 3 4B has no audio encoder"))
        assertTrue(deaf.contains("3 audio clip(s)"))
        val whisper = SpeechInGate.modelProblem(1, "Whisper", Modality.STT, "STT")
        assertEquals("Whisper is not a text model, so it cannot take audio clips.", whisper)
    }

    @Test
    fun transcriptionAlwaysRunsWithThinkingOff() {
        // Silent + clips is an STT transcription: thinking off over whatever was resolved (app ask or hub lock).
        assertEquals(0, SpeechInGate.transcriptionThoughtTokens(silent = true, clipCount = 1, resolved = -1))
        assertEquals(0, SpeechInGate.transcriptionThoughtTokens(silent = true, clipCount = 2, resolved = 512))
        // A chat speech-in turn and a silent text turn keep the resolved budget.
        assertEquals(-1, SpeechInGate.transcriptionThoughtTokens(silent = false, clipCount = 1, resolved = -1))
        assertEquals(256, SpeechInGate.transcriptionThoughtTokens(silent = true, clipCount = 0, resolved = 256))
    }
}
