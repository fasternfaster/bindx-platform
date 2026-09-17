package org.bindx.runtime.storage

import android.content.Context
import org.bindx.core.Modality
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory

class SafModelLoaderTest {

    private val piperSidecarJson = """
        {
          "audio": { "sample_rate": 22050, "quality": "medium" },
          "espeak": { "voice": "en-us" },
          "phoneme_id_map": { "a": [14] },
          "piper_version": "1.0.0",
          "dataset": "lessac"
        }
    """.trimIndent()

    @Test
    fun `onnx json sidecar keys include the weight basename`() {
        val keys = ModelModalityClassifier.sidecarLookupKeys(
            id = "en_US-lessac-medium.onnx",
            jsonFileName = "en_US-lessac-medium.onnx.json"
        )
        assertTrue(keys.contains("en_US-lessac-medium"))
        assertTrue(keys.contains("en_US-lessac-medium.onnx"))
    }

    @Test
    fun `piper sidecar fields classify as TTS without using the filename`() {
        val modality = ModelModalityClassifier.classifyFromSidecar(JSONObject(piperSidecarJson))
        assertEquals(Modality.TTS, modality)
    }

    @Test
    fun `explicit sidecar modality is trusted`() {
        val json = JSONObject(
            """{"modality":"TEXT_LLM","engine":"LLAMA_CPP"}"""
        )
        assertEquals(Modality.TEXT_LLM, ModelModalityClassifier.classifyFromSidecar(json))
    }

    @Test
    fun `sidecar with no usable metadata does not guess a modality`() {
        assertNull(ModelModalityClassifier.classifyFromSidecar(JSONObject("{}")))
    }

    @Test
    fun `weights without sidecar or file metadata stay unclassified`() {
        assertEquals(
            Modality.UNCLASSIFIED,
            ModelModalityClassifier.resolveModality(null, null, hasProjector = false)
        )
        assertFalse(Modality.isUsable(Modality.UNCLASSIFIED))
    }

    @Test
    fun `gguf architecture in the weight file classifies as TEXT_LLM`() {
        val dir = createTempDirectory("aihub-gguf-scan").toFile()
        try {
            writeMinimalGguf(File(dir, "mystery-model.gguf"), "qwen2")
            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)
            assertEquals(1, models.size)
            assertEquals(Modality.TEXT_LLM, models[0].modality)
            assertTrue(models[0].isAvailable)
            assertFalse(models[0].hasSidecar)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory classifies from sidecar data and leaves bare onnx unavailable`() {
        val dir = createTempDirectory("aihub-piper-scan").toFile()
        try {
            File(dir, "en_US-lessac-medium.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "en_US-lessac-medium.onnx.json").writeText(piperSidecarJson)
            File(dir, "en_US-ryan-medium.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "en_US-ryan-medium.onnx.json").writeText(
                piperSidecarJson.replace("\"dataset\": \"lessac\"", "\"dataset\": \"ryan\"")
            )
            File(dir, "orphan-voice.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "piper-en_US-lessac-low.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "piper-en_US-lessac-low.json").writeText(
                """
                {
                  "name": "Piper Voice en_US Lessac",
                  "modality": "TTS",
                  "engine": "PIPER",
                  "tier": "NANO"
                }
                """.trimIndent()
            )
            File(dir, "qwen2.5-0.5b-instruct-q4_k_m.gguf").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "qwen2.5-0.5b-instruct-q4_k_m.json").writeText(
                """
                {
                  "id": "qwen2.5-0.5b-instruct-q4_k_m",
                  "display_name": "Qwen 2.5 0.5B Instruct",
                  "modality": "TEXT_LLM",
                  "tier": "NANO",
                  "engine": "LLAMA_CPP"
                }
                """.trimIndent()
            )

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)
            val byId = models.associateBy { it.modelId }

            assertEquals(Modality.TTS, byId.getValue("en_US-lessac-medium").modality)
            assertTrue(byId.getValue("en_US-lessac-medium").isAvailable)
            assertTrue(byId.getValue("en_US-lessac-medium").hasSidecar)

            assertEquals(Modality.TTS, byId.getValue("en_US-ryan-medium").modality)
            assertTrue(byId.getValue("en_US-ryan-medium").isAvailable)

            assertEquals(Modality.TTS, byId.getValue("piper-en_US-lessac-low").modality)
            assertEquals("Piper Voice en_US Lessac", byId.getValue("piper-en_US-lessac-low").displayName)

            assertEquals(Modality.TEXT_LLM, byId.getValue("qwen2.5-0.5b-instruct-q4_k_m").modality)
            assertEquals("Qwen 2.5 0.5B Instruct", byId.getValue("qwen2.5-0.5b-instruct-q4_k_m").displayName)

            val orphan = byId.getValue("orphan-voice")
            assertEquals(Modality.UNCLASSIFIED, orphan.modality)
            assertFalse(orphan.isAvailable)
            assertFalse(orphan.hasSidecar)
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun `dedupeFolderUris collapses file and content aliases of the same path`() {
        val fileUri = "file:///sdcard/Documents/LLM Models"
        val contentUri =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"
        val out = SafModelLoader.dedupeFolderUris(setOf(fileUri, contentUri))
        assertEquals(1, out.size)
        assertTrue(out.single().startsWith("content://"))
        assertEquals(
            SafModelLoader.normalizeFolderUriKey(fileUri),
            SafModelLoader.normalizeFolderUriKey(contentUri)
        )
        assertEquals(
            SafModelLoader.formatDisplayPath(fileUri),
            SafModelLoader.formatDisplayPath(contentUri)
        )
    }

    @Test
    fun `dedupeByDisplayLabel prefers content over file for identical labels`() {
        val fileUri = "file:///storage/emulated/0/Documents/LLM Models"
        val contentUri =
            "content://com.android.externalstorage.documents/tree/primary:Documents/LLM Models"
        val out = SafModelLoader.dedupeByDisplayLabel(listOf(fileUri, contentUri))
        assertEquals(1, out.size)
        assertTrue(out.single().startsWith("content://"))
    }

    @Test
    fun `removeFolderAliases drops every URI sharing the display path`() {
        val fileUri = "file:///sdcard/Documents/LLM Models"
        val contentUri =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"
        val other = "file:///sdcard/Documents/Other Models"
        val remaining = SafModelLoader.removeFolderAliases(setOf(fileUri, contentUri, other), fileUri)
        assertEquals(setOf(other), remaining)
    }

    @Test
    fun `dedupeFolderUris collapses alternate content tree encodings`() {
        val a = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"
        val b = "content://com.android.externalstorage.documents/tree/primary:Documents/LLM Models"
        val out = SafModelLoader.dedupeFolderUris(listOf(a, b))
        assertEquals(1, out.size)
    }

    private fun writeMinimalGguf(file: File, architecture: String) {
        val out = ByteArrayOutputStream()
        fun u32(v: Int) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v)
            out.write(buf.array())
        }
        fun u64(v: Long) {
            val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v)
            out.write(buf.array())
        }
        fun str(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            u64(bytes.size.toLong())
            out.write(bytes)
        }
        out.write("GGUF".toByteArray(Charsets.UTF_8))
        u32(3)
        u64(0)
        u64(1)
        str("general.architecture")
        u32(8)
        str(architecture)
        file.writeBytes(out.toByteArray())
    }

    @Test
    fun `parseContextWindow prefers context_length and n_ctx`() {
        assertEquals(
            8192,
            ModelModalityClassifier.parseContextWindow(
                JSONObject("""{"context_length": 8192}""")
            )
        )
        assertEquals(
            16384,
            ModelModalityClassifier.parseContextWindow(
                JSONObject("""{"n_ctx": 16384}""")
            )
        )
        assertEquals(
            4096,
            ModelModalityClassifier.parseContextWindow(
                JSONObject("""{"context_window": 4096, "context_length": 8192}""")
            )
        )
        assertEquals(
            0,
            ModelModalityClassifier.parseContextWindow(JSONObject("""{"context_window": 0}"""))
        )
    }

    @Test
    fun `modalitiesCsvFromSidecar supports array and any-to-any`() {
        val multi = ModelModalityClassifier.modalitiesCsvFromSidecar(
            JSONObject("""{"modalities": ["TEXT_LLM", "VISION"], "modality": "TEXT_LLM"}""")
        )
        assertTrue(multi.contains("TEXT_LLM"))
        assertTrue(multi.contains("VISION"))

        val omni = ModelModalityClassifier.modalitiesCsvFromSidecar(
            JSONObject("""{"modality": "TEXT_LLM", "omni": true}""")
        )
        assertTrue(omni.contains("ANY_TO_ANY"))
    }
}
