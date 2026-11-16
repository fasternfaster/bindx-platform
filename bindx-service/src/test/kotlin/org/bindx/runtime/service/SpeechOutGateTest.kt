package org.bindx.runtime.service

import io.mockk.every
import io.mockk.mockk
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.worker.Lfm3Voice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 23 Task 7: LFM3-Audio / Omni speak through the text path; untagged or projector-less models fail by name. */
class SpeechOutGateTest {
    private fun model(id: String, modality: String, csv: String, file: String = "content://m/$id.gguf", mmproj: String? = "content://m/mmproj.gguf") = mockk<LocalModelEntity>(relaxed = true) {
        every { modelId } returns id
        every { displayName } returns id
        every { this@mockk.modality } returns modality
        every { modalitiesCsv } returns csv
        every { fileUriString } returns file
        every { pairedProjectorUriString } returns mmproj
    }

    private val omni = model("LFM3-Omni-2B", Modality.TEXT_LLM, "TEXT_LLM,VISION,VIDEO,STT,TTS")
    private val piper = model("piper-lessac", Modality.TTS, "TTS", file = "content://m/piper.onnx", mmproj = null)
    private val qwen = model("Qwen3-4B", Modality.TEXT_LLM, "TEXT_LLM")

    @Test
    fun voiceEngineAndLfm3Speak() {
        assertNull(SpeechOutGate.modelProblem(piper))
        assertNull(SpeechOutGate.modelProblem(null))
        assertNull(SpeechOutGate.modelProblem(omni))
        assertTrue(SpeechOutGate.speaksThroughLlama(omni))
        assertTrue(!SpeechOutGate.speaksThroughLlama(piper))
    }

    @Test
    fun webApiModelWithTtsSpeaksThroughWebApi() {
        val webApiOmni = model("LFM3-Omni-Web", Modality.TEXT_LLM, "TEXT_LLM,TTS", file = "webapi://test-ep/LFM3-Omni", mmproj = null)
        every { webApiOmni.isCloud } returns true
        assertNull(SpeechOutGate.modelProblem(webApiOmni))
        assertTrue(SpeechOutGate.speaksThroughWebApi(webApiOmni))
        assertFalse(SpeechOutGate.speaksThroughLlama(webApiOmni))
    }

    @Test
    fun untaggedOrProjectorlessModelFailsByName() {
        assertTrue(SpeechOutGate.modelProblem(qwen)!!.startsWith("Qwen3-4B has no speech-out"))
        val bare = model("LFM3-Omni-2B", Modality.TEXT_LLM, "TEXT_LLM,TTS", mmproj = null)
        assertNotNull(SpeechOutGate.modelProblem(bare))
    }

    @Test
    fun anotherResidentModelIsSwitchedNotRefused() {
        assertEquals("Qwen3-4B", SpeechOutGate.switchFrom(omni, "Qwen3-4B", residentLoaded = true))
        assertNull(SpeechOutGate.switchFrom(omni, "LFM3-Omni-2B", residentLoaded = true))
        assertNull(SpeechOutGate.switchFrom(omni, "Qwen3-4B", residentLoaded = false))
        assertNull(SpeechOutGate.switchFrom(piper, "Qwen3-4B", residentLoaded = true))
    }

    @Test
    fun autoPickPrefersVoiceEngine() {
        assertEquals(piper, SpeechOutGate.autoPick(listOf(omni, piper)))
        assertEquals(omni, SpeechOutGate.autoPick(listOf(omni)))
    }

    @Test
    fun lfm3VoiceParsing() {
        assertEquals(Lfm3Voice("female", "en"), Lfm3Voice.parse(null))
        assertEquals(Lfm3Voice("male", "en"), Lfm3Voice.parse("Male"))
        assertEquals(Lfm3Voice("male", "de"), Lfm3Voice.parse("male@de"))
        assertEquals(Lfm3Voice("female", "en"), Lfm3Voice.parse("Female (US)"))
        assertEquals(Lfm3Voice("male", "en-gb"), Lfm3Voice.parse("Male (UK)"))
        assertEquals(Lfm3Voice("female", "ja"), Lfm3Voice.parse("Female (JA)"))
        assertThrows(IllegalArgumentException::class.java) { Lfm3Voice.parse("Delia (US)") }
        assertThrows(IllegalArgumentException::class.java) { Lfm3Voice.parse("lessac") }
        assertThrows(IllegalArgumentException::class.java) { Lfm3Voice.parse("female@xx") }
        assertEquals(80, Lfm3Voice.maxFrames("hi"))
        assertEquals(2250, Lfm3Voice.maxFrames("x".repeat(5000)))
    }
}
