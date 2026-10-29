package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokeModelCardHelpersTest {
    @Test
    fun resolveTierLevelOrdersKnownTiers() {
        assertEquals(1, resolveTierLevel("nano"))
        assertEquals(2, resolveTierLevel("small"))
        assertEquals(3, resolveTierLevel("medium"))
        assertEquals(4, resolveTierLevel("large"))
        assertEquals(2, resolveTierLevel("unknown"))
    }

    @Test
    fun mapFormatToIconIsStableForGguf() {
        val icon = mapFormatToIcon("gguf")
        assertEquals(mapFormatToIcon("GGUF"), icon)
    }

    @Test
    fun multimodalBadgeIsWhiteAndListsEveryModality() {
        val omni = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM,VISION,VIDEO,STT,TTS")
        org.junit.Assert.assertEquals("Multimodal" to SpokeMultimodalColor, resolveSpokeModalityBadge(omni))
        org.junit.Assert.assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), spokeModalityTags(omni))
        val audio = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM,STT,TTS")
        org.junit.Assert.assertEquals("Multimodal", resolveSpokeModalityBadge(audio).first)
        val text = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM")
        org.junit.Assert.assertEquals("Text Gen", resolveSpokeModalityBadge(text).first)
    }
}
