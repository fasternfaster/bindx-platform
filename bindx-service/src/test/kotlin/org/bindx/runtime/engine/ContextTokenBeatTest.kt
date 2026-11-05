package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTokenBeatTest {
    @Test
    fun firstChangePublishesAndRapidChangesWait() {
        var now = 1_000L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(10, beat.observe(10))
        now = 1_010L
        assertNull(beat.observe(11))
        now = 1_149L
        assertNull(beat.observe(12))
        now = 1_150L
        assertEquals(14, beat.observe(14))
    }

    @Test
    fun slowChangePublishesOnEachChange() {
        var now = 0L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(1, beat.observe(1))
        now = 400L
        assertEquals(2, beat.observe(2))
        now = 800L
        assertEquals(3, beat.observe(3))
    }

    @Test
    fun unchangedCountDoesNotPublish() {
        var now = 0L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(5, beat.observe(5))
        now = 500L
        assertNull(beat.observe(5))
    }

    @Test
    fun resetPublishesTheNextCountImmediately() {
        var now = 0L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(1, beat.observe(1))
        beat.reset()
        now = 10L
        assertEquals(2, beat.observe(2))
    }

    @Test
    fun forceNextPublishesInsideTheInterval() {
        var now = 1_000L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(10, beat.observe(10))
        now = 1_005L
        assertNull(beat.observe(11))
        beat.forceNext()
        now = 1_006L
        assertEquals(12, beat.observe(12))
        // Only the next count is forced.
        now = 1_007L
        assertNull(beat.observe(13))
    }

    @Test
    fun finishReturnsTheCountTheCoalescerStillHolds() {
        var now = 1_000L
        val beat = ContextTokenBeat(intervalMs = 150L) { now }
        assertEquals(10, beat.observe(10))
        now = 1_005L
        assertNull(beat.observe(11))
        assertEquals(11, beat.finish(11))
    }

    @Test
    fun finishIsNullWhenTheCountAlreadyWentOutOrIsEmpty() {
        val beat = ContextTokenBeat(intervalMs = 150L) { 0L }
        assertEquals(10, beat.observe(10))
        assertNull(beat.finish(10))
        assertNull(beat.finish(0))
        assertNull(beat.finish(-1))
    }

    @Test
    fun finishReasonCodesMapAndAnUnknownCodeFails() {
        assertEquals("STOP", EngineTurnCounts.finishReasonOf(0))
        assertEquals("LENGTH", EngineTurnCounts.finishReasonOf(1))
        val error = runCatching { EngineTurnCounts.finishReasonOf(7) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException || error is IllegalStateException)
    }
}
