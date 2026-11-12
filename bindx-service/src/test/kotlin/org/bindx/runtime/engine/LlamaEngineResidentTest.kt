package org.bindx.runtime.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A text load and a later dictation of the same file share one slot. The text load used to record no
 * path, so the microphone reloaded the weights and the next reply decoded into an empty cache.
 */
class LlamaEngineResidentTest {
    @Test
    fun textLoadRemembersTheWeightsSoTheSamePackStaysResident() {
        val dir = File(System.getProperty("java.io.tmpdir"), "resident-${System.nanoTime()}")
        dir.mkdirs()
        val weights = File(dir, "LFM3-Omni.gguf")
        val projector = File(dir, "mmproj-LFM3-Omni.gguf")
        weights.writeBytes(byteArrayOf(1))
        projector.writeBytes(byteArrayOf(2))
        val engine = LlamaEngine(null)
        val loaded = engine.loadModel(
            -1,
            weights.length(),
            EngineConfig(modelUri = "file://${weights.path}"),
        )
        assertTrue(loaded)
        assertEquals(weights.absolutePath, engine.weightsPathOf("file://${weights.path}"))
        val epoch = engine.weightsEpoch
        assertEquals(LlamaEngine.ResidentOutcome.RESIDENT, engine.ensureResident(weights, projector))
        assertEquals(epoch, engine.weightsEpoch)
    }

    @Test
    fun aDirectoryUriResolvesToTheWeightsFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "resident-dir-${System.nanoTime()}")
        dir.mkdirs()
        val weights = File(dir, "LFM3-Omni.gguf")
        weights.writeBytes(byteArrayOf(1))
        File(dir, "mmproj-LFM3-Omni.gguf").writeBytes(byteArrayOf(2))
        val engine = LlamaEngine(null)
        assertEquals(weights.absolutePath, engine.weightsPathOf("file://${dir.path}"))
    }

    @Test
    fun anUnnamedUriDoesNotClaimTheSlot() {
        assertNull(LlamaEngine(null).weightsPathOf(null))
        assertNull(LlamaEngine(null).weightsPathOf("not a uri"))
    }
}
