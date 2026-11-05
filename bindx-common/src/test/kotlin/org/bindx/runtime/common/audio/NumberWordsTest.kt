package org.bindx.runtime.common.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberWordsTest {
    @Test
    fun triadToWordsCoversUnitsTeensTensAndHundreds() {
        assertEquals("", NumberWords.triadToWords(0))
        assertEquals("nineteen", NumberWords.triadToWords(19))
        assertEquals("ninety", NumberWords.triadToWords(90))
        assertEquals("three hundred forty-two", NumberWords.triadToWords(342))
        assertEquals("seven hundred", NumberWords.triadToWords(700))
    }

    @Test
    fun scalesStartAtUnitsAndThousand() {
        assertEquals("", NumberWords.SCALES[0])
        assertEquals("thousand", NumberWords.SCALES[1])
        assertEquals("vigintillion", NumberWords.SCALES.last())
    }
}
