package org.bindx.manager.ui.components.playground

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkStartupTest {
    private fun cfg(name: String, task: BenchmarkTask, withResults: Boolean = false) = SavedBenchmarkConfig(
        name = name,
        settings = BenchmarkSettings(),
        prompts = listOf("p"),
        expectedAnswers = listOf(""),
        candidateKeys = emptyList(),
        savedResults = if (withResults) listOf(SavedCandidateResultData(candidateKey = "k", displayLabel = "k", turns = emptyList(), isFinished = true)) else emptyList(),
        task = task.name,
    )

    private val textQuick = cfg("Quick", BenchmarkTask.TEXT, withResults = true)
    private val ttsQuick = cfg("Quick", BenchmarkTask.TTS)
    private val sttOther = cfg("Other", BenchmarkTask.STT, withResults = true)
    private val all = listOf(textQuick, ttsQuick, sttOther)

    @Test
    fun appStartReopensTheLastUsedTaskNotTheFirstSlotWithThatName() {
        assertEquals(ttsQuick, BenchmarkTaskScope.initial(all, "Quick", BenchmarkTask.TTS))
        assertEquals(textQuick, BenchmarkTaskScope.initial(all, "Quick", BenchmarkTask.TEXT))
    }

    @Test
    fun aMissingSlotFallsBackWithinTheSameTaskOrStartsFresh() {
        assertEquals(sttOther, BenchmarkTaskScope.initial(all, "Quick", BenchmarkTask.STT))
        assertNull(BenchmarkTaskScope.initial(listOf(textQuick), "Quick", BenchmarkTask.TTS))
    }

    @Test
    fun savesFromBeforeTheTaskWasStoredStillMatchByName() {
        assertEquals(sttOther, BenchmarkTaskScope.initial(all, "other", null))
        assertEquals(textQuick, BenchmarkTaskScope.initial(all, null, null))
    }

    @Test
    fun aNeverSavedTaskStartsFromItsOwnDefaults() {
        assertEquals(listOf(BenchmarkTaskScope.TEXT_DEFAULT_PROMPT), BenchmarkTaskScope.freshPrompts(BenchmarkTask.TEXT))
        assertEquals(listOf(""), BenchmarkTaskScope.freshPrompts(BenchmarkTask.TTS))
        assertEquals(listOf(""), BenchmarkTaskScope.freshPrompts(BenchmarkTask.STT))
        assertEquals(listOf(BenchmarkImageRun.DEFAULT_PROMPT), BenchmarkTaskScope.freshPrompts(BenchmarkTask.IMAGE))
    }
}
