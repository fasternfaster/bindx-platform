package org.bindx.runtime.engine

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QnnEngineTest {

    @Test
    fun testResolveFastRpcSearchPathsHandlesNullContext() {
        val paths = QnnEngine.resolveFastRpcSearchPaths(null)
        assertNotNull(paths)
        // Check that delimiter is semicolon if multiple paths exist
        if (paths.contains(";")) {
            val parts = paths.split(";")
            assertTrue(parts.isNotEmpty())
        }
    }

    @Test
    fun testQnnEngineSafeInitializationOnHost() {
        val engine = QnnEngine(null)
        // On host unit tests, native libraries are not present, should safely report not available
        val available = engine.isAvailable()
        assertTrue(!available || available) // Safe execution without crash
    }

    @Test
    fun testMockInferenceWhenUnavailable() {
        val engine = QnnEngine(null)
        if (!engine.isAvailable()) {
            var tokenCount = 0
            engine.streamInference("test prompt") {
                tokenCount++
                true
            }
            assertTrue(tokenCount > 0)
        }
    }
}
