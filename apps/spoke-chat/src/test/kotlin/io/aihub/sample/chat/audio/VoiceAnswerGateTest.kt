package io.aihub.sample.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAnswerGateTest {

    @Test
    fun skipsThinkingLikePreambleUntilAnswer() {
        val gate = VoiceAnswerGate()
        assertTrue(gate.accept("Let me think about this carefully.").isEmpty())
        assertFalse(gate.answerStarted)
        val spoken = gate.accept("Photosynthesis converts light into chemical energy.")
        assertEquals(listOf("Photosynthesis converts light into chemical energy."), spoken)
        assertTrue(gate.answerStarted)
        // After answer starts, pass everything through
        assertEquals(listOf("Let me think about the next part."), gate.accept("Let me think about the next part."))
    }

    @Test
    fun markersBypassHeuristic() {
        val gate = VoiceAnswerGate()
        gate.markersHandledThinking = true
        val spoken = gate.accept("Let me think about this carefully.")
        assertEquals(listOf("Let me think about this carefully."), spoken)
    }

    @Test
    fun longProseNotTreatedAsPreamble() {
        val long = "A" + " word".repeat(40) + "."
        assertFalse(VoiceAnswerGate.looksLikeThinkingPreamble(long))
    }
}
