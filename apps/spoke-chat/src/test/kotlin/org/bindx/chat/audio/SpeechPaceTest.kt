package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPaceTest {
    @Test
    fun firstChunkIsSentWhileTheBufferIsEmpty() {
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 0, alreadySentAChunk = false, coupledSpeech = true))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 5_000, alreadySentAChunk = false, coupledSpeech = true))
    }

    @Test
    fun laterChunkWaitsWhileFourSecondsAreQueued() {
        assertTrue(SpeechPace.holdNextChunk(queuedAudioMs = 4_000, alreadySentAChunk = true, coupledSpeech = true))
        assertTrue(SpeechPace.holdNextChunk(queuedAudioMs = 4_500, alreadySentAChunk = true, coupledSpeech = true))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 3_999, alreadySentAChunk = true, coupledSpeech = true))
    }

    @Test
    fun phononDoesNotWaitAndUnknownPaceDoesNotHold() {
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = 5_000, alreadySentAChunk = true, coupledSpeech = false))
        assertFalse(SpeechPace.holdNextChunk(queuedAudioMs = -1, alreadySentAChunk = true, coupledSpeech = true))
    }

    @Test
    fun queuedAudioMsAtNormalSpeedWithoutSonic() {
        val ms = StreamingWavPlayer.computeQueuedAudioMs(
            sampleRate = 24_000,
            playbackHeadFrames = 12_000,
            framesAccepted = 48_000,
            framesPopped = 24_000,
            framesWritten = 24_000,
            playbackSpeed = 1.0f,
            usingSonic = false,
        )
        assertEquals(1_500, ms)
    }

    @Test
    fun queuedAudioMsScalesUnstretchedQueueByPlaybackSpeedWhenSonicActive() {
        // 12_000 frames in track (500 ms) + 36_000 unstretched frames at 1.5x = 24_000 output frames (1000 ms) -> 1500 ms
        val ms = StreamingWavPlayer.computeQueuedAudioMs(
            sampleRate = 24_000,
            playbackHeadFrames = 12_000,
            framesAccepted = 60_000,
            framesPopped = 24_000,
            framesWritten = 24_000,
            playbackSpeed = 1.5f,
            usingSonic = true,
        )
        assertEquals(1_500, ms)
    }

    @Test
    fun queuedAudioMsScalesUnstretchedQueueWhenSlowerThanNormal() {
        // 12_000 frames in track (500 ms) + 18_000 unstretched frames at 0.75x = 24_000 output frames (1000 ms) -> 1500 ms
        val ms = StreamingWavPlayer.computeQueuedAudioMs(
            sampleRate = 24_000,
            playbackHeadFrames = 12_000,
            framesAccepted = 42_000,
            framesPopped = 24_000,
            framesWritten = 24_000,
            playbackSpeed = 0.75f,
            usingSonic = true,
        )
        assertEquals(1_500, ms)
    }

    @Test
    fun queuedAudioMsHandlesSpeedResetTo1xWhileUsingSonic() {
        // Track has 16_000 stretched frames written from 24_000 popped frames; speed changed back to 1.0x
        val ms = StreamingWavPlayer.computeQueuedAudioMs(
            sampleRate = 24_000,
            playbackHeadFrames = 4_000,
            framesAccepted = 48_000,
            framesPopped = 24_000,
            framesWritten = 16_000,
            playbackSpeed = 1.0f,
            usingSonic = true,
        )
        // inTrack = 12_000 + unstretched = 24_000 -> 36_000 frames = 1_500 ms
        assertEquals(1_500, ms)
    }

    @Test
    fun queuedAudioMsAccountsForPrePopFramesBeforeSonicInstantiation() {
        val ms = StreamingWavPlayer.computeQueuedAudioMs(
            sampleRate = 24_000,
            playbackHeadFrames = 0,
            framesAccepted = 36_000,
            framesPopped = 0,
            framesWritten = 0,
            playbackSpeed = 1.5f,
            usingSonic = false,
        )
        assertEquals(1_000, ms)
    }

    @Test
    fun adaptiveSpeedKeepsTargetWhenBufferIsHealthy() {
        val speed = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 1.0f,
            targetSpeed = 1.0f,
            queuedAudioMs = 1_500,
            moreAudioExpected = true,
        )
        assertEquals(1.0f, speed, 0.0001f)
    }

    @Test
    fun adaptiveSpeedRampsDownSmoothlyOnLowBufferAndFloorsAt085x() {
        val step1 = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 1.0f,
            targetSpeed = 1.0f,
            queuedAudioMs = 400,
            moreAudioExpected = true,
        )
        assertEquals(0.95f, step1, 0.0001f)

        val step2 = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = step1,
            targetSpeed = 1.0f,
            queuedAudioMs = 400,
            moreAudioExpected = true,
        )
        assertEquals(0.90f, step2, 0.0001f)

        val step3 = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = step2,
            targetSpeed = 1.0f,
            queuedAudioMs = 200,
            moreAudioExpected = true,
        )
        assertEquals(0.85f, step3, 0.0001f)

        // Does not go below 0.85f
        val step4 = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = step3,
            targetSpeed = 1.0f,
            queuedAudioMs = 0,
            moreAudioExpected = true,
        )
        assertEquals(0.85f, step4, 0.0001f)
    }

    @Test
    fun adaptiveSpeedRampsBackUpGentlyWhenBufferRecovers() {
        val recovered = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 0.85f,
            targetSpeed = 1.0f,
            queuedAudioMs = 2_000,
            moreAudioExpected = true,
        )
        assertEquals(0.87f, recovered, 0.0001f)
    }

    @Test
    fun adaptiveSpeedRestoresTargetImmediatelyOnFinalDrain() {
        val speed = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 0.85f,
            targetSpeed = 1.5f,
            queuedAudioMs = 300,
            moreAudioExpected = false,
        )
        assertEquals(1.5f, speed, 0.0001f)
    }

    @Test
    fun adaptiveSpeedRespectsExplicitSlowUserSpeed() {
        val speed = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 0.75f,
            targetSpeed = 0.75f,
            queuedAudioMs = 200,
            moreAudioExpected = true,
        )
        assertEquals(0.75f, speed, 0.0001f)
    }

    @Test
    fun adaptiveSpeedThrottlesFastPostGenTargetWhileSynthCatchesUp() {
        val slowed = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 1.5f,
            targetSpeed = 1.5f,
            queuedAudioMs = 400,
            moreAudioExpected = true,
        )
        assertEquals(1.45f, slowed, 0.0001f)

        val rising = SpeechPace.adaptivePlaybackSpeed(
            currentSpeed = 1.2f,
            targetSpeed = 1.5f,
            queuedAudioMs = 2_000,
            moreAudioExpected = true,
        )
        assertEquals(1.22f, rising, 0.0001f)
    }
}
