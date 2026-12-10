package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MmprojCatalogTest {
    // ---------------------------------------------------------------------------
    // Test 1: Case A — non-standard prefix, 1-to-1 directory match
    // The "custom-" prefix does not appear in the projector name. The pairing
    // must succeed via Case A (exactly one base model, one projector in the dir)
    // rather than filename matching, proving prefix-invariance for 1-to-1 folders.
    // ---------------------------------------------------------------------------
    @Test
    fun `case A - non-standard prefix pairs by strict 1-to-1 directory match`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("custom-gemma-4-E2B-it-Q4_0.gguf", "file:///models/custom-gemma-4-E2B-it-Q4_0.gguf"),
                    scanned("mmproj-gemma-4-E2B-it-Q8_0.gguf", "file:///models/mmproj-gemma-4-E2B-it-Q8_0.gguf"),
                ),
            )
        assertEquals(1, models.size)
        assertEquals(
            "file:///models/mmproj-gemma-4-E2B-it-Q8_0.gguf",
            models[0].pairedProjectorUriString,
        )
    }

    // ---------------------------------------------------------------------------
    // Test 2: Scale disambiguation — two models of the same family, one projector.
    // The 2B projector must pair only with the 2B model. The 9B model has no
    // compatible projector (scale conflict) and must receive null.
    // ---------------------------------------------------------------------------
    @Test
    fun `two model ggufs next to one mmproj fail the folder rule instead of picking`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("gemma-2-2b.gguf", "file:///models/gemma-2-2b.gguf"),
                    scanned("gemma-2-9b.gguf", "file:///models/gemma-2-9b.gguf"),
                    scanned("mmproj-gemma-2-2b.gguf", "file:///models/mmproj-gemma-2-2b.gguf"),
                ),
            )
        assertEquals(2, models.size)
        for (m in models) {
            assertNull(m.pairedProjectorUriString)
            assertFalse(m.isAvailable)
            assertTrue(m.classificationError!!.contains("Folder 'models' holds 2 model GGUFs"))
        }
    }

    // ---------------------------------------------------------------------------
    // Test 3: MTP co-location — MTP file is paired as draft model and suppressed
    // from appearing as a standalone model in the catalog.
    // The folder contains exactly one real base model, one MTP file, and one
    // projector. Base model pairs with both the mmproj and the mtp draft model.
    // Only 1 catalog model is emitted.
    // ---------------------------------------------------------------------------
    @Test
    fun `mtp co-location - base pairs with mmproj and mtp draft model, mtp suppressed`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("gemma-4-E2B.gguf", "file:///models/gemma-4-E2B.gguf"),
                    scanned("mtp-gemma-4-E2B.gguf", "file:///models/mtp-gemma-4-E2B.gguf"),
                    scanned("mmproj-gemma-4-E2B.gguf", "file:///models/mmproj-gemma-4-E2B.gguf"),
                ),
            )
        assertEquals(1, models.size)
        val base = models[0]
        assertEquals("file:///models/gemma-4-E2B.gguf", base.fileUriString)
        assertEquals("file:///models/mmproj-gemma-4-E2B.gguf", base.pairedProjectorUriString)
        assertEquals("file:///models/mtp-gemma-4-E2B.gguf", base.pairedDraftModelUriString)
        assertEquals("TEXT_LLM,VISION", base.modalitiesCsv)
    }

    @Test
    fun `dflash2 co-location - base pairs with dflash2 draft model, dflash2 suppressed`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("Nanbeige4.3-3B-Q4_0.gguf", "file:///models/Nanbeige4.3-3B-Q4_0.gguf"),
                    scanned("Nanbeige4.3-3B-Dflash2-Q8_0.gguf", "file:///models/Nanbeige4.3-3B-Dflash2-Q8_0.gguf"),
                ),
            )
        assertEquals(1, models.size)
        val base = models[0]
        assertEquals("file:///models/Nanbeige4.3-3B-Q4_0.gguf", base.fileUriString)
        assertEquals("file:///models/Nanbeige4.3-3B-Dflash2-Q8_0.gguf", base.pairedDraftModelUriString)
    }

    // ---------------------------------------------------------------------------
    // Test 4: Generic 1-to-1 folder — fully generic names with no shared tokens.
    // Case A must pair them regardless of low/zero Jaccard score.
    // ---------------------------------------------------------------------------
    @Test
    fun `generic 1-to-1 folder pairs by Case A regardless of token overlap`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("model.gguf", "file:///models/model.gguf"),
                    scanned("mmproj.gguf", "file:///models/mmproj.gguf"),
                ),
            )
        assertEquals(1, models.size)
        assertEquals("file:///models/mmproj.gguf", models[0].pairedProjectorUriString)
    }

    // ---------------------------------------------------------------------------
    // Test 5: Generic multi-model folder — two models, one projector, no scale
    // tokens, zero/low Jaccard score. The pairing must fail closed (both null).
    // ---------------------------------------------------------------------------
    @Test
    fun `generic multi-model folder with an mmproj is a classification error`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("model-a.gguf", "file:///models/model-a.gguf"),
                    scanned("model-b.gguf", "file:///models/model-b.gguf"),
                    scanned("mmproj.gguf", "file:///models/mmproj.gguf"),
                ),
            )
        assertEquals(2, models.size)
        assertTrue(models.all { it.pairedProjectorUriString == null && !it.isAvailable && it.classificationError != null })
    }

    @Test
    fun `gemma folder with main gguf, mtp draft and mmproj pairs both and keeps the main model`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("gemma-4-E2B_q4_0-it.gguf", "file:///models/gemma-4-E2B_q4_0-it.gguf"),
                    scanned("mtp-gemma-4-E2B-it-Q4_0.gguf", "file:///models/mtp-gemma-4-E2B-it-Q4_0.gguf"),
                    scanned("mmproj-gemma-4-E2B-it-Q8_0.gguf", "file:///models/mmproj-gemma-4-E2B-it-Q8_0.gguf"),
                ),
            )
        assertEquals(1, models.size)
        val m = models[0]
        assertEquals("file:///models/gemma-4-E2B_q4_0-it.gguf", m.fileUriString)
        assertEquals("file:///models/mmproj-gemma-4-E2B-it-Q8_0.gguf", m.pairedProjectorUriString)
        assertEquals("file:///models/mtp-gemma-4-E2B-it-Q4_0.gguf", m.pairedDraftModelUriString)
        assertNull(m.classificationError)
        assertTrue(m.isAvailable)
    }

    @Test
    fun `two mmproj files in one folder fail clearly naming the folder`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("LFM3-Omni-2B-Q4_K_M.gguf", "file:///models/LFM3-Omni-2B-Q4_K_M.gguf"),
                    scanned("mmproj-LFM3-Omni-2B-F16.gguf", "file:///models/mmproj-LFM3-Omni-2B-F16.gguf"),
                    scanned("mmproj-LFM3-Omni-2B-Q8_0.gguf", "file:///models/mmproj-LFM3-Omni-2B-Q8_0.gguf"),
                ),
            )
        assertEquals(1, models.size)
        val m = models[0]
        assertNull(m.pairedProjectorUriString)
        assertFalse(m.isAvailable)
        assertEquals(
            "Folder 'models' holds 2 mmproj files (mmproj-LFM3-Omni-2B-F16.gguf, mmproj-LFM3-Omni-2B-Q8_0.gguf). " +
                "Keep one model GGUF, at most one mmproj and at most one mtp- draft GGUF per folder.",
            m.classificationError,
        )
    }

    @Test
    fun `two mtp drafts in one folder fail clearly`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("gemma-4-E2B-it-Q4_0.gguf", "file:///models/gemma-4-E2B-it-Q4_0.gguf"),
                    scanned("mtp-gemma-4-E2B-it-Q4_0.gguf", "file:///models/mtp-gemma-4-E2B-it-Q4_0.gguf"),
                    scanned("mtp-gemma-4-E2B-it-Q8_0.gguf", "file:///models/mtp-gemma-4-E2B-it-Q8_0.gguf"),
                ),
            )
        assertEquals(1, models.size)
        assertNull(models[0].pairedDraftModelUriString)
        assertTrue(models[0].classificationError!!.contains("2 MTP draft files"))
    }

    @Test
    fun `mtp draft next to two models fails instead of picking`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("model-a.gguf", "file:///models/model-a.gguf"),
                    scanned("model-b.gguf", "file:///models/model-b.gguf"),
                    scanned("mtp-model-a.gguf", "file:///models/mtp-model-a.gguf"),
                ),
            )
        assertEquals(2, models.size)
        assertTrue(models.all { it.pairedDraftModelUriString == null && it.classificationError != null })
    }

    @Test
    fun `folder of several plain ggufs without companions is left as is`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("model-a.gguf", "file:///models/model-a.gguf"),
                    scanned("model-b.gguf", "file:///models/model-b.gguf"),
                ),
            )
        assertEquals(2, models.size)
        assertTrue(models.all { it.classificationError == null })
    }

    // ---------------------------------------------------------------------------
    // Test 6: Cross-directory isolation — projector in a different dirKey must
    // not be paired, even if the filename would score well.
    // ---------------------------------------------------------------------------
    @Test
    fun `cross-directory projector is not paired`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    ScannedFile(
                        name = "gemma-4-E2B.gguf",
                        length = 2_000_000_000L,
                        uriString = "file:///models/gemma-4-E2B.gguf",
                        parentDirName = "models",
                        dirKey = "/models",
                        openStream = { null },
                    ),
                    ScannedFile(
                        name = "mmproj-gemma-4-E2B.gguf",
                        length = 500_000_000L,
                        uriString = "file:///projectors/mmproj-gemma-4-E2B.gguf",
                        parentDirName = "projectors",
                        dirKey = "/projectors",
                        openStream = { null },
                    ),
                ),
            )
        assertEquals(1, models.size)
        assertNull(models[0].pairedProjectorUriString)
    }

    // ---------------------------------------------------------------------------
    // Test 7: Existing regression — original test with canonical naming convention.
    // Unchanged; must continue to pass.
    // ---------------------------------------------------------------------------
    @Test
    fun `paired projector uri is the sibling mmproj gguf`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scanned("gemma-4-E2B-it-Q4_K_M.gguf", "file:///models/gemma-4-E2B-it-Q4_K_M.gguf"),
                    scanned("mmproj-gemma-4-E2B-it-BF16.gguf", "file:///models/mmproj-gemma-4-E2B-it-BF16.gguf"),
                ),
            )
        assertEquals(1, models.size)
        assertEquals(
            "file:///models/mmproj-gemma-4-E2B-it-BF16.gguf",
            models[0].pairedProjectorUriString,
        )
    }

    // ---------------------------------------------------------------------------
    // Test 8: Existing regression — text-only model with no projector in scope.
    // Unchanged; must continue to pass.
    // ---------------------------------------------------------------------------
    @Test
    fun `text gguf without a projector has a null projector uri`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(scanned("llama-3.2-1b.gguf", "file:///models/llama-3.2-1b.gguf")),
            )
        assertEquals(1, models.size)
        assertNull(models[0].pairedProjectorUriString)
    }

    @Test
    fun `multiple standalone ggufs in one flat folder scan cleanly without companions`() {
        val models =
            ScannedModelAssembler.assemble(
                listOf(
                    scannedGguf("qwen2.5-0.5b-instruct-q4_k_m.gguf", "file:///models/qwen2.5-0.5b-instruct-q4_k_m.gguf"),
                    scannedGguf("llama-3.2-1b-q4_k_m.gguf", "file:///models/llama-3.2-1b-q4_k_m.gguf"),
                    scannedGguf("lfm3-1.7b-q4_k_m.gguf", "file:///models/lfm3-1.7b-q4_k_m.gguf"),
                ),
            )
        assertEquals(3, models.size)
        for (model in models) {
            assertTrue(model.isAvailable)
            assertNull(model.classificationError)
            assertNull(model.pairedProjectorUriString)
        }
    }

    // ---------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------

    private fun scanned(
        name: String,
        uri: String,
    ) = ScannedFile(
        name = name,
        length = 2_000_000_000L,
        uriString = uri,
        parentDirName = "models",
        dirKey = "/models",
        openStream = { null },
    )

    private fun scannedGguf(
        name: String,
        uri: String,
    ): ScannedFile {
        val out = java.io.ByteArrayOutputStream()
        fun le(size: Int, fill: java.nio.ByteBuffer.() -> Unit) =
            java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply(fill).array()
        fun str(s: String): ByteArray {
            val b = s.toByteArray(Charsets.UTF_8)
            return le(8) { putLong(b.size.toLong()) } + b
        }
        out.write(le(4) { putInt(0x46554747) }) // GGUF magic
        out.write(le(4) { putInt(3) }) // version 3
        out.write(le(8) { putLong(0) }) // tensor count
        out.write(le(8) { putLong(1) }) // kv count
        out.write(str("general.architecture"))
        out.write(le(4) { putInt(8) }) // string type
        out.write(str("llama"))
        val bytes = out.toByteArray()
        return ScannedFile(
            name = name,
            length = 2_000_000_000L,
            uriString = uri,
            parentDirName = "models",
            dirKey = "/models",
            openStream = { java.io.ByteArrayInputStream(bytes) },
        )
    }
}
