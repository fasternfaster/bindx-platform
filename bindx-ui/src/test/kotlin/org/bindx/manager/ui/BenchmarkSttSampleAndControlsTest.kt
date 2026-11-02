package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkRunControls
import org.bindx.manager.ui.components.playground.BenchmarkSttInputs
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkSttSampleAndControlsTest {
    @Test
    fun bundledSampleCarriesItsTranscriptAndItSurvivesSave() {
        val clip = BenchmarkSttInputs.sampleClip("/data/clip.wav", 6625)
        assertEquals(BenchmarkSttInputs.SAMPLE_TRANSCRIPT, clip.expectedTranscript)
        val reloaded = BenchmarkSttInputs.fromJson(BenchmarkSttInputs.toJson(listOf(clip)))
        assertEquals(listOf(clip), reloaded)
        // A perfect transcript scores 0; case and punctuation are ignored.
        assertEquals(0.0, BenchmarkSttInputs.wordErrorRate(clip.expectedTranscript, "after early nightfall, the yellow lamps would light up here and there the squalid quarter of the brothels")!!, 0.0)
        // An edited transcript persists too.
        val edited = clip.copy(expectedTranscript = "after early nightfall")
        assertEquals("after early nightfall", BenchmarkSttInputs.fromJson(BenchmarkSttInputs.toJson(listOf(edited)))[0].expectedTranscript)
    }

    private fun cand(id: String, installed: Boolean = true) =
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.STT), isModelAvailable = installed)

    @Test
    fun everyTaskExposesTheSameRunControls() {
        val selected = listOf(cand("a"), cand("b"), cand("gone", installed = false))
        val perTask = BenchmarkTask.entries.map { task ->
            val ready = BenchmarkRunControls.inputsReady(task, prompts = listOf("Hi"), clipCount = 1)
            assertTrue("$task inputs", ready)
            BenchmarkRunControls.state(selected, resultKeys = setOf("a"), inputsReady = ready, running = false)
        }
        perTask.forEach {
            assertEquals(listOf("Run", "View Results", "Re-run All", "Re-run Selected"), it.controls)
            assertTrue(it.runEnabled && it.rerunAllEnabled && it.rerunSelectedEnabled)
            assertEquals("Run Added Models (1)", it.runLabel)
            assertEquals(listOf("b"), it.target.map { c -> c.model.id })
            // Not-installed candidates are skipped (their old data is kept by resultsForRerun).
            assertEquals(listOf("a", "b"), it.runnable.map { c -> c.model.id })
        }
    }

    @Test
    fun sttRunNeedsAClipAndACandidate() {
        assertFalse(BenchmarkRunControls.inputsReady(BenchmarkTask.STT, prompts = emptyList(), clipCount = 0))
        assertTrue(BenchmarkRunControls.inputsReady(BenchmarkTask.STT, prompts = emptyList(), clipCount = 1))
        val noCand = BenchmarkRunControls.state(emptyList(), emptySet(), inputsReady = true, running = false)
        assertFalse(noCand.runEnabled)
        val fresh = BenchmarkRunControls.state(listOf(cand("w")), emptySet(), inputsReady = true, running = false)
        assertTrue(fresh.runEnabled)
        assertEquals("Run Benchmark (1 Models)", fresh.runLabel)
        assertEquals(listOf("Run"), fresh.controls)
        assertFalse(BenchmarkRunControls.state(listOf(cand("w")), emptySet(), inputsReady = true, running = true).runEnabled)
        assertFalse(BenchmarkRunControls.inputsReady(BenchmarkTask.TTS, prompts = listOf(" "), clipCount = 3))
    }

    @Test
    fun platformRecognizerFailsClearlyInSttBenchmark() {
        assertTrue(BenchmarkSttInputs.unsupportedReason(BenchmarkSttInputs.PLATFORM_STT_ID)!!.contains("cannot transcribe audio files"))
        assertEquals(null, BenchmarkSttInputs.unsupportedReason("whisper-base"))
    }
}
