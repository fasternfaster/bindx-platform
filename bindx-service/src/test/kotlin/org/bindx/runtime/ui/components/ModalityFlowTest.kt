package org.bindx.runtime.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityFlowTest {
    @Test
    fun omniShowsEveryModalityNotACollapsedMultimodalChip() {
        val tags = resolveDisplayModalities("TEXT_LLM", "TEXT_LLM,VISION,VIDEO,STT,TTS")
        assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), tags)
        assertTrue(isMultimodal(tags))
    }

    @Test
    fun lfm3AudioIsMultimodalAndBareMultimodalMeansTextPlusVision() {
        assertTrue(isMultimodal(resolveDisplayModalities("TEXT_LLM", "TEXT_LLM,STT,TTS")))
        assertEquals(listOf("TEXT_LLM", "VISION"), resolveDisplayModalities("MULTIMODAL", null))
        assertEquals(listOf("TEXT_LLM", "STT", "TTS"), resolveDisplayModalities("MULTIMODAL", "TEXT_LLM,STT,TTS"))
        assertFalse(isMultimodal(resolveDisplayModalities("TEXT_LLM", "TEXT_LLM")))
    }

    @Test
    fun multimodalBadgeIsNotTheVisionColour() {
        assertTrue(MultimodalBadgeColor != mapToHuggingFaceTask("VISION", compact = true).second)
    }

    @Test
    fun flowMatchesLevsExample() {
        val flow = ModalityFlows.of(listOf("TEXT_LLM", "VISION", "STT", "TTS"))
        assertEquals(listOf("Audio/Speech", "Image", "Text"), flow.inputs)
        assertEquals(listOf("Speech", "Text"), flow.outputs)
        assertEquals(listOf("TEXT_LLM", "VISION", "STT", "TTS"), flow.modalities)
    }

    @Test
    fun singleModalityFlows() {
        assertEquals(ModalityFlow(listOf("Audio/Speech"), listOf("STT"), listOf("Text")), ModalityFlows.of(listOf("STT")))
        assertEquals(ModalityFlow(listOf("Image"), listOf("VISION"), listOf("Text")), ModalityFlows.of(listOf("VISION")))
        assertEquals(ModalityFlow(listOf("Text"), listOf("TEXT_TO_IMAGE"), listOf("Image")), ModalityFlows.of(listOf("TEXT_TO_IMAGE")))
    }
}
