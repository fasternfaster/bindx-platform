package org.bindx.runtime.engine

import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live engine refuses, in words, and never crashes a Lane 4 session over a pack it cannot run
 * (SPEC STT-05.2: the refusal before the first partial names the pack and the reason).
 */
class LlamaLiveSttEngineTest {
    private fun dir(name: String, vararg files: String): File {
        val d = File(System.getProperty("java.io.tmpdir"), "live-engine-$name-${System.nanoTime()}")
        d.mkdirs()
        d.deleteOnExit()
        files.forEach { File(d, it).writeBytes(byteArrayOf(1, 2, 3)) }
        return d
    }

    @Test
    fun folderWithoutAPairRefusesAndNamesTheFolder() {
        val engine = LlamaLiveSttEngine(LlamaEngine(null))
        val empty = dir("empty")
        assertFalse(engine.load(empty.absolutePath))
        assertTrue(engine.failureReason()!!.contains("empty"))
    }

    @Test
    fun aProjectorAloneIsNotALivePack() {
        val engine = LlamaLiveSttEngine(LlamaEngine(null))
        val only = dir("mmproj-only", "mmproj-LFM3-Omni-2B-Q8_0.gguf")
        assertFalse(engine.load(only.absolutePath))
        assertTrue(engine.failureReason()!!.contains("weights and projector pair"))
    }

    @Test
    fun aPairThatCannotBeLoadedRefusesWithTheLoadersReason() {
        // No Android context in a JVM test, so the loader answers FAILED: the lane must see a refusal, not an
        // exception, and must not reach the microphone.
        val engine = LlamaLiveSttEngine(LlamaEngine(null))
        val pair = dir("pair", "LFM3-Omni-2B-Q4_K_M.gguf", "mmproj-LFM3-Omni-2B-Q8_0.gguf")
        assertFalse(engine.load(pair.absolutePath))
        assertFalse(engine.failureReason().isNullOrBlank())
    }

    @Test
    fun cancelJoinsTheNativeSessionEvenWhenThisOwnerNeverStarted() {
        val llama = mockk<LlamaEngine>(relaxed = true)
        val engine = LlamaLiveSttEngine(llama)
        engine.cancel()
        verify(exactly = 1) { llama.cancelLiveAsr() }
    }

    @Test
    fun anEngineThatNeverStartedSaysNothingAndLosesNothing() {
        val engine = LlamaLiveSttEngine(LlamaEngine(null))
        assertNull(engine.failureReason())
        assertEquals("", engine.getPartial())
        engine.feedPcm(FloatArray(160))
        engine.inputFinished()
        engine.reset()
        assertEquals("", engine.getPartial())
    }
}
