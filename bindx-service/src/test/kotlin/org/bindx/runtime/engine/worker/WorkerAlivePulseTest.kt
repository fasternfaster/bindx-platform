package org.bindx.runtime.engine.worker

import java.util.Collections
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerAlivePulseTest {
    @Test
    fun clock_beatsAboutEveryTenSecondsAndDoesNotBurst() {
        val clock = AliveBeatClock(WorkerAlivePulse.INTERVAL_MS, startedAtMs = 1_000L)
        assertNull(clock.take(10_999L, open = true))
        assertEquals(10_000L, clock.take(11_000L, open = true))
        assertNull(clock.take(11_000L, open = true))
        assertEquals(20_000L, clock.take(21_000L, open = true))
        assertNull(clock.take(25_000L, open = false))
        assertEquals(0L, clock.millisUntil(31_000L))
    }

    @Test
    fun gate_repeatsCode5UntilIdleAndKeepsPhases() {
        val events = RecordingEvents()
        val detail = InferenceStatusDetail.encode("TEXT_LLM", "qwen", "", "")
        val gate = WorkerAliveGate(events, detail, startedAtMs = 0L, startPulse = false)
        gate.onStatus(InferenceStatus.LOADING_WEIGHTS, detail, 1L)
        gate.beat(10_000L)
        gate.beat(20_000L)
        gate.onStatus(InferenceStatus.GENERATING, detail, 21_000L)
        gate.beat(30_000L)
        gate.onStatus(InferenceStatus.IDLE, detail, 40_000L)
        gate.beat(41_000L)
        gate.close()
        assertEquals(
            listOf(
                InferenceStatus.LOADING_WEIGHTS,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.GENERATING,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.IDLE,
            ),
            events.codes,
        )
        assertEquals(listOf(10_000L, 20_000L, 30_000L), events.aliveElapsed)
        assertEquals(detail, events.aliveDetail.single())
    }

    @Test
    fun gate_errorAndFinishStopTheBeat() {
        val finished = RecordingEvents()
        val finishGate = WorkerAliveGate(finished, "v=1", startedAtMs = 0L, startPulse = false)
        finishGate.onFinished(1, 1, 1L, "{}")
        finishGate.beat(10_000L)
        assertEquals(listOf(-2), finished.codes)

        val failed = RecordingEvents()
        val errorGate = WorkerAliveGate(failed, "v=1", startedAtMs = 0L, startPulse = false)
        errorGate.onError(1, "nope")
        errorGate.beat(10_000L)
        assertEquals(listOf(-1), failed.codes)
    }

    @Test
    fun pulse_beatsWhileCallerIsBlocked() {
        val beats = Collections.synchronizedList(mutableListOf<Long>())
        val start = System.currentTimeMillis()
        val pulse = WorkerAlivePulse(
            startedAtMs = start,
            intervalMs = 30L,
            onBeat = { beats.add(it) },
        )
        pulse.start()
        try {
            Thread.sleep(200)
            assertTrue("beats=$beats", beats.size >= 2)
        } finally {
            pulse.close()
        }
        val stopped = beats.size
        Thread.sleep(90)
        assertEquals(stopped, beats.size)
    }

    private class RecordingEvents : WorkerTurnEvents {
        val codes = mutableListOf<Int>()
        val aliveElapsed = mutableListOf<Long>()
        val aliveDetail = mutableSetOf<String>()

        override fun onStatus(code: Int, detail: String, elapsedMs: Long) {
            codes += code
            if (code == InferenceStatus.WORKER_ALIVE) {
                aliveElapsed += elapsedMs
                aliveDetail += detail
            }
        }

        override fun onError(code: Int, message: String) {
            codes += -1
        }

        override fun onFinished(chunksWritten: Int, promptTokens: Int, durationMs: Long, auditJson: String) {
            codes += -2
        }
    }
}
