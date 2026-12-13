package org.bindx.runtime.engine

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorFoldEngineTest {
    @Test
    fun `utf8 delta bridge reassembles split multi-byte emoji`() {
        val emitted = StringBuilder()
        val bridge = TensorFoldEngine.Utf8DeltaBridge(
            listener = { token ->
                emitted.append(token)
                true
            },
            onStopRequested = {},
        )
        val raw = "Hi 🚀!".toByteArray(Charsets.UTF_8)
        assertTrue(bridge.onDeltaBytes(raw.copyOfRange(0, 4))) // cuts inside 4-byte emoji
        assertTrue(bridge.onDeltaBytes(raw.copyOfRange(4, raw.size)))
        bridge.flushRemaining()
        assertEquals("Hi 🚀!", emitted.toString())
    }

    @Test
    fun `utf8 delta bridge invokes stop callback when listener cancels`() {
        var stopped = false
        val bridge = TensorFoldEngine.Utf8DeltaBridge(
            listener = { false },
            onStopRequested = { stopped = true },
        )
        assertFalse(bridge.onDeltaBytes("hello".toByteArray(Charsets.UTF_8)))
        assertTrue(stopped)
    }

    @Test
    fun `buildSingleUserMessagesJson produces valid chat array`() {
        val json = TensorFoldEngine.buildSingleUserMessagesJson("Hello Qwen")
        val arr = JSONArray(json)
        assertEquals(1, arr.length())
        assertEquals("user", arr.getJSONObject(0).getString("role"))
        assertEquals("Hello Qwen", arr.getJSONObject(0).getString("content"))
    }
}
