package org.bindx.runtime.storage

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafModelLoaderTest {
    private val piperSidecarJson =
        """
        {
          "audio": { "sample_rate": 22050, "quality": "medium" },
          "espeak": { "voice": "en-us" },
          "phoneme_id_map": { "a": [14] },
          "piper_version": "1.0.0",
          "dataset": "lessac"
        }
        """.trimIndent()

    @Test
    fun `onnx json sidecar does not strip onnx stem without bindx json`() {
        val keys =
            ModelModalityClassifier.sidecarLookupKeys(
                id = "en_US-lessac-medium.onnx",
                jsonFileName = "en_US-lessac-medium.onnx.json",
            )
        assertTrue(keys.contains("en_US-lessac-medium.onnx"))
        assertFalse(keys.contains("en_US-lessac-medium"))
    }

    @Test
    fun `raw piper phoneme json without engine or modality does not sniff as TTS`() {
        assertNull(ModelModalityClassifier.classifyFromSidecar(JSONObject(piperSidecarJson)))
        assertEquals(
            Modality.TTS,
            ModelModalityClassifier.classifyFromSidecar(JSONObject("""{"engine":"PIPER"}""")),
        )
    }

    @Test
    fun `explicit sidecar modality is trusted`() {
        val json =
            JSONObject(
                """{"modality":"TEXT_LLM","engine":"LLAMA_CPP"}""",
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
            ModelModalityClassifier.resolveModality(null, null, hasProjector = false),
        )
        assertFalse(Modality.isUsable(Modality.UNCLASSIFIED))
    }

    @Test
    fun `gguf architecture in the weight file classifies as TEXT_LLM`() {
        val dir = createTempDirectory("bindx-gguf-scan").toFile()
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
    fun `scanDirectory ingests piper manifest packs and leaves bare or legacy onnx ungrouped`() {
        val dir = createTempDirectory("bindx-piper-scan").toFile()
        try {
            val lessacDir = File(dir, "piper-lessac").apply { mkdirs() }
            File(lessacDir, "en_US-lessac-medium.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(lessacDir, "en_US-lessac-medium.onnx.json").writeText(piperSidecarJson)
            File(lessacDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "en_US-lessac-medium",
                  "display_name": "Piper Lessac Medium",
                  "modality": "TTS",
                  "tier": "NANO",
                  "engine": "PIPER",
                  "entry_points": {
                    "model": "en_US-lessac-medium.onnx",
                    "config": "en_US-lessac-medium.onnx.json"
                  }
                }
                """.trimIndent(),
            )

            // Bare .onnx + .onnx.json without bindx.json must NOT sniff as TTS (no legacy fallback)
            File(dir, "unmanifested-ryan.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "unmanifested-ryan.onnx.json").writeText(piperSidecarJson)
            File(dir, "orphan-voice.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))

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
                """.trimIndent(),
            )

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)
            val byId = models.associateBy { it.modelId }

            val lessac = byId.getValue("en_US-lessac-medium")
            assertEquals(Modality.TTS, lessac.modality)
            assertTrue(lessac.isAvailable)
            assertTrue(lessac.hasSidecar)
            assertTrue("Piper entity URI must target the .onnx weights", lessac.fileUriString.endsWith("en_US-lessac-medium.onnx"))

            assertEquals(Modality.TEXT_LLM, byId.getValue("qwen2.5-0.5b-instruct-q4_k_m").modality)
            assertEquals("Qwen 2.5 0.5B Instruct", byId.getValue("qwen2.5-0.5b-instruct-q4_k_m").displayName)

            val legacyRyan = byId.getValue("unmanifested-ryan")
            assertEquals(Modality.UNCLASSIFIED, legacyRyan.modality)
            assertFalse(legacyRyan.isAvailable)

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
            SafModelLoader.normalizeFolderUriKey(contentUri),
        )
        assertEquals(
            SafModelLoader.formatDisplayPath(fileUri),
            SafModelLoader.formatDisplayPath(contentUri),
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

    private fun writeMinimalGguf(
        file: File,
        architecture: String,
    ) {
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
                JSONObject("""{"context_length": 8192}"""),
            ),
        )
        assertEquals(
            16384,
            ModelModalityClassifier.parseContextWindow(
                JSONObject("""{"n_ctx": 16384}"""),
            ),
        )
        assertEquals(
            4096,
            ModelModalityClassifier.parseContextWindow(
                JSONObject("""{"context_window": 4096, "context_length": 8192}"""),
            ),
        )
        assertEquals(
            0,
            ModelModalityClassifier.parseContextWindow(JSONObject("""{"context_window": 0}""")),
        )
    }

    @Test
    fun `modalitiesCsvFromSidecar supports array and any-to-any`() {
        val multi =
            ModelModalityClassifier.modalitiesCsvFromSidecar(
                JSONObject("""{"modalities": ["TEXT_LLM", "VISION"], "modality": "TEXT_LLM"}"""),
            )
        assertTrue(multi.contains("TEXT_LLM"))
        assertTrue(multi.contains("VISION"))

        val omni =
            ModelModalityClassifier.modalitiesCsvFromSidecar(
                JSONObject("""{"modality": "TEXT_LLM", "omni": true}"""),
            )
        assertTrue(omni.contains("ANY_TO_ANY"))
    }

    @Test
    fun `geniex multi-part bin files aggregate via canonical bindx json`() {
        val dir = createTempDirectory("bindx-qwen-scan").toFile()
        try {
            val qwenSubdir = File(dir, "qwen3_4b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite")
            qwenSubdir.mkdirs()

            File(qwenSubdir, "part1_of_4.bin").apply { writeBytes(ByteArray(1000)) }
            File(qwenSubdir, "part2_of_4.bin").apply { writeBytes(ByteArray(800)) }
            File(qwenSubdir, "part3_of_4.bin").apply { writeBytes(ByteArray(800)) }
            File(qwenSubdir, "part4_of_4.bin").apply { writeBytes(ByteArray(1400)) }

            val genieCfg = File(qwenSubdir, "genie_config.json").apply {
                writeText("""{"dialog":{"context":{"size":4096}}}""")
            }
            val manifest = File(qwenSubdir, "bindx.json").apply {
                writeText(
                    """
                    {
                      "manifest_version": 1,
                      "id": "qwen3_4b",
                      "display_name": "Qwen3-4B",
                      "modality": "TEXT_LLM",
                      "engine": "GENIE_QAIRT",
                      "context_window": 4096,
                      "entry_points": {
                        "config": "genie_config.json",
                        "part_1": "part1_of_4.bin",
                        "part_2": "part2_of_4.bin",
                        "part_3": "part3_of_4.bin",
                        "part_4": "part4_of_4.bin"
                      }
                    }
                    """.trimIndent(),
                )
            }

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val qwen = models[0]
            assertEquals("qwen3_4b", qwen.modelId)
            assertEquals("Qwen3-4B", qwen.displayName)
            assertEquals(Modality.TEXT_LLM, qwen.modality)
            assertEquals(4000L + genieCfg.length() + manifest.length(), qwen.sizeBytes)
            assertEquals(4096, qwen.contextWindow)
            assertTrue(qwen.hasSidecar)
            assertTrue(qwen.fileUriString.contains("qwen3_4b"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `gguf multi-part shards aggregate into a single model`() {
        val dir = createTempDirectory("bindx-gguf-shards").toFile()
        try {
            val shard1 = File(dir, "llama-3-8b-instruct.Q4_K_M-00001-of-00002.gguf").apply { writeBytes(ByteArray(5000)) }
            val shard2 = File(dir, "llama-3-8b-instruct.Q4_K_M-00002-of-00002.gguf").apply { writeBytes(ByteArray(4500)) }

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals("llama-3-8b-instruct.Q4_K_M-00001-of-00002", model.modelId)
            assertEquals(9500L, model.sizeBytes)
            assertTrue(model.fileUriString.endsWith("00001-of-00002.gguf"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `subfolder multi-part shards do not overwrite sibling standalone models`() {
        val rootDir = createTempDirectory("bindx-mixed-models").toFile()
        try {
            // Sibling root models
            File(rootDir, "gemma-4-E2B_q4_0-it.gguf").apply { writeBytes(ByteArray(1000)) }
            File(rootDir, "Bonsai-1.7B-Q1_0.gguf").apply { writeBytes(ByteArray(1200)) }
            File(rootDir, "Bonsai-1.7B-Q1_0.json").apply {
                writeText("""{"id":"bonsai-1.7b","display_name":"Bonsai 1.7B","modality":"TEXT_LLM"}""")
            }

            // Subfolder with 4-part GenieX manifest pack
            val subDir = File(rootDir, "qwen3_4b-geniex_qairt-w4a16").apply { mkdirs() }
            val manifest = File(subDir, "bindx.json").apply {
                writeText(
                    """
                    {
                      "manifest_version": 1,
                      "id": "qwen3_4b",
                      "display_name": "Qwen3-4B",
                      "modality": "TEXT_LLM",
                      "engine": "GENIE_QAIRT",
                      "entry_points": {
                        "part_1": "part1_of_4.bin",
                        "part_2": "part2_of_4.bin",
                        "part_3": "part3_of_4.bin",
                        "part_4": "part4_of_4.bin"
                      }
                    }
                    """.trimIndent(),
                )
            }
            File(subDir, "part1_of_4.bin").apply { writeBytes(ByteArray(2000)) }
            File(subDir, "part2_of_4.bin").apply { writeBytes(ByteArray(2000)) }
            File(subDir, "part3_of_4.bin").apply { writeBytes(ByteArray(2000)) }
            File(subDir, "part4_of_4.bin").apply { writeBytes(ByteArray(2000)) }

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            // Should emit 3 models: gemma, bonsai, and the aggregated qwen3_4b
            assertEquals(3, models.size)

            val gemma = models.find { it.displayName.contains("gemma", ignoreCase = true) }
            assertNotNull(gemma)
            assertEquals("gemma-4-E2B_q4_0-it", gemma!!.modelId)

            val bonsai = models.find { it.modelId == "bonsai-1.7b" }
            assertNotNull(bonsai)
            assertEquals("Bonsai 1.7B", bonsai!!.displayName)

            val qwen = models.find { it.modelId == "qwen3_4b" }
            assertNotNull(qwen)
            assertEquals("Qwen3-4B", qwen!!.displayName)
            assertEquals(8000L + manifest.length(), qwen.sizeBytes)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `applyUserOverrides respects disabled models preference`() {
        val context = mockk<Context>()
        val namePrefs = mockk<SharedPreferences>(relaxed = true)
        val classPrefs = mockk<SharedPreferences>(relaxed = true)
        val disabledPrefs = mockk<SharedPreferences>()

        val hubNames = mockk<SharedPreferences>(relaxed = true)
        every { context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE) } returns namePrefs
        every { context.getSharedPreferences("ai_hub_model_display_names", Context.MODE_PRIVATE) } returns hubNames
        every { context.getSharedPreferences(SafModelLoader.PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE) } returns classPrefs
        every { context.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE) } returns disabledPrefs

        every { namePrefs.getString(any(), any()) } returns null
        every { hubNames.getString(any(), any()) } returns null
        every { classPrefs.getString(any(), any()) } returns null

        every { disabledPrefs.contains("disabled-model") } returns true
        every { disabledPrefs.getBoolean("disabled-model", false) } returns true
        every { disabledPrefs.contains("enabled-model") } returns false

        val loader = SafModelLoader(context)
        val input =
            listOf(
                org.bindx.runtime.data.db.LocalModelEntity(
                    modelId = "disabled-model",
                    displayName = "Disabled Model",
                    modality = Modality.TEXT_LLM,
                    tier = "NANO",
                    contextWindow = 2048,
                    fileUriString = "file:///models/disabled.gguf",
                    sizeBytes = 1000L,
                    isAvailable = true,
                ),
                org.bindx.runtime.data.db.LocalModelEntity(
                    modelId = "enabled-model",
                    displayName = "Enabled Model",
                    modality = Modality.TEXT_LLM,
                    tier = "NANO",
                    contextWindow = 2048,
                    fileUriString = "file:///models/enabled.gguf",
                    sizeBytes = 1000L,
                    isAvailable = true,
                ),
            )

        val output = loader.applyUserOverrides(input)
        assertFalse(output.first { it.modelId == "disabled-model" }.isAvailable)
        assertTrue(output.first { it.modelId == "enabled-model" }.isAvailable)
    }

    @Test
    fun `applyUserOverrides keeps a rename stored by the model dialog`() {
        val context = mockk<Context>()
        val namePrefs = mockk<SharedPreferences>()
        val hubNames = mockk<SharedPreferences>()
        val classPrefs = mockk<SharedPreferences>(relaxed = true)
        val disabledPrefs = mockk<SharedPreferences>(relaxed = true)

        every { context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE) } returns namePrefs
        every { context.getSharedPreferences("ai_hub_model_display_names", Context.MODE_PRIVATE) } returns hubNames
        every { context.getSharedPreferences(SafModelLoader.PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE) } returns classPrefs
        every { context.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE) } returns disabledPrefs
        every { namePrefs.getString("name_qwen-slice", null) } returns null
        every { hubNames.getString("name_qwen-slice", null) } returns "Qwen 4"
        every { classPrefs.getString(any(), any()) } returns null
        every { disabledPrefs.contains(any()) } returns false

        val loader = SafModelLoader(context)
        val output = loader.applyUserOverrides(
            listOf(
                org.bindx.runtime.data.db.LocalModelEntity(
                    modelId = "qwen-slice",
                    displayName = "Qwen4 35B A3B UD IQ2 XS 00001 of 00002",
                    modality = Modality.TEXT_LLM,
                    tier = "PLATFORM_NATIVE",
                    contextWindow = 8192,
                    fileUriString = "file:///models/shard.gguf",
                    sizeBytes = 1000L,
                    isAvailable = true,
                ),
            ),
        )
        assertEquals("Qwen 4", output.single().displayName)
    }

    private fun writeMinimalLiteRtLm(
        file: File,
        vision: Boolean = false,
        audio: Boolean = false,
    ) {
        val out = ByteArrayOutputStream()

        fun u32(v: Int) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v)
            out.write(buf.array())
        }

        fun u64(v: Long) {
            val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v)
            out.write(buf.array())
        }

        // Header: 32 bytes
        out.write("LITERTLM".toByteArray(Charsets.US_ASCII))
        u32(1) // version
        u32(5) // flags/subgraph count
        u64(0) // offset to metadata

        // Metadata payload
        val metaStrings = mutableListOf("tf_lite_prefill_decode", "tf_lite_embedder", "The ODML Authors")
        if (vision) {
            metaStrings.add("tf_lite_vision_encoder")
            metaStrings.add("tf_lite_vision_adapter")
        }
        if (audio) {
            metaStrings.add("tf_lite_audio_encoder_hw")
        }
        val metaBytes = metaStrings.joinToString(" ").toByteArray(Charsets.UTF_8)
        u64(metaBytes.size.toLong()) // metadata length
        out.write(metaBytes)

        file.writeBytes(out.toByteArray())
    }

    private fun writeMinimalZipLiteRt(
        file: File,
        vision: Boolean = false,
    ) {
        val out = java.io.FileOutputStream(file)
        val zos = java.util.zip.ZipOutputStream(out)
        zos.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
        zos.write("{}".toByteArray(Charsets.UTF_8))
        zos.closeEntry()
        zos.putNextEntry(java.util.zip.ZipEntry("prefill_decode.tflite"))
        zos.write(byteArrayOf(1, 2, 3))
        zos.closeEntry()
        if (vision) {
            zos.putNextEntry(java.util.zip.ZipEntry("vision_encoder.tflite"))
            zos.write(byteArrayOf(4, 5, 6))
            zos.closeEntry()
        }
        zos.close()
    }

    @Test
    fun `scanning multimodal litertlm tags VISION and TEXT_LLM with null pairedProjectorUriString`() {
        val dir = createTempDirectory("bindx-litertlm-multimodal").toFile()
        try {
            val modelFile = File(dir, "gemma-4-E2B-it.litertlm")
            writeMinimalLiteRtLm(modelFile, vision = true)

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.TEXT_LLM, model.modality)
            assertTrue("Expected modalitiesCsv to contain VISION: ${model.modalitiesCsv}", model.modalitiesCsv.contains(Modality.VISION))
            assertTrue(
                "Expected modalitiesCsv to contain TEXT_LLM: ${model.modalitiesCsv}",
                model.modalitiesCsv.contains(Modality.TEXT_LLM),
            )
            assertNull("Monolithic .litertlm must have null pairedProjectorUriString", model.pairedProjectorUriString)
            assertTrue(model.isAvailable)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanning text only litertlm tags strictly TEXT_LLM`() {
        val dir = createTempDirectory("bindx-litertlm-textonly").toFile()
        try {
            val modelFile = File(dir, "gemma-2-2b-it.litertlm")
            writeMinimalLiteRtLm(modelFile, vision = false)

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.TEXT_LLM, model.modality)
            assertFalse("Text-only model must not contain VISION: ${model.modalitiesCsv}", model.modalitiesCsv.contains(Modality.VISION))
            assertNull("Monolithic .litertlm must have null pairedProjectorUriString", model.pairedProjectorUriString)
            assertTrue(model.isAvailable)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanning zip based multimodal litertlm tags VISION and TEXT_LLM`() {
        val dir = createTempDirectory("bindx-litertlm-zip").toFile()
        try {
            val modelFile = File(dir, "multimodal_task.litertlm")
            writeMinimalZipLiteRt(modelFile, vision = true)

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.TEXT_LLM, model.modality)
            assertTrue("Expected modalitiesCsv to contain VISION: ${model.modalitiesCsv}", model.modalitiesCsv.contains(Modality.VISION))
            assertNull("Monolithic .litertlm must have null pairedProjectorUriString", model.pairedProjectorUriString)
            assertTrue(model.isAvailable)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanning unparseable litertlm without header tags UNCLASSIFIED and not available`() {
        val dir = createTempDirectory("bindx-litertlm-corrupt").toFile()
        try {
            val modelFile = File(dir, "corrupt.litertlm")
            modelFile.writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.UNCLASSIFIED, model.modality)
            assertFalse(model.isAvailable)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `huggingface model_index json classifies as TEXT_TO_IMAGE`() {
        val hfJson =
            JSONObject(
                """
                {
                  "_class_name": "StableDiffusionPipeline",
                  "_diffusers_version": "0.24.0.dev0",
                  "scheduler": ["diffusers", "EulerDiscreteScheduler"],
                  "unet": ["diffusers", "UNet2DConditionModel"]
                }
                """.trimIndent(),
            )
        val modality = ModelModalityClassifier.classifyFromSidecar(hfJson)
        assertEquals(Modality.TEXT_TO_IMAGE, modality)
    }

    @Test
    fun `huggingface pipeline_tag text-to-image classifies as TEXT_TO_IMAGE`() {
        val hfJson =
            JSONObject(
                """{"pipeline_tag": "text-to-image"}""",
            )
        val modality = ModelModalityClassifier.classifyFromSidecar(hfJson)
        assertEquals(Modality.TEXT_TO_IMAGE, modality)
    }

    @Test
    fun `scanDirectory with model_index json identifies diffusion model and assigns STABLE_DIFFUSION_CPP engine`() {
        val dir = createTempDirectory("bindx-sd-scan").toFile()
        try {
            File(dir, "model_index.json").writeText(
                """
                {
                  "_class_name": "StableDiffusionPipeline",
                  "_diffusers_version": "0.24.0.dev0"
                }
                """.trimIndent(),
            )
            File(dir, "sd_turbo-f16-q4_0.gguf").writeBytes(byteArrayOf(0, 1, 2, 3))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.TEXT_TO_IMAGE, model.modality)
            assertTrue(model.isAvailable)
            assertTrue(model.hasSidecar)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `qualcomm ai hub metadata with use_case Image Generation classifies as Modality IMAGE_DIFFUSION`() {
        val json =
            JSONObject(
                """
                {
                  "model_id": "stable_diffusion_v1_5",
                  "model_name": "Stable-Diffusion-v1.5",
                  "runtime": "qnn_context_binary",
                  "precision": "w8a16",
                  "use_case": "Image Generation",
                  "model_files": {
                    "text_encoder.bin": {},
                    "unet.bin": {},
                    "vae.bin": {}
                  }
                }
                """.trimIndent(),
            )
        val modality = ModelModalityClassifier.classifyFromSidecar(json)
        assertEquals(Modality.IMAGE_DIFFUSION, modality)
    }

    @Test
    fun `scanDirectory indexes QNN diffusion bundle strictly from bindx json and rejects metadata json only`() {
        val dir = createTempDirectory("bindx-qnn-sd-canonical-scan").toFile()
        try {
            val packDir = File(dir, "sd15-canonical").apply { mkdirs() }
            val manifest = File(packDir, "bindx.json").apply {
                writeText(
                    """
                    {
                      "manifest_version": 1,
                      "id": "stable_diffusion_v1_5",
                      "display_name": "Stable-Diffusion-v1.5",
                      "modality": "TEXT_TO_IMAGE",
                      "engine": "QNN",
                      "entry_points": {
                        "text_encoder": "text_encoder.bin",
                        "unet": "unet.bin",
                        "vae": "vae.bin"
                      }
                    }
                    """.trimIndent(),
                )
            }
            File(packDir, "text_encoder.bin").writeBytes(byteArrayOf(1, 2, 3))
            File(packDir, "unet.bin").writeBytes(byteArrayOf(4, 5, 6))
            File(packDir, "vae.bin").writeBytes(byteArrayOf(7, 8, 9))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(dir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals(Modality.TEXT_TO_IMAGE, model.modality)
            assertTrue(model.isAvailable)
            assertTrue(model.hasSidecar)
            assertEquals("Stable-Diffusion-v1.5", model.displayName)
            assertEquals("stable_diffusion_v1_5", model.modelId)
            assertEquals(9L + manifest.length(), model.sizeBytes)

            // Legacy folder with metadata.json only (no bindx.json) must NOT group as a QNN diffusion pack
            val legacyDir = createTempDirectory("bindx-qnn-legacy-only").toFile()
            try {
                File(legacyDir, "metadata.json").writeText(
                    """
                    {
                      "model_id": "stable_diffusion_v1_5",
                      "model_name": "Stable-Diffusion-v1.5",
                      "runtime": "qnn_context_binary",
                      "use_case": "Image Generation",
                      "model_files": {"text_encoder.bin":{},"unet.bin":{},"vae.bin":{}}
                    }
                    """.trimIndent(),
                )
                File(legacyDir, "text_encoder.bin").writeBytes(byteArrayOf(1, 2, 3))
                File(legacyDir, "unet.bin").writeBytes(byteArrayOf(4, 5, 6))
                File(legacyDir, "vae.bin").writeBytes(byteArrayOf(7, 8, 9))

                val legacyModels = loader.scanDirectory(legacyDir)
                assertTrue(legacyModels.none { it.modality == Modality.TEXT_TO_IMAGE || it.modality == Modality.IMAGE_DIFFUSION })
            } finally {
                legacyDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory with phonon manifest pack indexes as atomic TEXT_TO_SPEECH model without orphan subgraphs`() {
        val rootDir = createTempDirectory("bindx-manifest-scan").toFile()
        try {
            val packDir = File(rootDir, "phonon-31m-en").apply { mkdirs() }
            val voicesDir = File(packDir, "voices").apply { mkdirs() }

            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "phonon-31m-en",
                  "display_name": "Phonon 31M (Flow-Matching)",
                  "modality": "TEXT_TO_SPEECH",
                  "tier": "NANO",
                  "engine": "PHONON_ONNX",
                  "sample_rate": 24000,
                  "entry_points": {
                    "flow_lm": "flow_lm.onnx",
                    "mimi_decoder": "mimi_decoder.onnx",
                    "tokenizer": "tokenizer.json",
                    "default_voice": "voices/default-voice.safetensors"
                  },
                  "voices_dir": "voices",
                  "ram_required_mb": 140,
                  "hardware_target": "CPU_NEON"
                }
                """.trimIndent(),
            )
            File(packDir, "flow_lm.onnx").writeBytes(ByteArray(100) { 1 })
            File(packDir, "mimi_decoder.onnx").writeBytes(ByteArray(50) { 2 })
            File(packDir, "tokenizer.json").writeBytes(ByteArray(20) { 3 })
            File(packDir, "config.json").writeBytes(ByteArray(10) { 4 })
            File(voicesDir, "default-voice.safetensors").writeBytes(ByteArray(30) { 5 })

            // Unrelated model next to the pack
            File(rootDir, "tiny.gguf").writeBytes(byteArrayOf(0, 1, 2))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            // Exactly 2 models: phonon-31m-en and tiny.gguf; subgraphs must be suppressed
            assertEquals(2, models.size)
            val phonon = models.firstOrNull { it.modelId == "phonon-31m-en" }
            assertNotNull(phonon)
            assertEquals("Phonon 31M (Flow-Matching)", phonon!!.displayName)
            assertEquals(Modality.TTS, phonon.modality)
            assertEquals(ModelTier.NANO, phonon.tier)
            assertTrue(phonon.isAvailable)
            assertTrue(phonon.hasSidecar)
            assertEquals(Modality.TTS, phonon.modalitiesCsv)
            assertTrue("Total size must include all files in pack", phonon.sizeBytes >= 210L)

            // Assert no orphan subgraphs leaked
            assertNull(models.firstOrNull { it.modelId.contains("flow_lm") })
            assertNull(models.firstOrNull { it.modelId.contains("mimi_decoder") })
            assertNull(models.firstOrNull { it.modelId.contains("default-voice") })
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory with incomplete manifest pack marks isAvailable false with missing components in displayName`() {
        val rootDir = createTempDirectory("bindx-manifest-incomplete-scan").toFile()
        try {
            val packDir = File(rootDir, "phonon-40m").apply { mkdirs() }
            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "phonon-40m",
                  "display_name": "Phonon 40M",
                  "modality": "TEXT_TO_SPEECH",
                  "tier": "NANO",
                  "engine": "PHONON_ONNX",
                  "sample_rate": 24000,
                  "entry_points": {
                    "flow_lm": "flow_lm.onnx",
                    "mimi_decoder": "mimi_decoder.onnx"
                  }
                }
                """.trimIndent(),
            )
            File(packDir, "flow_lm.onnx").writeBytes(ByteArray(100) { 1 })
            // Missing mimi_decoder.onnx

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            assertEquals(1, models.size)
            val phonon = models[0]
            assertEquals("phonon-40m", phonon.modelId)
            assertFalse(phonon.isAvailable)
            assertEquals(Modality.UNCLASSIFIED, phonon.modality)
            assertTrue(phonon.displayName.contains("missing mimi_decoder.onnx"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `llama manifest keeps the weights gguf and hides the bundled tts graph`() {
        val rootDir = createTempDirectory("bindx-llama-manifest").toFile()
        try {
            val packDir = File(rootDir, "LFM3-Audio-2B-GGUF").apply { mkdirs() }
            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "entry_points": {
                    "weights": "LFM3-Audio-2B-Q4_K_M.gguf",
                    "tts_sm8750": "tts-sm8750.onnx",
                    "tts_sm8750_context": "tts-sm8750.bin"
                  }
                }
                """.trimIndent(),
            )
            File(packDir, "LFM3-Audio-2B-Q4_K_M.gguf").writeBytes(ByteArray(10))
            File(packDir, "mmproj-LFM3-Audio-2B-F16.gguf").writeBytes(ByteArray(4))
            File(packDir, "tts-sm8750.onnx").writeBytes(ByteArray(3))
            File(packDir, "tts-sm8750.bin").writeBytes(ByteArray(5))

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(rootDir)

            assertEquals(1, models.size)
            val model = models[0]
            assertEquals("LFM3-Audio-2B-Q4_K_M", model.modelId)
            assertTrue(model.fileUriString.endsWith("LFM3-Audio-2B-Q4_K_M.gguf"))
            assertTrue(model.pairedProjectorUriString?.endsWith("mmproj-LFM3-Audio-2B-F16.gguf") == true)
            assertEquals(10L + 4L + 3L + 5L + File(packDir, "bindx.json").length(), model.sizeBytes)
            assertNull(models.firstOrNull { it.fileUriString.endsWith(".onnx") || it.fileUriString.endsWith(".bin") })
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `llama manifest with a missing weights file does not hide the gguf or emit a directory pack`() {
        val rootDir = createTempDirectory("bindx-llama-manifest-typo").toFile()
        try {
            val packDir = File(rootDir, "LFM3-Audio-2B-GGUF").apply { mkdirs() }
            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "pack",
                  "engine": "LLAMA_CPP",
                  "entry_points": { "weights": "missing.gguf" }
                }
                """.trimIndent(),
            )
            File(packDir, "LFM3-Audio-2B-Q4_K_M.gguf").writeBytes(ByteArray(8))

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(rootDir)

            assertEquals(1, models.size)
            assertTrue(models[0].fileUriString.endsWith("LFM3-Audio-2B-Q4_K_M.gguf"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `arbitrary or invalid json beside litertlm bundle does not crash or emit model classification error`() {
        val rootDir = createTempDirectory("bindx-litertlm-sidecar-test").toFile()
        try {
            val bundle = File(rootDir, "gemma-4-E2B-it.litertlm").apply { writeBytes(ByteArray(64)) }
            val badJson = File(rootDir, "gemma-4-E2B-it.json").apply { writeText("{ this is not valid json : ") }
            val otherJson = File(rootDir, "arbitrary_descriptor.json").apply { writeText("not a json") }

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(rootDir)

            assertEquals(1, models.size)
            assertEquals(null, models[0].classificationError)
            assertTrue(models[0].fileUriString.endsWith("gemma-4-E2B-it.litertlm"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory marks model unavailable when mmap probe fails with unsupported error`() {
        val dir = createTempDirectory("bindx-mmap-probe").toFile()
        try {
            val file = File(dir, "unsupported-storage.gguf")
            writeMinimalGguf(file, "llama")
            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            loader.mmapProbeOp = { _ -> SafModelLoader.MMAP_UNSUPPORTED_ERROR }

            val models = loader.scanDirectory(dir)
            assertEquals(1, models.size)
            assertFalse(models[0].isAvailable)
            assertEquals(SafModelLoader.MMAP_UNSUPPORTED_ERROR, models[0].classificationError)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory records cumulative footprint of weights shards manifests companions and sidecars`() {
        val rootDir = createTempDirectory("bindx-total-footprint").toFile()
        try {
            // 1. Standalone GGUF + JSON sidecar + mmproj companion
            val ggufDir = File(rootDir, "vlm").apply { mkdirs() }
            val ggufWeight = File(ggufDir, "gemma-vlm.gguf").apply { writeBytes(ByteArray(1_000)) }
            val ggufProj = File(ggufDir, "mmproj-gemma-vlm.gguf").apply { writeBytes(ByteArray(300)) }
            val ggufSidecar = File(ggufDir, "gemma-vlm.json").apply {
                writeText("""{"id":"gemma-vlm","display_name":"Gemma VLM","modality":"VISION"}""")
            }

            // 2. Multi-part GGUF shards
            val shardsDir = File(rootDir, "sharded").apply { mkdirs() }
            val shard1 = File(shardsDir, "llama-00001-of-00002.gguf").apply { writeBytes(ByteArray(2_000)) }
            val shard2 = File(shardsDir, "llama-00002-of-00002.gguf").apply { writeBytes(ByteArray(1_500)) }

            // 3. Manifest pack (bindx.json + ONNX subgraphs + voice safetensors)
            val packDir = File(rootDir, "phonon-pack").apply { mkdirs() }
            val manifestFile = File(packDir, "bindx.json").apply {
                writeText(
                    """
                    {
                      "manifest_version": 1,
                      "id": "phonon-pack",
                      "display_name": "Phonon Pack",
                      "modality": "TEXT_TO_SPEECH",
                      "engine": "PHONON_ONNX",
                      "entry_points": {
                        "flow_lm": "flow_lm.onnx",
                        "mimi_decoder": "mimi_decoder.onnx"
                      }
                    }
                    """.trimIndent(),
                )
            }
            val flowOnnx = File(packDir, "flow_lm.onnx").apply { writeBytes(ByteArray(400)) }
            val mimiOnnx = File(packDir, "mimi_decoder.onnx").apply { writeBytes(ByteArray(250)) }

            // Ignored temp file must not be counted
            File(rootDir, "partial.tmp").writeBytes(ByteArray(9_999))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            assertEquals(3, models.size)
            val expectedTotal =
                ggufWeight.length() +
                    ggufProj.length() +
                    ggufSidecar.length() +
                    shard1.length() +
                    shard2.length() +
                    manifestFile.length() +
                    flowOnnx.length() +
                    mimiOnnx.length()
            assertEquals(expectedTotal, loader.lastScannedTotalBytes)
            val vlmModel = models.first { it.modelId == "gemma-vlm" }
            assertEquals(ggufWeight.length() + ggufProj.length(), vlmModel.sizeBytes)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory with legacy manifest_json only is NOT recognized as manifest pack (no legacy fallback)`() {
        val rootDir = createTempDirectory("bindx-legacy-manifest-scan").toFile()
        try {
            val packDir = File(rootDir, "phonon-legacy").apply { mkdirs() }
            File(packDir, "manifest.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "phonon-legacy",
                  "display_name": "Phonon Legacy",
                  "modality": "TEXT_TO_SPEECH",
                  "tier": "NANO",
                  "engine": "PHONON_ONNX",
                  "entry_points": {
                    "flow_lm": "flow_lm.onnx",
                    "mimi_decoder": "mimi_decoder.onnx"
                  }
                }
                """.trimIndent(),
            )
            File(packDir, "flow_lm.onnx").writeBytes(ByteArray(100) { 1 })
            File(packDir, "mimi_decoder.onnx").writeBytes(ByteArray(50) { 2 })

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            // Strictly no legacy fallback: phonon-legacy is NOT recognized as a directory model pack
            assertNull(models.firstOrNull { it.modelId == "phonon-legacy" })
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `scanDirectory detects duplicate modelId groups across folders`() {
        val rootDir = createTempDirectory("bindx-dup-scan").toFile()
        try {
            val dirA = File(rootDir, "sd21-context-bin").apply { mkdirs() }
            val mA = File(dirA, "bindx.json").apply {
                writeText(
                    """{"manifest_version":1,"id":"stable_diffusion_v2_1","display_name":"Stable-Diffusion-v2.1","modality":"TEXT_TO_IMAGE","engine":"QNN","entry_points":{"text_encoder":"text_encoder.bin","unet":"unet.bin","vae":"vae.bin"}}""",
                )
            }
            File(dirA, "text_encoder.bin").writeBytes(ByteArray(100))
            File(dirA, "unet.bin").writeBytes(ByteArray(200))
            File(dirA, "vae.bin").writeBytes(ByteArray(100))

            val dirB = File(rootDir, "sd21-copy").apply { mkdirs() }
            val mB = File(dirB, "bindx.json").apply {
                writeText(
                    """{"manifest_version":1,"id":"stable_diffusion_v2_1","display_name":"Stable-Diffusion-v2.1","modality":"TEXT_TO_IMAGE","engine":"QNN","entry_points":{"text_encoder":"text_encoder.bin","unet":"unet.bin","vae":"vae.bin"}}""",
                )
            }
            File(dirB, "text_encoder.bin").writeBytes(ByteArray(50))
            File(dirB, "unet.bin").writeBytes(ByteArray(50))
            File(dirB, "vae.bin").writeBytes(ByteArray(50))

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            loader.scanDirectory(rootDir)

            assertEquals(1, loader.lastDetectedDuplicates.size)
            val dup = loader.lastDetectedDuplicates.single()
            assertEquals("stable_diffusion_v2_1", dup.modelId)
            assertEquals(2, dup.copies.size)
            assertEquals(setOf(400L + mA.length(), 150L + mB.length()), dup.copies.map { it.sizeBytes }.toSet())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `sherpa pack without bindx json does not group into an STT model`() {
        val rootDir = createTempDirectory("bindx-sherpa-no-manifest").toFile()
        try {
            val packDir = File(rootDir, "sherpa-pack").apply { mkdirs() }
            File(packDir, "encoder.onnx").writeBytes(ByteArray(100))
            File(packDir, "decoder.onnx").writeBytes(ByteArray(50))
            File(packDir, "joiner.onnx").writeBytes(ByteArray(25))
            File(packDir, "tokens.txt").writeText("a 0\n")

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(rootDir)
            assertTrue(models.none { it.modality == Modality.STT })
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `llama pack with explicit entry_points mmproj and draft pairs custom named companions`() {
        val rootDir = createTempDirectory("bindx-llama-explicit-companions").toFile()
        try {
            val packDir = File(rootDir, "custom-vlm").apply { mkdirs() }
            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "engine": "LLAMA_CPP",
                  "entry_points": {
                    "weights": "base-q4.gguf",
                    "mmproj": "vision-adapter-q8.gguf",
                    "draft": "speculative-q4.gguf"
                  }
                }
                """.trimIndent(),
            )
            writeMinimalGguf(File(packDir, "base-q4.gguf"), "qwen2")
            writeMinimalGguf(File(packDir, "vision-adapter-q8.gguf"), "clip")
            writeMinimalGguf(File(packDir, "speculative-q4.gguf"), "qwen2")

            val models = SafModelLoader(mockk<Context>(relaxed = true)).scanDirectory(rootDir)
            assertEquals(1, models.size)
            val m = models.single()
            assertTrue(m.fileUriString.endsWith("base-q4.gguf"))
            assertTrue(m.pairedProjectorUriString?.endsWith("vision-adapter-q8.gguf") == true)
            assertTrue(m.pairedDraftModelUriString?.endsWith("speculative-q4.gguf") == true)
            assertTrue(m.isAvailable)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `llama pack with only entry_points weights still pairs co-located dflash2 draft`() {
        val rootDir = createTempDirectory("bindx-llama-dflash2-pack").toFile()
        try {
            val packDir = File(rootDir, "prithivMLmods-Nanbeige4.3-3B-GGUF").apply { mkdirs() }
            File(packDir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "prithivMLmods-Nanbeige4.3-3B-GGUF",
                  "engine": "LLAMA_CPP",
                  "modality": "TEXT_LLM",
                  "entry_points": {
                    "weights": "Nanbeige4.3-3B.Q4_0.gguf"
                  }
                }
                """.trimIndent(),
            )
            writeMinimalGguf(File(packDir, "Nanbeige4.3-3B.Q4_0.gguf"), "nanbeige")
            writeMinimalGguf(File(packDir, "Nanbeige4.3-3B-dflash2.Q8_0.gguf"), "dflash")

            val loader = SafModelLoader(mockk<Context>(relaxed = true))
            val models = loader.scanDirectory(rootDir)

            assertEquals(1, models.size)
            val m = models[0]
            assertTrue(m.fileUriString.endsWith("Nanbeige4.3-3B.Q4_0.gguf"))
            assertTrue(m.pairedDraftModelUriString?.endsWith("Nanbeige4.3-3B-dflash2.Q8_0.gguf") == true)
            assertTrue(m.isAvailable)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun `findDuplicateModelGroups ignores content and file aliases for the same file`() {
        val safCopy = org.bindx.runtime.data.db.LocalModelEntity(
            modelId = "gemma-4-E2B-it",
            displayName = "gemma 4 E2B it",
            modality = "TEXT_LLM",
            tier = "MEDIUM",
            contextWindow = 0,
            fileUriString = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/document/primary%3ADocuments%2FLLM%20Models%2Fgemma-4-E2B%2Fgemma-4-E2B-it.litertlm",
            sizeBytes = 2588147712L,
            isAvailable = true,
        )
        val fileAlias = safCopy.copy(
            fileUriString = "file:///sdcard/Documents/LLM%20Models/gemma-4-E2B/gemma-4-E2B-it.litertlm",
        )
        assertTrue(SafModelLoader.findDuplicateModelGroups(listOf(safCopy, fileAlias)).isEmpty())

        val secondCopy = safCopy.copy(
            fileUriString = "file:///sdcard/Documents/Backup/gemma-4-E2B-it.litertlm",
        )
        val realDuplicates = SafModelLoader.findDuplicateModelGroups(listOf(safCopy, fileAlias, secondCopy))
        assertEquals(1, realDuplicates.size)
        assertEquals(2, realDuplicates[0].copies.size)
    }
}
