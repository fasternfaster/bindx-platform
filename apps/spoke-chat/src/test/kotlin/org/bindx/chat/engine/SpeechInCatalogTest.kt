package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.HubSttMode
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInCatalogTest {
    private fun stt(id: String, name: String, mode: String = "") = ModelOption(
        id = id,
        name = name,
        modality = Modality.STT,
        tier = "S",
        sizeText = "10 MB",
        sttMode = mode,
    )

    @Test
    fun groupsStreamingAndBatch() {
        val models = listOf(
            stt("sherpa-en", "Sherpa Zipformer", "streaming"),
            stt("whisper-tiny", "Whisper Tiny", "batch"),
            ModelOption("gemma", "Gemma 4", Modality.TEXT_LLM, "M", "1 GB", modalitiesCsv = "TEXT_LLM,VISION,MULTIMODAL"),
        )
        assertEquals(listOf("sherpa-en"), SpeechInCatalog.streamingModels(models).map { it.id })
        assertEquals(listOf("whisper-tiny"), SpeechInCatalog.batchModels(models).map { it.id })
        assertFalse(SpeechInCatalog.bindxSttModels(models).any { it.id == "gemma" })
    }

    @Test
    fun platformSelectionMeansNoHubStt() {
        assertEquals(HubSttMode.NONE, SpeechInCatalog.hubModeForSelection(SpeechInCatalog.platformSttOption()))
        assertEquals(HubSttMode.NONE, SpeechInCatalog.hubModeForSelection(null))
        assertEquals(
            HubSttMode.STREAMING,
            SpeechInCatalog.hubModeForSelection(stt("s", "Sherpa", "streaming")),
        )
        assertTrue(SpeechInCatalog.platformSttOption().note.contains("Not from BindX"))
        assertTrue(SpeechInCatalog.platformTtsOption().note.contains("Not from BindX"))
        assertTrue(SpeechInCatalog.INFO_PLATFORM_STT.contains("phone settings"))
        assertTrue(SpeechInCatalog.INFO_PLATFORM_STT.contains("internet"))
        assertEquals("", SpeechInCatalog.platformSttOption().tier)
        assertEquals("", SpeechInCatalog.platformSttOption().sizeText)
    }

    @Test
    fun infersModeFromNameWhenUnset() {
        assertEquals(HubSttMode.STREAMING, SpeechInCatalog.inferSttMode("pack", "Sherpa ONNX Zipformer"))
        assertEquals(HubSttMode.BATCH, SpeechInCatalog.inferSttMode("w", "Whisper Tiny EN"))
    }
}
