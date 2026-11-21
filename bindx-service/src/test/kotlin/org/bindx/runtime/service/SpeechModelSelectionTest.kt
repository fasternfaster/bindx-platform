package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechModelSelectionTest {
    private fun model(id: String, modality: String) = LocalModelEntity(modelId = id, displayName = id, modality = modality, tier = "SMALL", contextWindow = 0, fileUriString = "file:///m/$id", sizeBytes = 1)

    private val voices = listOf(model("piper-amy-medium", Modality.TTS), model("piper-ryan-high", Modality.TTS), model("phonon", Modality.TTS))
    private val stt = listOf(model("gemma", Modality.TEXT_LLM), model("sherpa-zipformer", Modality.STT), model("whisper-base", Modality.STT))
    private val whisper: (LocalModelEntity) -> Boolean = { it.modelId.startsWith("whisper") }

    @Test
    fun ttsExactVoiceIsSelected() {
        assertEquals("phonon", SpeechModelSelection.tts(voices, "phonon").model?.modelId)
    }

    @Test
    fun ttsMissingVoiceIsRefusedInsteadOfRyan() {
        val r = SpeechModelSelection.tts(voices, "piper-lessac-medium")
        assertNull(r.model)
        assertEquals("Voice 'piper-lessac-medium' is not installed.", r.error)
    }

    @Test
    fun ttsNoVoicePrefersRyanThenAmy() {
        assertEquals("piper-ryan-high", SpeechModelSelection.tts(voices, null).model?.modelId)
        assertEquals("piper-amy-medium", SpeechModelSelection.tts(voices.filterNot { it.modelId.contains("ryan") }, "").model?.modelId)
        assertNull(SpeechModelSelection.tts(emptyList(), null).model)
    }

    @Test
    fun sttMissingModelIsRefusedInsteadOfWhisper() {
        val r = SpeechModelSelection.stt(stt, "whisper-large", whisper)
        assertNull(r.model)
        assertEquals("Speech-in model 'whisper-large' is not installed.", r.error)
    }

    @Test
    fun sttTextModelIdIsRefused() {
        val r = SpeechModelSelection.stt(stt, "gemma", whisper)
        assertNull(r.model)
        assertEquals("'gemma' is not a speech-in (STT) model.", r.error)
    }

    @Test
    fun sttTextModelThatHearsIsLlmAsrAndNeverWhisper() {
        val gemmaAudio = model("gemma-4-e2b", Modality.TEXT_LLM).copy(modalitiesCsv = "TEXT_LLM,VISION,STT")
        val r = SpeechModelSelection.stt(stt + gemmaAudio, "gemma-4-e2b", whisper)
        assertEquals("gemma-4-e2b", r.model?.modelId)
        assertNull(r.error)
        assertTrue(r.llmAsr)
        assertFalse(SpeechModelSelection.stt(stt, "whisper-base", whisper).llmAsr)
        // No ID never picks a text model, even one that hears.
        assertEquals("whisper-base", SpeechModelSelection.stt(listOf(gemmaAudio) + stt, null, whisper).model?.modelId)
    }

    @Test
    fun sttExactAndDefault() {
        assertEquals("sherpa-zipformer", SpeechModelSelection.stt(stt, "sherpa-zipformer", whisper).model?.modelId)
        assertEquals("whisper-base", SpeechModelSelection.stt(stt, null, whisper).model?.modelId)
        assertNull(SpeechModelSelection.stt(stt.take(1), null, whisper).model)
    }

    @Test
    fun sttNoIdPrefersFavoritePrimarySttModel() {
        val models = listOf(
            model("whisper-tiny", Modality.STT),
            model("whisper-large-v3", Modality.STT),
            model("gemma-4-e2b", Modality.TEXT_LLM).copy(modalitiesCsv = "TEXT_LLM,STT"),
        )
        assertEquals(
            "whisper-large-v3",
            SpeechModelSelection.stt(models, null, whisper, favoriteModelId = "whisper-large-v3").model?.modelId,
        )
        // A text model favorite does not hijack primary STT selection when preferredModelId is omitted.
        assertEquals(
            "whisper-tiny",
            SpeechModelSelection.stt(models, null, whisper, favoriteModelId = "gemma-4-e2b").model?.modelId,
        )
    }
}
