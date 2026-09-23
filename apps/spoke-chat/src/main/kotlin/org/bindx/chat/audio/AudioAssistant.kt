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
    var onPlaybackStateChanged: ((TtsPlaybackState) -> Unit)? = null
    /** Fired after barge-in cancels TTS and schedules STT (tap or VAD). */
    var onBargeInListening: (() -> Unit)? = null
    /** Final utterance handed to Hub Whisper Ã¢â‚¬â€ overlay should show transcribing. */
    var onTranscribing: (() -> Unit)? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    /** Live-voice VoIP AEC session (SPOKE-04.1/04.2); null when idle / platform STT owns mic. */
    private var voipSession: VoipAudioSession? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var ttsJob: Job? = null
    /** Bumps on every speak()/stopSpeaking() so stale jobs never play audio. */
    private var ttsGeneration: Long = 0L
    /** Inbox of sanitized sentence chunks for the current utterance (prefetch producer). */
    private var chunkInbox: Channel<String>? = null
    /** Chunks that arrived before beginUtterance opened the inbox (or after close). */
    private val pendingSpeakChunks = ArrayDeque<String>()
    private var isTtsInitialized = false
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

    private var isTtsPlaying = false
    private var isTtsPaused = false
    private var lastSpeakText: String? = null
    private var lastPreferredVoice: String? = null
    private var lastOnDone: (() -> Unit)? = null
    private var lastWavFile: File? = null
    var playbackState: TtsPlaybackState = TtsPlaybackState.IDLE
        private set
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
            get() = this@AudioAssistant.isTtsPlaying
        override val ttsOrLoading: Boolean
            get() = isTtsPlaying ||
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
    private var hubStreamJob: Job? = null
    private var hubStreamPcmChannel: Channel<ByteArray>? = null
    private var hubSttTranscribeJob: Job? = null
    @Volatile private var hubSttRecording = false
    @Volatile private var hubSttDiscarded = false
    @Volatile private var hubUtteranceDelivered = false
    @Volatile private var lastStreamingPartial: String? = null
    val isHubSttRecording: Boolean get() = hubSttRecording
    val isHubSttBusy: Boolean get() =
        hubSttRecording || hubSttTranscribeJob?.isActive == true || hubStreamJob?.isActive == true

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "Audio focus lost ($change); stopping TTS for mic handoff")
                // Do not auto-arm STT here â€” caller (barge-in / tap) owns that transition.
                stopSpeaking()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try { mediaPlayer?.setVolume(0.2f, 0.2f) } catch (_: Exception) {}
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try { mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
            }
        }
    }

    init {
        initTts()
    }

    companion object {
        private const val BARGE_IN_DUCK_VOLUME = 0.32f
        /**
         * Platform SpeechRecognizer cannot ingest prepended PCM, so we cannot truly
         * "replay" pre-roll. Keep handoff near zero so STT opens while the user is
         * still mid-onset (paired with earlier VAD + ring buffer for future hub STT).
         */
        private const val BARGE_IN_ARM_STT_DELAY_MS = 80L // brief settle; leading words recovered via speech-gated preroll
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
        private const val HUB_STT_TRAILING_PAD_MS = 400
        /** Raw lookback prepended on first Silero forward so onset words are not dropped. */
        private const val HUB_STT_ONSET_LOOKBACK_MS = 600
        /** Energy silence can end utterance even if Silero stays open on noise. */
        private const val HUB_STT_ENERGY_END_MS = 3200
        private const val HUB_STT_NO_SPEECH_MS = 8_000
        private const val HUB_STT_MAX_MS = 12_000
        private const val HUB_STT_SPEECH_RMS = 700.0
        private const val PLATFORM_STT_GET_AUDIO = "android.speech.extra.GET_AUDIO"
        private const val PLATFORM_STT_GET_AUDIO_FORMAT = "android.speech.extra.GET_AUDIO_FORMAT"
        private const val PLATFORM_STT_AUDIO_RESULT = "android.speech.extra.AUDIO"
    }


    private fun cancelPending() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
    }

    private fun notifyPlayback(state: TtsPlaybackState) {
        playbackState = state
        when (state) {
            TtsPlaybackState.PLAYING -> VoiceCapture.event("tts_play_start")
            TtsPlaybackState.IDLE, TtsPlaybackState.PAUSED -> VoiceCapture.event(
                "tts_play_end",
                mapOf("state" to state.name)
            )
            else -> Unit
        }
        val cb = onPlaybackStateChanged
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb?.invoke(state)
        } else {
            mainHandler.post { cb?.invoke(state) }
        }
    }

    private fun finishPlayback(onDone: (() -> Unit)?) {
        barge.stopBargeInMonitor()
        isTtsPlaying = false
        isTtsPaused = false
        abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.IDLE)
        onDone?.invoke()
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
        try { mediaPlayer?.setVolume(g, g) } catch (_: Exception) {}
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
        try { mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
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
        synchronized(this) { stopSpeakingLocked(bumpGeneration = true, clearCache = true) }
        abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.IDLE)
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
            if (isContinuousMode && !isTtsPlaying) {
                startListening()
            }
        }
        if (BARGE_IN_ARM_STT_DELAY_MS <= 0L) {
            mainHandler.post(pendingRunnable!!)
        } else {
            mainHandler.postDelayed(pendingRunnable!!, BARGE_IN_ARM_STT_DELAY_MS)
        }
    }

    private fun initTts() {
        val t0 = System.currentTimeMillis()
        try {
            textToSpeech = TextToSpeech(context, { status ->
                if (status == TextToSpeech.SUCCESS) {
                    textToSpeech?.language = Locale.US
                    isTtsInitialized = true
                    val dt = System.currentTimeMillis() - t0
                    Log.i(TAG, "Local TextToSpeech initialized in ${dt}ms")
                } else {
                    Log.w(TAG, "Local TextToSpeech initialization failed: $status")
                }
            }, "com.google.android.tts")
        } catch (e: Exception) {
            Log.w(TAG, "Failed binding Google TTS explicitly, falling back to default: ${e.message}")
            textToSpeech = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    textToSpeech?.language = Locale.US
                    isTtsInitialized = true
                }
            }
        }
    }

    fun startListening() {
        cancelPending()
        if (hubSttTranscribeJob?.isActive == true) {
            Log.i(TAG, "Hub STT transcribe in flight; not reopening mic")
            return
        }
        if (hubStreamJob?.isActive == true && hubSttRecording) {
            Log.i(TAG, "Streaming Hub STT already listening; skip re-open")
            return
        }
        when (preferHubSttMode()) {
            HubSttMode.STREAMING -> {
                Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: mode=MODE_IN_COMMUNICATION usesHubStt=true sttMode=streaming")
                startHubStreamingSttListening()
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
                            if (isTtsPlaying) {
                                mainHandler.postDelayed({
                                    if (isContinuousMode && isTtsPlaying && speechRecognizer == null) {
                                        startListening()
                                    }
                                }, 200L)
                            } else {
                                mainHandler.postDelayed({
                                    if (isContinuousMode && !isTtsPlaying && speechRecognizer == null) {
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
                            if (isTtsPlaying || textToSpeech?.isSpeaking == true) {
                                Log.i(TAG, "Barge-in words detected: \"$text\"! Interrupting TTS.")
                                barge.stopBargeInMonitor()
                                synchronized(this@AudioAssistant) {
                                    stopSpeakingLocked(bumpGeneration = true, clearCache = true)
                                }
                                abandonTtsAudioFocus()
                                notifyPlayback(TtsPlaybackState.IDLE)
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
        stopHubStreamingStt()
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
        try { hubStreamPcmChannel?.close() } catch (_: Exception) {}
    }

    /** Hard stop for leaving voice mode: cancel stream/batch and discard. */
    fun forceStopHubVoice() {
        hubSttDiscarded = true
        hubSttRecording = false
        stopHubStreamingStt()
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
        val stream = hubStreamJob
        val batch = hubSttTranscribeJob
        scope.launch(Dispatchers.IO) {
            try {
                withTimeout(2500L) {
                    stream?.join()
                    batch?.join()
                }
            } catch (_: Exception) {
                try { stream?.cancel() } catch (_: Exception) {}
                try { batch?.cancel() } catch (_: Exception) {}
            } finally {
                withContext(Dispatchers.Main) {
                    // If Final never arrived, still persist barge-confirm text into chat.
                    val seed = barge.lastBargeConfirmText?.trim().orEmpty()
                    val partial = lastStreamingPartial?.trim().orEmpty()
                    val flush = when {
                        partial.isEmpty() -> seed
                        seed.isEmpty() -> partial
                        partial.length >= seed.length -> partial
                        else -> seed
                    }
                    if (!hubUtteranceDelivered && flush.isNotEmpty()) {
                        Log.i(TAG, "softEndHubVoice: flushing into chat '$flush' (partial='${partial.take(40)}' seed='${seed.take(40)}')")
                        barge.lastBargeConfirmText = null
                        lastStreamingPartial = null
                        hubUtteranceDelivered = true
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

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        // Synth text Ã¢â€°Â  display text: strip markdown/symbols before Piper/platform TTS.
        val cleanText = SpeechTextSanitizer.sanitizeForSpeech(text)

        if (cleanText.isEmpty()) {
            onDone?.invoke()
            return
        }

        val chunks = SpeechTextSanitizer.splitSentences(cleanText).ifEmpty { listOf(cleanText) }
        beginUtterance(preferredVoice, onDone, seedText = cleanText)
        val inbox = chunkInbox
        if (inbox == null) {
            // Platform TTS path already started in beginUtterance
            return
        }
        // Do not replace ttsJob Ã¢â‚¬â€ beginUtterance already launched the consumer.
        scope.launch {
            try {
                for (chunk in chunks) {
                    ensureActive()
                    inbox.send(chunk)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed queueing TTS chunks: ${e.message}")
            } finally {
                inbox.close()
            }
        }
    }

    /**
     * Start a streaming utterance (OVERLAP). Subsequent [enqueueSpeakChunk] calls feed the
     * prefetch queue; [finishSpeakQueue] closes it so [onDone] runs after the last WAV.
     */
    fun beginStreamingSpeak(preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        beginUtterance(preferredVoice, onDone, seedText = null)
    }

    fun enqueueSpeakChunk(text: String) {
        val clean = SpeechTextSanitizer.sanitizeForSpeech(text)
        if (clean.isEmpty()) return
        lastSpeakText = listOfNotNull(lastSpeakText?.takeIf { it.isNotBlank() }, clean).joinToString(" ")
        val inbox = chunkInbox
        if (inbox != null) {
            val sent = inbox.trySend(clean)
            if (sent.isSuccess) {
                Log.i(TAG, "TTS enqueue chunk '${clean.take(40)}'")
                return
            }
            // Inbox closed mid-utterance (finishSpeakQueue raced) â€” keep text for platform fallback.
            Log.w(TAG, "enqueueSpeakChunk inbox closed; buffering '${clean.take(40)}'")
            synchronized(pendingSpeakChunks) { pendingSpeakChunks.addLast(clean) }
            return
        }
        // No active utterance yet: buffer. VoiceCoordinator.beginStreamingSpeak / finishSpeakQueue
        // will open the inbox and flush, or fall back to platform TTS.
        Log.w(TAG, "enqueueSpeakChunk no inbox yet; buffering '${clean.take(40)}'")
        synchronized(pendingSpeakChunks) { pendingSpeakChunks.addLast(clean) }
    }

    fun finishSpeakQueue() {
        flushPendingSpeakChunks()
        val inbox = chunkInbox
        if (inbox != null) {
            inbox.close()
            return
        }
        val pending = synchronized(pendingSpeakChunks) {
            val joined = pendingSpeakChunks.joinToString(" ")
            pendingSpeakChunks.clear()
            joined
        }
        val text = listOfNotNull(lastSpeakText?.takeIf { it.isNotBlank() }, pending.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { null }
        if (!text.isNullOrBlank() && !isTtsPlaying) {
            speakWithPlatformTts(text, lastOnDone)
        } else if (text.isNullOrBlank()) {
            finishPlayback(lastOnDone)
        }
    }

    private fun flushPendingSpeakChunks() {
        val inbox = chunkInbox ?: return
        val batch = synchronized(pendingSpeakChunks) {
            val copy = pendingSpeakChunks.toList()
            pendingSpeakChunks.clear()
            copy
        }
        for (chunk in batch) {
            val sent = inbox.trySend(chunk)
            if (sent.isFailure) {
                synchronized(pendingSpeakChunks) { pendingSpeakChunks.addLast(chunk) }
                break
            }
        }
    }

    private fun beginUtterance(preferredVoice: String?, onDone: (() -> Unit)?, seedText: String?) {
        lastSpeakText = seedText
        lastPreferredVoice = preferredVoice
        lastOnDone = onDone
        isTtsPaused = false

        // Single-flight: drop barge-in monitor + prior player focus before a new utterance.
        barge.stopBargeInMonitor()
        val myGeneration = synchronized(this) {
            stopSpeakingLocked(bumpGeneration = false, clearCache = true)
            ++ttsGeneration
        }
        abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.LOADING)

        val client = hubClientProvider?.invoke()
        val hasOnDeviceTts = try {
            client?.hasCapability(Modality.TTS) == true
        } catch (e: Exception) {
            Log.e(TAG, "hasCapability(TTS) check threw: ${e.message}", e)
            false
        }
        Log.i(TAG, "utterance start: client=$client, hasOnDeviceTts=$hasOnDeviceTts, voice=$preferredVoice, gen=$myGeneration")

        if (!hasOnDeviceTts) {
            chunkInbox = null
            val text = seedText
            if (!text.isNullOrBlank()) {
                speakWithPlatformTts(text, onDone)
            } else {
                // Streaming without Piper: finishSpeakQueue will play lastSpeakText.
                Log.i(TAG, "No on-device TTS; will use platform engine when queue finishes")
            }
            return
        }

        val inbox = Channel<String>(Channel.UNLIMITED)
        chunkInbox = inbox
        flushPendingSpeakChunks()
        ttsJob = scope.launch {
            try {
                consumeChunksAndPlay(inbox, client, preferredVoice, onDone, myGeneration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (myGeneration != ttsGeneration) return@launch
                Log.w(TAG, "BindX TTS stream failed: ${e.message}; degrading to platform TTS")
                val fallback = lastSpeakText
                if (!fallback.isNullOrBlank()) speakWithPlatformTts(fallback, onDone)
                else finishPlayback(onDone)
            }
        }
    }

    /**
     * Producer synths the next sentence while the consumer plays the current WAV
     * (serial OrtSession.run on the hub; prefetch hides MediaPlayer prepare).
     */
    private suspend fun consumeChunksAndPlay(
        chunks: ReceiveChannel<String>,
        client: BindXClient?,
        preferredVoice: String?,
        onDone: (() -> Unit)?,
        myGeneration: Long
    ) {
        val wavQueue = Channel<String>(Channel.UNLIMITED)
        val producer = scope.launch {
            var index = 0
            try {
                for (chunk in chunks) {
                    ensureActive()
                    if (myGeneration != ttsGeneration) return@launch
                    index++
                    Log.i(TAG, "TTS chunk $index synth: '${chunk.take(40)}...'")
                    val payload = try {
                        synthNeuralChunk(client, chunk, preferredVoice, myGeneration)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Binder/onError used to escape as an uncaught Main coroutine crash.
                        Log.w(TAG, "TTS chunk $index synth failed: ${e.message}; degrading to platform TTS")
                        val rest = StringBuilder(chunk)
                        while (true) {
                            val next = chunks.tryReceive().getOrNull() ?: break
                            rest.append(' ').append(next)
                        }
                        wavQueue.close()
                        if (myGeneration == ttsGeneration) {
                            speakWithPlatformTts(rest.toString(), onDone)
                        }
                        return@launch
                    }
                    if (myGeneration != ttsGeneration) return@launch
                    if (payload != null) {
                        wavQueue.send(payload)
                    } else {
                        Log.w(TAG, "No audio payload for chunk $index; degrading remainder to platform TTS")
                        val rest = StringBuilder(chunk)
                        while (true) {
                            val next = chunks.tryReceive().getOrNull() ?: break
                            rest.append(' ').append(next)
                        }
                        wavQueue.close()
                        if (myGeneration == ttsGeneration) {
                            speakWithPlatformTts(rest.toString(), onDone)
                        }
                        return@launch
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "TTS producer failed: ${e.message}")
            } finally {
                wavQueue.close()
            }
        }
        var played = 0
        try {
            for (payload in wavQueue) {
                currentCoroutineContext().ensureActive()
                if (myGeneration != ttsGeneration) return
                played++
                Log.i(TAG, "TTS play chunk $played (prefetch may already be synthing next)")
                playWavDataUri(payload, null, myGeneration, awaitCompletion = true)
            }
        } finally {
            producer.cancel()
        }
        if (myGeneration == ttsGeneration) {
            finishPlayback(onDone)
            if (isContinuousMode) startListeningAfterDelay()
        }
    }

    private suspend fun synthNeuralChunk(
        client: BindXClient?,
        chunk: String,
        preferredVoice: String?,
        myGeneration: Long
    ): String? {
        val audioBuffer = StringBuilder()
        client?.prompt(chunk, modality = Modality.TTS, preferredModelId = preferredVoice, sessionId = auditSessionId)?.collect { token ->
            currentCoroutineContext().ensureActive()
            if (myGeneration != ttsGeneration) return@collect
            audioBuffer.append(token)
        }
        val fullPayload = audioBuffer.toString()
        return if (fullPayload.startsWith("data:audio")) fullPayload else null
    }

    private suspend fun playWavDataUri(
        dataUri: String,
        onDone: (() -> Unit)?,
        generation: Long = ttsGeneration,
        awaitCompletion: Boolean = false
    ) {
        if (generation != ttsGeneration) {
            Log.i(TAG, "Skip playWav for stale gen=$generation current=$ttsGeneration")
            return
        }
        try {
            val base64Data = dataUri.substringAfter("base64,")
            val audioBytes = Base64.decode(base64Data, Base64.DEFAULT)
            if (audioBytes.size < 44) {
                throw IllegalStateException("TTS WAV too small (${audioBytes.size} bytes); refusing to play (possible OOM/corrupt synth)")
            }
            val tempFile = File.createTempFile("tts_neural_", ".wav", context.cacheDir)
            tempFile.writeBytes(audioBytes)

            if (generation != ttsGeneration) {
                tempFile.delete()
                return
            }

            lastWavFile?.takeIf { it != tempFile }?.delete()
            lastWavFile = tempFile
            Log.i(TAG, "Playing on-device neural WAV audio (${audioBytes.size} bytes)")
            Log.i(
                TAG,
                "TEST_CHAT_TTS_SUCCESS: session=$auditSessionId bytes=${audioBytes.size}"
            )
            if (awaitCompletion) {
                playWavAndAwait(tempFile, onDone, generation)
            } else {
                startMediaPlayer(tempFile, onDone, generation)
            }
        } catch (e: Exception) {
            Log.e(TAG, "MediaPlayer failed: ${e.message}")
            finishPlayback(onDone)
        }
    }


    /**
     * Play a WAV file through the VoIP [AudioTrack] (SPOKE-04.1). Returns false to fall back to MediaPlayer.
     */
    private suspend fun playWavViaVoipTrack(file: File, generation: Long): Boolean {
        if (generation != ttsGeneration) return true
        // Transcript speaker-icon replay must stay on MediaPlayer (SPOKE-04 replay isolation).
        if (!isContinuousMode) return false
        val bytes = try { file.readBytes() } catch (e: Exception) {
            Log.w(TAG, "read WAV failed: ${e.message}")
            return false
        }
        val decoded = VoipAudioSession.decodeWavPcm16Mono(bytes) ?: return false
        val (rawPcm, rate) = decoded
        val pcm = if (rate == VoipAudioSession.SAMPLE_RATE) {
            rawPcm
        } else {
            Log.i(TAG, "Resampling TTS WAV $rate Hz -> ${VoipAudioSession.SAMPLE_RATE} Hz for VoIP AudioTrack")
            VoipAudioSession.resamplePcm16Mono(rawPcm, rate)
        }
        val session = try {
            ensureVoipSession()
        } catch (e: Exception) {
            Log.w(TAG, "ensureVoipSession threw: ${e.message}")
            null
        } ?: return false
        return withContext(Dispatchers.IO) {
            try {
                requestTtsAudioFocus()
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                onTtsPlaybackStarted()
                Log.i(TAG, "Playing neural TTS via VoIP AudioTrack (${pcm.size} bytes PCM)")
                val written = session.writePcm16(pcm)
                if (written <= 0) {
                    Log.w(TAG, "AudioTrack write failed ($written)")
                    return@withContext false
                }
                // Brief settle so the last buffer drains
                kotlinx.coroutines.delay(40)
                true
            } catch (e: Exception) {
                Log.w(TAG, "VoIP AudioTrack play failed: ${e.message}")
                false
            }
        }
    }

    private suspend fun playWavAndAwait(file: File, onDone: (() -> Unit)?, generation: Long) {
        if (generation != ttsGeneration) return
        if (playWavViaVoipTrack(file, generation)) {
            // Mid-utterance chunks: keep isTtsPlaying; final onDone tears down.
            if (onDone != null) {
                isTtsPlaying = false
                isTtsPaused = false
                abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                onDone.invoke()
                if (isContinuousMode) startListeningAfterDelay()
            }
            return
        }
        suspendCancellableCoroutine { cont ->
            try {
                mediaPlayer?.release()
            } catch (_: Exception) {}
            val player = MediaPlayer()
            mediaPlayer = player
            applyPlaybackAudioAttributes(player)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                // Keep isTtsPlaying across mid-utterance sentence chunks so VAD stays armed.
                // Final onDone tears down focus / monitor.
                if (onDone != null) {
                    isTtsPlaying = false
                    isTtsPaused = false
                    barge.stopBargeInMonitor()
                    abandonTtsAudioFocus()
                    notifyPlayback(TtsPlaybackState.IDLE)
                    onDone.invoke()
                    if (isContinuousMode) startListeningAfterDelay()
                }
                if (cont.isActive) cont.resume(Unit) { _ -> }
            }
            player.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                finishPlayback(onDone)
                if (cont.isActive) cont.resume(Unit) { _ -> }
                true
            }
            cont.invokeOnCancellation {
                try {
                    player.stop()
                    player.reset()
                    player.release()
                } catch (_: Exception) {}
                if (mediaPlayer === player) mediaPlayer = null
            }
            try {
                requestTtsAudioFocus()
                player.prepare()
                applyBargeInDuck(player)
                player.start()
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                onTtsPlaybackStarted()
            } catch (e: Exception) {
                finishPlayback(onDone)
                if (cont.isActive) cont.resumeWith(Result.failure(e))
            }
        }
    }

    private fun startMediaPlayer(file: File, onDone: (() -> Unit)?, generation: Long) {
        if (generation != ttsGeneration) return
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        requestTtsAudioFocus()
        mediaPlayer = MediaPlayer().apply {
            applyPlaybackAudioAttributes(this)
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                barge.stopBargeInMonitor()
                isTtsPlaying = false
                isTtsPaused = false
                abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                onDone?.invoke()
                if (isContinuousMode) {
                    startListeningAfterDelay()
                }
            }
            setOnErrorListener { _, _, _ ->
                finishPlayback(onDone)
                true
            }
            prepare()
            applyBargeInDuck(this)
            start()
        }
        isTtsPlaying = true
        isTtsPaused = false
        notifyPlayback(TtsPlaybackState.PLAYING)
        onTtsPlaybackStarted()
    }

    private fun startListeningAfterDelay() {
        cancelPending()
        if (!hubSttAvailable()) warmSpeechRecognizerIfNeeded()
        pendingRunnable = Runnable {
            if (isContinuousMode && !isTtsPlaying) {
                startListening()
            }
        }
        mainHandler.postDelayed(pendingRunnable!!, POST_TTS_LISTEN_DELAY_MS)
    }

    private fun speakWithPlatformTts(cleanText: String, onDone: (() -> Unit)?) {
        if (!isTtsInitialized || textToSpeech == null) {
            onError?.invoke("Text-to-speech engine is not ready.")
            finishPlayback(onDone)
            return
        }

        val utteranceId = "utterance_${System.currentTimeMillis()}"
        val t0 = System.currentTimeMillis()
        isTtsPlaying = true
        isTtsPaused = false
        notifyPlayback(TtsPlaybackState.PLAYING)

        textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                onTtsPlaybackStarted()
                val latency = System.currentTimeMillis() - t0
                Log.i(TAG, "Platform TextToSpeech playback started (audio generation latency: ${latency}ms)")
            }

            override fun onDone(id: String?) {
                barge.stopBargeInMonitor()
                isTtsPlaying = false
                isTtsPaused = false
                abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                Log.i(TAG, "Platform TextToSpeech playback completed.")
                onDone?.invoke()
                if (isContinuousMode) {
                    startListeningAfterDelay()
                }
            }

            override fun onError(id: String?) {
                Log.w(TAG, "Platform TextToSpeech playback encountered an error.")
                finishPlayback(onDone)
            }
        })

        requestTtsAudioFocus()
        textToSpeech?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun stopSpeaking() {
        barge.stopBargeInMonitor()
        synchronized(this) { stopSpeakingLocked() }
        abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.IDLE)
    }

    fun pauseSpeaking() {
        barge.stopBargeInMonitor()
        synchronized(this) {
            val player = mediaPlayer
            if (player != null) {
                try {
                    if (player.isPlaying) player.pause()
                } catch (_: Exception) {}
                isTtsPlaying = false
                isTtsPaused = true
                notifyPlayback(TtsPlaybackState.PAUSED)
                return
            }
            if (textToSpeech?.isSpeaking == true) {
                try { textToSpeech?.stop() } catch (_: Exception) {}
                isTtsPlaying = false
                isTtsPaused = true
                notifyPlayback(TtsPlaybackState.PAUSED)
                return
            }
            if (ttsJob?.isActive == true) {
                stopSpeakingLocked(bumpGeneration = true, clearCache = false)
                isTtsPaused = true
                notifyPlayback(TtsPlaybackState.PAUSED)
            }
        }
    }

    fun resumeSpeaking() {
        synchronized(this) {
            val player = mediaPlayer
            if (isTtsPaused && player != null) {
                try {
                    requestTtsAudioFocus()
                    applyBargeInDuck(player)
                    player.start()
                    isTtsPlaying = true
                    isTtsPaused = false
                    notifyPlayback(TtsPlaybackState.PLAYING)
                    onTtsPlaybackStarted()
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "MediaPlayer resume failed: ${e.message}")
                }
            }
        }
        val text = lastSpeakText ?: return
        speak(text, lastPreferredVoice, lastOnDone)
    }

    fun restartSpeaking() {
        val wav = lastWavFile
        val generation = synchronized(this) {
            if (wav != null && wav.exists()) {
                stopSpeakingLocked(bumpGeneration = false, clearCache = false)
                ++ttsGeneration
            } else {
                null
            }
        }
        if (generation != null && wav != null && wav.exists()) {
            startMediaPlayer(wav, lastOnDone, generation)
            return
        }
        val text = lastSpeakText ?: return
        speak(text, lastPreferredVoice, lastOnDone)
    }

    fun cachedUtteranceMatches(text: String): Boolean {
        return lastSpeakText == SpeechTextSanitizer.sanitizeForSpeech(text)
    }

    private fun stopSpeakingLocked(bumpGeneration: Boolean = true, clearCache: Boolean = true) {
        isTtsPlaying = false
        isTtsPaused = false
        if (bumpGeneration) ttsGeneration++ // invalidate any in-flight collect/play
        ttsJob?.cancel()
        ttsJob = null
        try { chunkInbox?.close() } catch (_: Exception) {}
        chunkInbox = null
        synchronized(pendingSpeakChunks) { pendingSpeakChunks.clear() }
        try {
            mediaPlayer?.stop()
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        if (clearCache) {
            lastWavFile?.delete()
            lastWavFile = null
        }
    }

    /**
     * Immediate non-silence cue while the LLM is working (voice THINKING).
     * Uses platform TTS only so we do not load Piper during a large SERIAL generate,
     * and does **not** re-arm STT on completion (unlike a normal speak turn).
     */
    fun playQuickAck(phrase: String = "Okay.") {
        // Disabled: platform voice sounds wrong next to Piper. Spoken ack is model-driven.
        Log.i(TAG, "playQuickAck skipped (model hint owns ack): \"${phrase.trim()}\"")
        return
        val clean = phrase.trim().ifBlank { "Okay." }
        if (!isTtsInitialized || textToSpeech == null) {
            Log.i(TAG, "playQuickAck skipped (platform TTS not ready): \"$clean\"")
            return
        }
        // Do not bump ttsGeneration / tear down neural queue â€” answer stream may start soon.
        val utteranceId = "voice_ack_${System.currentTimeMillis()}"
        try {
            textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    Log.i(TAG, "Quick ack started: \"$clean\"")
                }
                override fun onDone(id: String?) {
                    Log.i(TAG, "Quick ack done (no STT re-arm)")
                }
                override fun onError(id: String?) {
                    Log.w(TAG, "Quick ack error")
                }
            })
            // Soft focus; ignore failure â€” ack is best-effort filler, not the answer.
            requestTtsAudioFocus()
            textToSpeech?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (e: Exception) {
            Log.w(TAG, "playQuickAck failed: ${e.message}")
        }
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
                val channel = hubStreamPcmChannel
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
                    preferredModelId = preferredVoice ?: lastPreferredVoice,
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


    /**
     * Step 2.6 streaming path: VoIP post-AEC PCM Ã¢â€ â€™ Silero gate Ã¢â€ â€™ BindXClient.streamAudioEvents (Sherpa).
     * Whisper batch [startHubSttListening] remains for HubSttMode.BATCH.
     */


    /** Keep from first Silero-forwarded frame to end of barge ring (drops leading TTS bleed). */
    private fun speechGatedPreroll(pcm16: ShortArray): ShortArray {
        if (pcm16.isEmpty()) return pcm16
        val vad = try {
            SileroVad.create(context.applicationContext)
        } catch (e: Exception) {
            Log.w(TAG, "speechGatedPreroll Vad open failed: ${e.message}; using raw preroll")
            return pcm16
        }
        try {
            val gate = SileroVadGate(vad)
            gate.markTtsPlaying(false)
            val frame = SileroVad.FRAME_SAMPLES
            var onset = -1
            var i = 0
            while (i + frame <= pcm16.size) {
                val chunk = pcm16.copyOfRange(i, i + frame)
                if (gate.acceptPcm16(chunk)) {
                    onset = i
                    break
                }
                i += frame
            }
            if (onset < 0) return ShortArray(0)
            return pcm16.copyOfRange(onset, pcm16.size)
        } finally {
            try { vad.close() } catch (_: Exception) {}
        }
    }

    private fun startHubStreamingSttListening() {
        hubUtteranceDelivered = false
        lastStreamingPartial = null
        discardHubSttRecord()
        stopHubStreamingStt()
        stopListeningInternal()
        destroyWarmedSpeechRecognizer()
        val session = ensureVoipSession()
        if (session == null || !session.isOpen) {
            Log.e(TAG, "Streaming Hub STT: VoIP session failed; falling back to batch if available")
            if (hubSttAvailable()) {
                startHubSttListening()
            } else {
                onError?.invoke("VoIP audio session failed to open for streaming STT.")
            }
            return
        }
        hubSttDiscarded = false
        hubSttRecording = true
        speechStartTime = System.currentTimeMillis()
        beginSttCapture()
        val pcmChannel = Channel<ByteArray>(capacity = Channel.BUFFERED)
        hubStreamPcmChannel = pcmChannel
        val prerollRaw = barge.lastBargeInPreroll ?: ShortArray(0)
        val fromBargeListen = barge.lastBargeConfirmText != null || prerollRaw.isNotEmpty()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
        VoiceCapture.ensureTurn(context, auditSessionId ?: "")
        VoiceCapture.event(
            "stt_arm",
            mapOf(
                "delayMs" to BARGE_IN_ARM_STT_DELAY_MS,
                "prerollRawSamples" to prerollRaw.size
            )
        )
        hubStreamJob = scope.launch(Dispatchers.IO) {
            // Speech-gate barge preroll so TTS bleed is dropped but leading user words survive.
            // Leading silence so Sherpa does not drop the first word.
            run {
                val lead = silencePadBytes(HUB_STT_LEADING_PAD_MS)
                if (lead.isNotEmpty()) {
                    appendSttPcm(lead)
                    VoiceCapture.appendLane4Pcm(lead)
                    pcmChannel.trySend(lead)
                }
            }
            if (prerollRaw.isNotEmpty()) {
                // Barge path already includes live bridge speech — do not speech-gate again (chops mid-phrase).
                val speechPreroll = if (fromBargeListen) prerollRaw else speechGatedPreroll(prerollRaw)
                if (speechPreroll.isNotEmpty()) {
                    val bytes = shortsToLeBytes(speechPreroll)
                    appendSttPcm(bytes)
                    pcmChannel.trySend(bytes)
                    VoiceCapture.writeWav("barge_preroll_gated.wav", bytes)
                    VoiceCapture.appendLane4Pcm(bytes)
                    VoiceCapture.event(
                        "preroll_prepend",
                        mapOf(
                            "samples" to speechPreroll.size,
                            "rawSamples" to prerollRaw.size,
                            "fromBarge" to fromBargeListen
                        )
                    )
                    Log.i(
                        TAG,
                        "Streaming Hub STT prepended speech preroll samples=${speechPreroll.size} (raw=${prerollRaw.size} fromBarge=$fromBargeListen)"
                    )
                } else {
                    VoiceCapture.event("preroll_gated_empty", mapOf("rawSamples" to prerollRaw.size))
                    Log.i(TAG, "Streaming Hub STT preroll empty after speech gate (raw=${prerollRaw.size})")
                }
            }
            val client = hubClientProvider?.invoke()
            if (client == null) {
                hubSttRecording = false
                withContext(Dispatchers.Main) { onError?.invoke("BindXClient not bound") }
                return@launch
            }
            val vad = try {
                SileroVad.create(context.applicationContext)
            } catch (e: Exception) {
                Log.e(TAG, "SileroVad open failed for streaming STT: ${e.message}", e)
                hubSttRecording = false
                withContext(Dispatchers.Main) { onError?.invoke(e.message ?: "Silero VAD failed") }
                return@launch
            }
            val gate = SileroVadGate(
                vad,
                // Be sure the user stopped: long hangover so last syllable is not clipped.
                endHangoverMs = if (fromBargeListen) 1500L else 1200L
            )
            gate.markTtsPlaying(false)
            var sawSpeech = false
            var firstPartialAt = -1L
            var energySilenceMs = 0
            val onsetAt = System.currentTimeMillis()
            val minUtteranceMs = if (fromBargeListen) 2500L else 1500L
            fun closeStreamingUtterance(reason: String) {
                if (!hubSttRecording) return
                hubSttRecording = false
                session.onPcmCaptured = null
                val padSamples = (BARGE_IN_SAMPLE_RATE * HUB_STT_TRAILING_PAD_MS / 1000).toInt().coerceAtLeast(0)
                if (padSamples > 0) {
                    val pad = ShortArray(padSamples)
                    val padBytes = shortsToLeBytes(pad)
                    appendSttPcm(padBytes)
                    VoiceCapture.appendLane4Pcm(padBytes)
                    pcmChannel.trySend(padBytes)
                }
                Log.i(TAG, "Streaming STT close ($reason) padMs=$HUB_STT_TRAILING_PAD_MS")
                pcmChannel.close()
            }
            val onsetLookback = PcmRingBuffer(BARGE_IN_SAMPLE_RATE * HUB_STT_ONSET_LOOKBACK_MS / 1000)
            var onsetSeeded = prerollRaw.isNotEmpty() // barge preroll already carries onset
            session.onPcmCaptured = pcm@{ samples, n ->
                if (!hubSttRecording || hubSttDiscarded || n <= 0) return@pcm
                val chunk = if (n == samples.size) samples else samples.copyOf(n)
                val frameMs = chunk.size * 1000 / BARGE_IN_SAMPLE_RATE
                val rms = pcmRms(chunk, chunk.size)
                onsetLookback.push(chunk, chunk.size)
                val forward = gate.acceptPcm16(chunk)
                if (forward) {
                    sawSpeech = true
                    if (rms < HUB_STT_SPEECH_RMS) energySilenceMs += frameMs
                    else energySilenceMs = 0
                    // Hangover quiet: wait on Silero timer but do NOT write silence into STT/WAV.
                    val writeAudio = rms >= HUB_STT_SPEECH_RMS || !onsetSeeded
                    if (writeAudio) {
                        if (!onsetSeeded) {
                            onsetSeeded = true
                            val look = onsetLookback.snapshot()
                            if (look.isNotEmpty()) {
                                val lookBytes = shortsToLeBytes(look)
                                appendSttPcm(lookBytes)
                                VoiceCapture.appendLane4Pcm(lookBytes)
                                pcmChannel.trySend(lookBytes)
                                Log.i(TAG, "Streaming STT onset lookback samples=${look.size}")
                            }
                        } else {
                            val bytes = shortsToLeBytes(chunk)
                            appendSttPcm(bytes)
                            VoiceCapture.appendLane4Pcm(bytes)
                            if (!pcmChannel.trySend(bytes).isSuccess) {
                                Log.w(TAG, "Streaming STT PCM channel full; dropping frame")
                            }
                        }
                    }
                    if (
                        energySilenceMs >= HUB_STT_ENERGY_END_MS &&
                        System.currentTimeMillis() - onsetAt >= minUtteranceMs
                    ) {
                        closeStreamingUtterance("energy_silence_stuck_open")
                    }
                } else if (sawSpeech && gate.stats.chunksForwarded > 0) {
                    energySilenceMs = 0
                    if (System.currentTimeMillis() - onsetAt < minUtteranceMs) {
                        return@pcm
                    }
                    closeStreamingUtterance("silero_hangover")
                }
            }
            Log.i(TAG, "Streaming Hub STT listening on VoIP+Silero")
            try {
                var seq = 0L
                // After silence hangover closes pcmChannel, emit explicit isLast so Runtime finalizes.
                val chunkFlow = kotlinx.coroutines.flow.flow {
                    for (bytes in pcmChannel) {
                        emit(
                            AudioChunk(
                                pcmData = bytes,
                                sequenceNumber = seq++,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                    }
                    emit(
                        AudioChunk(
                            pcmData = ByteArray(0),
                            isLast = true,
                            sequenceNumber = seq++,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                }

                val request = InferenceRequest(
                    requestId = java.util.UUID.randomUUID().toString(),
                    sessionId = auditSessionId,
                    prompt = "",
                    modality = Modality.STT,
                    executionMode = ExecutionMode.INTERACTIVE
                )
                client.streamAudioEvents(chunkFlow, request).collect { event ->
                    when (event) {
                        is AudioStreamEvent.PartialToken -> {
                            if (event.text.isNotBlank()) {
                                lastStreamingPartial = event.text.trim()
                                if (firstPartialAt < 0) {
                                    firstPartialAt = System.currentTimeMillis()
                                    Log.i(
                                        TAG,
                                        "TEST_STT_PARTIAL_LATENCY: durationMs=${firstPartialAt - onsetAt}"
                                    )
                                }
                                VoiceCapture.event("partial", mapOf("text" to event.text))
                                withContext(Dispatchers.Main) { onSpeechPartial?.invoke(event.text) }
                            }
                        }
                        is AudioStreamEvent.FinalTranscript -> {
                            hubSttRecording = false
                            val streamed = event.text.trim()
                            val confirmSeed = barge.lastBargeConfirmText?.trim().orEmpty()
                            barge.lastBargeConfirmText = null
                            val merged = when {
                                streamed.isBlank() -> confirmSeed
                                confirmSeed.isBlank() -> streamed
                                streamed.startsWith(confirmSeed, ignoreCase = true) -> streamed
                                else -> (confirmSeed + " " + streamed).trim()
                            }
                            // If Final is a clipped prefix of the live partial, keep the richer partial.
                            val partial = lastStreamingPartial?.trim().orEmpty()
                            val text = when {
                                partial.isEmpty() -> merged
                                merged.isBlank() -> partial
                                partial.startsWith(merged, ignoreCase = true) && partial.length > merged.length -> partial
                                merged.startsWith(partial, ignoreCase = true) -> merged
                                partial.split(Regex("\\s+")).size >= merged.split(Regex("\\s+")).size + 2 -> partial
                                else -> merged
                            }
                            lastStreamingPartial = null
                            Log.i(TAG, "Streaming Hub STT final: '${text.take(80)}'")
                            VoiceCapture.event("final", mapOf("text" to text, "confirmSeed" to confirmSeed))
                            VoiceCapture.endTurn(context, "final")
                            if (text.isNotBlank()) {
                                withContext(Dispatchers.Main) {
                                    hubUtteranceDelivered = true
                                    onSpeechPartial?.invoke(text)
                                    onSpeechResult(text)
                                }
                            } else {
                                withContext(Dispatchers.Main) { onError?.invoke("No speech recognized.") }
                            }
                        }
                        is AudioStreamEvent.Error -> {
                            hubSttRecording = false
                            Log.e(TAG, "Streaming Hub STT error ${event.code}: ${event.message}")
                            VoiceCapture.event(
                                "stt_error",
                                mapOf("code" to event.code, "message" to event.message)
                            )
                            VoiceCapture.endTurn(context, "error")
                            withContext(Dispatchers.Main) {
                                onError?.invoke(event.message.ifBlank { "Hub streaming STT failed." })
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Streaming Hub STT failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onError?.invoke(e.message ?: "Hub streaming STT failed.")
                }
            } finally {
                session.onPcmCaptured = null
                try { vad.close() } catch (_: Exception) {}
                hubSttRecording = false
                try { pcmChannel.close() } catch (_: Exception) {}
                VoiceCapture.event("stt_stop")
                VoiceCapture.endTurn(context, "stream_closed")
                Log.i(TAG, "TEST_SPEECH_RECOGNIZER_INVOCATIONS: 0")
            }
        }
    }

    private fun stopHubStreamingStt() {
        hubSttRecording = false
        hubStreamJob?.cancel()
        hubStreamJob = null
        try { hubStreamPcmChannel?.close() } catch (_: Exception) {}
        hubStreamPcmChannel = null
        try { voipSession?.onPcmCaptured = null } catch (_: Exception) {}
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
        stopHubStreamingStt()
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
        try {
            mediaPlayer?.release()
            mediaPlayer = null
        } catch (_: Exception) {}
        try {
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
    }
}
