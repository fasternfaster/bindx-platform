package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speech-in tagging: an mmproj with `clip.has_audio_encoder` makes its paired GGUF hear. */
class GgufAudioProjectorTest {
    private class Kv(val key: String, val type: Int, val value: ByteArray)

    private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    private fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return le(8) { putLong(b.size.toLong()) } + b
    }

    private fun gguf(vararg kvs: Kv): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(4) { putInt(0x46554747) })
        out.write(le(4) { putInt(3) })
        out.write(le(8) { putLong(0) })
        out.write(le(8) { putLong(kvs.size.toLong()) })
        for (kv in kvs) {
            out.write(str(kv.key))
            out.write(le(4) { putInt(kv.type) })
            out.write(kv.value)
        }
        return out.toByteArray()
    }

    private fun s(key: String, v: String) = Kv(key, 8, str(v))
    private fun b(key: String, v: Boolean) = Kv(key, 7, byteArrayOf(if (v) 1 else 0))
    private fun u32(key: String, v: Int) = Kv(key, 4, le(4) { putInt(v) })

    private fun inspect(bytes: ByteArray) =
        WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(bytes), "mmproj-gemma-4-E2B-it-Q8_0.gguf")

    @Test
    fun gemma4MixedProjectorReportsAudio() {
        // The phone's Gemma 4 mmproj has per-modality projector types and no clip.projector_type.
        val info = inspect(
            gguf(
                s("general.architecture", "clip"),
                b("clip.has_vision_encoder", true),
                b("clip.has_audio_encoder", true),
                s("clip.vision.projector_type", "gemma4v"),
                s("clip.audio.projector_type", "gemma4a"),
                u32("clip.vision.projection_dim", 1536),
                u32("clip.vision.embedding_length", 768),
            ),
        )
        assertNotNull(info)
        assertEquals(true, info!!.hasAudioEncoder)
        assertEquals(1536, info.projectionDim)
        assertNull(info.projectorType)
    }

    @Test
    fun visionOnlyProjectorDoesNotHear() {
        val off = inspect(gguf(s("general.architecture", "clip"), b("clip.has_audio_encoder", false)))
        assertEquals(false, off!!.hasAudioEncoder)
        val absent = inspect(gguf(s("general.architecture", "clip"), s("clip.projector_type", "mlp")))
        assertNull(absent!!.hasAudioEncoder)
    }

    @Test
    fun audioFlagAfterTheVisionKeysIsStillRead() {
        // The early exit waits for the audio flag, so a flag written last is not missed.
        val info = inspect(
            gguf(
                s("general.architecture", "clip"),
                s("clip.projector_type", "gemma3"),
                u32("clip.vision.projection_dim", 2560),
                u32("clip.vision.embedding_length", 1152),
                b("clip.has_audio_encoder", true),
            ),
        )
        assertEquals(true, info!!.hasAudioEncoder)
    }

    @Test
    fun projectorModalitiesAddVisionThenStt() {
        assertEquals(
            "TEXT_LLM,VISION,STT",
            ScannedModelAssembler.projectorModalitiesCsv("", Modality.TEXT_LLM, projectorHasAudio = true),
        )
        assertEquals(
            "TEXT_LLM,VISION",
            ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM", Modality.TEXT_LLM, projectorHasAudio = false),
        )
        val kept = ScannedModelAssembler.projectorModalitiesCsv("TOOLS", Modality.TEXT_LLM, projectorHasAudio = true)
        assertEquals("TEXT_LLM,TOOLS,VISION,STT", kept)
        val once = ScannedModelAssembler.projectorModalitiesCsv("TEXT_LLM,VISION,STT", Modality.TEXT_LLM, true)
        assertEquals("TEXT_LLM,VISION,STT", once)
        assertFalse(once.split(',').groupBy { it }.any { it.value.size > 1 })
        assertTrue(kept.endsWith(Modality.STT))
    }
}
