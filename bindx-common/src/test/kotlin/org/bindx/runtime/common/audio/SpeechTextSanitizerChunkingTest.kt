package org.bindx.runtime.common.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextSanitizerChunkingTest {

    @Test
    fun testShortTextReturnsSingleChunk() {
        val text = "Short text under the limit."
        val chunks = SpeechTextSanitizer.chunkTextForTts(text, maxChars = 100)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks[0])
    }

    @Test
    fun testSplitsOnSentenceBoundary() {
        val s1 = "This is the first complete sentence."
        val s2 = "This is the second complete sentence."
        val combined = "$s1 $s2"

        val chunks = SpeechTextSanitizer.chunkTextForTts(combined, maxChars = 45)
        assertEquals(2, chunks.size)
        assertEquals(s1, chunks[0])
        assertEquals(s2, chunks[1])
    }

    @Test
    fun testSplitsOnClauseBoundary() {
        val c1 = "When traversing the neural network model,"
        val c2 = "ensure all tensor shapes match expected dimensions."
        val combined = "$c1 $c2"

        val chunks = SpeechTextSanitizer.chunkTextForTts(combined, maxChars = 60)
        assertEquals(2, chunks.size)
        assertEquals(c1, chunks[0])
        assertEquals(c2, chunks[1])
    }

    @Test
    fun testUnpunctuatedRunOnTextSplitsOnWordBoundarySpaces() {
        val unpunctuated = "this is a very long text without any punctuation whatsoever that just keeps on going without stopping for periods or commas and we want to ensure it splits on whole word boundaries and never cuts words in half"
        val chunks = SpeechTextSanitizer.chunkTextForTts(unpunctuated, maxChars = 60)

        assertTrue(chunks.size > 1)
        for (chunk in chunks) {
            assertTrue("Chunk '${chunk}' exceeds maxChars 60", chunk.length <= 60)
            // Assert no word is cut off in weird ways (chunks should start and end cleanly)
            assertTrue("Chunk should not start with space", !chunk.startsWith(" "))
            assertTrue("Chunk should not end with space", !chunk.endsWith(" "))
        }

        // Verify all words are preserved
        val reassembled = chunks.joinToString(" ")
        assertEquals(unpunctuated, reassembled)
    }

    @Test
    fun testDecimalNumbersNotTreatedAsSentenceBreaks() {
        val text = "The price is $3.50 for a small cup and $12.99 for a large bag."
        val chunks = SpeechTextSanitizer.chunkTextForTts(text, maxChars = 100)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks[0])
    }

    @Test
    fun testUnbrokenLongStringHardCut() {
        val unbroken = "A".repeat(150)
        val chunks = SpeechTextSanitizer.chunkTextForTts(unbroken, maxChars = 50)
        assertEquals(3, chunks.size)
        assertEquals(50, chunks[0].length)
        assertEquals(50, chunks[1].length)
        assertEquals(50, chunks[2].length)
    }
}
