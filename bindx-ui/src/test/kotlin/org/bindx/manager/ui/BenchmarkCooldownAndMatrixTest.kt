package org.bindx.manager.ui

import kotlinx.coroutines.runBlocking
import org.bindx.manager.ui.components.playground.BenchmarkCooldownPolicy
import org.bindx.manager.ui.components.playground.BenchmarkCooldownPolicy.Outcome
import org.bindx.manager.ui.components.playground.BenchmarkCooldownPolicy.Reading
import org.bindx.manager.ui.components.playground.naturalCompare
import org.bindx.manager.ui.components.playground.sortMatrixRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkCooldownAndMatrixTest {

    private class Harness(readings: List<Reading>) {
        private val queue = ArrayDeque(readings)
        private var last = readings.last()
        var waits = 0
        var sleeps = 0L
        var skip = false
        var cancel = false
        fun read(): Reading = (queue.removeFirstOrNull() ?: last).also { last = it }
        suspend fun run(batResume: Float = 36.0f): Outcome = BenchmarkCooldownPolicy.awaitResume(
            batteryResumeCelsius = batResume,
            read = ::read,
            isCancelled = { cancel },
            isSkipped = { skip },
            onWaiting = { _, _ -> waits++ },
            sleep = { sleeps += it },
        )
    }

    @Test
    fun coolDeviceRunsImmediately() = runBlocking {
        val h = Harness(listOf(Reading(41f, 33f)))
        assertEquals(Outcome.READY, h.run())
        assertEquals(0, h.waits)
    }

    @Test
    fun exactlyAtResumeThresholdIsReady() = runBlocking {
        val h = Harness(listOf(Reading(BenchmarkCooldownPolicy.SOC_RESUME_CELSIUS, 36.0f)))
        assertEquals(Outcome.READY, h.run())
    }

    @Test
    fun hotSocBelowOldTriggerStillWaits() = runBlocking {
        // Old logic only paused at SoC >= 75; 74C started the next run immediately.
        val h = Harness(listOf(Reading(74f, 35f), Reading(60f, 35f), Reading(50f, 35f)))
        assertEquals(Outcome.COOLED, h.run())
        assertEquals(2, h.waits)
        assertEquals(2 * BenchmarkCooldownPolicy.POLL_INTERVAL_MS, h.sleeps)
    }

    @Test
    fun batteryAboveResumeWaits() = runBlocking {
        val h = Harness(listOf(Reading(45f, 36.6f), Reading(45f, 36.0f)))
        assertEquals(Outcome.COOLED, h.run(batResume = 36.0f))
        assertEquals(1, h.waits)
    }

    @Test
    fun noTimeCap() = runBlocking {
        val hot = List(900) { Reading(90f, 40f) }
        val h = Harness(hot + Reading(49f, 35f))
        assertEquals(Outcome.COOLED, h.run())
        assertEquals(900, h.waits)
    }

    @Test
    fun skipAndCancel() = runBlocking {
        val skip = Harness(listOf(Reading(90f, 40f))).apply { this.skip = true }
        assertEquals(Outcome.SKIPPED, skip.run())
        val cancel = Harness(listOf(Reading(90f, 40f))).apply { this.cancel = true }
        assertEquals(Outcome.CANCELLED, cancel.run())
    }

    @Test(expected = BenchmarkCooldownPolicy.SensorUnavailableException::class)
    fun missingSensorFailsFast() {
        runBlocking { Harness(listOf(Reading(0f, 0f))).run() }
    }

    @Test
    fun socBelowResumeButBatteryHotKeepsWaitingThenResumesOnItsOwn() = runBlocking {
        // Nov 1 phone run: SoC fell under 50C but battery sat at 37-40C (logcat), so the gate held.
        val readings = listOf(Reading(70f, 39f), Reading(48f, 37.3f), Reading(46f, 36.4f), Reading(45f, 36.0f))
        val seen = mutableListOf<List<BenchmarkCooldownPolicy.Sensor>>()
        val q = ArrayDeque(readings)
        val outcome = BenchmarkCooldownPolicy.awaitResume(
            batteryResumeCelsius = 36.0f,
            read = { q.removeFirst() },
            isCancelled = { false },
            isSkipped = { false },
            onWaiting = { r, _ -> seen += BenchmarkCooldownPolicy.blockers(r, 36.0f) },
            sleep = {},
        )
        assertEquals(Outcome.COOLED, outcome)
        assertEquals(
            listOf(
                listOf(BenchmarkCooldownPolicy.Sensor.SOC, BenchmarkCooldownPolicy.Sensor.BATTERY),
                listOf(BenchmarkCooldownPolicy.Sensor.BATTERY),
                listOf(BenchmarkCooldownPolicy.Sensor.BATTERY),
            ),
            seen,
        )
    }

    @Test
    fun socDropResumesNextPollWhenBatteryAlreadyCool() = runBlocking {
        val h = Harness(listOf(Reading(55f, 33f), Reading(49.9f, 33f)))
        assertEquals(Outcome.COOLED, h.run())
        assertEquals(1, h.waits)
    }

    @Test
    fun statusTextLeadsWithTheBlockingSensor() {
        val text = BenchmarkCooldownPolicy.statusText(Reading(48.2f, 37.3f), 36.0f, 95_000L)
        assertTrue(text, text.startsWith("Cooling: waiting on Bat 37.3"))
        assertTrue(text, text.contains("SoC 48.2"))
        assertTrue(text, text.endsWith("(95s)"))
        val both = BenchmarkCooldownPolicy.statusText(Reading(60f, 37f), 36.0f, 0L)
        assertTrue(both, both.startsWith("Cooling: waiting on SoC 60.0"))
        assertTrue(both, both.contains("+ Bat 37.0"))
    }

    @Test
    fun naturalCompareIsNumericAware() {
        assertTrue(naturalCompare("Qwen3 1.7B", "Qwen3 14B") < 0)
        assertTrue(naturalCompare("model 9", "model 10") < 0)
        assertTrue(naturalCompare("abc", "ABD") < 0)
        assertEquals(0, naturalCompare("Q4_0", "q4_0"))
    }

    @Test
    fun sortNumericWithMissingLast() {
        data class R(val name: String, val v: Double?)
        val rows = listOf(R("a", 9.5), R("b", null), R("c", 102.0), R("d", 9.5), R("e", 20.0))
        val asc = sortMatrixRows(rows, ascending = true) { it.v }.map { it.name }
        assertEquals(listOf("a", "d", "e", "c", "b"), asc)
        val desc = sortMatrixRows(rows, ascending = false) { it.v }.map { it.name }
        assertEquals(listOf("c", "e", "a", "d", "b"), desc)
    }

    @Test
    fun sortTextColumns() {
        val rows = listOf("Qwen3 14B", "gemma 4", "Qwen3 1.7B")
        assertEquals(listOf("gemma 4", "Qwen3 1.7B", "Qwen3 14B"), sortMatrixRows(rows, true) { it })
    }
}
