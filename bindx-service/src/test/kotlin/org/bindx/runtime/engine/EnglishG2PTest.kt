package org.bindx.runtime.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class EnglishG2PTest {

    @Before
    fun setUp() {
        EnglishG2P.clearDictionaryForTesting()
    }

    @After
    fun tearDown() {
        EnglishG2P.clearDictionaryForTesting()
    }

    @Test
    fun resolvesHyphenatedCompoundDirectly() {
        // e.g. "space-time" is in CMUDict, "spacetime" is not
        EnglishG2P.setWordForTesting("space-time", "spˈeɪstˈaɪm")

        val result = EnglishG2P.findCompoundIpa("spacetime")
        assertNotNull(result)
        assertEquals("spˈeɪstˈaɪm", result)
    }

    @Test
    fun decomposesTwoWordCompoundWithSubwordStress() {
        // "worm" and "hole" exist, "wormhole" does not
        EnglishG2P.setWordForTesting("worm", "wˈɜːm")
        EnglishG2P.setWordForTesting("hole", "hˈoʊl")

        val result = EnglishG2P.findCompoundIpa("wormhole")
        assertNotNull(result)
        assertEquals("wˈɜːm hˌoʊl", result)
    }

    @Test
    fun decomposesThreeWordCompoundRecursively() {
        // "quantum", "wave", "length"
        EnglishG2P.setWordForTesting("quantum", "kwˈɑntəm")
        EnglishG2P.setWordForTesting("wave", "wˈeɪv")
        EnglishG2P.setWordForTesting("length", "lˈɛŋkθ")

        val result = EnglishG2P.findCompoundIpa("quantumwavelength")
        assertNotNull(result)
        assertEquals("kwˈɑntəm wˌeɪv lˌɛŋkθ", result)
    }

    @Test
    fun returnsNullForUnresolvableNonCompounds() {
        EnglishG2P.setWordForTesting("cat", "kˈæt")

        val result = EnglishG2P.findCompoundIpa("xyznonexistent")
        assertNull(result)
    }

    @Test
    fun colonEmitsPauseTokensInTextToPhonemeIds() {
        val idMap = mapOf(
            "^" to longArrayOf(1L),
            "$" to longArrayOf(2L),
            "_" to longArrayOf(0L),
            " " to longArrayOf(3L),
            ":" to longArrayOf(17L),
            "a" to longArrayOf(10L),
        )
        // ":" should emit the colon token (if in idMap) AND 2 pause tokens (spaceId + padId)
        val tokens = EnglishG2P.textToPhonemeIds("a:", idMap)
        // Check that spaceId (3L) is emitted for pause
        val spaceCount = tokens.count { it == 3L }
        org.junit.Assert.assertTrue("Colon must emit pause spaces", spaceCount >= 2)
    }

    @Test
    fun normalizesLargeNumbersToScaleWords() {
        val result = EnglishG2P.normalizeNumbers("100,000,000,000,000")
        assertEquals("one hundred trillion", result)

        val billion = EnglishG2P.normalizeNumbers("5,000,000,000")
        assertEquals("five billion", billion)

        val underOneBillion = EnglishG2P.normalizeNumbers("500000000")
        assertEquals("five hundred million", underOneBillion)

        val sextillionWithCommas = EnglishG2P.normalizeNumbers("1,000,000,000,000,000,000,000")
        assertEquals("one sextillion", sextillionWithCommas)
    }

    @Test
    fun normalizesPhoneNumbersAndIpAddresses() {
        val phoneHyphen = EnglishG2P.normalizeNumbers("Call 123-456-7890 today.")
        assertEquals("Call one two three, four five six, seven eight nine zero today.", phoneHyphen)

        val phoneDot = EnglishG2P.normalizeNumbers("Call 123.456.7890 today.")
        assertEquals("Call one two three, four five six, seven eight nine zero today.", phoneDot)

        val phoneTollFree = EnglishG2P.normalizeNumbers("Support at 1-800-555-0199.")
        assertEquals("Support at one, eight zero zero, five five five, zero one nine nine.", phoneTollFree)

        val ipv4 = EnglishG2P.normalizeNumbers("Server is 192.168.1.1.")
        assertEquals("Server is one nine two point one six eight point one point one.", ipv4)
    }

    @Test
    fun normalizesDecimalsToSpokenWords() {
        assertEquals("five point three", EnglishG2P.normalizeNumbers("5.3"))
        assertEquals("zero point zero five", EnglishG2P.normalizeNumbers("0.05"))
        assertEquals("negative five point three", EnglishG2P.normalizeNumbers("-5.3"))
    }

    @Test
    fun pronouncesDictionaryWordInAllCapsAsWholeWord() {
        EnglishG2P.setWordForTesting("roadmap", "ɹˈoʊdmˌæp")
        EnglishG2P.setWordForTesting("ram", "ɹˈæm")

        assertEquals("ɹˈoʊdmˌæp", EnglishG2P.wordToIpa("ROADMAP"))
        assertEquals("ɹˈæm", EnglishG2P.wordToIpa("RAM"))
    }

    @Test
    fun spellsOutAllCapsNonDictionaryAcronymsLetterByLetter() {
        assertEquals("sˈiː pˈiː pˈiː", EnglishG2P.wordToIpa("CPP"))
        assertEquals("dʒˈiː ˈɑːɹ", EnglishG2P.wordToIpa("GR"))
        assertEquals("kjˈuː ˈɛf tˈiː", EnglishG2P.wordToIpa("QFT"))
        assertEquals("vˈiː ˈeɪ dˈiː", EnglishG2P.wordToIpa("VAD"))
    }

    @Test
    fun textToIpaPronouncesRoadmapAsWordAndCppAsSpelledOut() {
        EnglishG2P.setWordForTesting("roadmap", "ɹˈoʊdmˌæp")
        EnglishG2P.setWordForTesting("is", "ˈɪz")
        EnglishG2P.setWordForTesting("not", "nˈɑt")

        val ipa = EnglishG2P.textToIpa("ROADMAP is not CPP")
        assertEquals("ɹˈoʊdmˌæp ˈɪz nˈɑt sˈiː pˈiː pˈiː", ipa)
    }

    @Test
    fun normalizesUnformattedLargeNumbersDigitByDigit() {
        val result22 = EnglishG2P.normalizeNumbers("1000000000000000000000")
        assertEquals("one zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero zero", result22)

        val inSentence = EnglishG2P.normalizeNumbers("The value is 1,000,000,000,000,000,000,000 meters.")
        assertEquals("The value is one sextillion meters.", inSentence)
    }

    @Test
    fun ruleBasedG2PNeverDropsDigits() {
        val phonemes = EnglishG2P.ruleBasedG2P("42")
        assertEquals("fˈɔɹtˈuː", phonemes)
    }

    @Test
    fun spellsOutAlphanumericAcronymsLetterByLetterAndDigit() {
        assertEquals("ˈaɪ pˈiː vˈiː fˈɔɹ", EnglishG2P.wordToIpa("IPv4"))
        assertEquals("ˈaɪ pˈiː vˈiː sˈɪks", EnglishG2P.wordToIpa("IPv6"))
        assertEquals("ˈɛm pˈiː θɹˈiː", EnglishG2P.wordToIpa("MP3"))
        assertEquals("fˈɔɹ kˈeɪ", EnglishG2P.wordToIpa("4K"))
        assertEquals("θɹˈiː dˈiː", EnglishG2P.wordToIpa("3D"))
    }

    @Test
    fun textToIpaPronouncesAlphanumericAcronymsInSentences() {
        EnglishG2P.setWordForTesting("configure", "kənfˈɪɡjɚ")
        EnglishG2P.setWordForTesting("and", "ænd")
        val ipa = EnglishG2P.textToIpa("Configure IPv4 and MP3")
        assertEquals("kənfˈɪɡjɚ ˈaɪ pˈiː vˈiː fˈɔɹ ænd ˈɛm pˈiː θɹˈiː", ipa)
    }

    @Test
    fun ipAddressDoesNotEmitCommaTokensBetweenOctets() {
        val idMap = mapOf(
            "^" to longArrayOf(1L),
            "$" to longArrayOf(2L),
            "_" to longArrayOf(0L),
            " " to longArrayOf(3L),
            "," to longArrayOf(18L),
            "." to longArrayOf(19L),
        )
        val tokens = EnglishG2P.textToPhonemeIds("192.168.1.1", idMap)
        val commaCount = tokens.count { it == 18L }
        assertEquals("IPv4 point cadence has no comma pause", 0, commaCount)
    }

    @Test
    fun decodesLeetspeakAgainstDictionary() {
        EnglishG2P.setWordForTesting("leet", "lˈiːt")
        EnglishG2P.setWordForTesting("hacker", "hˈækɚ")
        EnglishG2P.setWordForTesting("green", "ɡɹˈiːn")
        EnglishG2P.setWordForTesting("boss", "bˈɑs")

        assertEquals("leet", EnglishG2P.decodeLeetWord("1337"))
        assertEquals("hacker", EnglishG2P.decodeLeetWord("h4ck3r"))
        assertEquals("leet", EnglishG2P.decodeLeetWord("l33t"))
        assertEquals("green", EnglishG2P.decodeLeetWord("gr33n"))
        assertEquals("boss", EnglishG2P.decodeLeetWord("b0ss"))
        assertEquals("pwned", EnglishG2P.decodeLeetWord("pwn3d"))
        assertEquals("noob", EnglishG2P.decodeLeetWord("n00b"))
    }

    @Test
    fun preservesShortTokensAndHexFromLeetspeak() {
        assertNull(EnglishG2P.decodeLeetWord("3D"))
        assertNull(EnglishG2P.decodeLeetWord("4K"))
        assertNull(EnglishG2P.decodeLeetWord("A1"))
        assertNull(EnglishG2P.decodeLeetWord("0x7FFF"))
        assertNull(EnglishG2P.decodeLeetWord("#FF00AA"))
    }

    @Test
    fun decodeLeetspeakInTextPreservesCasing() {
        EnglishG2P.setWordForTesting("leet", "lˈiːt")
        EnglishG2P.setWordForTesting("hacker", "hˈækɚ")
        EnglishG2P.setWordForTesting("skills", "skˈɪlz")

        val result = EnglishG2P.decodeLeetspeakInText("The 1337 H4ck3r has L33T skills.")
        assertEquals("The leet Hacker has LEET skills.", result)
    }

    @Test
    fun textToIpaResolvesLeetspeakPhonetically() {
        EnglishG2P.setWordForTesting("leet", "lˈiːt")
        EnglishG2P.setWordForTesting("hacker", "hˈækɚ")
        EnglishG2P.setWordForTesting("is", "ˈɪz")

        val ipa = EnglishG2P.textToIpa("1337 h4ck3r is", enableLeetspeak = true)
        assertEquals("lˈiːt hˈækɚ ˈɪz", ipa)

        // Verify that by default (enableLeetspeak = false), 100 or numbers are NEVER decoded as leetspeak
        val defaultIpa = EnglishG2P.textToIpa("100")
        assertFalse(defaultIpa.contains("lˈuː"))
    }
}
