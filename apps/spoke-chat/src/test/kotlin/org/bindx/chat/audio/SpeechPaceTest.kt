package org.bindx.chat.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPaceTest {
    @Test
    fun firstChunkIsSentWhileTheBufferIsEmpty() {
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 0, alreadySentAChunk = false, coupledSpeech = true))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 3_000, alreadySentAChunk = false, coupledSpeech = true))
    }

    @Test
    fun laterChunkWaitsWhileTwoSecondsAreQueued() {
        assertTrue(SpeechPace.holdNextChunk(queuedAudioMs = 2_000, alreadySentAChunk = true, coupledSpeech = true))
        assertTrue(SpeechPace.holdNextChunk(queuedAudioMs = 2_500, alreadySentAChunk = true, coupledSpeech = true))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 1_999, alreadySentAChunk = true, coupledSpeech = true))
    }

    @Test
    fun phononDoesNotWaitAndUnknownPaceDoesNotHold() {
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 3_000, alreadySentAChunk = true, coupledSpeech = false))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = -1, alreadySentAChunk = true, coupledSpeech = true))
    }
}
