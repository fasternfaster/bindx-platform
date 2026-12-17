package org.bindx.chat.viewmodel

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamRefreshCoalescerTest {

    @Test
    fun `first request flushes immediately and rapid bursts coalesce into one delayed flush`() = runBlocking {
        var flushes = 0
        var now = 100L
        val coalescer = StreamRefreshCoalescer(
            scope = this,
            minIntervalMs = 24L,
            nowMs = { now },
        ) {
            flushes++
        }

        coalescer.request()
        assertEquals(1, flushes)

        // Rapid burst within the 24ms window should coalesce into a single scheduled flush.
        now = 105L
        coalescer.request()
        coalescer.request()
        coalescer.request()
        assertEquals(1, flushes)

        now = 130L
        delay(40L)
        assertEquals(2, flushes)
    }

    @Test
    fun `flushNow cancels pending delayed flush and flushes immediately`() = runBlocking {
        var flushes = 0
        var now = 100L
        val coalescer = StreamRefreshCoalescer(
            scope = this,
            minIntervalMs = 24L,
            nowMs = { now },
        ) {
            flushes++
        }

        coalescer.request()
        assertEquals(1, flushes)

        now = 105L
        coalescer.request()
        assertEquals(1, flushes)

        coalescer.flushNow()
        assertEquals(2, flushes)

        now = 140L
        delay(40L)
        assertEquals(2, flushes)
    }

    @Test
    fun `cancel drops pending delayed flush`() = runBlocking {
        var flushes = 0
        var now = 100L
        val coalescer = StreamRefreshCoalescer(
            scope = this,
            minIntervalMs = 24L,
            nowMs = { now },
        ) {
            flushes++
        }

        coalescer.request()
        assertEquals(1, flushes)

        now = 105L
        coalescer.request()
        coalescer.cancel()

        now = 140L
        delay(40L)
        assertEquals(1, flushes)
    }

    @Test
    fun `tryEarlySalvageFromThinkingTail finds marker in long buffer without false mid-line match`() {
        val longPrefix = buildString {
            repeat(60) { idx ->
                append("Step ").append(idx).append(": analyzing intermediate details and checking constraints.\n")
            }
        }
        val noMarker = StringBuilder(longPrefix).append("Still reasoning about the problem without a marker yet.")
        assertNull(InferenceTurnText.tryEarlySalvageFromThinkingTail(noMarker))

        val midLine = StringBuilder(longPrefix).append("We should consider the Answer: maybe later in this sentence.")
        assertNull(InferenceTurnText.tryEarlySalvageFromThinkingTail(midLine))

        val withMarker = StringBuilder(longPrefix).append("\nAnswer: Here is the final concise result.")
        val salvaged = InferenceTurnText.tryEarlySalvageFromThinkingTail(withMarker)
        assertNotNull(salvaged)
        assertEquals(longPrefix.trim(), salvaged!!.first)
        assertEquals("Here is the final concise result.", salvaged.second)
    }
}
