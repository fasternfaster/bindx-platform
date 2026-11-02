package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkMatrixColumns
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkSpeech
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedTurnResultData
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
                prompt = "p", response = "r", durationMs = procMs * 3, audioDurationMs = audioMs,
                realTimeFactor = BenchmarkSpeech.realTimeFactor(procMs, audioMs), generationMs = procMs,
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
        assertEquals("n/a", BenchmarkSpeech.rtfText(null))
        assertEquals("0.42", BenchmarkSpeech.rtfText(0.4234))
        assertEquals("RTF 0.50 = 1.00s generation / 2.00s audio", BenchmarkSpeech.turnRtfLine(1000, 2000))
        assertEquals("RTF 0.50 = 1.00s synth-to-file / 2.00s audio", BenchmarkSpeech.turnRtfLine(1000, 2000, wallClock = true))
        assertEquals("RTF 1.01 = 6.67s recognition, clip fed in real time / 6.63s audio", BenchmarkSpeech.turnRtfLine(6667, 6625, wallClock = true, stt = true))
        assertEquals("RTF (real-time fed)", BenchmarkSpeech.rtfLabel(wallClock = true, stt = true))
        assertEquals("RTF (synth-to-file)", BenchmarkSpeech.rtfLabel(wallClock = true, stt = false))
        assertEquals("RTF (gen)", BenchmarkSpeech.rtfLabel(wallClock = false, stt = true))
        assertEquals("RTF n/a (generation time not reported)", BenchmarkSpeech.turnRtfLine(0, 2000))
        assertNull(BenchmarkSpeech.turnRtfLine(1000, 0))
    }

    @Test
    fun rtfIsGenerationOnlyAndNeverFallsBackToTotal() {
        // Total 1500 ms, generation 500 ms: RTF uses generation.
        assertEquals(0.25, tts("a", 500, 2000).overallRealTimeFactor, 1e-9)
        val noGen = tts("b", 500, 2000).let { r -> r.copy(turns = r.turns.map { it.copy(generationMs = 0) }) }
        assertEquals(0.0, noGen.overallRealTimeFactor, 0.0)
        assertEquals("n/a", matrixColumnsFor(listOf(noGen), 1, false, false).first { it.id == "rtf" }.text(noGen))
        // One turn without generation time makes the whole RTF n/a rather than a partial sum.
        val mixed = tts("c", 500, 2000).let { r -> r.copy(turns = r.turns + r.turns.map { it.copy(generationMs = 0) }) }
        assertEquals(0.0, mixed.overallRealTimeFactor, 0.0)
    }

    @Test
    fun oldSavesWithoutGenerationTimeShowNa() {
        val cand = BenchmarkCandidate(PlaygroundModel(id = "old", displayName = "old", modality = Modality.TTS))
        val old = SavedTurnResultData(prompt = "p", response = "r", durationMs = 500, audioDurationMs = 2000, realTimeFactor = 0.25)
        val json = old.toJson()
        assertFalse(json.has("generationMs"))
        val turn = BenchmarkResultCodec.toTurn(SavedTurnResultData.fromJson(json))
        assertEquals(0L, turn.generationMs)
        assertEquals(0.0, turn.realTimeFactor, 0.0)
        val r = BenchmarkCandidateResult(cand, task = BenchmarkTask.TTS, turns = listOf(turn), isFinished = true)
        assertEquals("n/a", BenchmarkSpeech.rtfText(r.overallRealTimeFactor))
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
