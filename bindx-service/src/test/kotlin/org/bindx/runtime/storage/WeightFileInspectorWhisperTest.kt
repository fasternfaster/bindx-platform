package org.bindx.runtime.storage

import android.content.Context
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AST-02.2.5: whisper.cpp GGML `.bin` is classified from its header, never from its filename. */
class WeightFileInspectorWhisperTest {
    private fun header(
        magic: Int = 0x67676d6c,
        fields: IntArray,
        padding: Int = 64,
    ): ByteArray {
        val buf = ByteBuffer.allocate(4 + fields.size * 4 + padding).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(magic)
        fields.forEach { buf.putInt(it) }
        return buf.array()
    }

    // n_vocab, n_audio_ctx, n_audio_state, n_audio_head, n_audio_layer,
    // n_text_ctx, n_text_state, n_text_head, n_text_layer, n_mels, ftype
    private val tinyEnQ5 = intArrayOf(51864, 1500, 384, 6, 4, 448, 384, 6, 4, 80, 1009)
    private val largeV3F16 = intArrayOf(51866, 1500, 1280, 20, 32, 448, 1280, 20, 32, 128, 1)

    // Legacy llama GGML hparams: n_vocab, n_embd, n_mult, n_head, n_layer, n_rot, ftype (+ zeros)
    private val legacyLlamaGgml = intArrayOf(32000, 4096, 256, 32, 32, 128, 2, 0, 0, 0, 0)

    private fun stream(bytes: ByteArray) = ByteArrayInputStream(bytes)

    @Test
    fun `whisper tiny GGML header classifies as STT with whisper defaults`() {
        val bytes = header(fields = tinyEnQ5)
        val info = WeightFileInspector.inspectWeightFile(stream(bytes), "weights.bin")
        assertNotNull(info)
        assertEquals(Modality.STT, info!!.primaryModality)
        assertEquals(setOf(Modality.STT), info.modalities)
        assertEquals(WeightFileInspector.WHISPER_ARCHITECTURE, info.architecture)
        assertEquals(ModelTier.NANO, info.tier)
        assertEquals(Modality.STT, WeightFileInspector.inspect(stream(bytes), "weights.bin"))
    }

    @Test
    fun `whisper large v3 header with 128 mels classifies as STT LARGE`() {
        val h = WeightFileInspector.inspectWhisperGgml(stream(header(fields = largeV3F16)))
        assertNotNull(h)
        assertEquals(128, h!!.nMels)
        assertEquals(32, h.nAudioLayer)
        assertEquals(ModelTier.LARGE, h.tier)
    }

    @Test
    fun `classification ignores the filename`() {
        val bytes = header(fields = tinyEnQ5)
        assertEquals(Modality.STT, WeightFileInspector.inspect(stream(bytes), "part1_of_4.bin"))
        assertNull(WeightFileInspector.inspect(stream(ByteArray(64)), "ggml-whisper-tiny.bin"))
    }

    @Test
    fun `non whisper GGML header stays unclassified`() {
        val bytes = header(fields = legacyLlamaGgml)
        assertNull(WeightFileInspector.inspectWhisperGgml(stream(bytes)))
        assertNull(WeightFileInspector.inspectWeightFile(stream(bytes), "model.bin"))
        assertNull(WeightFileInspector.inspect(stream(bytes), "model.bin"))
    }

    @Test
    fun `whisper shape rejects bad mel count and mismatched states`() {
        val badMels = tinyEnQ5.copyOf().also { it[9] = 64 }
        val mismatchedState = tinyEnQ5.copyOf().also { it[6] = 512 }
        val badFtype = tinyEnQ5.copyOf().also { it[10] = 1099 }
        assertNull(WeightFileInspector.inspectWhisperGgml(stream(header(fields = badMels))))
        assertNull(WeightFileInspector.inspectWhisperGgml(stream(header(fields = mismatchedState))))
        assertNull(WeightFileInspector.inspectWhisperGgml(stream(header(fields = badFtype))))
    }

    @Test
    fun `random bytes and truncated headers give null`() {
        val random = ByteArray(256) { (it * 37 + 11).toByte() }
        assertNull(WeightFileInspector.inspectWeightFile(stream(random), "random.bin"))
        val truncated = header(fields = tinyEnQ5, padding = 0).copyOf(20)
        assertNull(WeightFileInspector.inspectWhisperGgml(stream(truncated)))
        assertNull(WeightFileInspector.inspectWeightFile(stream(ByteArray(0)), "empty.bin"))
    }

    @Test
    fun `GGUF and QNN context binaries named bin are not STT`() {
        val gguf = header(magic = 0x46554747, fields = intArrayOf(3, 0, 0, 0, 0))
        assertNull(WeightFileInspector.inspectWeightFile(stream(gguf), "model.bin"))
        // QNN context binaries carry their own (non-GGML) header.
        val qnnCtx = ByteArray(4096).also { b -> "QNNCTX".toByteArray().copyInto(b) }
        assertNull(WeightFileInspector.inspectWeightFile(stream(qnnCtx), "model.serialized.bin"))
        assertNull(WeightFileInspector.inspect(stream(qnnCtx), "part1_of_4.bin"))
    }

    @Test
    fun `scanDirectory lists a sidecar-less whisper bin as available STT`() {
        val dir = createTempDirectory("bindx-whisper-scan").toFile()
        try {
            File(dir, "ggml-tiny.en-q5_1.bin").writeBytes(header(fields = tinyEnQ5, padding = 4096))
            // Small file, large-v3 shape: tier must come from n_audio_layer, not the size band.
            File(dir, "enc.bin").writeBytes(header(fields = largeV3F16, padding = 4096))
            File(dir, "notes.bin").writeBytes(header(fields = legacyLlamaGgml, padding = 4096))
            File(dir, "model.serialized.bin").writeBytes(ByteArray(4096))

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(dir)
            val byFile = models.associateBy { it.fileUriString.substringAfterLast('/').substringAfterLast('\\') }

            val whisper = byFile.getValue("ggml-tiny.en-q5_1.bin")
            assertEquals(Modality.STT, whisper.modality)
            assertTrue(whisper.isAvailable)
            assertFalse(whisper.hasSidecar)
            assertEquals(ModelTier.NANO, whisper.tier)
            assertEquals(Modality.STT, whisper.modalitiesCsv)

            val large = byFile.getValue("enc.bin")
            assertEquals(Modality.STT, large.modality)
            assertEquals(ModelTier.LARGE, large.tier)
            assertFalse(large.hasSidecar)

            val legacy = byFile.getValue("notes.bin")
            assertEquals(Modality.UNCLASSIFIED, legacy.modality)
            assertFalse(legacy.isAvailable)

            val qnn = byFile.getValue("model.serialized.bin")
            assertFalse(qnn.modality == Modality.STT)
        } finally {
            dir.deleteRecursively()
        }
    }
}
