package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [KeepWarmGate]: the turn count and deferred pressure behind [LifecycleManager]. */
class LifecycleManagerTest {
    @Test
    fun pressureWhileIdleReleasesAtOnce() {
        val gate = KeepWarmGate()
        assertTrue(gate.pressure("trim 40"))
    }

    @Test
    fun pressureDuringATurnWaitsForTheLastTurn() {
        val gate = KeepWarmGate()
        gate.turnStarted()
        gate.turnStarted()
        assertFalse(gate.pressure("low memory"))
        assertNull(gate.turnFinished())
        assertEquals("low memory", gate.turnFinished())
        assertNull(gate.turnFinished())
        assertEquals(0, gate.activeTurns())
    }

    @Test
    fun aTurnWithoutPressureEndsWithNothingToRelease() {
        val gate = KeepWarmGate()
        assertEquals(1, gate.turnStarted())
        assertNull(gate.turnFinished())
    }
}
