package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufVisionCapsTest {
    private fun writeGgufString(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        val lenBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(bytes.size.toLong())
        out.write(lenBuf.array())
        out.write(bytes)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Long) {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt())
        out.write(buf.array())
    }

    private fun writeU64(out: ByteArrayOutputStream, v: Long) {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v)
        out.write(buf.array())
    }

    private fun buildGguf(entries: List<Pair<String, Any>>): ByteArray {
        val out = ByteArrayOutputStream()
        writeU32(out, 0x46554747L) // GGUF
        writeU32(out, 3L) // version
        writeU64(out, 0L) // tensor count
        writeU64(out, entries.size.toLong())
        for ((k, v) in entries) {
            writeGgufString(out, k)
            when (v) {
                is String -> {
                    writeU32(out, 8L) // GGUF_TYPE_STRING
                    writeGgufString(out, v)
                }
                is Boolean -> {
                    writeU32(out, 7L) // GGUF_TYPE_BOOL
                    out.write(if (v) 1 else 0)
                }
                is Int -> {
                    writeU32(out, 4L) // GGUF_TYPE_UINT32
                    writeU32(out, v.toLong())
                }
                is Long -> {
                    writeU32(out, 10L) // GGUF_TYPE_UINT64
                    writeU64(out, v)
                }
            }
        }
        return out.toByteArray()
    }

    @Test
    fun parsesLfm3StyleDynamicVisionMetadata() {
        val gguf = buildGguf(
            listOf(
                "general.architecture" to "clip",
                "clip.projector_type" to "lfm3vl",
                "clip.has_vision_encoder" to true,
                "clip.vision.projection_dim" to 2048,
                "clip.vision.patch_size" to 16,
                "clip.vision.spatial_merge_size" to 2,
                "clip.vision.image_min_pixels" to 65_536,
                "clip.vision.image_max_pixels" to 16_777_216,
            ),
        )
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(gguf), "mmproj.gguf")
        assertNotNull(info)
        val geom = GgufVisionCaps.fromGgufInfo(info!!)
        assertNotNull(geom)
        assertTrue(geom!!.isDynamicTokenBudget)
        assertEquals(32, geom.patchPx)
        assertEquals(64, geom.minTokens)
        assertEquals(16384, geom.maxTokens)
    }

    @Test
    fun parsesQwen25VlStyleMetadata() {
        val gguf = buildGguf(
            listOf(
                "general.architecture" to "clip",
                "clip.projector_type" to "qwen25vl",
                "clip.has_vision_encoder" to true,
                "clip.vision.patch_size" to 14,
                "clip.vision.spatial_merge_size" to 2,
                "clip.vision.image_min_pixels" to 256 * 28 * 28,
                "clip.vision.image_max_pixels" to 1280 * 28 * 28,
            ),
        )
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(gguf), "mmproj.gguf")!!
        val geom = GgufVisionCaps.fromGgufInfo(info)!!
        assertEquals(28, geom.patchPx)
        assertEquals(256, geom.minTokens)
        assertEquals(1280, geom.maxTokens)
    }

    @Test
    fun parsesGemma4StyleMetadataWithProjScaleFactor() {
        val gguf = buildGguf(
            listOf(
                "general.architecture" to "clip",
                "clip.projector_type" to "gemma4v",
                "clip.has_vision_encoder" to true,
                "clip.vision.patch_size" to 16,
                "clip.vision.proj_scale_factor" to 3,
            ),
        )
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(gguf), "mmproj.gguf")!!
        val geom = GgufVisionCaps.fromGgufInfo(info)!!
        assertTrue(geom.isDynamicTokenBudget)
        assertEquals(48, geom.patchPx)
        assertEquals(70, geom.minTokens)
        assertEquals(1120, geom.maxTokens)
    }

    @Test
    fun parsesFixedSizeClipEncoder() {
        val gguf = buildGguf(
            listOf(
                "general.architecture" to "clip",
                "clip.projector_type" to "mlp",
                "clip.has_vision_encoder" to true,
                "clip.vision.patch_size" to 14,
                "clip.vision.image_size" to 336,
            ),
        )
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(gguf), "mmproj.gguf")!!
        val geom = GgufVisionCaps.fromGgufInfo(info)!!
        assertEquals(false, geom.isDynamicTokenBudget)
        assertEquals(336, geom.imageSize)
    }

    @Test
    fun returnsNullWithoutPatchSize() {
        val gguf = buildGguf(
            listOf(
                "general.architecture" to "llama",
            ),
        )
        val info = WeightFileInspector.inspectGgufInfo(ByteArrayInputStream(gguf), "base.gguf")!!
        assertNull(GgufVisionCaps.fromGgufInfo(info))
    }
}
