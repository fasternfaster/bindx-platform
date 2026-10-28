package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Speech-in tag for a GGUF (Task 15): the mmproj's `clip.has_audio_encoder` decides STT. The synthetic
 * headers follow the key order of the real Gemma 4 E2B mmproj (mmproj-gemma-4-E2B-it-Q8_0.gguf): the audio
 * flag comes after vision keys, the projector types are per tower and there is no `clip.projector_type`.
 */
class MmprojAudioEncoderTest {
    private class Gguf {
        private val out = ByteArrayOutputStream()
        private var count = 0L
        private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        private fun str(s: String) {
            val b = s.toByteArray()
            out.write(le(8).putLong(b.size.toLong()).array())
            out.write(b)
        }
        private fun key(k: String, type: Int) {
            count++
            str(k)
            out.write(le(4).putInt(type).array())
        }
        fun s(k: String, v: String) = apply { key(k, 8); str(v) }
        fun u32(k: String, v: Int) = apply { key(k, 4); out.write(le(4).putInt(v).array()) }
        fun f32(k: String, v: Float) = apply { key(k, 6); out.write(le(4).putFloat(v).array()) }
        fun bool(k: String, v: Boolean) = apply { key(k, 7); out.write(if (v) 1 else 0) }
        fun f32s(k: String, vararg v: Float) = apply {
            key(k, 9)
            out.write(le(4).putInt(6).array())
            out.write(le(8).putLong(v.size.toLong()).array())
            v.forEach { out.write(le(4).putFloat(it).array()) }
        }
        fun bytes(): ByteArray {
            val head = le(24).putInt(0x46554747).putInt(3).putLong(0L).putLong(count).array()
            return head + out.toByteArray()
        }
    }

    private fun gemmaMmproj(audio: Boolean?): ByteArray {
        val g = Gguf()
            .s("general.architecture", "clip")
            .s("general.type", "mmproj")
            .bool("clip.has_vision_encoder", true)
            .u32("clip.vision.projection_dim", 1536)
            .u32("clip.vision.embedding_length", 768)
            .f32("clip.vision.attention.layer_norm_epsilon", 1e-6f)
            .f32s("clip.vision.image_mean", 0.5f, 0.5f, 0.5f)
        if (audio != null) g.bool("clip.has_audio_encoder", audio)
        if (audio == true) g.u32("clip.audio.embedding_length", 1024)
        g.s("clip.vision.projector_type", "gemma4v")
        if (audio == true) g.s("clip.audio.projector_type", "gemma4a")
        return g.bytes()
    }

    private fun inspect(bytes: ByteArray) =
        WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(bytes), "mmproj-gemma-4-E2B-it-Q8_0.gguf")

    @Test
    fun gemmaMmprojWithAudioEncoderHears() {
        val info = inspect(gemmaMmproj(audio = true))
        assertNotNull(info)
        assertEquals("clip", info!!.architecture)
        assertEquals(1536, info.projectionDim)
        assertEquals(true, info.hasAudioEncoder)
        assertEquals(
            "TEXT_LLM,VISION,STT",
            ScannedModelAssembler.projectorModalitiesCsv("", Modality.TEXT_LLM, info.hasAudioEncoder == true),
        )
    }

    @Test
    fun visionOnlyMmprojDoesNotHear() {
        assertEquals(false, inspect(gemmaMmproj(audio = false))!!.hasAudioEncoder)
        val noFlag = inspect(gemmaMmproj(audio = null))!!
        assertEquals(null, noFlag.hasAudioEncoder)
        assertEquals(
            "TEXT_LLM,VISION",
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM", Modality.TEXT_LLM, noFlag.hasAudioEncoder == true),
        )
    }

    /** The real E2B mmproj when it is staged under models/ on this machine; skipped elsewhere. */
    @Test
    fun realGemmaE2bMmprojHears() {
        val name = "gemma-4-E2B/mmproj-gemma-4-E2B-it-Q8_0.gguf"
        val file = listOf(File("models/$name"), File("../models/$name")).firstOrNull { it.exists() }
        assumeTrue("real mmproj not staged", file != null)
        val info = FileInputStream(file!!).use { WeightFileInspector.inspectGgufInfo(it, file.name) }
        assertNotNull(info)
        assertTrue(info!!.hasAudioEncoder == true)
    }
}
