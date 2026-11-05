package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tags and encoder flags below are copied from the LiquidAI LFM3 GGUF headers (Sprint 23). */
class Lfm3FamilyTest {
    private val textTags = listOf("liquid", "lfm3", "edge", "conversational", "custom_code", "text-generation")
    private val vlTags = listOf("liquid", "lfm3", "edge", "conversational", "custom_code", "image-text-to-text")
    private val audioTags = listOf("liquid", "lfm3", "audio", "speech", "edge", "conversational", "multilingual", "custom_code", "any-to-any")
    private val omniTags =
        listOf("liquid", "lfm3", "lfm3-omni", "omni", "audio", "vision", "speech-to-speech", "edge", "conversational", "custom_code", "any-to-any")

    private fun base(tags: List<String>) = WeightFileInspector.GgufInfo("TEXT_LLM", "lfm3", null, 2048, null, tags = tags)

    private fun mmproj(vision: Boolean?, audio: Boolean?) = WeightFileInspector.GgufInfo(null, "clip", null, null, 2048, hasAudioEncoder = audio, hasVisionEncoder = vision)

    @Test
    fun `variants come from general tags`() {
        assertEquals(Lfm3Family.Variant.TEXT, Lfm3Family.variant(base(textTags)))
        assertEquals(Lfm3Family.Variant.VL, Lfm3Family.variant(base(vlTags)))
        assertEquals(Lfm3Family.Variant.AUDIO, Lfm3Family.variant(base(audioTags)))
        assertEquals(Lfm3Family.Variant.OMNI, Lfm3Family.variant(base(omniTags)))
    }

    @Test
    fun `other architectures are not lfm3`() {
        assertNull(Lfm3Family.variant(WeightFileInspector.GgufInfo("TEXT_LLM", "gemma4", null, 1536, null, tags = omniTags)))
        assertNull(Lfm3Family.variant(null))
    }

    @Test
    fun `multimodal variants need their mmproj`() {
        val err = Lfm3Family.projectorProblem(Lfm3Family.Variant.OMNI, "LFM3-Omni-2B-Q4_K_M.gguf", null, null)
        assertEquals("LFM3-Omni-2B-Q4_K_M.gguf is LFM3-Omni and needs its mmproj GGUF in the same folder.", err)
        assertNull(Lfm3Family.projectorProblem(Lfm3Family.Variant.TEXT, "LFM3-1.7B.gguf", null, null))
    }

    @Test
    fun `mmproj must carry the encoders the variant needs`() {
        assertNull(Lfm3Family.projectorProblem(Lfm3Family.Variant.OMNI, "o.gguf", "mmproj-o.gguf", mmproj(true, true)))
        assertNull(Lfm3Family.projectorProblem(Lfm3Family.Variant.VL, "v.gguf", "mmproj-v.gguf", mmproj(true, null)))
        assertNull(Lfm3Family.projectorProblem(Lfm3Family.Variant.AUDIO, "a.gguf", "mmproj-a.gguf", mmproj(null, true)))
        val err = Lfm3Family.projectorProblem(Lfm3Family.Variant.OMNI, "o.gguf", "mmproj-a.gguf", mmproj(null, true))
        assertEquals("mmproj-a.gguf has no vision encoder, which LFM3-Omni needs.", err)
    }

    @Test
    fun `modalities follow the mmproj encoders`() {
        assertEquals(
            "TEXT_LLM,STT",
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM", "TEXT_LLM", projectorHasAudio = true, projectorHasVision = false),
        )
        assertEquals(
            "TEXT_LLM,VISION,VIDEO,STT",
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM", "TEXT_LLM", projectorHasAudio = true, projectorHasVision = true, seesVideo = true),
        )
        assertTrue(
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM", "TEXT_LLM", projectorHasAudio = false).contains("VISION"),
        )
    }

    @Test
    fun `a speech-out decoder adds TTS`() {
        // LFM3-Audio: audio + gen-audio, no vision.
        assertEquals(
            "TEXT_LLM,STT,TTS",
            ScannedModelAssembler.projectorModalitiesCsv(
                "TEXT_LLM",
                "TEXT_LLM",
                projectorHasAudio = true,
                projectorHasVision = false,
                projectorSpeaks = true,
            ),
        )
        // LFM3-Omni: vision + audio + gen-audio.
        assertEquals(
            "TEXT_LLM,VISION,VIDEO,STT,TTS",
            ScannedModelAssembler.projectorModalitiesCsv(
                "TEXT_LLM",
                "TEXT_LLM",
                projectorHasAudio = true,
                projectorHasVision = true,
                seesVideo = true,
                projectorSpeaks = true,
            ),
        )
        // Sidecar TTS tag is not duplicated.
        assertEquals(
            "TEXT_LLM,TTS,STT",
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM,TTS", "TEXT_LLM", true, projectorHasVision = false, projectorSpeaks = true),
        )
    }
}
