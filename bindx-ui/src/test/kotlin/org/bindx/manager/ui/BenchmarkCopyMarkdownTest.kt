package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkMatrixColumns
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.generateMarkdownSummary
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copy MD per modality: same visible columns as the matrix, one row per result, task-specific input label. */
class BenchmarkCopyMarkdownTest {
    private fun result(task: BenchmarkTask, modality: String, turn: TurnResult, error: String? = null, accel: String? = null) = BenchmarkCandidateResult(
        BenchmarkCandidate(PlaygroundModel(id = "m", displayName = "Model A", modality = modality), acceleration = accel),
        task = task,
        turns = listOf(turn),
        totalTokens = turn.tokens,
        totalDurationMs = turn.durationMs,
        isFinished = error == null,
        errorMessage = error,
    )

    private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map { it.trim() }

    private fun check(results: List<BenchmarkCandidateResult>, inputs: List<String>, task: BenchmarkTask, hidden: Set<String> = emptySet()): List<String> {
        val md = generateMarkdownSummary(results, inputs, task == BenchmarkTask.TEXT, hiddenColumns = hidden, task = task)
        println("---- $task\n$md")
        val lines = md.lines()
        val table = lines.filter { it.startsWith("|") }
        val evalShown = task == BenchmarkTask.TEXT && results.any { r -> r.turns.any { it.evalPassed != null } }
        val visible = BenchmarkMatrixColumns.visible(
            matrixColumnsFor(results, inputs.size, results.any { it.totalThoughtTokens > 0 }, evalShown),
            hidden,
        ).map { it.title }
        assertEquals(visible, cells(table[0]))
        assertEquals(results.size, table.size - 2)
        table.drop(2).forEach { assertEquals(visible.size, cells(it).size) }
        return lines
    }

    @Test
    fun textHasTokenColumnsAndPrompts() {
        val r = result(BenchmarkTask.TEXT, Modality.TEXT_LLM, TurnResult(prompt = "p", response = "r", ttftMs = 200, tokPerSec = 15.0, prefillTokPerSec = 80.0, tokens = 30, durationMs = 2000, evalPassed = true), accel = "CPU")
        val lines = check(listOf(r), listOf("What is 2+2?"), BenchmarkTask.TEXT)
        val header = lines.first { it.startsWith("|") }
        assertTrue(lines.contains("**Turn 1 Prompt:** \"What is 2+2?\""))
        assertTrue(header.contains("Gen t/s") && header.contains("Prefill t/s"))
        assertFalse(header.contains("RTF") || header.contains("WER"))
        assertTrue(lines.any { it.contains("Model A \u00B7 CPU") })
    }

    @Test
    fun ttsHasAudioColumnsAndPhrases() {
        val r = result(BenchmarkTask.TTS, Modality.TTS, TurnResult(prompt = "Hello", response = "Audio", ttftMs = 300, durationMs = 900, audioDurationMs = 2000, realTimeFactor = 0.25, generationMs = 500))
        val lines = check(listOf(r), listOf("Hello"), BenchmarkTask.TTS)
        val header = lines.first { it.startsWith("|") }
        assertTrue(lines.contains("**Turn 1 Text:** \"Hello\""))
        assertTrue(header.contains("RTF") && header.contains("1st Audio") && header.contains("Audio"))
        assertFalse(header.contains("Gen t/s") || header.contains("WER"))
    }

    @Test
    fun sttHasWerAndClipLabels() {
        val r = result(BenchmarkTask.STT, Modality.STT, TurnResult(prompt = "clip", response = "hello", ttftMs = 400, durationMs = 1200, audioDurationMs = 6600, wordErrorRate = 0.1, generationMs = 1000))
        val lines = check(listOf(r), listOf("Clip 1: sample.wav (6.6s)"), BenchmarkTask.STT)
        val header = lines.first { it.startsWith("|") }
        assertTrue(lines.contains("**Turn 1 Clip:** \"Clip 1: sample.wav (6.6s)\""))
        assertTrue(header.contains("WER") && header.contains("1st Token") && header.contains("RTF"))
        assertFalse(header.contains("Gen t/s") || header.contains("1st Audio"))
    }

    @Test
    fun hiddenColumnsAndCellPipesKeepTheTableAligned() {
        val ok = result(BenchmarkTask.TEXT, Modality.TEXT_LLM, TurnResult(prompt = "p", response = "r", tokPerSec = 10.0, tokens = 5, durationMs = 500))
        val bad = result(BenchmarkTask.TEXT, Modality.TEXT_LLM, TurnResult(prompt = "p", response = ""), error = "load failed | code 3\nretry later")
        val lines = check(listOf(ok, bad), listOf("p"), BenchmarkTask.TEXT, hidden = setOf("peaktps"))
        assertFalse(lines.first { it.startsWith("|") }.contains("Peak t/s"))
        assertFalse(lines.any { it.startsWith("retry later") })
    }

    @Test
    fun decodeTokPerSecAndOverallExcludeColdLoadAndPrefill() {
        val decodeTps = org.bindx.manager.ui.components.playground.computeDecodeTokPerSec(
            tokenCount = 277,
            decodeDurationMs = 6700L,
            turnDurationMs = 15150L,
        )
        assertEquals(276.0 * 1000.0 / 6700.0, decodeTps, 0.01)

        val candidate = result(
            BenchmarkTask.TEXT,
            Modality.TEXT_LLM,
            TurnResult(
                prompt = "p",
                response = "r",
                ttftMs = 8450L,
                tokPerSec = decodeTps,
                tokens = 277,
                durationMs = 15150L,
                generationMs = 6700L,
            ),
        )
        assertEquals(276.0 * 1000.0 / 6700.0, candidate.overallTokPerSec, 0.01)

        // Micro-batched chunks (e.g. 3 IPC chunks for 10 vocab tokens) must use reported vocab tokens
        // and TurnPhases.decodeMs(durationMs, ttftMs), matching the chat bubble footer.
        val runtimeDecodeMs = org.bindx.runtime.common.stats.TurnPhases.decodeMs(durationMs = 2000L, ttftMs = 1800L)
        assertEquals(200L, runtimeDecodeMs)
        val vocabTps = org.bindx.manager.ui.components.playground.computeDecodeTokPerSec(
            tokenCount = 10,
            decodeDurationMs = runtimeDecodeMs,
            turnDurationMs = 2000L,
        )
        assertEquals(45.0, vocabTps, 0.01)

        // peakContextSliceTps measures real (contextTokens, timestampNs) windows without chunk scaling.
        val peak = org.bindx.manager.ui.components.playground.BenchmarkThrottle.peakContextSliceTps(
            beats = listOf(
                100 to 0L,
                116 to 400_000_000L,   // 16 tokens in 0.4s = 40.0 t/s
                132 to 200_000_000L + 400_000_000L, // 16 tokens in 0.2s = 80.0 t/s
            ),
        )
        assertEquals(80.0, peak!!, 0.01)
    }
}
