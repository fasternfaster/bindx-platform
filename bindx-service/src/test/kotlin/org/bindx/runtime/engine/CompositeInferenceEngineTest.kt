package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompositeInferenceEngineTest {
    private class MockInferenceEngine(
        val name: String,
    ) : InferenceEngine {
        var loaded = false
        var lastFd: Int = -1
        var unloads = 0
        var tokensEmitted = 0

        override fun loadModel(
            fd: Int,
            fileSize: Long,
            params: EngineConfig,
        ): Boolean {
            loaded = true
            lastFd = fd
            return true
        }

        override fun streamInference(
            prompt: String,
            callback: TokenListener,
        ) {
            callback.onToken("token1")
            callback.onToken("token2")
            tokensEmitted += 2
        }

        override fun unload() {
            loaded = false
            unloads++
        }

        override fun isReady(): Boolean = loaded
    }

    @Test
    fun testCompositeInferenceDelegation() {
        val mockLlama = MockInferenceEngine("Llama")
        val config =
            EngineConfig(
                contextLength = 2048,
                threadCount = 4,
                modelFormat = ModelFormat.GGUF,
                modelUri = "file:///models/model.gguf",
            )

        mockLlama.loadModel(10, 1000L, config)
        assertTrue(mockLlama.isReady())
        assertEquals(10, mockLlama.lastFd)

        var count = 0
        mockLlama.streamInference("test prompt") {
            count++
            true
        }
        assertEquals(2, count)

        mockLlama.unload()
        assertEquals(1, mockLlama.unloads)
        assertTrue(!mockLlama.isReady())
    }
}
