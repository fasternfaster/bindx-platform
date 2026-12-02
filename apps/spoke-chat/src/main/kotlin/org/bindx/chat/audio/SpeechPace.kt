package org.bindx.chat.audio

/**
 * When to hand the next TTS chunk to the hub.
 * The native worker pauses chat decode below 2500 ms of queued audio (when TTS has work)
 * and resumes chat decode at or above 4000 ms (or when TTS runs out of complete chunks).
 * Unsent characters are reported with the buffer so a later chunk is not sent while playback is ahead.
 * A negative [queuedAudioMs] means the player has not reported a buffer.
 */
internal object SpeechPace {
    const val SPEECH_YIELDS_ABOVE_MS = 4_000
    const val REPORT_INTERVAL_MS = 100L

    const val MIN_ADAPTIVE_SPEED = 0.85f
    const val SLOWDOWN_START_MS = 1_500
    const val SLOWDOWN_FLOOR_MS = 400
    const val MAX_SPEED_DROP_PER_TICK = 0.05f
    const val MAX_SPEED_RISE_PER_TICK = 0.02f

    /**
     * The first chunk is sent immediately. A later coupled-LFM chunk waits while playback is
     * already ahead, so the text reply can keep the GPU. Phonon and Piper do not wait.
     */
    fun holdNextChunk(queuedAudioMs: Int, alreadySentAChunk: Boolean, coupledSpeech: Boolean): Boolean = coupledSpeech && alreadySentAChunk && queuedAudioMs >= SPEECH_YIELDS_ABOVE_MS

    /**
     * Smoothly slows playback down toward [MIN_ADAPTIVE_SPEED] when the audio buffer drops
     * below [SLOWDOWN_START_MS] while [moreAudioExpected] is true, and ramps back up toward
     * [targetSpeed] as the buffer recovers.
     */
    fun adaptivePlaybackSpeed(
        currentSpeed: Float,
        targetSpeed: Float,
        queuedAudioMs: Int,
        moreAudioExpected: Boolean,
    ): Float {
        if (!moreAudioExpected || queuedAudioMs < 0 || targetSpeed <= MIN_ADAPTIVE_SPEED) {
            return targetSpeed
        }
        val floor = minOf(targetSpeed, MIN_ADAPTIVE_SPEED)
        val desired = when {
            queuedAudioMs >= SLOWDOWN_START_MS -> targetSpeed
            queuedAudioMs <= SLOWDOWN_FLOOR_MS -> floor
            else -> {
                val fraction = (queuedAudioMs - SLOWDOWN_FLOOR_MS).toFloat() /
                    (SLOWDOWN_START_MS - SLOWDOWN_FLOOR_MS).toFloat()
                floor + (targetSpeed - floor) * fraction
            }
        }
        return when {
            desired < currentSpeed -> maxOf(desired, currentSpeed - MAX_SPEED_DROP_PER_TICK)
            desired > currentSpeed -> minOf(desired, currentSpeed + MAX_SPEED_RISE_PER_TICK)
            else -> desired
        }
    }
}
