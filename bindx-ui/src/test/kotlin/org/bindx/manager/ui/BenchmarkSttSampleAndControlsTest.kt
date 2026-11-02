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
            BenchmarkRunControls.state(selected, untickedKeys = setOf("b"), resultKeys = setOf("a"), inputsReady = ready, running = false)
        }
        perTask.forEach {
            assertEquals(listOf("Run Selected", "View Results", "Re-run All"), it.controls)
            assertTrue(it.runSelectedEnabled && it.rerunAllEnabled)
            // Ticked and installed only; "b" is unticked, "gone" is not installed.
            assertEquals("Run Selected (1)", it.runSelectedLabel)
            assertEquals(listOf("a"), it.runSelected.map { c -> c.model.id })
            // Re-run All ignores ticks; not-installed entries are skipped (their old data is kept by resultsForRerun).
            assertEquals(listOf("a", "b"), it.runnable.map { c -> c.model.id })
            // Re-run All includes the not-installed entry so the run marks it Skipped.
            assertEquals(listOf("a", "b", "gone"), it.rerunAll.map { c -> c.model.id })
        }
    }

    @Test
    fun sttRunNeedsAClipAndACandidate() {
        assertFalse(BenchmarkRunControls.inputsReady(BenchmarkTask.STT, prompts = emptyList(), clipCount = 0))
        assertTrue(BenchmarkRunControls.inputsReady(BenchmarkTask.STT, prompts = emptyList(), clipCount = 1))
        val noCand = BenchmarkRunControls.state(emptyList(), emptySet(), emptySet(), inputsReady = true, running = false)
        assertFalse(noCand.runSelectedEnabled)
        val fresh = BenchmarkRunControls.state(listOf(cand("w")), emptySet(), emptySet(), inputsReady = true, running = false)
        assertTrue(fresh.runSelectedEnabled)
        assertEquals("Run Selected (1)", fresh.runSelectedLabel)
        assertEquals(listOf("Run Selected"), fresh.controls)
        assertFalse(BenchmarkRunControls.state(listOf(cand("w")), emptySet(), emptySet(), inputsReady = true, running = true).runSelectedEnabled)
        // Nothing ticked: Run Selected (0) is disabled.
        val none = BenchmarkRunControls.state(listOf(cand("w")), setOf("w"), emptySet(), inputsReady = true, running = false)
        assertEquals("Run Selected (0)", none.runSelectedLabel)
        assertFalse(none.runSelectedEnabled)
        assertFalse(BenchmarkRunControls.inputsReady(BenchmarkTask.TTS, prompts = listOf(" "), clipCount = 3))
    }
}
