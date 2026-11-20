package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The chat template is read from the GGUF KV section. Tensor bytes are not part of the fixture. */
class GgufChatTemplateTest {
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

    private fun sources(bytes: ByteArray, name: String = "model.gguf") =
        WeightFileInspector.chatTemplateSources(ByteArrayInputStream(bytes), name)

    @Test
    fun readsBothTemplatesPastASkippedTokenizerString() {
        val read = sources(
            gguf(
                s("general.architecture", "llama"),
                s("tokenizer.ggml.model", "gpt2"),
                s("tokenizer.chat_template", "{{ messages }}"),
                s("tokenizer.chat_template.tool_use", "{{ tools }}"),
            ),
        )
        assertEquals("{{ messages }}", read?.defaultTemplate)
        assertEquals("{{ tools }}", read?.toolUseTemplate)
    }

    @Test
    fun aReadableHeaderWithoutTheKeysIsEmptyAndABadFileIsUnknown() {
        val empty = sources(gguf(s("general.architecture", "llama")))
        assertEquals("", empty?.defaultTemplate)
        assertEquals("", empty?.toolUseTemplate)
        assertNull(sources(byteArrayOf(1, 2, 3, 4)))
        assertNull(sources(gguf(s("general.architecture", "llama")), "model.bin"))
    }
}
