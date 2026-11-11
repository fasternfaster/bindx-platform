package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceNamesTest {

    @Test
    fun testNormalizeAndGroup() {
        val input = listOf(
            "herald.safetensors",
            "default-voice.safetensors",
            "default.bin",
            "Zoey (US).bin",
            "Alfie (UK).bin",
            "Delia (US).bin",
            "aria.safetensors",
            "Lottie (UK).bin",
        )
        val result = VoiceNames.normalizeAndGroup(input)

        // 1. Default first, deduplicated
        assertEquals("Default (US)", result[0])
        assertEquals(1, result.count { it.startsWith("Default") })

        // 2. US voices alphabetically next
        val usVoices = result.filter { !it.startsWith("Default") && it.endsWith("(US)") }
        assertEquals(listOf("Aria (US)", "Delia (US)", "Herald (US)", "Zoey (US)"), usVoices)

        // 3. UK voices alphabetically after US
        val ukVoices = result.filter { it.endsWith("(UK)") }
        assertEquals(listOf("Alfie (UK)", "Lottie (UK)"), ukVoices)

        // Total count: 1 default + 4 US + 2 UK = 7
        assertEquals(7, result.size)
    }

    @Test
    fun testCandidateFilenames() {
        val defaultCandidates = VoiceNames.candidateFilenames("Default (US)")
        assertTrue(defaultCandidates.contains("default-voice"))
        assertTrue(defaultCandidates.contains("default"))

        val deliaCandidates = VoiceNames.candidateFilenames("Delia (US)")
        assertTrue(deliaCandidates.contains("Delia (US)"))
        assertTrue(deliaCandidates.contains("Delia"))
        assertTrue(deliaCandidates.contains("delia"))
        assertTrue(deliaCandidates.contains("Delia-us"))
        assertTrue(deliaCandidates.contains("delia-us"))

        val ariaCandidates = VoiceNames.candidateFilenames("Aria (US)")
        assertTrue(ariaCandidates.contains("aria"))
        assertTrue(ariaCandidates.contains("Aria"))
    }

    @Test
    fun testMultiWordNamesKeepSpaces() {
        val input = listOf(
            "Morwenna of the Deep.safetensors",
            "Captain Silas Blackwater.safetensors",
            "Zoey (US).bin",
            "Elodie-Rose (UK).bin",
        )
        val once = VoiceNames.normalizeAndGroup(input)
        assertEquals(
            listOf(
                "Captain Silas Blackwater (US)",
                "Morwenna of the Deep (US)",
                "Zoey (US)",
                "Elodie-Rose (UK)",
            ),
            once,
        )
        assertEquals(once, VoiceNames.normalizeAndGroup(once))

        val spaced = VoiceNames.candidateFilenames("Morwenna of the Deep (US)")
        assertTrue(spaced.contains("Morwenna of the Deep"))

        val hyphenated = VoiceNames.candidateFilenames("Morwenna-Of-The-Deep (US)")
        assertTrue(hyphenated.contains("Morwenna Of The Deep"))
    }
}
