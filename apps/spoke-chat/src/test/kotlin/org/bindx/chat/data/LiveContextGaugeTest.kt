package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveContextGaugeTest {
    @Test
    fun `cold reload prefill never draws below the size the branch already had`() {
        val gauge = LiveContextGauge(startValue = 1949)
        // The engine re-reads the history from zero.
        assertEquals(1949, gauge.onBeat(120, generating = false))
        assertEquals(1949, gauge.onBeat(900, generating = false))
        assertEquals(1949, gauge.onBeat(1500, generating = false))
        // New text lands on top of the history.
        assertEquals(2010, gauge.onBeat(2010, generating = false))
    }

    @Test
    fun `the gauge follows each beat up and the final total is the last beat so nothing jumps`() {
        val gauge = LiveContextGauge(startValue = 1100)
        val shown = mutableListOf<Int>()
        shown += gauge.onBeat(1180, generating = false) // prefill
        shown += gauge.onBeat(1240, generating = false) // prefill done
        shown += gauge.onBeat(1290, generating = true) // reply grows
        shown += gauge.onBeat(1355, generating = true)
        assertEquals(listOf(1180, 1240, 1290, 1355), shown)
        // The turn ends with the engine's own total, the same count as the last beat.
        assertEquals(1355, gauge.onFinal(1355))
        assertEquals(1355, gauge.value)
    }

    @Test
    fun `once the reply runs the live value is never lower than an earlier one`() {
        val gauge = LiveContextGauge(startValue = 0)
        assertEquals(500, gauge.onBeat(500, generating = true))
        assertEquals(500, gauge.onBeat(480, generating = true))
        assertEquals(520, gauge.onBeat(520, generating = true))
    }

    @Test
    fun `a shorter re-read history moves the gauge when the reply starts, not at the end`() {
        // Phone log 2026-10-27 14:47 ET, LiteRT: the previous turn ended at 1344 (its thinking included); the
        // re-sent history without that thinking read as 795; the reply ended at 1219.
        val gauge = LiveContextGauge(startValue = 1344)
        assertEquals(1344, gauge.onBeat(795, generating = false)) // prefill report, reply not started
        assertEquals(796, gauge.onBeat(796, generating = true)) // first reply token: engine count
        val shown = listOf(801, 805, 1201, 1210).map { gauge.onBeat(it, generating = true) }
        assertEquals(listOf(801, 805, 1201, 1210), shown)
        // The final total is at or above the live count, never below it.
        val live = gauge.value
        val final = gauge.onFinal(1219)
        assertEquals(1219, final)
        assertTrue(final >= live)
    }

    @Test
    fun `a longer history keeps growing from the engine count with no drop`() {
        val gauge = LiveContextGauge(startValue = 1100)
        assertEquals(1100, gauge.onBeat(400, generating = false)) // cold re-read in progress
        assertEquals(1240, gauge.onBeat(1240, generating = false))
        assertEquals(1241, gauge.onBeat(1241, generating = true))
        assertEquals(1300, gauge.onBeat(1300, generating = true))
        assertEquals(1302, gauge.onFinal(1302))
    }

    @Test
    fun `the first beat after the first token is the baseline for generated tokens`() {
        val gauge = LiveContextGauge(startValue = 0)
        gauge.onBeat(800, generating = false)
        assertEquals(0, gauge.generatedSince(800))
        gauge.onBeat(803, generating = true)
        gauge.onBeat(860, generating = true)
        assertEquals(57, gauge.generatedSince(860))
    }

    @Test
    fun `the engine total wins over a live beat that was higher`() {
        val gauge = LiveContextGauge(startValue = 100)
        gauge.onBeat(2200, generating = true)
        assertEquals(2100, gauge.onFinal(2100))
    }

    @Test
    fun `no engine total keeps the drawn value`() {
        val gauge = LiveContextGauge(startValue = 100)
        gauge.onBeat(300, generating = true)
        assertEquals(300, gauge.onFinal(0))
    }

    @Test
    fun `a turn with no beats and no total shows the starting size`() {
        val gauge = LiveContextGauge(startValue = 640)
        assertEquals(640, gauge.value)
        assertEquals(-1, gauge.lastBeat)
    }
}
