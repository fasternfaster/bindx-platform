package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkClip
import org.bindx.manager.ui.components.playground.BenchmarkSttInputs
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkSttTest {
    @Test
    fun wordErrorRateIgnoresCaseAndPunctuation() {
        assertEquals(0.0, BenchmarkSttInputs.wordErrorRate("Hello, world!", "hello world")!!, 0.0)
        // one substitution out of four words
        assertEquals(0.25, BenchmarkSttInputs.wordErrorRate("the quick brown fox", "the quick brown box")!!, 1e-9)
        // one deletion + one insertion
        assertEquals(0.5, BenchmarkSttInputs.wordErrorRate("a b c d", "a c d e")!!, 1e-9)
        assertNull(BenchmarkSttInputs.wordErrorRate("", "anything"))
    }

    @Test
    fun clipsRoundTripThroughSavedConfig() {
        val clip = BenchmarkClip("talk.m4a", "/data/clip_1.wav", 3200L, "hello there")
        assertEquals("talk.m4a (3.2s)", clip.label)
        val cfg = SavedBenchmarkConfig(name = "STT", task = BenchmarkTask.STT.name, clips = listOf(clip))
        val back = SavedBenchmarkConfig.fromJson(cfg.toJson())
        assertEquals(listOf(clip), back.clips)
        assertEquals(emptyList<BenchmarkClip>(), SavedBenchmarkConfig.fromJson(cfg.toJson().apply { remove("clips") }).clips)
    }

    @Test
    fun sttMatrixShowsFirstTokenRtfAndWer() {
        val whisper = BenchmarkCandidate(PlaygroundModel(id = "whisper", displayName = "Whisper", modality = Modality.STT))
        val r = BenchmarkCandidateResult(
            candidate = whisper,
            task = BenchmarkTask.STT,
            turns = listOf(
                TurnResult(prompt = "a", response = "x", durationMs = 900, audioDurationMs = 2000, wordErrorRate = 0.1, generationMs = 500),
                TurnResult(prompt = "b", response = "y", durationMs = 900, audioDurationMs = 2000, wordErrorRate = 0.3, generationMs = 500),
            ),
        )
        assertEquals(0.2, r.meanWordErrorRate!!, 1e-9)
        assertEquals(0.25, r.overallRealTimeFactor, 1e-9)
        val cols = matrixColumnsFor(listOf(r), 2, hasAnyReasoning = false, hasAnyEval = false)
        assertEquals("1st Token", cols.first { it.id == "ttfa" }.title)
        assertEquals("20.0%", cols.first { it.id == "wer" }.text(r))
        assertTrue(cols.none { it.id.startsWith("gen") })
    }

    @Test
    fun speechInLlmsAreTaggedAndLongClipsAreRefusedNotCut() {
        val gemma = PlaygroundModel(id = "gemma-4-e2b", displayName = "Gemma", modality = Modality.TEXT_LLM, modalitiesCsv = "TEXT_LLM,VISION,STT")
        assertTrue(gemma.isSpeechInLlm)
        assertTrue(!PlaygroundModel(id = "qwen", displayName = "Qwen", modality = Modality.TEXT_LLM).isSpeechInLlm)
        assertTrue(!PlaygroundModel(id = "whisper", displayName = "Whisper", modality = Modality.STT, modalitiesCsv = "STT").isSpeechInLlm)
        assertEquals(300_000L, BenchmarkSttInputs.MAX_CLIP_MS)
        val why = BenchmarkSttInputs.tooLong("talk.mp3")
        assertTrue(why, why.contains("longer than 300 s") && why.contains("10 chunks of 30 s") && why.contains("never cut short"))
    }
}
