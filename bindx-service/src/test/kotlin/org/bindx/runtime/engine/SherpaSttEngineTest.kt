package org.bindx.runtime.engine

import java.io.File
import kotlin.io.path.createTempDirectory
import org.bindx.runtime.storage.ManifestPackGrouper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SherpaSttEngineTest {
    @Test
    fun testDefaultStateBeforeLoading() {
        val engine = SherpaSttEngine()
        assertFalse(engine.isResident())
        assertEquals("", engine.getPartial())
        assertFalse(engine.isEndpoint())
        assertEquals(0L, engine.feedPcm(FloatArray(0)))
        assertEquals(0L, engine.feedPcm(FloatArray(1600)))
    }

    @Test
    fun testSafeLifecycleCallsWhenUnloaded() {
        val engine = SherpaSttEngine()
        engine.reset()
        engine.inputFinished()
        engine.unload()
        assertFalse(engine.isResident())
    }

    @Test
    fun loadFromDirRefusesFolderWithoutBindxJson() {
        val dir = createTempDirectory("sherpa-no-manifest").toFile()
        try {
            File(dir, "encoder.onnx").writeBytes(byteArrayOf(1))
            File(dir, "decoder.onnx").writeBytes(byteArrayOf(1))
            File(dir, "joiner.onnx").writeBytes(byteArrayOf(1))
            File(dir, "tokens.txt").writeText("a 0\n")

            assertNull(ManifestPackGrouper.readSherpaEntryPoints(dir))
            assertFalse(SherpaSttEngine().loadFromDir(dir.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readSherpaEntryPointsResolvesCanonicalBindxJson() {
        val dir = createTempDirectory("sherpa-manifest").toFile()
        try {
            File(dir, "custom-enc.onnx").writeBytes(byteArrayOf(1))
            File(dir, "custom-dec.onnx").writeBytes(byteArrayOf(1))
            File(dir, "custom-joi.onnx").writeBytes(byteArrayOf(1))
            File(dir, "vocab.txt").writeText("a 0\n")
            File(dir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "custom-sherpa",
                  "modality": "STT",
                  "engine": "SHERPA_ONNX",
                  "entry_points": {
                    "encoder": "custom-enc.onnx",
                    "decoder": "custom-dec.onnx",
                    "joiner": "custom-joi.onnx",
                    "tokens": "vocab.txt"
                  }
                }
                """.trimIndent(),
            )

            val ep = ManifestPackGrouper.readSherpaEntryPoints(dir)
            assertNotNull(ep)
            assertEquals("custom-enc.onnx", ep!!.encoder.name)
            assertEquals("custom-dec.onnx", ep.decoder.name)
            assertEquals("custom-joi.onnx", ep.joiner.name)
            assertEquals("vocab.txt", ep.tokens.name)
        } finally {
            dir.deleteRecursively()
        }
    }
}
