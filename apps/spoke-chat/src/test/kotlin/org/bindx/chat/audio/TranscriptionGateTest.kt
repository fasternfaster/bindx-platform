package org.bindx.chat.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionGateTest {
    @Test
    fun aRunningTranscriptionDeliversOnce() {
        val gate = TranscriptionGate()
        val t = gate.open()
        assertTrue(gate.admits(t))
        gate.close(t)
        assertFalse(gate.admits(t))
    }

    @Test
    fun cancelDropsTheLateResult() {
        val gate = TranscriptionGate()
        val t = gate.open()
        assertTrue(gate.cancel())
        assertFalse(gate.admits(t))
        assertFalse(gate.isOpen())
    }

    @Test
    fun aLateResultFromACancelledRunNeverReachesTheNextRecording() {
        val gate = TranscriptionGate()
        val first = gate.open()
        gate.cancel()
        val second = gate.open()
        assertFalse(gate.admits(first))
        assertTrue(gate.admits(second))
    }

    @Test
    fun cancelWithNothingRunningSaysSo() {
        val gate = TranscriptionGate()
        assertFalse(gate.cancel())
        val t = gate.open()
        gate.close(t)
        assertFalse(gate.cancel())
    }
}
