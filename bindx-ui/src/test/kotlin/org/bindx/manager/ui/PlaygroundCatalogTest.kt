package org.bindx.manager.ui

import org.bindx.client.DiscoveredModel
import org.bindx.core.Modality
import org.bindx.manager.ui.components.playgroundMenuHeightPx
import org.bindx.manager.ui.model.PlaygroundCatalog
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.manager.ui.model.findPlaygroundApiModel
import org.bindx.manager.ui.model.playgroundSelection
import org.bindx.manager.ui.model.playgroundSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlaygroundCatalogTest {
    @Test
    fun sttModeComesFromTheDaemon() {
        val stt = DiscoveredModel(id = "w", displayName = "W", modality = Modality.STT, tier = "SMALL", sizeBytes = 1, isResident = false, sttMode = "batch")
        val rows = PlaygroundCatalog.entries(listOf(stt))
        assertEquals("batch", rows.first { it.id == "w" }.sttMode)
        // The platform recognizer requests partial results, so it streams.
        assertEquals("streaming", rows.first { it.id == "platform-speech-recognizer" }.sttMode)
    }

    @Test
    fun eachModelIsListedOnceAndVideoOpensTheVisionSurface() {
        val omni = DiscoveredModel(
            id = "lfm3-omni",
            displayName = "LFM3-Omni",
            modality = Modality.TEXT_LLM,
            tier = "STANDARD",
            sizeBytes = 1_200_000_000,
            isResident = false,
            modalitiesCsv = "TEXT_LLM,VISION,VIDEO,STT,TTS",
        )
        val text = DiscoveredModel(
            id = "qwen",
            displayName = "Qwen",
            modality = Modality.TEXT_LLM,
            tier = "SMALL",
            sizeBytes = 400_000_000,
            isResident = false,
        )
        val rows = PlaygroundCatalog.entries(listOf(omni, text))
            .filter { !it.id.startsWith("platform-") }

        assertEquals(listOf("lfm3-omni", "qwen"), rows.map { it.id })
        assertEquals("LFM3-Omni", rows[0].displayName)
        assertFalse(rows.any { it.displayName.contains("(Speech)") || it.displayName.contains("(Vision)") })
        assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), rows[0].testModalities())
        assertEquals(listOf("TEXT_LLM"), rows[1].testModalities())
        assertEquals("vision", playgroundSurface("VIDEO"))
        assertEquals("tts", playgroundSurface(Modality.TTS))
        assertEquals("text", playgroundSurface(rows[0].modality))
    }

    @Test
    fun anOpenModelPicksUpVoicesAddedLater() {
        val open = PlaygroundModel(id = "phonon-31m-en", displayName = "Phonon", modality = Modality.TTS, voices = listOf("Default (US)"))
        val other = PlaygroundModel(id = "piper", displayName = "Piper", modality = Modality.TTS)
        val refreshed = open.copy(voices = listOf("Default (US)", "Zoey (US)"))
        assertEquals(refreshed, playgroundSelection(open, listOf(other, refreshed)))
        assertEquals(open, playgroundSelection(open, listOf(other, open)))
        assertEquals(other, playgroundSelection(open, listOf(other)))
    }

    @Test
    fun menuRunsFromTheButtonToTheNavigationBar() {
        assertEquals(2400 - 300 - 144, playgroundMenuHeightPx(2400, 300, 144))
        assertEquals(0, playgroundMenuHeightPx(300, 300, 48))
    }

    @Test
    fun findPlaygroundApiModelMatchesWebApiUriAndDisambiguatesEndpoints() {
        val epA = PlaygroundModel(
            id = "webapi://ep-a/LiquidAI/LFM3-1.7B-GGUF",
            displayName = "LFM3 A",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val epB = PlaygroundModel(
            id = "webapi://ep-b/LiquidAI/LFM3-1.7B-GGUF",
            displayName = "LFM3 B",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val raw = PlaygroundModel(
            id = "gpt-4o",
            displayName = "GPT-4o",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val models = listOf(epA, epB, raw)

        assertEquals(epB, findPlaygroundApiModel(models, "ep-b", "liquidai/lfm3-1.7b-gguf"))
        assertEquals(epA, findPlaygroundApiModel(models, "ep-a", "LiquidAI/LFM3-1.7B-GGUF"))
        assertEquals(raw, findPlaygroundApiModel(models, "ep-other", "gpt-4o"))
        assertNull(findPlaygroundApiModel(models, "ep-c", "missing-model"))
    }
}
