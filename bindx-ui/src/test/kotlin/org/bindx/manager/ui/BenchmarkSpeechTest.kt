package org.bindx.manager.ui

import java.util.Base64
import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkSpeech
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.buildSummaryMatrixColumns
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkSpeechTest {
    private val tts = PlaygroundModel(id = "kokoro", displayName = "Kokoro", modality = Modality.TTS, voices = listOf("A", "B"))
    private val llm = PlaygroundModel(id = "qwen", displayName = "Qwen", modality = Modality.TEXT_LLM)
    private val voices = { c: BenchmarkCandidate -> c.model.voices }

    @Test
    fun realTimeFactorIsProcessingOverAudio() {
        assertEquals(0.5, BenchmarkSpeech.realTimeFactor(1000, 2000), 1e-9)
        assertEquals(0.0, BenchmarkSpeech.realTimeFactor(1000, 0), 0.0)
    }

    @Test
    fun nextUnusedVoiceSkipsVoicesAlreadyBenchmarked() {
        assertEquals("B", BenchmarkSpeech.nextUnusedVoice(listOf("A", "B"), listOf("A")))
        assertNull(BenchmarkSpeech.nextUnusedVoice(listOf("A", "B"), listOf("A", "B")))
    }

    @Test
    fun ttsTaskGivesEveryCandidateAVoiceOtherTasksDropAndDedupe() {
        val ttsSel = BenchmarkSpeech.normalizeVoices(listOf(BenchmarkCandidate(tts)), BenchmarkTask.TTS, voices)
        assertEquals(listOf("kokoro::A"), ttsSel.map { it.uniqueKey })
        val textSel = BenchmarkSpeech.normalizeVoices(
            listOf(BenchmarkCandidate(tts, "A"), BenchmarkCandidate(tts, "B"), BenchmarkCandidate(llm)),
            BenchmarkTask.TEXT,
            voices,
        )
        assertEquals(listOf("kokoro", "qwen"), textSel.map { it.uniqueKey })
    }

    @Test
    fun rawPcmPayloadGetsWavHeaderAndRiffPassesThrough() {
        val pcm = ByteArray(44100) // 1 s of 22.05 kHz mono 16-bit
        val wav = BenchmarkSpeech.wavFromPayload(Base64.getEncoder().encodeToString(pcm))!!
        assertTrue(BenchmarkSpeech.isRiff(wav))
        assertEquals(44 + pcm.size, wav.size)
        assertNull(BenchmarkSpeech.wavFromPayload(""))
    }

    @Test
    fun lfm3OffersFemaleAndMaleVoicesPerLocale() {
        val v = BenchmarkSpeech.voiceOptions("lfm3-audio", emptyList())
        assertEquals("Female (US)", v.first())
        assertEquals(38, v.size)
    }

    @Test
    fun savedVoiceKeysResolveToVoiceCandidates() {
        assertEquals("kokoro" to "B", BenchmarkResultCodec.parseKey("kokoro::B"))
        assertEquals("qwen" to null, BenchmarkResultCodec.parseKey("qwen"))
        val live = BenchmarkResultCodec.resolveCandidate("kokoro::B", listOf(tts), null)
        assertEquals("kokoro::B", live.uniqueKey)
        assertTrue(live.isModelAvailable)
        val gone = BenchmarkResultCodec.resolveCandidate(
            "old::A",
            emptyList(),
            SavedCandidateResultData(candidateKey = "old::A", displayLabel = "Old (A)", modality = Modality.TTS),
        )
        assertFalse(gone.isModelAvailable)
        assertEquals("Old (A)", gone.displayLabel)
    }

    @Test
    fun speechResultsRoundTripThroughSavedConfig() {
        val cand = BenchmarkCandidate(tts, "A")
        val result = BenchmarkCandidateResult(
            candidate = cand,
            task = BenchmarkTask.TTS,
            turns = listOf(TurnResult(prompt = "Hello", response = "", ttftMs = 120, durationMs = 900, audioDurationMs = 2000, realTimeFactor = 0.25, audioPath = "/x.wav", generationMs = 500)),
            totalDurationMs = 500,
            isFinished = true,
        )
        val cfg = SavedBenchmarkConfig(name = "Voices", task = BenchmarkTask.TTS.name, candidateKeys = listOf(cand.uniqueKey), savedResults = listOf(BenchmarkResultCodec.toSaved(cand, result)))
        val back = SavedBenchmarkConfig.fromJson(cfg.toJson())
        assertEquals("TTS", back.task)
        val restored = BenchmarkResultCodec.toResult(cand, back.savedResults.single())
        assertEquals(result.turns, restored.turns)
        assertEquals(BenchmarkTask.TTS, restored.task)
        assertEquals(0.25, restored.overallRealTimeFactor, 1e-9)
        // Configs saved before Task 8 load as text benchmarks.
        assertEquals("TEXT", SavedBenchmarkConfig.fromJson(cfg.toJson().apply { remove("task") }).task)
    }

    @Test
    fun matrixShowsSpeechColumnsInsteadOfTokenColumnsForSpeechOnlyRuns() {
        val ids = buildSummaryMatrixColumns(1, hasAnyReasoning = false, hasAnyEval = false, hasText = false, hasSpeech = true).map { it.id }
        assertEquals(listOf("model", "format", "rtf", "ttfa", "audio", "peakram", "total", "dtemp", "thermal"), ids)
        val textIds = buildSummaryMatrixColumns(1, false, false).map { it.id }
        assertTrue("gen0" in textIds && "rtf" !in textIds)
    }

    @Test
    fun peakRamIsMaxOverTurnsAndBlankWhenUnmeasured() {
        val m = BenchmarkCandidate(PlaygroundModel(id = "q", displayName = "Q", modality = Modality.TEXT_LLM))
        val measured = BenchmarkCandidateResult(
            candidate = m,
            turns = listOf(
                TurnResult(prompt = "a", response = "x", peakRssKb = 1_048_576L),
                TurnResult(prompt = "b", response = "y", peakRssKb = 2_097_152L),
            ),
        )
        val unmeasured = BenchmarkCandidateResult(candidate = m, turns = listOf(TurnResult(prompt = "a", response = "x")))
        val col = buildSummaryMatrixColumns(1, false, false).first { it.id == "peakram" }
        assertEquals("2048 MB", col.text(measured))
        assertEquals(2_097_152.0, col.sortValue(measured))
        assertEquals("---", col.text(unmeasured))
        assertNull(col.sortValue(unmeasured))
        val saved = BenchmarkResultCodec.toSaved(measured.turns[1])
        assertEquals(2_097_152L, BenchmarkResultCodec.toTurn(saved).peakRssKb)
    }
}
