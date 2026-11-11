package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.runtime.storage.Lfm3Family.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live speech-in capability comes from the pack's bytes (SPEC STT-05.2): the weights GGUF names its chat
 * templates in `tokenizer.chat_templates`, which sits past the key `WeightFileInspector.inspectGguf` stops at,
 * so a separate pass reads it. LFM3-Audio ships `asr`; LFM3-Omni ships only `tts` and stays the whole-clip turn.
 */
class LiveAsrCapabilityTest {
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

    private fun arr(key: String, values: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(4) { putInt(8) })
        out.write(le(8) { putLong(values.size.toLong()) })
        values.forEach { out.write(str(it)) }
        return Kv(key, 9, out.toByteArray()).let { it.value }
    }

    private fun templates(vararg kvs: Kv): List<String> =
        WeightFileInspector.chatTemplates(ByteArrayInputStream(gguf(*kvs)), "LFM3-Audio-2B-Q4_K_M.gguf")

    @Test
    fun readsChatTemplatesPastTheFirstTokenizerKey() {
        // The real LFM3 order: general.architecture, then tokenizer.* keys, with chat_templates last (index 41
        // of 44 on the phone's file). The header scan stops at the first tokenizer key, so it never sees it.
        assertEquals(
            listOf("tts", "asr"),
            templates(
                s("general.architecture", "lfm3"),
                s("tokenizer.ggml.model", "gpt2"),
                s("tokenizer.ggml.eos_token_id_dummy", "1"),
                Kv("tokenizer.chat_templates", 9, arr("tokenizer.chat_templates", listOf("tts", "ASR"))),
            ),
        )
    }

    @Test
    fun absentKeyOrWrongFileTypeIsNoModesAndNeverThrows() {
        assertEquals(
            emptyList<String>(),
            templates(s("general.architecture", "lfm3"), s("tokenizer.ggml.model", "gpt2")),
        )
        assertEquals(
            emptyList<String>(),
            WeightFileInspector.chatTemplates(ByteArrayInputStream(byteArrayOf(1, 2, 3)), "model.gguf"),
        )
        assertEquals(
            emptyList<String>(),
            WeightFileInspector.chatTemplates(ByteArrayInputStream(gguf(s("general.architecture", "lfm3"))), "model.bin"),
        )
    }

    @Test
    fun everyVariantThatHearsStreamsAndTheRestDoNot() {
        // Capability is the encoder. Liquid's Omni modeling code implements transcribe_live with the same
        // [A x 12] text<|text_end|> layout as LFM3-Audio; only the named asr template is missing there.
        assertTrue(Lfm3Family.hearsLive(Variant.AUDIO))
        assertTrue(Lfm3Family.hearsLive(Variant.OMNI))
        assertFalse(Lfm3Family.hearsLive(Variant.TEXT))
        assertFalse(Lfm3Family.hearsLive(Variant.VL))
        assertFalse(Lfm3Family.hearsLive(null))
        assertEquals("Perform live ASR.", Lfm3Family.LIVE_ASR_PROMPT)
    }
}
