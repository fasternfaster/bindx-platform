package org.bindx.audio.duplex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoipSessionManagerTest {

    @Test
    fun testStatusProperties() {
        val status = VoipSessionManager.Status(
            modeInCommunication = true,
            audioSessionId = 42,
            aecAvailable = true,
            aecEnabled = true,
            nsAvailable = false,
            nsEnabled = false,
            sampleRate = 16_000,
        )

        assertTrue(status.modeInCommunication)
        assertEquals(42, status.audioSessionId)
        assertTrue(status.aecAvailable)
        assertTrue(status.aecEnabled)
        assertFalse(status.nsAvailable)
        assertFalse(status.nsEnabled)
        assertEquals(16_000, status.sampleRate)
    }

    @Test
    fun testSampleRateConstant() {
        assertEquals(16_000, VoipSessionManager.SAMPLE_RATE)
    }
}
