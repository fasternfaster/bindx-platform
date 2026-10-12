package org.bindx.runtime.engine.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerReleaseGateTest {
    @Test
    fun releasesImmediatelyWhenIdle() {
        val released = mutableListOf<String>()
        val gate = WorkerReleaseGate { released += it }
        assertTrue(gate.request("IMAGE"))
        assertEquals(listOf("IMAGE"), released)
    }

    @Test
    fun defersReleaseUntilLastJobEnds() {
        val released = mutableListOf<String>()
        val gate = WorkerReleaseGate { released += it }
        gate.jobStarted()
        gate.jobStarted()
        assertFalse(gate.request("IMAGE"))
        assertFalse(gate.request("IMAGE"))
        gate.jobFinished()
        assertEquals(emptyList<String>(), released)
        gate.jobFinished()
        assertEquals(listOf("IMAGE"), released)
    }

    @Test
    fun allSupersedesQueuedKinds() {
        val released = mutableListOf<String>()
        val gate = WorkerReleaseGate { released += it }
        gate.jobStarted()
        gate.request("TEXT")
        gate.request("ALL")
        gate.jobFinished()
        assertEquals(listOf("ALL"), released)
    }
}
