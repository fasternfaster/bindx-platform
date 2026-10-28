package org.bindx.chat.audio

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.util.Log
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.core.Modality

/**
 * Device [SpeechRecognizer] listen path.
 * [HubStreamingStt.start] is live Sherpa. [HubBatchStt.start] records then calls Whisper.
 * This [start] is the on-device recognizer used when Hub STT is unavailable.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class PlatformSpeechRecognizer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hubClientProvider: (() -> BindXClient?)?,
    private val host: Host,
) {
    interface Host {
        val lock: Any
        var isContinuousMode: Boolean
        var speechStartTime: Long
        var lastResultAudioUri: android.net.Uri?
        var bargePreroll: ShortArray?
        val auditSessionId: String?
        val ttsPlaying: Boolean
        val ttsEngineSpeaking: Boolean
        fun onError(message: String)
        fun onSpeechPartial(text: String)
        fun onSpeechResult(text: String)
        fun onRms(level: Float)
        fun postToMain(block: () -> Unit)
        fun postDelayed(block: () -> Unit, delayMs: Long)
        fun cancelPending()
        fun releaseVoipSession()
        fun releaseBargeRecord()
        fun stopBargeMonitor()
        fun stopSpeakingLockedForBarge()
        fun abandonAudioFocus()
        fun notifyPlaybackIdle()
        fun stopSpeaking()
        fun clearBargeRing()
        fun appendSttPcm(bytes: ByteArray)
        fun beginSttCapture()
        fun finalizeSttCaptureWav(): ByteArray?
        fun stopListeningInternal()
        fun startListening()
    }

    private val TAG = "SpokeAudioAssistant"
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var isSystemMuted = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var warmedSpeechRecognizer: SpeechRecognizer? = null

    /** True while a device recognizer session is open. Hub STT does not set this. */
    val hasSession: Boolean get() = speechRecognizer != null

    private fun muteSystemBeep() {
        try {
            if (!isSystemMuted && audioManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.setStreamMute(AudioManager.STREAM_SYSTEM, true)
                }
                isSystemMuted = true
            }
        } catch (e: Exception) {
            Log.d(TAG, "Mute system earcon skipped: ${e.message}")
        }
    }

    private fun unmuteSystemBeep() {
        try {
            if (isSystemMuted && audioManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.setStreamMute(AudioManager.STREAM_SYSTEM, false)
                }
                isSystemMuted = false
            }
        } catch (e: Exception) {
            Log.d(TAG, "Unmute system earcon skipped: ${e.message}")
        }
    }

    /** Prefer on-device recognizer — OEMs more often deliver onBufferReceived / GET_AUDIO. */
    private fun createBestSpeechRecognizer(): SpeechRecognizer {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                    Log.i(TAG, "Using on-device SpeechRecognizer")
                    return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                }
            } catch (e: Exception) {
                Log.w(TAG, "on-device SpeechRecognizer unavailable: ${e.message}")
            }
        }
        return SpeechRecognizer.createSpeechRecognizer(context)
    }

    fun warm() {
        if (warmedSpeechRecognizer != null) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return
        val create = Runnable {
            if (warmedSpeechRecognizer != null) return@Runnable
            try {
                warmedSpeechRecognizer = createBestSpeechRecognizer()
                Log.i(TAG, "Pre-warmed SpeechRecognizer for barge-in handoff")
            } catch (e: Exception) {
                Log.w(TAG, "SpeechRecognizer pre-warm failed: ${e.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) create.run() else host.postToMain { create.run() }
    }

    private fun takeWarmedSpeechRecognizer(): SpeechRecognizer? {
        val warmed = warmedSpeechRecognizer
        warmedSpeechRecognizer = null
        return warmed
    }

    fun destroyWarmed() {
        try {
            warmedSpeechRecognizer?.destroy()
        } catch (_: Exception) {}
        warmedSpeechRecognizer = null
    }

    fun start() {
        // Platform SpeechRecognizer needs exclusive mic until Hub STT (Step 2.6).
        host.releaseVoipSession()

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            host.onError("Speech recognition is not available on this device.")
            return
        }

        // Ensure VAD mic is gone before SpeechRecognizer opens AudioRecord.
        host.releaseBargeRecord()
        host.stopListeningInternal()

        try {
            val recognizer = takeWarmedSpeechRecognizer()
                ?: createBestSpeechRecognizer()
            speechRecognizer = recognizer.apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        host.speechStartTime = System.currentTimeMillis()
                        unmuteSystemBeep()
                        Log.i(TAG, "Microphone ready for speech.")
                    }

                    override fun onBeginningOfSpeech() {
                        Log.d(TAG, "Beginning of acoustic speech detected.")
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        host.onRms(rmsdB)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {
                        if (buffer != null && buffer.isNotEmpty()) host.appendSttPcm(buffer)
                    }

                    override fun onEndOfSpeech() {
                        val duration = System.currentTimeMillis() - host.speechStartTime
                        Log.i(TAG, "Speech ended after ${duration}ms.")
                    }

                    override fun onError(error: Int) {
                        unmuteSystemBeep()
                        host.cancelPending()

                        val message = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timed out."
                            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                            SpeechRecognizer.ERROR_CLIENT -> "Client audio error."
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy."
                            else -> "Speech recognition error: $error"
                        }
                        Log.w(TAG, "$message (error code $error). Pausing listener.")

                        host.stopListeningInternal()
                        // While TTS is playing, NO_MATCH/TIMEOUT are common (ducked speech);
                        // keep continuous mode and retry listen instead of killing voice mode.
                        // Soft errors while TTS is up, or recognizer disconnect (11): keep voice mode.
                        val soft = error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == 11 // ERROR_SERVER_DISCONNECTED
                        if (host.isContinuousMode && soft) {
                            if (host.ttsPlaying) {
                                host.postDelayed({
                                    if (host.isContinuousMode && host.ttsPlaying && speechRecognizer == null) {
                                        host.startListening()
                                    }
                                }, 200L)
                            } else {
                                host.postDelayed({
                                    if (host.isContinuousMode && !host.ttsPlaying && speechRecognizer == null) {
                                        host.startListening()
                                    }
                                }, 250L)
                            }
                            return
                        }
                        // Other errors: stop continuous to prevent endless mic chirping loops
                        host.isContinuousMode = false
                        val wav = try {
                            host.finalizeSttCaptureWav()
                        } catch (_: Exception) {
                            null
                        }
                        val duration = System.currentTimeMillis() - host.speechStartTime
                        submitAudit(
                            transcript = "",
                            durationMs = duration.coerceAtLeast(1L),
                            wavBytes = wav,
                            routeUsed = "Platform SpeechRecognizer [error: $message]",
                            force = true,
                        )
                        host.onError(message)
                    }

                    override fun onResults(results: Bundle?) {
                        unmuteSystemBeep()
                        host.cancelPending()
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: ""
                        val duration = System.currentTimeMillis() - host.speechStartTime
                        host.lastResultAudioUri = readRecognizerAudioUri(results)
                        Log.i(TAG, "Speech-to-Text completed in ${duration}ms: \"$text\"")

                        // Stop listening while model processes and generates response
                        val wav = host.finalizeSttCaptureWav()
                        host.bargePreroll = null
                        host.clearBargeRing()
                        host.stopListeningInternal()
                        host.stopSpeaking()

                        if (wav == null || wav.size <= 44) {
                            Log.w(TAG, "STT audit WAV empty (onBufferReceived/GET_AUDIO/preroll all missed)")
                        }
                        submitAudit(text, duration, wav)
                        if (text.isNotBlank()) {
                            host.onSpeechResult(text)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: ""
                        if (text.isNotBlank()) {
                            // Instant barge-in when user speaks actual words (STT already owns mic)
                            if (host.ttsPlaying || host.ttsEngineSpeaking) {
                                Log.i(TAG, "Barge-in words detected: \"$text\"! Interrupting TTS.")
                                host.stopBargeMonitor()
                                host.stopSpeakingLockedForBarge()
                                host.abandonAudioFocus()
                                host.notifyPlaybackIdle()
                                // Keep current SpeechRecognizer session capturing.
                            }
                            host.onSpeechPartial(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Best-effort: some recognizers return a URI we can replay in Inspector.
                putExtra(PLATFORM_STT_GET_AUDIO, true)
                // Prefer WAV when the engine supports it; AMR still accepted in finalize.
                putExtra(PLATFORM_STT_GET_AUDIO_FORMAT, "audio/wav")
            }

            muteSystemBeep()
            host.beginSttCapture()
            speechRecognizer?.startListening(intent)
            // Safety timeout to unmute after 750ms if onReadyForSpeech is delayed
            host.postDelayed({ unmuteSystemBeep() }, 750L)
            // No sidecar AudioRecord here — SpeechRecognizer must own the mic exclusively.
        } catch (e: Exception) {
            unmuteSystemBeep()
            Log.e(TAG, "Failed to start speech recognizer: ${e.message}")
        }
    }

    private fun readRecognizerAudioUri(results: Bundle?): android.net.Uri? {
        if (results == null) return null
        val keys = listOf(
            PLATFORM_STT_AUDIO_RESULT,
            "android.speech.extra.AUDIO_URI",
            "audio_uri",
            "android.speech.extras.AUDIO_RESULT",
        )
        for (key in keys) {
            try {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    results.getParcelable(key, android.net.Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    results.getParcelable(key) as? android.net.Uri
                }
                if (uri != null) return uri
            } catch (_: Exception) {}
            try {
                val asString = results.getString(key)
                if (!asString.isNullOrBlank()) {
                    return android.net.Uri.parse(asString)
                }
            } catch (_: Exception) {}
        }
        return null
    }

    /**
     * Platform SpeechRecognizer never hits Hub STT. Push an STT-shaped audit row
     * (transcript + optional WAV) so Inspector can show user voice for new turns.
     */
    fun submitAudit(
        transcript: String,
        durationMs: Long,
        wavBytes: ByteArray?,
        routeUsed: String = "Platform SpeechRecognizer",
        force: Boolean = false,
    ) {
        // Every attempt (success/fail) is an audited turn when force, or when we have text/audio.
        if (!force && transcript.isBlank() && (wavBytes == null || wavBytes.size < 44)) return
        val client = hubClientProvider?.invoke()
        if (client == null) {
            Log.w(TAG, "Platform STT audit skipped — BindXClient not bound")
            return
        }
        val session = host.auditSessionId
        val spokenAt = if (host.speechStartTime > 0L) host.speechStartTime else System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            try {
                val prompt = if (wavBytes != null && wavBytes.size > 44) {
                    "data:audio/wav;base64," + Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                } else {
                    ""
                }
                val tokens = (transcript.length / 4).coerceAtLeast(if (transcript.isBlank()) 0 else 1)
                val response = transcript.ifBlank {
                    if (force) "[STT attempt — no transcript]" else ""
                }
                client.recordSpokeAudit(
                    prompt = prompt,
                    responseText = response,
                    modality = Modality.STT,
                    sessionId = session,
                    routeUsed = routeUsed,
                    durationMs = durationMs,
                    promptTokens = 0,
                    completionTokens = tokens.coerceAtLeast(if (force) 1 else 0),
                    timestampMs = spokenAt,
                )
                Log.i(
                    TAG,
                    "Submitted platform STT audit session=$session wav=${wavBytes?.size ?: 0}B route='$routeUsed' transcript='${response.take(40)}'",
                )
            } catch (e: Exception) {
                Log.w(TAG, "submitPlatformSttAudit failed: ${e.message}")
            }
        }
    }

    /**
     * Ask the recognizer for a final result without destroying the instance.
     * Used by Gboard-style composer dictation stop (STT-03.14).
     */
    fun finishListening() {
        unmuteSystemBeep()
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {}
    }

    /** Drop the live session and restore the system beep. Keeps a pre-warmed recognizer. */
    fun stop() {
        unmuteSystemBeep()
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private companion object {
        private const val PLATFORM_STT_GET_AUDIO = "android.speech.extra.GET_AUDIO"
        private const val PLATFORM_STT_GET_AUDIO_FORMAT = "android.speech.extra.GET_AUDIO_FORMAT"
        private const val PLATFORM_STT_AUDIO_RESULT = "android.speech.extra.AUDIO"
    }
}
