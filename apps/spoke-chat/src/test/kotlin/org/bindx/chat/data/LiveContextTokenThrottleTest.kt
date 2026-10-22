package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveContextTokenThrottleTest {

    @Test
    fun firstConsiderAlwaysPublishes() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(40))
        assertEquals(40, throttle.published)
    }

    @Test
    fun considerThrottlesWithinInterval() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(10))
        now = 1_050L
        assertFalse(throttle.consider(20))
        assertEquals(10, throttle.published)
        now = 1_160L
        assertTrue(throttle.consider(30))
        assertEquals(30, throttle.published)
    }

    @Test
    fun snapBypassesThrottle() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(10))
        now = 1_020L
        assertTrue(throttle.snap(99))
        assertEquals(99, throttle.published)
    }

    @Test
    fun snapNoOpWhenUnchanged() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(50))
        now = 1_010L
        assertFalse(throttle.snap(50))
        assertEquals(50, throttle.published)
    }

    @Test
    fun gaugeUsesRuntimeCountNotTextLengthOrPieceCount() {
        val partial = "x".repeat(400)
        assertEquals(17, VocabCounts.gauge(17))
        assertEquals(0, VocabCounts.gauge(null))
        assertEquals(
            17,
            VocabCounts.completionTokens(enginePublished = true, vocabulary = 17, pieces = partial.length),
        )
        assertEquals(
            3,
            VocabCounts.promptTokens(enginePublished = true, vocabulary = 3, textLength = partial.length),
        )
        assertEquals(partial.length, VocabCounts.completionTokens(enginePublished = false, vocabulary = 17, pieces = partial.length))
        assertTrue(VocabCounts.enginePublished(sawContext = true, contextTokens = 0, prefillMs = 0L))
        assertTrue(VocabCounts.enginePublished(sawContext = false, contextTokens = 0, prefillMs = 12L))
        assertFalse(VocabCounts.enginePublished(sawContext = false, contextTokens = 0, prefillMs = 0L))
        assertEquals(5, VocabCounts.liveRateTokens(pieces = 5, contextGenerated = 0))
        assertEquals(8, VocabCounts.liveRateTokens(pieces = 5, contextGenerated = 8))
        assertEquals(0, VocabCounts.liveRateTokens(pieces = 0, contextGenerated = 0))
    }
}
