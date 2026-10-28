package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveContextCountTest {
    @Test
    fun prefillPublishesThenDecodeStepsWaitForTheBeat() {
        var now = 1_000L
        val live = LiveContextCount(resident = 0, beat = ContextTokenBeat(intervalMs = 150L) { now })
        assertEquals(40, live.onPrefill(40))
        now = 1_040L
        assertNull(live.onDecodeStep())
        now = 1_150L
        assertEquals(42, live.onDecodeStep())
        assertEquals(42, live.occupancy())
    }

    @Test
    fun warmSessionAddsTheNewPrefillToTheResidentCount() {
        var now = 0L
        val live = LiveContextCount(resident = 1_008, beat = ContextTokenBeat { now })
        assertEquals(1_020, live.onPrefill(12))
        now = 200L
        assertEquals(1_021, live.onDecodeStep())
    }

    @Test
    fun smallerPrefillDoesNotShrinkTheCount() {
        val live = LiveContextCount(resident = 0, beat = ContextTokenBeat { 0L })
        assertEquals(40, live.onPrefill(40))
        assertNull(live.onPrefill(10))
        assertEquals(40, live.occupancy())
    }
}
