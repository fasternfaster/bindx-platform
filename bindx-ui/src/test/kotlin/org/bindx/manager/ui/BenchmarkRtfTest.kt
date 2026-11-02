package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkMatrixColumns
import org.bindx.manager.ui.components.playground.BenchmarkSpeech
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.TtsSamplePhrases
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.generateMarkdownSummary
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.components.playground.sortMatrixRows
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRtfTest {
    private fun tts(id: String, procMs: Long, audioMs: Long, task: BenchmarkTask = BenchmarkTask.TTS) = BenchmarkCandidateResult(
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TTS)),
        task = task,
        turns = listOf(
            TurnResult(
                prompt = "p", response = "r", durationMs = procMs, audioDurationMs = audioMs,
                realTimeFactor = BenchmarkSpeech.realTimeFactor(procMs, audioMs),
            ),
        ),
        totalDurationMs = procMs,
        isFinished = true,
    )

    @Test
    fun rtfColorAndTextFollowLowerIsBetter() {
        assertEquals(BenchmarkSpeech.RTF_FAST_COLOR, BenchmarkSpeech.rtfColor(0.4))
        assertEquals(BenchmarkSpeech.RTF_SLOW_COLOR, BenchmarkSpeech.rtfColor(1.2))
        assertEquals(BenchmarkSpeech.RTF_TOO_SLOW_COLOR, BenchmarkSpeech.rtfColor(2.0))
        assertEquals(BenchmarkSpeech.RTF_UNKNOWN_COLOR, BenchmarkSpeech.rtfColor(0.0))
        assertEquals("---", BenchmarkSpeech.rtfText(null))
        assertEquals("0.42", BenchmarkSpeech.rtfText(0.4234))
        assertEquals("RTF 0.50 = 1.00s processing / 2.00s audio", BenchmarkSpeech.turnRtfLine(1000, 2000))
        assertNull(BenchmarkSpeech.turnRtfLine(1000, 0))
    }

    @Test
    fun rtfColumnIsFirstSpeechMetricVisibleByDefaultAndSortsLowFirst() {
        for (task in listOf(BenchmarkTask.TTS, BenchmarkTask.STT)) {
            val fast = tts("fast", 500, 2000, task)
            val slow = tts("slow", 4000, 2000, task)
            val cols = matrixColumnsFor(listOf(slow, fast), 1, false, false)
            val visible = BenchmarkMatrixColumns.visible(cols, BenchmarkMatrixColumns.DEFAULT_HIDDEN).map { it.id }
            assertEquals("rtf", visible[1])
            val rtf = cols.first { it.id == "rtf" }
            assertTrue(rtf.lowerIsBetter && rtf.numeric)
            assertEquals("0.25", rtf.text(fast))
            assertEquals(BenchmarkSpeech.RTF_TOO_SLOW_COLOR, rtf.cellColor(slow))
            // First tap sorts ascending for lower-is-better columns.
            assertEquals(listOf("fast", "slow"), sortMatrixRows(listOf(slow, fast), true, rtf.sortValue).map { it.candidate.model.id })
        }
        assertFalse(matrixColumnsFor(listOf(tts("t", 1, 1).copy(task = BenchmarkTask.TEXT)), 1, false, false).any { it.id == "rtf" })
    }

    @Test
    fun copyMarkdownHasRtfColumnAndDefinition() {
        val md = generateMarkdownSummary(listOf(tts("a", 500, 2000)), listOf("p"), false)
        assertTrue(md.contains("| RTF |") && md.contains("| 0.25 |"))
        assertTrue(md.contains(BenchmarkSpeech.RTF_DEFINITION))
        val hidden = generateMarkdownSummary(listOf(tts("a", 500, 2000)), listOf("p"), false, hiddenColumns = setOf("rtf"))
        assertFalse(hidden.contains(BenchmarkSpeech.RTF_DEFINITION))
    }

    @Test
    fun ttsSamplePhrasesAreOneSharedList() {
        assertEquals(9, TtsSamplePhrases.PHRASES.size)
        assertEquals(3, TtsSamplePhrases.indexOf(TtsSamplePhrases.PHRASES[3]))
        assertEquals(-1, TtsSamplePhrases.indexOf("my own text"))
    }
}
