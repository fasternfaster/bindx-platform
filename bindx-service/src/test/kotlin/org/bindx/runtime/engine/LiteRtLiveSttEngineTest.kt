package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtLiveSttEngineTest {
    private fun tone(ms: Int, amplitude: Float): FloatArray {
        val n = ms * AudioClip.SAMPLE_RATE / 1000
        return FloatArray(n) { i -> if (i % 2 == 0) amplitude else -amplitude }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(ms * AudioClip.SAMPLE_RATE / 1000)

    @Test
    fun `flushes phrase on 600ms pause and appends second phrase with space`() {
        var callCount = 0
        var seenSystem: String? = null
        val engine = LiteRtLiveSttEngine(
            transcribeFn = { _, system, _, listener ->
                callCount++
                seenSystem = system
                listener.onToken(if (callCount == 1) "Hello world." else "How are you?")
                true
            },
            ensureLoadedFn = { _, _ -> true },
        )
        assertTrue(engine.load("dummy.litertlm"))

        // Phrase 1: 300ms speech + 600ms silence -> triggers async flush
        engine.feedPcm(tone(300, 0.2f))
        engine.feedPcm(silence(600))

        // Wait briefly for single-thread executor to commit phrase 1 while mic is still open
        val deadline = System.currentTimeMillis() + 2000L
        while (engine.getPartial().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
        }
        assertEquals("Hello world.", engine.getPartial())

        // Phrase 2: 300ms speech + inputFinished()
        engine.feedPcm(tone(300, 0.2f))
        engine.inputFinished()

        assertEquals(2, callCount)
        assertTrue(!seenSystem.isNullOrBlank() && seenSystem!!.contains("Never answer questions"))
        assertEquals("Hello world. How are you?", engine.getPartial())
    }

    @Test
    fun `skips silent tap below 120ms speech threshold`() {
        var called = false
        val engine = LiteRtLiveSttEngine(
            transcribeFn = { _, _, _, listener ->
                called = true
                listener.onToken("Should not appear")
                true
            },
            ensureLoadedFn = { _, _ -> true },
        )
        assertTrue(engine.load("dummy.litertlm"))

        engine.feedPcm(tone(40, 0.2f))
        engine.feedPcm(silence(800))
        engine.inputFinished()

        assertEquals(false, called)
        assertEquals("", engine.getPartial())
    }
}
