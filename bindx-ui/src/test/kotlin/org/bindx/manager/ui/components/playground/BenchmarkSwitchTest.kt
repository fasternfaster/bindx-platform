package org.bindx.manager.ui.components.playground

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkSwitchTest {
    private fun finished(key: String) = SavedBenchmarkConfig(
        name = "Quick Benchmark",
        task = BenchmarkTask.TTS.name,
        savedResults = listOf(
            SavedCandidateResultData(
                candidateKey = key,
                displayLabel = key,
                task = BenchmarkTask.TTS.name,
                turns = listOf(TurnResult(prompt = "Hello", response = "Audio 1.0s")),
                isFinished = true,
            ),
        ),
    )

    @Test
    fun runningAlwaysAsks() {
        val current = finished("kokoro")
        assertTrue(BenchmarkSwitch.needsOffer(running = true, current = current, stored = current))
    }

    @Test
    fun storedResultsDoNotAsk() {
        val current = finished("kokoro")
        assertFalse(BenchmarkSwitch.needsOffer(running = false, current = current, stored = current))
    }

    @Test
    fun unsavedResultsAsk() {
        assertTrue(BenchmarkSwitch.needsOffer(running = false, current = finished("kokoro"), stored = null))
    }

    @Test
    fun changedResultsAsk() {
        val current = finished("kokoro")
        val stored = finished("piper")
        assertTrue(BenchmarkSwitch.needsOffer(running = false, current = current, stored = stored))
    }

    @Test
    fun emptyBenchmarkDoesNotAsk() {
        val current = SavedBenchmarkConfig(name = "Quick Benchmark", task = BenchmarkTask.TTS.name)
        assertFalse(BenchmarkSwitch.needsOffer(running = false, current = current, stored = null))
    }
}
