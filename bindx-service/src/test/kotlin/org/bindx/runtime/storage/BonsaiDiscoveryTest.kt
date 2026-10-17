package org.bindx.runtime.storage

import java.io.File
import java.io.FileInputStream
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BonsaiDiscoveryTest {

    private fun resolveModelFile(): File {
        val rootCandidate = File("models/Ternary-Bonsai-2-2B-Q2_0/Ternary-Bonsai-2-2B-Q2_0.gguf")
        if (rootCandidate.exists()) return rootCandidate
        val parentCandidate = File("../models/Ternary-Bonsai-2-2B-Q2_0/Ternary-Bonsai-2-2B-Q2_0.gguf")
        if (parentCandidate.exists()) return parentCandidate
        return rootCandidate
    }

    @Test
    fun `inspect real Bonsai 2 Q2_0 GGUF header without sidecar`() {
        val modelFile = resolveModelFile()
        if (!modelFile.exists()) {
            // Skip if running in environment where weights are not staged locally
            return
        }

        val info = FileInputStream(modelFile).use {
            WeightFileInspector.inspectGgufInfo(it, modelFile.name)
        }

        assertNotNull("GGUF header inspection must succeed on Bonsai 2 Q2_0", info)
        assertEquals("qwen35", info!!.architecture)
        assertEquals(2048, info.embeddingLength)
        assertEquals(Modality.TEXT_LLM, info.modality)
    }

    @Test
    fun `assemble Bonsai 2 Q2_0 with zero sidecar produces valid LocalModelEntity`() {
        val modelFile = resolveModelFile()
        val streamProvider: () -> java.io.InputStream? = {
            if (modelFile.exists()) FileInputStream(modelFile) else null
        }

        val scanned = ScannedFile(
            name = "Ternary-Bonsai-2-2B-Q2_0.gguf",
            length = 546_689_504L,
            uriString = "file:///models/Ternary-Bonsai-2-2B-Q2_0/Ternary-Bonsai-2-2B-Q2_0.gguf",
            parentDirName = "Ternary-Bonsai-2-2B-Q2_0",
            dirKey = "/models/Ternary-Bonsai-2-2B-Q2_0",
            openStream = streamProvider,
        )

        val models = ScannedModelAssembler.assemble(listOf(scanned))

        assertEquals(1, models.size)
        val entity = models[0]

        assertEquals("Ternary-Bonsai-2-2B-Q2_0", entity.modelId)
        assertEquals("Ternary Bonsai 2 2B Q2 0", entity.displayName)
        assertEquals(Modality.TEXT_LLM, entity.modality)
        assertEquals(ModelTier.NANO, entity.tier)
        assertFalse("GGUF model must not require or claim a sidecar", entity.hasSidecar)
        assertNull(entity.pairedProjectorUriString)
    }

    @Test
    fun `assemble Bonsai 2 with companion mmproj automatically upgrades to VISION`() {
        val baseFile = ScannedFile(
            name = "Ternary-Bonsai-2-2B-Q2_0.gguf",
            length = 546_689_504L,
            uriString = "file:///models/Ternary-Bonsai-2-2B/Ternary-Bonsai-2-2B-Q2_0.gguf",
            parentDirName = "Ternary-Bonsai-2-2B",
            dirKey = "/models/Ternary-Bonsai-2-2B",
            openStream = { null },
        )
        val mmprojFile = ScannedFile(
            name = "Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf",
            length = 364_664_352L,
            uriString = "file:///models/Ternary-Bonsai-2-2B/Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf",
            parentDirName = "Ternary-Bonsai-2-2B",
            dirKey = "/models/Ternary-Bonsai-2-2B",
            openStream = { null },
        )

        val models = ScannedModelAssembler.assemble(listOf(baseFile, mmprojFile))

        assertEquals(1, models.size)
        val entity = models[0]

        assertEquals(Modality.VISION, entity.modality)
        assertEquals("file:///models/Ternary-Bonsai-2-2B/Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf", entity.pairedProjectorUriString)
        assertEquals("${Modality.TEXT_LLM},${Modality.VISION}", entity.modalitiesCsv)
    }
}
