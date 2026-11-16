package org.bindx.runtime.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TuningSheetSectionsTest {
    @Test
    fun textModelShowsCoreThenSamplingThenHardware() {
        assertEquals(
            listOf(TuningSheetSection.CORE, TuningSheetSection.SAMPLING, TuningSheetSection.HARDWARE),
            tuningSheetSections(textLikeSampling = true, textToImage = false, tts = false),
        )
    }

    @Test
    fun imageModelSkipsSampling() {
        assertEquals(
            listOf(TuningSheetSection.CORE, TuningSheetSection.HARDWARE),
            tuningSheetSections(textLikeSampling = false, textToImage = true, tts = false),
        )
    }

    @Test
    fun ttsModelSkipsSampling() {
        assertEquals(
            listOf(TuningSheetSection.CORE, TuningSheetSection.HARDWARE),
            tuningSheetSections(textLikeSampling = false, textToImage = false, tts = true),
        )
    }

    @Test
    fun otherModalityKeepsTheRamSectionOnly() {
        assertEquals(
            listOf(TuningSheetSection.HARDWARE),
            tuningSheetSections(textLikeSampling = false, textToImage = false, tts = false),
        )
    }

    @Test
    fun samplingStartsClosedAndTheOtherSectionsStartOpen() {
        assertTrue(tuningSectionExpandedByDefault(TuningSheetSection.CORE))
        assertFalse(tuningSectionExpandedByDefault(TuningSheetSection.SAMPLING))
        assertTrue(tuningSectionExpandedByDefault(TuningSheetSection.HARDWARE))
    }

    @Test
    fun topKHiddenOnlyForOpenAiProtocols() {
        assertFalse(apiProtocolSupportsTopK("OPENAI_CHAT"))
        assertFalse(apiProtocolSupportsTopK("OPENAI_RESPONSES"))
        assertTrue(apiProtocolSupportsTopK("ANTHROPIC_MESSAGES"))
        assertTrue(apiProtocolSupportsTopK("GEMINI"))
        assertTrue(apiProtocolSupportsTopK(""))
    }

    @Test
    fun apiModalitiesCsvAlwaysKeepsText() {
        assertEquals("TEXT", apiModalitiesCsv(vision = false, audio = false))
        assertEquals("TEXT,VISION,STT", apiModalitiesCsv(vision = true, audio = true))
        assertEquals("TEXT,VISION?,STT", apiModalitiesCsv(vision = true, audio = true, visionStatus = "UNCONFIRMED"))
        assertEquals("TEXT,VISION✗,STT", apiModalitiesCsv(vision = true, audio = true, visionStatus = "FAILED"))
        assertEquals("TEXT,VISION,STT,TTS", apiModalitiesCsv(vision = true, audio = true, tts = true))
        assertEquals("TEXT,STT,TTS?", apiModalitiesCsv(vision = false, audio = true, tts = true, ttsStatus = "UNCONFIRMED"))
        assertEquals("TEXT,STT,TTS✗", apiModalitiesCsv(vision = false, audio = true, tts = true, ttsStatus = "FAILED"))
    }

    @Test
    fun sectionTitlesMatchTheSheet() {
        assertEquals("Core Generation", tuningSectionTitle(TuningSheetSection.CORE))
        assertEquals("Sampling Parameters", tuningSectionTitle(TuningSheetSection.SAMPLING))
        assertEquals("Hardware & Memory", tuningSectionTitle(TuningSheetSection.HARDWARE))
    }
}
