package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AttentionLayoutTest {
    @Test
    fun ggufLayerArraysDriveKvWithoutTheModelName() {
        val heads = layerHeads()
        val swa = layerSwa()
        val bytes = gguf {
            str("general.architecture", "liquid")
            u32("liquid.block_count", 24)
            u32("liquid.context_length", 262144)
            u32("liquid.embedding_length", 2048)
            u32("liquid.attention.head_count", 16)
            u32Array("liquid.attention.head_count_kv", heads)
            u32("liquid.attention.key_length", 128)
            u32("liquid.attention.sliding_window", 256)
            boolArray("liquid.attention.sliding_window_pattern", swa)
            u32("liquid.shortconv.l_cache", 7)
            str("tokenizer.ggml.model", "gpt2")
        }
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(bytes), "weights.gguf")
        val layout = AttentionLayout.fromGguf(info!!)!!
        val kv = layout.kvBytes(262144)
        assertTrue("kv=$kv", kv in 3_200_000_000L..3_300_000_000L)
        assertEquals(262144, layout.declaredContext)
        val full = layout.kvHeadsPerLayer.indices.count {
            layout.kvHeadsPerLayer[it] > 0 && !layout.slidingWindowPerLayer[it]
        }
        assertEquals(6, full)
    }

    @Test
    fun fullAttentionCountIgnoresTheFileName() {
        val bytes = gguf {
            str("general.architecture", "liquid")
            u32("liquid.block_count", 24)
            u32("liquid.embedding_length", 2048)
            u32("liquid.attention.head_count", 16)
            u32Array("liquid.attention.head_count_kv", layerHeads())
            u32("liquid.attention.key_length", 128)
            u32("liquid.attention.sliding_window", 256)
            boolArray("liquid.attention.sliding_window_pattern", layerSwa())
            u32("liquid.shortconv.l_cache", 7)
        }
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(bytes), "LFM3-Audio-2B-Q4_K_M.gguf")!!
        val layout = AttentionLayout.fromGguf(info)!!
        val full = layout.kvHeadsPerLayer.indices.count { layout.kvHeadsPerLayer[it] > 0 && !layout.slidingWindowPerLayer[it] }
        val swa = layout.slidingWindowPerLayer.count { it }
        val conv = layout.kvHeadsPerLayer.count { it == 0 }
        assertEquals(6, full)
        assertEquals(5, swa)
        assertEquals(13, conv)
    }

    @Test
    fun missingLayerKeysDoNotInventAHybridCache() {
        val bytes = gguf {
            str("general.architecture", "lfm3")
            u32("lfm3.context_length", 262144)
            u32("lfm3.embedding_length", 2048)
        }
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(bytes), "LFM3-Audio-2B.gguf")
        assertNull(AttentionLayout.fromGguf(info!!))
    }

    @Test
    fun manifestLlmBlockSuppliesTheSameGeometry() {
        val heads = JSONArray()
        val swa = JSONArray()
        layerHeads().forEach { heads.put(it) }
        layerSwa().forEach { swa.put(if (it) 1 else 0) }
        val json = JSONObject()
            .put("manifest_version", 1)
            .put(
                "llm",
                JSONObject()
                    .put("block_count", 24)
                    .put("embedding_length", 2048)
                    .put("context_length", 128000)
                    .put("attention.head_count_kv", heads)
                    .put("attention.key_length", 128)
                    .put("attention.sliding_window", 256)
                    .put("attention.sliding_window_pattern", swa)
                    .put("shortconv.l_cache", 7),
            )
        val layout = AttentionLayout.fromManifest(json)!!
        assertEquals(128000, layout.declaredContext)
        val full = layout.kvHeadsPerLayer.indices.count { layout.kvHeadsPerLayer[it] > 0 && !layout.slidingWindowPerLayer[it] }
        assertEquals(6, full)
        val dir = createTempDirectory("attn-manifest").toFile()
        try {
            File(dir, "manifest.json").writeText(json.toString())
            File(dir, "weights.gguf").writeBytes(ByteArray(32))
            val marker = File(dir, "not-a-model.bin").apply { writeBytes(byteArrayOf(0)) }
            val header = ModelWeightHeader.read(marker.absolutePath)
            val readBack = header.layout!!
            val fullFromFile = readBack.kvHeadsPerLayer.indices.count {
                readBack.kvHeadsPerLayer[it] > 0 && !readBack.slidingWindowPerLayer[it]
            }
            assertEquals(6, fullFromFile)
            assertEquals(128000, header.declaredContext)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Staged weight files, when present. The file name is not the geometry. */
    @Test
    fun stagedWeightsExposeHybridLayersFromTheHeader() {
        val root = listOf(File("models/LiquidAI"), File("../models/LiquidAI")).firstOrNull { it.isDirectory }
        assumeTrue("LFM weights not staged", root != null)
        val cases = listOf(
            "LFM3-1.7B-GGUF/LFM3-1.7B-QAD-Q4_0.gguf" to 262144,
            "LFM3-Audio-2B-GGUF/LFM3-Audio-2B-Q4_K_M.gguf" to 128000,
            "LFM3-Omni-2B-GGUF/LFM3-Omni-2B-Q4_K_M.gguf" to 128000,
            "LFM3-VL-2B-GGUF/LFM3-VL-2B-QAD-Q4_0.gguf" to 128000,
        )
        val staged = cases.mapNotNull { (rel, ctx) ->
            File(root, rel).takeIf { it.isFile }?.let { it to ctx }
        }
        assumeTrue("LFM weights not staged", staged.isNotEmpty())
        for ((file, ctx) in staged) {
            val info = FileInputStream(file).use { WeightFileInspector.inspectGgufInfo(it, file.name) }
            val layout = AttentionLayout.fromGguf(info!!)
            assertNotNull(file.name, layout)
            layout!!
            assertEquals(file.name, ctx, layout.declaredContext)
            val full = layout.kvHeadsPerLayer.indices.count {
                layout.kvHeadsPerLayer[it] > 0 && !layout.slidingWindowPerLayer[it]
            }
            assertEquals(file.name, 6, full)
            assertEquals(file.name, 5, layout.slidingWindowPerLayer.count { it })
            assertEquals(file.name, 13, layout.kvHeadsPerLayer.count { it == 0 })
            val expectedKv = if (ctx == 262144) 3_224_592_384L else 1_576_230_912L
            assertEquals(file.name, expectedKv, layout.kvBytes(ctx))
        }
    }

    private fun layerHeads(): List<Int> = layerKinds().map { if (it == "c") 0 else 4 }

    private fun layerSwa(): List<Boolean> = layerKinds().map { it == "s" }

    private fun layerKinds(): List<String> = listOf(
        "c", "c",
        "f", "c", "s", "c",
        "f", "c", "s", "c",
        "f", "c", "s", "c",
        "f", "c", "s", "c",
        "f", "c", "s", "c",
        "f", "c",
    )

    private fun gguf(fill: GgufWriter.() -> Unit): ByteArray {
        val writer = GgufWriter()
        writer.fill()
        return writer.bytes()
    }

    private class GgufWriter {
        private val out = ByteArrayOutputStream()
        private var pairs = 0

        fun str(key: String, value: String) {
            key(key)
            u32(8)
            writeString(value)
            pairs++
        }

        fun u32(key: String, value: Int) {
            key(key)
            u32(4)
            u32(value)
            pairs++
        }

        fun u32Array(key: String, values: List<Int>) {
            key(key)
            u32(9)
            u32(4)
            u64(values.size.toLong())
            values.forEach { u32(it) }
            pairs++
        }

        fun boolArray(key: String, values: List<Boolean>) {
            key(key)
            u32(9)
            u32(7)
            u64(values.size.toLong())
            values.forEach { out.write(if (it) 1 else 0) }
            pairs++
        }

        fun bytes(): ByteArray {
            val body = out.toByteArray()
            val header = ByteArrayOutputStream()
            header.write("GGUF".toByteArray(Charsets.UTF_8))
            putU32(header, 3)
            putU64(header, 0)
            putU64(header, pairs.toLong())
            header.write(body)
            return header.toByteArray()
        }

        private fun key(name: String) = writeString(name)

        private fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            u64(bytes.size.toLong())
            out.write(bytes)
        }

        private fun u32(value: Int) = putU32(out, value)

        private fun u64(value: Long) = putU64(out, value)

        private fun putU32(target: ByteArrayOutputStream, value: Int) {
            target.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        }

        private fun putU64(target: ByteArrayOutputStream, value: Long) {
            target.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
        }
    }
}
