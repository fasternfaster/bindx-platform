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

    @Test
    fun `turnTracker emits prefillBeat and contextBeat and preserves counts across continuation`() {
        var clockMs = 1000L
        val prefillEvents = mutableListOf<Pair<Int, Long>>()
        val contextEvents = mutableListOf<Int>()
        val tokensOut = mutableListOf<String>()

        val tracker = TensorFoldEngine.TurnTracker(
            promptTokens = 120,
            priorCounts = null,
            nowMs = { clockMs },
            prefillBeat = { tokens, ms -> prefillEvents.add(tokens to ms) },
            contextBeat = { count -> contextEvents.add(count) },
            downstream = TokenListener { token ->
                tokensOut.add(token)
                true
            },
        )

        // First token arrives after 2500ms prefill
        clockMs = 3500L
        assertTrue(tracker.onToken("Hello"))
        clockMs = 3700L
        assertTrue(tracker.onToken(" world"))
        val firstCounts = tracker.finish()

        assertEquals(listOf(120 to 2500L), prefillEvents)
        assertTrue(contextEvents.isNotEmpty())
        assertEquals(122, contextEvents.last())
        assertEquals(120, firstCounts.promptTokens)
        assertEquals(2, firstCounts.completionTokens)
        assertEquals(122, firstCounts.contextTokens)
        assertEquals(2500L, firstCounts.prefillMs)
        assertEquals(listOf("Hello", " world"), tokensOut)

        // Continuation pass (e.g., Loop Guard recovery): must not re-fire prefillBeat
        val contContextEvents = mutableListOf<Int>()
        clockMs = 4000L
        val contTracker = TensorFoldEngine.TurnTracker(
            promptTokens = 130,
            priorCounts = firstCounts,
            nowMs = { clockMs },
            prefillBeat = { tokens, ms -> prefillEvents.add(tokens to ms) },
            contextBeat = { count -> contContextEvents.add(count) },
            downstream = TokenListener { true },
        )
        clockMs = 4300L
        assertTrue(contTracker.onToken(" answer"))
        clockMs = 4500L
        assertTrue(contTracker.onToken("!"))
        val mergedCounts = contTracker.finish()

        assertEquals(1, prefillEvents.size)
        assertEquals(120, mergedCounts.promptTokens)
        assertEquals(2500L, mergedCounts.prefillMs)
        assertEquals(4, mergedCounts.completionTokens)
        assertEquals(124, mergedCounts.contextTokens)
        assertEquals(124, contContextEvents.last())
    }

    @Test
    fun `turnTracker with unknown promptTokens reports prefillMs and completionTokens without inventing prompt or context`() {
        var clockMs = 100L
        val prefillEvents = mutableListOf<Pair<Int, Long>>()
        val contextEvents = mutableListOf<Int>()
        val tracker = TensorFoldEngine.TurnTracker(
            promptTokens = 0,
            nowMs = { clockMs },
            prefillBeat = { tokens, ms -> prefillEvents.add(tokens to ms) },
            contextBeat = { count -> contextEvents.add(count) },
            downstream = TokenListener { true },
        )
        clockMs = 1350L
        assertTrue(tracker.onToken("Hi"))
        clockMs = 1550L
        assertTrue(tracker.onToken("!"))
        val counts = tracker.finish()

        assertEquals(listOf(0 to 1250L), prefillEvents)
        assertTrue(contextEvents.isEmpty())
        assertEquals(0, counts.promptTokens)
        assertEquals(2, counts.completionTokens)
        assertEquals(0, counts.contextTokens)
        assertEquals(1250L, counts.prefillMs)
    }
}
