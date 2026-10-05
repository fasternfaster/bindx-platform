package org.bindx.runtime.engine

import org.junit.After
import org.junit.Assert.assertEquals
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
}
