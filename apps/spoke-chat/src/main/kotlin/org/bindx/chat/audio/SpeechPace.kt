package org.bindx.chat.audio

/**
 * When to hand the next TTS chunk to the hub.
 * The native worker uses the same 2000 ms line to yield the GPU back to text, and yields
 * text back under 800 ms of queued audio. Between those, text yields at a sentence boundary.
 * Unsent characters are reported with the buffer so a later chunk is not sent while playback is ahead.
 * A negative [queuedAudioMs] means the player has not reported a buffer.
 */
internal object SpeechPace {
    const val SPEECH_YIELDS_ABOVE_MS = 2_000
    const val REPORT_INTERVAL_MS = 100L

    /**
     * The first chunk is sent immediately. A later coupled-LFM chunk waits while playback is
     * already ahead, so the text reply can keep the GPU. Phonon and Piper do not wait.
     */
    fun holdNextChunk(queuedAudioMs: Int, alreadySentAChunk: Boolean, coupledSpeech: Boolean): Boolean =
        coupledSpeech && alreadySentAChunk && queuedAudioMs >= SPEECH_YIELDS_ABOVE_MS
}
