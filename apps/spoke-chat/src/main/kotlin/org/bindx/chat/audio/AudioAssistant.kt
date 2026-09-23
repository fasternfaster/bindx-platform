package org.bindx.chat.audio

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.util.Log
import org.bindx.core.Modality
import kotlinx.coroutines.flow.map
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.AudioChunk
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.client.AudioStreamEvent
import org.bindx.client.vad.SileroVad
import org.bindx.client.vad.SileroVadGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.channels.ReceiveChannel
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

enum class TtsPlaybackState {
    IDLE, LOADING, PLAYING, PAUSED
}

class AudioAssistant(
    private val context: Context,
    private val hubClientProvider: (() -> BindXClient?)? = null,
    private val onSpeechResult: (String) -> Unit,
    private val onSpeechPartial: ((String) -> Unit)? = null,
    private val onRmsChanged: ((Float) -> Unit)? = null,
    private val onError: ((String) -> Unit)? = null
) {
    private val TAG = "SpokeAudioAssistant"
    /** Fired after barge-in cancels TTS and schedules STT (tap or VAD). */
    var onBargeInListening: (() -> Unit)? = null
    /** Final utterance handed to Hub Whisper Ã¢â‚¬â€ overlay should show transcribing. */
    var onTranscribing: (() -> Unit)? = null

    private var speechRecognizer: SpeechRecognizer? = null
    /** Live-voice VoIP AEC session (SPOKE-04.1/04.2); null when idle / platform STT owns mic. */
    private var voipSession: VoipAudioSession? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val ttsHost: TtsPlayback.Host = object : TtsPlayback.Host {
        override val lock: Any get() = this@AudioAssistant
        override val isContinuousMode: Boolean get() = this@AudioAssistant.isContinuousMode
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override fun onError(message: String) { onError?.invoke(message) }
        override fun stopBargeInMonitor() { barge.stopBargeInMonitor() }
        override fun onTtsPlaybackStarted() { this@AudioAssistant.onTtsPlaybackStarted() }
        override fun requestTtsAudioFocus(): Boolean = this@AudioAssistant.requestTtsAudioFocus()
        override fun abandonTtsAudioFocus() { this@AudioAssistant.abandonTtsAudioFocus() }
        override fun applyBargeInDuck(player: MediaPlayer?) { this@AudioAssistant.applyBargeInDuck(player) }
        override fun applyPlaybackAudioAttributes(player: MediaPlayer) {
            this@AudioAssistant.applyPlaybackAudioAttributes(player)
        }
        override fun ensureVoipSession(): VoipAudioSession? = this@AudioAssistant.ensureVoipSession()
        override fun startListeningAfterDelay() { this@AudioAssistant.startListeningAfterDelay() }
        override fun postToMain(block: () -> Unit) { mainHandler.post(block) }
    }
    private val tts: TtsPlayback = TtsPlayback(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = ttsHost,
    )
    var onPlaybackStateChanged: ((TtsPlaybackState) -> Unit)?
        get() = tts.onPlaybackStateChanged
        set(value) { tts.onPlaybackStateChanged = value }
    val playbackState: TtsPlaybackState get() = tts.playbackState

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) =
        tts.speak(text, preferredVoice, onDone)

    fun beginStreamingSpeak(preferredVoice: String? = null, onDone: (() -> Unit)? = null) =
        tts.beginStreamingSpeak(preferredVoice, onDone)

    fun enqueueSpeakChunk(text: String) = tts.enqueueSpeakChunk(text)

    fun finishSpeakQueue() = tts.finishSpeakQueue()

    /** Cancel playback, drop the cached WAV, and return to idle. */
    fun stopSpeaking() = tts.stopSpeaking()

    /** Freeze the current player and keep the cached WAV so it can resume. */
    fun pauseSpeaking() = tts.pauseSpeaking()

    /**
     * Continue a paused player from the pause point.
     * If nothing is paused, speak the last utterance again from the start.
     */
    fun resumeSpeaking() = tts.resumeSpeaking()

    /**
     * Replay the cached WAV from the beginning.
     * Unlike [resumeSpeaking], this does not continue from a pause point.
     * If no WAV is cached, speak the last utterance again.
     */
    fun restartSpeaking() = tts.restartSpeaking()

    fun cachedUtteranceMatches(text: String): Boolean = tts.cachedUtteranceMatches(text)

    fun playQuickAck(phrase: String = "Okay.") = tts.playQuickAck(phrase)

    private var speechStartTime = 0L
    var isContinuousMode = false

    /** Spoke conversation id â€” must match TEXT_LLM audit sessionId. */
    var auditSessionId: String? = null
    /** When false, Chat uses platform SpeechRecognizer even if Hub has Whisper. */
    var preferHubStt: () -> Boolean = { true }
    /** Streaming Sherpa vs batch Whisper; NONE falls back to platform SpeechRecognizer. */
    var preferHubSttMode: () -> HubSttMode = { HubSttMode.NONE }

    /**
     * PCM from SpeechRecognizer.onBufferReceived (+ optional barge-in preroll) for Hub audit.
     * Do NOT open a parallel AudioRecord while SpeechRecognizer is listening Ã¢â‚¬â€ that steals
     * the mic on most devices and yields ERROR_AUDIO / empty transcripts.
     */
    private val sttPcmLock = Any()
    private val sttPcmChunks = mutableListOf<ByteArray>()
    private var lastResultAudioUri: android.net.Uri? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var isSystemMuted = false
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var ttsPlayStartedAtMs = 0L
    private val bargeHost = object : BargeInMonitor.Host {
        override val isContinuousMode: Boolean
            get() = this@AudioAssistant.isContinuousMode
        override val isTtsPlaying: Boolean
            get() = tts.isTtsPlaying
        override val ttsOrLoading: Boolean
            get() = tts.isTtsPlaying ||
                playbackState == TtsPlaybackState.PLAYING ||
                playbackState == TtsPlaybackState.LOADING
        override val auditSessionId: String?
            get() = this@AudioAssistant.auditSessionId
        override fun voipSession(): VoipAudioSession? = voipSession
        override fun hubSttAvailable(): Boolean = this@AudioAssistant.hubSttAvailable()
        override fun warmSpeechRecognizerIfNeeded() {
            this@AudioAssistant.warmSpeechRecognizerIfNeeded()
        }
        override fun setNominatingDuck(active: Boolean) {
            this@AudioAssistant.setNominatingDuck(active)
        }
        override fun bargeInToListen() {
            this@AudioAssistant.bargeInToListen()
        }
    }
    private val barge = BargeInMonitor(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = bargeHost,
    )
    /** Pre-created recognizer so barge-in startListening avoids cold create cost. */
    private var warmedSpeechRecognizer: SpeechRecognizer? = null
    private var hubSttJob: Job? = null
    private var hubSttTranscribeJob: Job? = null
    @Volatile private var hubSttRecording = false
    @Volatile private var hubSttDiscarded = false
    val isHubSttRecording: Boolean get() = hubSttRecording
    val isHubSttBusy: Boolean get() =
        hubSttRecording || hubSttTranscribeJob?.isActive == true || stream.streamJob?.isActive == true
    private val streamHost: HubStreamingStt.Host = object : HubStreamingStt.Host {
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override var hubRecording: Boolean
            get() = hubSttRecording
            set(value) { hubSttRecording = value }
        override var hubDiscarded: Boolean
            get() = hubSttDiscarded
            set(value) { hubSttDiscarded = value }
        override var speechStartTime: Long
            get() = this@AudioAssistant.speechStartTime
            set(value) { this@AudioAssistant.speechStartTime = value }
        override var bargePreroll: ShortArray?
            get() = barge.lastBargeInPreroll
            set(value) { barge.lastBargeInPreroll = value }
        override var bargeConfirmText: String?
            get() = barge.lastBargeConfirmText
            set(value) { barge.lastBargeConfirmText = value }
        override fun clearBargeRing() { barge.bargeInRing.clear() }
        override fun onError(message: String) { onError?.invoke(message) }
        override fun onSpeechPartial(text: String) { this@AudioAssistant.onSpeechPartial?.invoke(text) }
        override fun onSpeechResult(text: String) { this@AudioAssistant.onSpeechResult(text) }
        override fun discardHubSttRecord() { this@AudioAssistant.discardHubSttRecord() }
        override fun stopListeningInternal() { this@AudioAssistant.stopListeningInternal() }
        override fun destroyWarmedSpeechRecognizer() { this@AudioAssistant.destroyWarmedSpeechRecognizer() }
        override fun ensureVoipSession(): VoipAudioSession? = this@AudioAssistant.ensureVoipSession()
        override fun voipSession(): VoipAudioSession? = this@AudioAssistant.voipSession
        override fun hubSttAvailable(): Boolean = this@AudioAssistant.hubSttAvailable()
        override fun startBatchListening() { this@AudioAssistant.startHubSttListening() }
        override fun beginSttCapture() { this@AudioAssistant.beginSttCapture() }
        override fun appendSttPcm(bytes: ByteArray) { this@AudioAssistant.appendSttPcm(bytes) }
    }
    private val stream: HubStreamingStt = HubStreamingStt(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = streamHost,
    )


    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "Audio focus lost ($change); stopping TTS for mic handoff")
                // Do not auto-arm STT here â€” caller (barge-in / tap) owns that transition.
                stopSpeaking()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try { tts.mediaPlayer?.setVolume(0.2f, 0.2f) } catch (_: Exception) {}
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try { tts.mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
            }
        }
    }


    companion object {
        private const val BARGE_IN_DUCK_VOLUME = 0.32f
        /**
         * Platform SpeechRecognizer cannot ingest prepended PCM, so we cannot truly
         * "replay" pre-roll. Keep handoff near zero so STT opens while the user is
         * still mid-onset (paired with earlier VAD + ring buffer for future hub STT).
         */
        internal const val BARGE_IN_ARM_STT_DELAY_MS = 80L // brief settle; leading words recovered via speech-gated preroll
        internal const val BARGE_IN_SAMPLE_RATE = 16_000
        /** Absolute PCM RMS floor (16-bit) after ducking; relative check uses noise floor. */
        private const val BARGE_IN_ABS_RMS = 700.0
        private const val BARGE_IN_REL_MULT = 2.2
        /** Fire sooner so leading words are still being spoken when STT arms. */
        private const val BARGE_IN_HOT_FRAMES = 2
        /** Natural end-of-TTS â†’ listen handoff (not barge-in). */
        private const val POST_TTS_LISTEN_DELAY_MS = 350L
        /** ~12s of 16-bit/16kHz mono â€” stays under Binder 1MB after base64. */
        private const val MAX_STT_PCM_BYTES = 16_000 * 2 * 12
        /** End Hub STT utterance after this much trailing silence (energy VAD; Silero is Sprint 5). */
        private const val HUB_STT_SILENCE_END_MS = 1500
        /** Silence PCM appended before isLast so Sherpa can finish last words. */
        internal const val HUB_STT_LEADING_PAD_MS = 400
        internal const val HUB_STT_TRAILING_PAD_MS = 400
        /** Raw lookback prepended on first Silero forward so onset words are not dropped. */
        internal const val HUB_STT_ONSET_LOOKBACK_MS = 600
        /** Energy silence can end utterance even if Silero stays open on noise. */
        internal const val HUB_STT_ENERGY_END_MS = 3200
        private const val HUB_STT_NO_SPEECH_MS = 8_000
        private const val HUB_STT_MAX_MS = 12_000
        internal const val HUB_STT_SPEECH_RMS = 700.0
        private const val PLATFORM_STT_GET_AUDIO = "android.speech.extra.GET_AUDIO"
        private const val PLATFORM_STT_GET_AUDIO_FORMAT = "android.speech.extra.GET_AUDIO_FORMAT"
        private const val PLATFORM_STT_AUDIO_RESULT = "android.speech.extra.AUDIO"
    }


    private fun cancelPending() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
    }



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

    private fun requestTtsAudioFocus(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = req
            val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            hasAudioFocus = granted
            if (!granted) Log.w(TAG, "TTS audio focus not granted")
            granted
        } catch (e: Exception) {
            Log.w(TAG, "requestTtsAudioFocus failed: ${e.message}")
            true
        }
    }

    private fun abandonTtsAudioFocus() {
        val am = audioManager ?: return
        if (!hasAudioFocus && audioFocusRequest == null) return
        try {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } catch (e: Exception) {
            Log.d(TAG, "abandonAudioFocusRequest: ${e.message}")
        }
        audioFocusRequest = null
        hasAudioFocus = false
    }

    private fun applyPlaybackAudioAttributes(player: MediaPlayer) {
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        } catch (e: Exception) {
            Log.d(TAG, "setAudioAttributes skipped: ${e.message}")
        }
    }

    @Volatile private var ttsNominatingDuck = false

    private fun applyBargeInDuck(player: MediaPlayer?) {
        setTtsPlaybackGain(if (ttsNominatingDuck) BARGE_IN_DUCK_VOLUME.toFloat() else 1f)
    }

    private fun setTtsPlaybackGain(gain: Float) {
        val g = gain.coerceIn(0f, 1f)
        try { tts.mediaPlayer?.setVolume(g, g) } catch (_: Exception) {}
        try { voipSession?.setPlaybackVolume(g) } catch (_: Exception) {}
    }

    /** Lower TTS while Silero thinks the user may be speaking; restore if nomination drops. */
    private fun setNominatingDuck(active: Boolean) {
        if (ttsNominatingDuck == active) return
        ttsNominatingDuck = active
        val g = if (active) BARGE_IN_DUCK_VOLUME.toFloat() else 1f
        Log.i(TAG, "Barge nominate duck=${active} gain=$g")
        setTtsPlaybackGain(g)
    }



    /** Open paired Record/Track + AEC for live neural TTS (SPOKE-04.1/04.2). */
    private fun ensureVoipSession(): VoipAudioSession? {
        voipSession?.let { if (it.isOpen) return it }
        return try {
            VoipAudioSession(context).also {
                val st = it.open(enableAec = true)
                voipSession = it
                Log.i(
                    TAG,
                    "VoIP session ready sessionId=${st.audioSessionId} aec=${st.aecEnabled} " +
                        "(avail=${st.aecAvailable})"
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "VoIP session open failed (will fall back to MediaPlayer): ${e.message}")
            voipSession = null
            null
        }
    }

    /** Release VoIP mic so platform SpeechRecognizer can own AudioRecord (until Step 2.6). */
    private fun releaseVoipSession() {
        try { voipSession?.close() } catch (_: Exception) {}
        voipSession = null
    }

    private fun onTtsPlaybackStarted() {
        ttsPlayStartedAtMs = System.currentTimeMillis()
        // Step 2.5: Silero v5 (with context window) on VoIP post-AEC PCM.
        barge.startBargeInMonitor()
        try { tts.mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
    }


    /** Prefer on-device recognizer â€” OEMs more often deliver onBufferReceived / GET_AUDIO. */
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


    private fun warmSpeechRecognizerIfNeeded() {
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
        if (Looper.myLooper() == Looper.getMainLooper()) create.run() else mainHandler.post(create)
    }

    private fun takeWarmedSpeechRecognizer(): SpeechRecognizer? {
        val warmed = warmedSpeechRecognizer
        warmedSpeechRecognizer = null
        return warmed
    }

    private fun destroyWarmedSpeechRecognizer() {
        try {
            warmedSpeechRecognizer?.destroy()
        } catch (_: Exception) {}
        warmedSpeechRecognizer = null
    }



    /**
     * speaking â†’ (VAD or tap) â†’ cancel TTS â†’ abandon player focus â†’ arm STT.
     * Keeps continuous voice mode on so the listen window opens immediately.
     * Does not wait for TTS echo silence â€” cancels playback and opens the mic ASAP.
     */
    fun bargeInToListen() {
        val prerollMs = barge.lastBargeInPreroll?.let { it.size * 1000L / BARGE_IN_SAMPLE_RATE } ?: 0L
        val alreadyListening = speechRecognizer != null || hubSttRecording
        Log.i(
            TAG,
            "bargeInToListen: stop TTS, abandon focus, arm STT " +
                "(prerollMs=$prerollMs alreadyListening=$alreadyListening delayMs=$BARGE_IN_ARM_STT_DELAY_MS)"
        )
        VoiceCapture.event(
            "barge_in_to_listen",
            mapOf(
                "prerollMs" to prerollMs,
                "alreadyListening" to alreadyListening,
                "delayMs" to BARGE_IN_ARM_STT_DELAY_MS
            )
        )
        barge.stopBargeInMonitor(releaseRecord = false)
        synchronized(this) { tts.stopSpeakingLocked(bumpGeneration = true, clearCache = true) }
        abandonTtsAudioFocus()
        tts.notifyPlayback(TtsPlaybackState.IDLE)
        isContinuousMode = true
        cancelPending()
        val notify = onBargeInListening
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notify?.invoke()
        } else {
            mainHandler.post { notify?.invoke() }
        }
        barge.releaseBargeInRecord()
        // Keep lastBargeInPreroll for speech-gated streaming prepend (leading barge words).
        // If STT was already running during TTS, keep that session (preserves leading words).
        if (alreadyListening) {
            Log.i(TAG, "bargeInToListen: keeping existing STT session")
            return
        }
        pendingRunnable = Runnable {
            if (isContinuousMode && !tts.isTtsPlaying) {
                startListening()
            }
        }
        if (BARGE_IN_ARM_STT_DELAY_MS <= 0L) {
            mainHandler.post(pendingRunnable!!)
        } else {
            mainHandler.postDelayed(pendingRunnable!!, BARGE_IN_ARM_STT_DELAY_MS)
        }
    }


    fun startListening() {
        cancelPending()
        if (hubSttTranscribeJob?.isActive == true) {
            Log.i(TAG, "Hub STT transcribe in flight; not reopening mic")
            return
        }
        if (stream.streamJob?.isActive == true && hubSttRecording) {
            Log.i(TAG, "Streaming Hub STT already listening; skip re-open")
            return
        }
        when (preferHubSttMode()) {
            HubSttMode.STREAMING -> {
                Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: mode=MODE_IN_COMMUNICATION usesHubStt=true sttMode=streaming")
                stream.start()
            }
            HubSttMode.BATCH -> {
                Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: usesHubStt=true sttMode=batch (Whisper fallback)")
                startHubSttListening()
            }
            HubSttMode.NONE -> {
                if (hubSttAvailable()) {
                    // Legacy preferHubStt without mode Ã¢â€ â€™ batch Whisper path (kept).
                    startHubSttListening()
                } else {
                    startPlatformListening()
                }
            }
        }
    }

    private fun hubSttAvailable(): Boolean =
        preferHubStt() && hubClientProvider?.invoke()?.hasCapability(Modality.STT) == true

    private fun startPlatformListening() {
        // Platform SpeechRecognizer needs exclusive mic until Hub STT (Step 2.6).
        releaseVoipSession()

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError?.invoke("Speech recognition is not available on this device.")
            return
        }

        // Ensure VAD mic is gone before SpeechRecognizer opens AudioRecord.
        barge.releaseBargeInRecord()
        stopListeningInternal()

        try {
            val recognizer = takeWarmedSpeechRecognizer()
                ?: createBestSpeechRecognizer()
            speechRecognizer = recognizer.apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        speechStartTime = System.currentTimeMillis()
                        unmuteSystemBeep()
                        Log.i(TAG, "Microphone ready for speech.")
                    }

                    override fun onBeginningOfSpeech() {
                        Log.d(TAG, "Beginning of acoustic speech detected.")
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        onRmsChanged?.invoke(rmsdB)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {
                        if (buffer != null && buffer.isNotEmpty()) appendSttPcm(buffer)
                    }

                    override fun onEndOfSpeech() {
                        val duration = System.currentTimeMillis() - speechStartTime
                        Log.i(TAG, "Speech ended after ${duration}ms.")
                    }

                    override fun onError(error: Int) {
                        unmuteSystemBeep()
                        cancelPending()

                        val message = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timed out."
                            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                            SpeechRecognizer.ERROR_CLIENT -> "Client audio error."
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy."
                            else -> "Speech recognition error: $error"
                        }
                        Log.w(TAG, "$message (error code $error). Pausing listener.")

                        stopListeningInternal()
                        // While TTS is playing, NO_MATCH/TIMEOUT are common (ducked speech);
                        // keep continuous mode and retry listen instead of killing voice mode.
                        // Soft errors while TTS is up, or recognizer disconnect (11): keep voice mode.
                        val soft = error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == 11 // ERROR_SERVER_DISCONNECTED
                        if (isContinuousMode && soft) {
                            if (tts.isTtsPlaying) {
                                mainHandler.postDelayed({
                                    if (isContinuousMode && tts.isTtsPlaying && speechRecognizer == null) {
                                        startListening()
                                    }
                                }, 200L)
                            } else {
                                mainHandler.postDelayed({
                                    if (isContinuousMode && !tts.isTtsPlaying && speechRecognizer == null) {
                                        startListening()
                                    }
                                }, 250L)
                            }
                            return
                        }
                        // Other errors: stop continuous to prevent endless mic chirping loops
                        isContinuousMode = false
                        onError?.invoke(message)
                    }

                    override fun onResults(results: Bundle?) {
                        unmuteSystemBeep()
                        cancelPending()
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: ""
                        val duration = System.currentTimeMillis() - speechStartTime
                        lastResultAudioUri = readRecognizerAudioUri(results)
                        Log.i(TAG, "Speech-to-Text completed in ${duration}ms: \"$text\"")

                        // Stop listening while model processes and generates response
                        val wav = finalizeSttCaptureWav()
                        barge.lastBargeInPreroll = null
                        barge.bargeInRing.clear()
                        stopListeningInternal()
                        stopSpeaking()

                        if (wav == null || wav.size <= 44) {
                            Log.w(TAG, "STT audit WAV empty (onBufferReceived/GET_AUDIO/preroll all missed)")
                        }
                        submitPlatformSttAudit(text, duration, wav)
                        if (text.isNotBlank()) {
                            onSpeechResult(text)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: ""
                        if (text.isNotBlank()) {
                            // Instant barge-in when user speaks actual words (STT already owns mic)
                            if (tts.isTtsPlaying || tts.platformSpeaking) {
                                Log.i(TAG, "Barge-in words detected: \"$text\"! Interrupting TTS.")
                                barge.stopBargeInMonitor()
                                synchronized(this@AudioAssistant) {
                                    tts.stopSpeakingLocked(bumpGeneration = true, clearCache = true)
                                }
                                abandonTtsAudioFocus()
                                tts.notifyPlayback(TtsPlaybackState.IDLE)
                                // Keep current SpeechRecognizer session capturing.
                            }
                            onSpeechPartial?.invoke(text)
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
            beginSttCapture()
            speechRecognizer?.startListening(intent)
            // Safety timeout to unmute after 750ms if onReadyForSpeech is delayed
            mainHandler.postDelayed({ unmuteSystemBeep() }, 750L)
            // No sidecar AudioRecord here â€” SpeechRecognizer must own the mic exclusively.
        } catch (e: Exception) {
            unmuteSystemBeep()
            Log.e(TAG, "Failed to start speech recognizer: ${e.message}")
        }
    }

    private fun stopListeningInternal() {
        stream.stop()
        cancelPending()
        unmuteSystemBeep()
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        // Keep warmed instance unless fully pausing voice mode.
    }

    fun stopListening() {
        isContinuousMode = false
        if (hubSttRecording) {
            endHubUtterance()
        } else {
            discardHubSttRecord()
        }
        stopListeningInternal()
        destroyWarmedSpeechRecognizer()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
        releaseVoipSession()
        abandonTtsAudioFocus()
    }

    /**
     * Mic-stop / silence: keep captured PCM and let Whisper finish.
     * Do not cancel [hubSttTranscribeJob].
     */
    fun endHubUtterance() {
        hubSttDiscarded = false
        hubSttRecording = false
        // Streaming Lane 4: close PCM so Sherpa can emit Final (do not cancel collect).
        try { voipSession?.onPcmCaptured = null } catch (_: Exception) {}
        try { stream.pcmChannel?.close() } catch (_: Exception) {}
    }

    /** Hard stop for leaving voice mode: cancel stream/batch and discard. */
    fun forceStopHubVoice() {
        hubSttDiscarded = true
        hubSttRecording = false
        stream.stop()
        try { hubSttTranscribeJob?.cancel() } catch (_: Exception) {}
        hubSttTranscribeJob = null
        discardHubSttRecord()
        barge.stopBargeInMonitor(releaseRecord = true)
        releaseVoipSession()
        abandonTtsAudioFocus()
        setNominatingDuck(false)
        barge.lastBargeConfirmText = null
        VoiceCapture.event("voice_closed", mapOf("reason" to "force_stop"))
        VoiceCapture.endTurn(context, "force_stop")
    }

    /**
     * Leaving voice while Lane 4 is active: close PCM so Sherpa emits Final (history save),
     * then tear down. Does not discard — barge turns must land in chat.
     */
    fun softEndHubVoiceForHistory() {
        hubSttDiscarded = false
        endHubUtterance()
        barge.stopBargeInMonitor(releaseRecord = true)
        setNominatingDuck(false)
        val activeStream = stream.streamJob
        val batch = hubSttTranscribeJob
        scope.launch(Dispatchers.IO) {
            try {
                withTimeout(2500L) {
                    activeStream?.join()
                    batch?.join()
                }
            } catch (_: Exception) {
                try { activeStream?.cancel() } catch (_: Exception) {}
                try { batch?.cancel() } catch (_: Exception) {}
            } finally {
                withContext(Dispatchers.Main) {
                    // If Final never arrived, still persist barge-confirm text into chat.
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
                        onSpeechPartial?.invoke(flush)
                        onSpeechResult(flush)
                    }
                    releaseVoipSession()
                    abandonTtsAudioFocus()
                    VoiceCapture.event("voice_closed", mapOf("reason" to "soft_end"))
                    VoiceCapture.endTurn(context, "soft_end")
                }
            }
        }
    }

    fun pause() {
        cancelPending()
        if (isHubSttBusy) {
            // Keep Hub record/transcribe alive across onPause (shade, brief unfocus).
            return
        }
        isContinuousMode = false
        discardHubSttRecord()
        stopListeningInternal()
        destroyWarmedSpeechRecognizer()
        stopSpeaking()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
    }














    private fun startListeningAfterDelay() {
        cancelPending()
        if (!hubSttAvailable()) warmSpeechRecognizerIfNeeded()
        pendingRunnable = Runnable {
            if (isContinuousMode && !tts.isTtsPlaying) {
                startListening()
            }
        }
        mainHandler.postDelayed(pendingRunnable!!, POST_TTS_LISTEN_DELAY_MS)
    }









    /**
     * Test harness method: allows injecting simulated voice prompt without human speech.
     */

    /**
     * Step 2.6 harness: feed PCM into the live VoIP onPcmCaptured callback (Silero?stream)
     * without relying on the emulator microphone. Uses bundled speech_fixture.wav by default,
     * or an absolute path via [wavPath].
     */
    fun injectStreamingSpeechFixture(wavPath: String? = null) {
        scope.launch(Dispatchers.IO) {
            try {
                val bytes = if (!wavPath.isNullOrBlank()) {
                    java.io.File(wavPath).readBytes()
                } else {
                    context.assets.open("org/bindx/chat/vad/speech_fixture.wav").use { it.readBytes() }
                }
                val decoded = VoipAudioSession.decodeWavPcm16Mono(bytes)
                    ?: error("fixture is not PCM16 mono WAV")
                val (pcmBytes, rate) = decoded
                val pcm16 = if (rate == 16_000) {
                    shortsFromLe(pcmBytes)
                } else {
                    shortsFromLe(VoipAudioSession.resamplePcm16Mono(pcmBytes, rate))
                }
                val channel = stream.pcmChannel
                val cb = voipSession?.onPcmCaptured
                if (channel == null && cb == null) {
                    Log.e(TAG, "TEST_STREAM_FIXTURE_FAILED: streaming listen not active (no PCM channel)")
                    return@launch
                }
                // Keep hangover from closing mid-inject when feeding via VoIP callback.
                hubSttRecording = true
                Log.i(TAG, "TEST_STREAM_FIXTURE: injecting samples=${pcm16.size} directChannel=${channel != null}")
                val frame = 1600 // 100ms @ 16 kHz
                var offset = 0
                var frames = 0
                while (offset < pcm16.size) {
                    val n = minOf(frame, pcm16.size - offset)
                    val chunk = pcm16.copyOfRange(offset, offset + n)
                    val bytes = shortsToLeBytes(chunk)
                    if (channel != null) {
                        if (!channel.trySend(bytes).isSuccess) {
                            Log.w(TAG, "TEST_STREAM_FIXTURE: channel full/closed at frame=$frames")
                            break
                        }
                    } else {
                        cb!!.invoke(chunk, n)
                    }
                    frames++
                    offset += n
                    kotlinx.coroutines.delay(20L)
                }
                // Close channel so Sherpa finalizes after fixture.
                try { channel?.close() } catch (_: Exception) {}
                hubSttRecording = false
                Log.i(TAG, "TEST_STREAM_FIXTURE_DONE: frames=$frames samples=${pcm16.size}")
            } catch (e: Exception) {
                Log.e(TAG, "TEST_STREAM_FIXTURE_FAILED: ${e.message}", e)
            }
        }
    }

    private fun shortsFromLe(pcm: ByteArray): ShortArray {
        val n = pcm.size / 2
        val out = ShortArray(n)
        val buf = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) out[i] = buf.short
        return out
    }

    fun simulateVoiceTurn(text: String) {
        Log.i(TAG, "Simulating voice prompt turn: \"$text\"")
        stopSpeaking()
        isContinuousMode = false
        stopListening()
        submitPlatformSttAudit(text, 0L, null)
        onSpeechPartial?.invoke(text)
        onSpeechResult(text)
        Log.i(TAG, "TEST_PLATFORM_STT_SUCCESS: session=$auditSessionId transcript='${text.take(80)}'")
    }

    /**
     * Sprint 1 harness: Chat â†’ Hub TTS fixture WAV â†’ Hub `prompt(STT)`.
     * Does not use platform SpeechRecognizer. Logs TEST_CHAT_STT_SUCCESS / FAILED.
     */
    fun testHubSttFromText(text: String, preferredVoice: String? = null) {
        val phrase = text.ifBlank { "Hello from BindX." }
        Log.i(TAG, "TEST_HUB_STT fixture phrase='$phrase'")
        stopSpeaking()
        isContinuousMode = false
        scope.launch(Dispatchers.IO) {
            val client = hubClientProvider?.invoke()
            if (client == null) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: BindXClient not bound")
                return@launch
            }
            if (!client.hasCapability(Modality.STT)) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: Hub has no STT capability")
                return@launch
            }
            val audioBuffer = StringBuilder()
            try {
                client.prompt(
                    phrase,
                    modality = Modality.TTS,
                    preferredModelId = preferredVoice ?: tts.lastPreferredVoice,
                    sessionId = auditSessionId
                ).collect { token -> audioBuffer.append(token) }
            } catch (e: Exception) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: TTS fixture ${e.message}")
                return@launch
            }
            val payload = audioBuffer.toString()
            if (!payload.startsWith("data:audio")) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: TTS did not return a WAV payload (${payload.length} chars)")
                return@launch
            }
            Log.i(TAG, "TEST_CHAT_STT: fixture WAV ready chars=${payload.length}; sending Hub prompt(STT)")
            transcribeHubStt(payload, fromTest = true)
        }
    }







    private fun startHubSttListening() {
        discardHubSttRecord()
        stopListeningInternal()
        val preroll = barge.lastBargeInPreroll ?: barge.bargeInRing.snapshot()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
        barge.releaseBargeInRecord()
        beginSttCapture()
        if (preroll.isNotEmpty()) {
            appendSttPcm(shortsToLeBytes(preroll))
            Log.i(TAG, "Hub STT prepended preroll ${preroll.size} samples")
        }
        hubSttDiscarded = false
        hubSttRecording = true
        speechStartTime = System.currentTimeMillis()
        hubSttJob = scope.launch(Dispatchers.IO) {
            try {
                val heard = recordHubUtterance()
                if (hubSttDiscarded || !isActive) return@launch
                val wav = finalizeSttCaptureWav()
                hubSttRecording = false
                if (wav == null || wav.size <= 44) {
                    Log.w(TAG, "Hub STT captured empty WAV (heard=$heard)")
                    withContext(Dispatchers.Main) {
                        onError?.invoke("No speech recognized.")
                    }
                    return@launch
                }
                val payload = "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
                withContext(Dispatchers.Main) { onTranscribing?.invoke() }
                hubSttTranscribeJob = scope.launch(Dispatchers.IO) {
                    transcribeHubStt(payload, fromTest = false, partialOnly = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hubSttRecording = false
                Log.e(TAG, "Hub STT listen failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    onError?.invoke(e.message ?: "Hub speech recognition failed.")
                }
            }
        }
    }

    /** Stop the recorder only. Never cancel an in-flight final Whisper job. */
    private fun discardHubSttRecord() {
        hubSttDiscarded = true
        hubSttRecording = false
        stream.stop()
        hubSttJob?.cancel()
        hubSttJob = null
        if (hubSttTranscribeJob?.isActive != true) {
            synchronized(sttPcmLock) { sttPcmChunks.clear() }
        }
    }

    private fun recordHubUtterance(): Boolean {
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(BARGE_IN_SAMPLE_RATE, channelConfig, encoding)
        if (minBuf <= 0) {
            Log.w(TAG, "Hub STT AudioRecord minBuf invalid: $minBuf")
            return false
        }
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                BARGE_IN_SAMPLE_RATE,
                channelConfig,
                encoding,
                minBuf * 2
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Hub STT AudioRecord permission denied: ${e.message}")
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Hub STT AudioRecord create failed: ${e.message}")
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "Hub STT AudioRecord not initialized")
            try { record.release() } catch (_: Exception) {}
            return false
        }
        val buf = ShortArray((minBuf / 2).coerceAtLeast(320))
        var heardSpeech = synchronized(sttPcmLock) { sttPcmChunks.isNotEmpty() }
        var signaledSpeech = heardSpeech
        var silenceMs = 0
        val started = System.currentTimeMillis()
        try {
            record.startRecording()
            Log.i(TAG, "Hub STT AudioRecord listening")
            while (hubSttRecording && !Thread.currentThread().isInterrupted) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) continue
                appendSttPcm(shortsToLeBytes(buf.copyOf(n)))
                val rms = pcmRms(buf, n)
                val rmsUi = ((rms / 2000.0).toFloat() * 8f).coerceIn(0f, 10f) - 2f
                mainHandler.post { onRmsChanged?.invoke(rmsUi) }
                val frameMs = n * 1000 / BARGE_IN_SAMPLE_RATE
                val elapsed = System.currentTimeMillis() - started
                if (rms >= HUB_STT_SPEECH_RMS) {
                    heardSpeech = true
                    silenceMs = 0
                    if (!signaledSpeech) {
                        signaledSpeech = true
                        mainHandler.post { onSpeechPartial?.invoke("â€¦") }
                    }
                } else if (heardSpeech) {
                    silenceMs += frameMs
                    if (silenceMs >= HUB_STT_SILENCE_END_MS) {
                        Log.i(TAG, "Hub STT silence endpoint after ${elapsed}ms")
                        break
                    }
                } else if (elapsed >= HUB_STT_NO_SPEECH_MS) {
                    Log.i(TAG, "Hub STT no-speech timeout ${elapsed}ms")
                    break
                }
                if (elapsed >= HUB_STT_MAX_MS) {
                    Log.i(TAG, "Hub STT max utterance ${elapsed}ms")
                    break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Hub STT record loop: ${e.message}")
        } finally {
            try { record.stop() } catch (_: Exception) {}
            try { record.release() } catch (_: Exception) {}
        }
        return heardSpeech
    }

    private suspend fun transcribeHubStt(dataUri: String, fromTest: Boolean, partialOnly: Boolean = false) {
        val client = hubClientProvider?.invoke()
        if (client == null) {
            if (partialOnly) return
            val msg = "BindXClient not bound"
            Log.e(TAG, "TEST_CHAT_STT_FAILED: $msg")
            withContext(Dispatchers.Main) { onError?.invoke(msg) }
            return
        }
        val session = auditSessionId
        val t0 = System.currentTimeMillis()
        val buf = StringBuilder()
        try {
            client.prompt(
                dataUri,
                modality = Modality.STT,
                sessionId = session
            ).collect { token -> buf.append(token) }
        } catch (e: CancellationException) {
            if (partialOnly) return
            throw e
        } catch (e: Exception) {
            if (partialOnly) return
            val msg = e.message ?: "Hub STT failed"
            if (msg.contains("cancelled", ignoreCase = true)) {
                Log.w(TAG, "Hub STT collect cancelled: $msg")
                return
            }
            Log.e(TAG, if (fromTest) "TEST_CHAT_STT_FAILED: $msg" else "Hub STT failed: $msg")
            withContext(Dispatchers.Main) { onError?.invoke(msg) }
            return
        }
        val transcript = buf.toString().trim()
        val dur = System.currentTimeMillis() - t0
        if (transcript.isBlank()) {
            if (partialOnly) return
            val msg = "empty transcript after ${dur}ms"
            Log.e(TAG, "TEST_CHAT_STT_FAILED: $msg")
            withContext(Dispatchers.Main) { onError?.invoke("No speech recognized.") }
            return
        }
        if (partialOnly) {
            Log.i(TAG, "Hub STT partial (${dur}ms): '$transcript'")
            withContext(Dispatchers.Main) { onSpeechPartial?.invoke(transcript) }
            return
        }
        Log.i(
            TAG,
            "TEST_CHAT_STT_SUCCESS: session=$session dur=${dur}ms transcript='$transcript'"
        )
        withContext(Dispatchers.Main) {
            onSpeechPartial?.invoke(transcript)
            onSpeechResult(transcript)
        }
    }

    private fun beginSttCapture() {
        synchronized(sttPcmLock) { sttPcmChunks.clear() }
        lastResultAudioUri = null
    }

    private fun appendSttPcm(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(sttPcmLock) {
            val used = sttPcmChunks.sumOf { it.size }
            if (used >= MAX_STT_PCM_BYTES) return
            val room = MAX_STT_PCM_BYTES - used
            sttPcmChunks.add(if (bytes.size > room) bytes.copyOf(room) else bytes)
        }
    }

    private fun readRecognizerAudioUri(results: Bundle?): android.net.Uri? {
        if (results == null) return null
        val keys = listOf(
            PLATFORM_STT_AUDIO_RESULT,
            "android.speech.extra.AUDIO_URI",
            "audio_uri",
            "android.speech.extras.AUDIO_RESULT"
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

    private fun finalizeSttCaptureWav(): ByteArray? {
        // Prefer recognizer-provided audio URI; else onBufferReceived PCM + barge-in preroll.
        val uriBytes = lastResultAudioUri?.let { readUriBytes(it) }
        lastResultAudioUri = null
        if (uriBytes != null && uriBytes.size > 16) {
            return if (isRiffWav(uriBytes)) uriBytes else wrapPcm16MonoWav(uriBytes)
        }
        val captured: ByteArray
        synchronized(sttPcmLock) {
            val total = sttPcmChunks.sumOf { it.size }
            val out = ByteArray(total)
            var off = 0
            for (c in sttPcmChunks) {
                System.arraycopy(c, 0, out, off, c.size)
                off += c.size
            }
            sttPcmChunks.clear()
            captured = out
        }
        val preroll = barge.lastBargeInPreroll
        val prerollBytes = if (preroll != null && preroll.isNotEmpty()) {
            shortsToLeBytes(preroll)
        } else {
            ByteArray(0)
        }
        val pcm = when {
            captured.isNotEmpty() && prerollBytes.isNotEmpty() -> prerollBytes + captured
            captured.isNotEmpty() -> captured
            prerollBytes.isNotEmpty() -> prerollBytes
            else -> ByteArray(0)
        }
        if (pcm.size < 320) return null
        val clipped = if (pcm.size > MAX_STT_PCM_BYTES) pcm.copyOf(MAX_STT_PCM_BYTES) else pcm
        return wrapPcm16MonoWav(clipped)
    }

    private fun readUriBytes(uri: android.net.Uri): ByteArray? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            Log.d(TAG, "STT audio URI read failed: ${e.message}")
            null
        }
    }

    /**
     * Platform SpeechRecognizer never hits Hub STT. Push an STT-shaped audit row
     * (transcript + optional WAV) so Inspector can show user voice for new turns.
     */
    private fun submitPlatformSttAudit(transcript: String, durationMs: Long, wavBytes: ByteArray?) {
        if (transcript.isBlank() && (wavBytes == null || wavBytes.size < 44)) return
        val client = hubClientProvider?.invoke()
        if (client == null) {
            Log.w(TAG, "Platform STT audit skipped â€” BindXClient not bound")
            return
        }
        val session = auditSessionId
        val spokenAt = if (speechStartTime > 0L) speechStartTime else System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            try {
                val prompt = if (wavBytes != null && wavBytes.size > 44) {
                    "data:audio/wav;base64," + Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                } else {
                    ""
                }
                val tokens = (transcript.length / 4).coerceAtLeast(if (transcript.isBlank()) 0 else 1)
                client.recordSpokeAudit(
                    prompt = prompt,
                    responseText = transcript,
                    modality = Modality.STT,
                    sessionId = session,
                    routeUsed = "Platform SpeechRecognizer",
                    durationMs = durationMs,
                    promptTokens = 0,
                    completionTokens = tokens,
                    timestampMs = spokenAt
                )
                Log.i(
                    TAG,
                    "Submitted platform STT audit session=$session wav=${wavBytes?.size ?: 0}B transcript='${transcript.take(40)}'"
                )
            } catch (e: Exception) {
                Log.w(TAG, "submitPlatformSttAudit failed: ${e.message}")
            }
        }
    }

    fun release() {
        releaseVoipSession()

        hubSttTranscribeJob?.cancel()
        discardHubSttRecord()
        pause()
        destroyWarmedSpeechRecognizer()
        barge.releaseBargeInRecord()
        tts.release()
    }
}
