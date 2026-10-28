package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundLeaseTest {
    private var now = 1_000L
    private val lease = ForegroundLease(clock = { now }, idleLingerMs = 5_000L, hungTimeoutMs = 120_000L)

    @Test
    fun heartbeatsKeepAnActiveTurnPastTheIdleLinger() {
        lease.turnStarted()
        repeat(60) {
            now += 1_000L
            lease.beat()
            assertFalse(lease.expired(now, modelResident = false))
        }
        assertEquals(now + 120_000L, lease.deadline(modelResident = false))
    }

    @Test
    fun outsideDropIsRefusedWhileATurnIsActive() {
        lease.hold()
        lease.turnStarted()
        assertFalse(lease.dropAllowed())
        lease.turnFinished()
        assertTrue(lease.dropAllowed())
    }

    @Test
    fun silentTurnExpiresAfterTheHungTimeout() {
        lease.turnStarted()
        now += 119_999L
        assertFalse(lease.expired(now, modelResident = true))
        now += 1L
        assertTrue(lease.expired(now, modelResident = true))
        lease.released()
        assertEquals(0, lease.activeTurns())
        assertNull(lease.deadline(modelResident = false))
    }

    @Test
    fun idleCountsDownFromTheLastHeartbeatWhenKeepWarmIsOff() {
        lease.turnStarted()
        now += 30_000L
        lease.turnFinished()
        assertEquals(now + 5_000L, lease.deadline(modelResident = true))
        assertEquals(now + 5_000L, lease.deadline(modelResident = false))
        now += 4_999L
        assertFalse(lease.expired(now, modelResident = true))
        now += 1L
        assertTrue(lease.expired(now, modelResident = true))
    }

    @Test
    fun keepWarmHoldsAResidentModelWithNoDeadline() {
        lease.keepsWarm = { true }
        lease.turnStarted()
        now += 3_000L
        lease.turnFinished()
        assertNull(lease.deadline(modelResident = true))
        now += 24L * 3_600_000L
        assertFalse(lease.expired(now, modelResident = true))
    }

    @Test
    fun keepWarmWithNothingResidentStillLingersOnly() {
        lease.keepsWarm = { true }
        lease.turnStarted()
        lease.turnFinished()
        assertEquals(now + 5_000L, lease.deadline(modelResident = false))
    }

    @Test
    fun keepWarmDoesNotHideAHungTurn() {
        lease.keepsWarm = { true }
        lease.turnStarted()
        assertEquals(now + 120_000L, lease.deadline(modelResident = true))
    }

    @Test
    fun elevateBeforeItsTurnSurvivesUntilTheTurnStarts() {
        lease.hold()
        now += 2_000L
        assertFalse(lease.expired(now, modelResident = false))
        lease.turnStarted()
        now += 60_000L
        assertFalse(lease.expired(now, modelResident = false))
    }
}
