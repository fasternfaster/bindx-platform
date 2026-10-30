package org.bindx.runtime.storage

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Lfm3DepthManifestTest {
    private val soc = "SM8750"

    @Test
    fun `tts_rules keeps numbers and ignores unknown tokens`() {
        val dir = createTempDirectory("lfm3-tts-rules").toFile()
        try {
            val weights = File(dir, "model.gguf").apply { writeBytes(byteArrayOf(1)) }
            File(dir, "manifest.json").writeText(
                """{"manifest_version":1,"tts_rules":["numbers","acronyms"],"entry_points":{"weights":"model.gguf"}}""",
            )
            assertEquals("numbers", Lfm3DepthManifest.ttsRules(weights.toURI().toString()))
            File(dir, "manifest.json").writeText(
                """{"manifest_version":1,"entry_points":{"weights":"model.gguf"}}""",
            )
            assertEquals("", Lfm3DepthManifest.ttsRules(weights.toURI().toString()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `no manifest uses the gguf speech graph`() {
        val dir = createTempDirectory("lfm3-tts-none").toFile()
        try {
            val weights = File(dir, "model.gguf").apply { writeBytes(byteArrayOf(1)) }
            val choice = Lfm3DepthManifest.resolve(weights.toURI().toString(), null, soc)
            assertEquals(Lfm3DepthManifest.GGUF, choice.backend)
            assertNull(choice.directory)
            assertNull(choice.wrapper)
            assertNull(choice.error)
            assertNull(Lfm3DepthManifest.peek(weights.toURI().toString(), soc))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `declared bundle defaults to npu and a gguf override ignores the files`() {
        val dir = createTempDirectory("lfm3-tts-npu").toFile()
        try {
            writeBundle(dir, backend = null)
            val weights = File(dir, "model.gguf").toURI().toString()
            val bundled = Lfm3DepthManifest.resolve(weights, null, soc)
            assertEquals(Lfm3DepthManifest.NPU, bundled.backend)
            assertEquals(dir, bundled.directory)
            assertEquals("tts-sm8750.onnx", bundled.wrapper?.name)
            assertEquals("tts-sm8750.bin", bundled.contextBin?.name)
            assertNull(bundled.error)
            assertEquals(Lfm3DepthManifest.NPU, Lfm3DepthManifest.peek(weights, soc))

            val gguf = Lfm3DepthManifest.resolve(weights, Lfm3DepthManifest.GGUF, soc)
            assertEquals(Lfm3DepthManifest.GGUF, gguf.backend)
            assertNull(gguf.directory)
            assertNull(gguf.wrapper)
            assertNull(gguf.error)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `manifest backend gguf is the default until the switch asks for npu`() {
        val dir = createTempDirectory("lfm3-tts-gguf").toFile()
        try {
            writeBundle(dir, backend = "gguf")
            val weights = File(dir, "model.gguf").toURI().toString()
            val choice = Lfm3DepthManifest.resolve(weights, null, soc)
            assertEquals(Lfm3DepthManifest.GGUF, choice.backend)
            assertEquals(Lfm3DepthManifest.GGUF, Lfm3DepthManifest.peek(weights, soc))

            val npu = Lfm3DepthManifest.resolve(weights, Lfm3DepthManifest.HTP, soc)
            assertEquals(Lfm3DepthManifest.NPU, npu.backend)
            assertEquals(dir, npu.directory)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `npu without the context binary fails and does not invent a download path`() {
        val dir = createTempDirectory("lfm3-tts-missing").toFile()
        try {
            File(dir, "model.gguf").writeBytes(byteArrayOf(1))
            File(dir, "tts-sm8750.onnx").writeBytes("tts-sm8750.bin".toByteArray())
            File(dir, "manifest.json").writeText(
                """
                {"manifest_version":1,"tts_backend":"npu","entry_points":{"tts_sm8750":"tts-sm8750.onnx"}}
                """.trimIndent(),
            )
            val choice = Lfm3DepthManifest.resolve(File(dir, "model.gguf").toURI().toString(), null, soc)
            assertEquals(Lfm3DepthManifest.NPU, choice.backend)
            assertNull(choice.directory)
            assertTrue(choice.error!!.contains("tts-sm8750.bin"))
            assertTrue(!choice.error.contains("Download"))
            assertTrue(!choice.error.contains("depthformer"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a graph built for another chipset is not selected`() {
        val dir = createTempDirectory("lfm3-tts-other-soc").toFile()
        try {
            writeBundle(dir, backend = "npu", token = "sm8650")
            val weights = File(dir, "model.gguf").toURI().toString()
            assertNull(Lfm3DepthManifest.peek(weights, soc))
            val choice = Lfm3DepthManifest.resolve(weights, null, soc)
            assertEquals(Lfm3DepthManifest.NPU, choice.backend)
            assertNull(choice.wrapper)
            assertTrue(choice.error!!.contains("SM8750"))
            assertTrue(!choice.error.contains("sm8650"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a wrapper that still names model bin fails before open`() {
        val dir = createTempDirectory("lfm3-tts-stale-wrapper").toFile()
        try {
            File(dir, "model.gguf").writeBytes(byteArrayOf(1))
            File(dir, "tts-sm8750.onnx").writeBytes("./model.bin".toByteArray())
            File(dir, "tts-sm8750.bin").writeBytes(byteArrayOf(3))
            File(dir, "manifest.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "tts_backend": "npu",
                  "entry_points": {
                    "tts_sm8750": "tts-sm8750.onnx",
                    "tts_sm8750_context": "tts-sm8750.bin"
                  }
                }
                """.trimIndent(),
            )
            val choice = Lfm3DepthManifest.resolve(File(dir, "model.gguf").toURI().toString(), null, soc)
            assertEquals(Lfm3DepthManifest.NPU, choice.backend)
            assertNull(choice.wrapper)
            assertTrue(choice.error!!.contains("does not name tts-sm8750.bin"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun writeBundle(dir: File, backend: String?, token: String = "sm8750") {
        File(dir, "model.gguf").writeBytes(byteArrayOf(1))
        File(dir, "tts-$token.onnx").writeBytes("./tts-$token.bin".toByteArray())
        File(dir, "tts-$token.bin").writeBytes(byteArrayOf(3))
        val backendLine = if (backend == null) "" else "\"tts_backend\": \"$backend\","
        File(dir, "manifest.json").writeText(
            """
            {
              "manifest_version": 1,
              $backendLine
              "entry_points": {
                "weights": "model.gguf",
                "tts_$token": "tts-$token.onnx",
                "tts_${token}_context": "tts-$token.bin"
              }
            }
            """.trimIndent(),
        )
    }
}
