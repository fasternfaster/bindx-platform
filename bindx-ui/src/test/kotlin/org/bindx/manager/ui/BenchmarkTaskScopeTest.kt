package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.BenchmarkTaskScope
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.components.playground.SavedTurnResultData
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.generateMarkdownSummary
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lev ran STT, then TTS: the TTS results were appended to the STT benchmark. Each task is now its own slot. */
class BenchmarkTaskScopeTest {
    private fun saved(key: String, task: BenchmarkTask, ran: Boolean = true) = SavedCandidateResultData(
        candidateKey = key,
        displayLabel = key,
        task = task.name,
        turns = if (ran) listOf(SavedTurnResultData(prompt = "p", response = "r", audioDurationMs = 1000)) else emptyList(),
        isFinished = ran,
    )

    private val mixed = SavedBenchmarkConfig(
        name = "Quick Benchmark",
        task = BenchmarkTask.TTS.name,
        candidateKeys = listOf("whisper-base", "kokoro::A", "piper::B", "never-run"),
        savedResults = listOf(
            saved("whisper-base", BenchmarkTask.STT),
            saved("kokoro::A", BenchmarkTask.TTS),
            saved("piper::B", BenchmarkTask.TTS),
            saved("never-run", BenchmarkTask.TEXT, ran = false),
        ),
    )

    @Test
    fun mixedSaveSplitsIntoOneSlotPerTask() {
        val parts = BenchmarkTaskScope.split(mixed)
        assertEquals(listOf("TTS", "STT"), parts.map { it.task })
        val tts = parts.first { it.task == "TTS" }
        assertEquals(listOf("kokoro::A", "piper::B", "never-run"), tts.candidateKeys)
        assertTrue(tts.savedResults.none { it.task == "STT" })
        val stt = parts.first { it.task == "STT" }
        assertEquals(listOf("whisper-base"), stt.candidateKeys)
        assertEquals(listOf("whisper-base"), stt.savedResults.map { it.candidateKey })
    }

    @Test
    fun singleTaskSaveIsUnchanged() {
        val clean = mixed.copy(task = "STT", candidateKeys = listOf("whisper-base"), savedResults = listOf(saved("whisper-base", BenchmarkTask.STT)))
        assertEquals(listOf(clean), BenchmarkTaskScope.split(clean))
    }

    @Test
    fun saveReplacesOnlyItsOwnTaskSlotAndJsonRoundTrips() {
        val parts = BenchmarkTaskScope.split(SavedBenchmarkConfig.fromJson(mixed.toJson()))
        val newTts = parts.first { it.task == "TTS" }.copy(savedResults = listOf(saved("kokoro::B", BenchmarkTask.TTS)))
        val after = BenchmarkTaskScope.upsert(parts, newTts)
        assertEquals(2, after.size)
        assertEquals(listOf("kokoro::B"), BenchmarkTaskScope.find(after, "quick benchmark", BenchmarkTask.TTS)!!.savedResults.map { it.candidateKey })
        assertEquals(listOf("whisper-base"), BenchmarkTaskScope.find(after, "Quick Benchmark", BenchmarkTask.STT)!!.savedResults.map { it.candidateKey })
        assertNull(BenchmarkTaskScope.find(after, "Quick Benchmark", BenchmarkTask.TEXT))
        val removed = BenchmarkTaskScope.remove(after, "Quick Benchmark", BenchmarkTask.TTS)
        assertEquals(listOf("STT"), removed.map { it.task })
    }

    @Test
    fun aTtsSaveUnderAPresetNameKeepsThePresetsTextSlot() {
        val preset = SavedBenchmarkConfig(name = "Bakery Arithmetic", prompts = listOf("48 croissants..."))
        val ttsSave = SavedBenchmarkConfig(name = "Bakery Arithmetic", task = "TTS", prompts = listOf("Hello"))
        val merged = BenchmarkTaskScope.withPresets(listOf(ttsSave), listOf(preset))
        assertEquals(listOf("TTS", "TEXT"), merged.map { it.task })
        assertEquals(listOf("48 croissants..."), BenchmarkTaskScope.find(merged, "Bakery Arithmetic", BenchmarkTask.TEXT)!!.prompts)
        val textSave = preset.copy(prompts = listOf("edited"))
        assertEquals(listOf("edited"), BenchmarkTaskScope.find(BenchmarkTaskScope.withPresets(listOf(textSave), listOf(preset)), "Bakery Arithmetic", BenchmarkTask.TEXT)!!.prompts)
    }

    @Test
    fun textPresetsAreNeverOfferedOrReusedForSpeech() {
        val preset = SavedBenchmarkConfig(name = "Bakery Arithmetic", prompts = listOf("48 croissants..."))
        val ttsSave = SavedBenchmarkConfig(name = "Bakery Arithmetic", task = "TTS", prompts = listOf("Hello"))
        val merged = BenchmarkTaskScope.withPresets(listOf(ttsSave), listOf(preset))
        // Only the task's own slots are offered; the old TTS save keeps its own name and is not a preset.
        assertEquals(listOf(preset), BenchmarkTaskScope.offeredFor(merged, BenchmarkTask.TEXT))
        assertEquals(listOf(ttsSave), BenchmarkTaskScope.offeredFor(merged, BenchmarkTask.TTS))
        assertTrue(BenchmarkTaskScope.offeredFor(merged, BenchmarkTask.STT).isEmpty())
        assertTrue(BenchmarkTaskScope.isPreset(preset, listOf(preset)))
        assertFalse(BenchmarkTaskScope.isPreset(ttsSave, listOf(preset)))
        // Switching from the preset: TTS opens the existing save, STT falls back instead of reusing the preset name.
        assertEquals("Bakery Arithmetic", BenchmarkTaskScope.slotNameFor("Bakery Arithmetic", BenchmarkTask.TTS, merged, listOf(preset), "Quick"))
        assertEquals("Quick", BenchmarkTaskScope.slotNameFor("Bakery Arithmetic", BenchmarkTask.STT, merged, listOf(preset), "Quick"))
        assertEquals("Mine", BenchmarkTaskScope.slotNameFor("Mine", BenchmarkTask.STT, merged, listOf(preset), "Quick"))
    }

    @Test
    fun matrixAndCopyMdOnlySeeTheSelectedTask() {
        val stt = BenchmarkCandidate(PlaygroundModel(id = "whisper-base", displayName = "Whisper Base", modality = Modality.STT))
        val tts = BenchmarkCandidate(PlaygroundModel(id = "kokoro", displayName = "Kokoro", modality = Modality.TTS), voiceId = "A")
        val results = mapOf(
            stt.uniqueKey to BenchmarkCandidateResult(stt, BenchmarkTask.STT, listOf(TurnResult(prompt = "clip", response = "hi", audioDurationMs = 1000, wordErrorRate = 0.1)), isFinished = true),
            tts.uniqueKey to BenchmarkCandidateResult(tts, BenchmarkTask.TTS, listOf(TurnResult(prompt = "Hello", response = "Audio", audioDurationMs = 1000)), isFinished = true),
        )
        val ttsOnly = BenchmarkTaskScope.resultsFor(results, BenchmarkTask.TTS)
        assertEquals(setOf(tts.uniqueKey), ttsOnly.keys)
        val md = generateMarkdownSummary(ttsOnly.values.toList(), listOf("Hello"), false, emptyList())
        assertTrue(md.contains("Kokoro"))
        assertFalse(md.contains("Whisper Base"))
        // A never-run TTS candidate is saved under TTS, not TEXT.
        assertEquals("TTS", BenchmarkResultCodec.toSaved(tts, null, BenchmarkTask.TTS).task)
    }
}
