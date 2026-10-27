package org.bindx.chat.audio

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bindx.audio.duplex.BargeInCoordinator

/**
 * Ways to leave a live voice turn. They are not interchangeable:
 * [endUtterance] closes the mic stream and keeps the audio so a transcript can finish.
 * [stopListening] leaves continuous mode and uses [endUtterance] only when a Hub utterance is open.
 * [forceStop] throws away audio that has not been transcribed.
 * [softEndForHistory] waits for the transcript and writes barge text into chat if it never arrives.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class VoiceModeStop(
    private val context: Context,
    private val scope: CoroutineScope,
    private val stream: HubStreamingStt,
    private val hubBatch: HubBatchStt,
    private val voip: VoipSessionHolder,
    private val barge: BargeInCoordinator,
    private val platform: PlatformSpeechRecognizer,
    private val host: Host,
) {
    interface Host {
        var continuous: Boolean
        var recording: Boolean
        var discarded: Boolean

        /** Drop the mic buffer. Does not cancel an in-flight Whisper job. */
        fun discardRecord()

        /** Stop streaming and the device recognizer. Does not leave continuous mode by itself. */
        fun stopSession()
        fun abandonFocus()
        fun clearNomination()
        fun onPartial(text: String)
        fun onResult(text: String)

        /** Snapshot buffered PCM into lastCaptureWav for dictation clip staging. */
        fun finalizeCapture(): ByteArray? = null
    }

    private val TAG = "SpokeAudioAssistant"

    /**
     * Stop the microphone and leave continuous mode.
     * An open Hub utterance is closed with [endUtterance] so its transcript can finish.
     * Otherwise the capture buffer is thrown away.
     */
    fun stopListening() {
        host.continuous = false
        if (host.recording) {
            endUtterance()
        } else {
            host.discardRecord()
        }
        host.stopSession()
        platform.destroyWarmed()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
        voip.release()
        host.abandonFocus()
    }

    /**
     * Mic-stop or silence: keep captured PCM and let Whisper or Sherpa finish.
     * Does not cancel [HubBatchStt.transcribeJob].
     */
    fun endUtterance() {
        host.discarded = false
        host.recording = false
        // Snapshot clip before closing the stream so dictation can attach dictation.wav.
        try {
            host.finalizeCapture()
        } catch (_: Exception) {}
        // Streaming Lane 4: close PCM so Sherpa can emit Final (do not cancel collect).
        try {
            voip.current?.onPcmCaptured = null
        } catch (_: Exception) {}
        try {
            stream.pcmChannel?.close()
        } catch (_: Exception) {}
        // Batch: hubRecording=false ends the record loop. Platform: request final results.
        try {
            platform.finishListening()
        } catch (_: Exception) {}
    }

    /** Leave voice mode and throw away audio that has not been transcribed. */
    fun forceStop() {
        host.discarded = true
        host.recording = false
        stream.stop()
        try {
            hubBatch.transcribeJob?.cancel()
        } catch (_: Exception) {}
        hubBatch.transcribeJob = null
        host.discardRecord()
        barge.stopBargeInMonitor(releaseRecord = true)
        voip.release()
        host.abandonFocus()
        host.clearNomination()
        barge.lastBargeConfirmText = null
        VoiceCapture.event("voice_closed", mapOf("reason" to "force_stop"))
        VoiceCapture.endTurn(context, "force_stop")
    }

    /**
     * Leave voice mode, wait for the final transcript, and keep the turn in chat.
     * If Final never arrives, barge-confirm or partial text is still delivered.
     */
    fun softEndForHistory() {
        host.discarded = false
        endUtterance()
        barge.stopBargeInMonitor(releaseRecord = true)
        host.clearNomination()
        val activeStream = stream.streamJob
        val batch = hubBatch.transcribeJob
        scope.launch(Dispatchers.IO) {
            try {
                withTimeout(2500L) {
                    activeStream?.join()
                    batch?.join()
                }
            } catch (_: Exception) {
                try {
                    activeStream?.cancel()
                } catch (_: Exception) {}
                try {
                    batch?.cancel()
                } catch (_: Exception) {}
            } finally {
                withContext(Dispatchers.Main) {
                    val seed = barge.lastBargeConfirmText?.trim().orEmpty()
                    val partial = stream.lastPartial?.trim().orEmpty()
                    val flush = when {
                        partial.isEmpty() -> seed
                        seed.isEmpty() -> partial
                        partial.length >= seed.length -> partial
                        else -> seed
                    }
                    if (!stream.utteranceDelivered && flush.isNotEmpty()) {
                        Log.i(TAG, "softEndHubVoice: flushing into chat '$flush' (partial='${partial.take(40)}' seed='${seed.take(40)}')")
                        barge.lastBargeConfirmText = null
                        stream.lastPartial = null
                        stream.utteranceDelivered = true
                        host.onPartial(flush)
                        host.onResult(flush)
                    }
                    voip.release()
                    host.abandonFocus()
                    VoiceCapture.event("voice_closed", mapOf("reason" to "soft_end"))
                    VoiceCapture.endTurn(context, "soft_end")
                }
            }
        }
    }
}
