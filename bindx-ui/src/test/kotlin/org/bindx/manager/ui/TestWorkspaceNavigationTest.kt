package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.model.ManagerTab
import org.bindx.manager.ui.model.ModalityClassifier
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestWorkspaceNavigationTest {

    @Test
    fun testManagerTabNavigationEnum() {
        val tabs = ManagerTab.entries
        assertEquals(5, tabs.size)
        assertEquals("Catalog", tabs[0].title)
        assertEquals("API", tabs[1].title)
        assertEquals("Playground", tabs[2].title)
        assertEquals("Benchmark", tabs[3].title)
        assertEquals("Settings", tabs[4].title)

        assertNotNull(tabs[0].icon)
        assertNotNull(tabs[1].icon)
        assertNotNull(tabs[2].icon)
        assertNotNull(tabs[3].icon)
        assertNotNull(tabs[4].icon)

        assertTrue(tabs[0].subtitle.isNotEmpty())
        assertTrue(tabs[1].subtitle.isNotEmpty())
        assertTrue(tabs[2].subtitle.isNotEmpty())
        assertTrue(tabs[3].subtitle.isNotEmpty())
        assertTrue(tabs[4].subtitle.isNotEmpty())
    }

    @Test
    fun testModalityClassifierDetection() {
        // Text LLM
        assertEquals(Modality.TEXT_LLM, ModalityClassifier.detectModality("qwen2.5-0.5b-instruct-q4_k_m.gguf"))
        assertEquals(Modality.TEXT_LLM, ModalityClassifier.detectModality("smollm2-135m-instruct.gguf"))

        // Speech-to-Text (STT)
        assertEquals(Modality.STT, ModalityClassifier.detectModality("ggml-tiny.en.bin"))
        assertEquals(Modality.STT, ModalityClassifier.detectModality("whisper-base.bin"))
        assertEquals(Modality.STT, ModalityClassifier.detectModality("sherpa-onnx-streaming-zipformer"))

        // Text-to-Speech (TTS)
        assertEquals(Modality.TTS, ModalityClassifier.detectModality("piper-en-us-lessac.onnx"))
        assertEquals(Modality.TTS, ModalityClassifier.detectModality("phonon-tts-en.bin"))
        assertEquals(Modality.TTS, ModalityClassifier.detectModality("vits-russian.onnx"))

        // Image Generation
        assertEquals(Modality.TEXT_TO_IMAGE, ModalityClassifier.detectModality("bk-sdm-tiny-lcm.safetensors"))
        assertEquals(Modality.TEXT_TO_IMAGE, ModalityClassifier.detectModality("stable-diffusion-v1-5.gguf"))
        assertEquals(Modality.TEXT_TO_IMAGE, ModalityClassifier.detectModality("sd-turbo.safetensors"))

        // Vision Multimodal
        assertEquals(Modality.VISION, ModalityClassifier.detectModality("minicpm-v-2_6.gguf"))
        assertEquals(Modality.VISION, ModalityClassifier.detectModality("llava-v1.6-vicuna.gguf"))
        assertEquals(Modality.VISION, ModalityClassifier.detectModality("gemma-4-vision-it.litertlm"))
    }

    @Test
    fun testModalityClassifierExplicitOverride() {
        // Declared modality should take precedence over filename heuristics if valid
        assertEquals(
            Modality.TTS,
            ModalityClassifier.detectModality("custom-model-weights.bin", Modality.TTS),
        )
        assertEquals(
            Modality.TEXT_TO_IMAGE,
            ModalityClassifier.detectModality("image-model.onnx", Modality.TEXT_TO_IMAGE),
        )
        assertEquals(
            Modality.VISION,
            ModalityClassifier.detectModality("omni-agent.gguf", Modality.VISION),
        )
    }

    @Test
    fun testPlaygroundModelSizeMbCalculation() {
        val model = PlaygroundModel(
            id = "test-model",
            displayName = "Test Model",
            modality = Modality.TEXT_LLM,
            sizeBytes = 1024L * 1024L * 512L, // 512 MB
        )
        assertEquals(512L, model.sizeMb)
    }
}
