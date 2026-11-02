package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.BenchmarkSttInputs
import org.bindx.manager.ui.components.playground.BenchmarkWerDiff
import org.bindx.manager.ui.components.playground.WordOp
import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkWerDiffTest {
    private val truth = "The quick brown fox jumps over the lazy dog."

    @Test
    fun alignmentMarksWrongMissingAndExtraWords() {
        val edits = BenchmarkSttInputs.alignWords(truth, "the quick brawn fox jumps over over the dog")
        assertEquals(
            "the quick [brown\u2192brawn] fox jumps +over over the -lazy dog",
            BenchmarkWerDiff.plain(edits),
        )
        assertEquals("1 wrong \u00B7 1 missing \u00B7 1 extra of 9 words", BenchmarkWerDiff.summary(edits))
    }

    @Test
    fun diffErrorCountIsExactlyTheWer() {
        val cases = listOf(
            truth to truth,
            truth to "",
            truth to "a completely different sentence here",
            "one two three" to "zero one two three four",
            "" to "noise",
            "hello, world!" to "Hello world",
        )
        cases.forEach { (ref, hyp) ->
            val edits = BenchmarkSttInputs.alignWords(ref, hyp)
            val refWords = BenchmarkSttInputs.normalizeWords(ref)
            assertEquals(refWords, edits.mapNotNull { it.expected })
            assertEquals(BenchmarkSttInputs.normalizeWords(hyp), edits.mapNotNull { it.actual })
            val wer = BenchmarkSttInputs.wordErrorRate(ref, hyp)
            if (refWords.isEmpty()) {
                assertEquals(null, wer)
            } else {
                assertEquals(edits.count { it.op != WordOp.MATCH }.toDouble() / refWords.size, wer!!, 1e-12)
            }
        }
        assertEquals(1.0, BenchmarkSttInputs.wordErrorRate(truth, "")!!, 0.0)
        assertEquals(0.0, BenchmarkSttInputs.wordErrorRate("hello, world!", "Hello world")!!, 0.0)
    }
}
