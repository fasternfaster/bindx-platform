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
import org.bindx.client.BindXClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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
    /** Final utterance handed to Hub Whisper — overlay should show transcribing. */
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

    /** Spoke conversation id — must match TEXT_LLM audit sessionId. */
    var auditSessionId: String? = null
    /** When false, Chat uses platform SpeechRecognizer even if Hub has Whisper. */
    var preferHubStt: () -> Boolean = { true }

    /**
     * PCM from SpeechRecognizer.onBufferReceived (+ optional barge-in preroll) for Hub audit.
     * Do NOT open a parallel AudioRecord while SpeechRecognizer is listening — that steals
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
    private var bargeInMonitorJob: Job? = null
    private var bargeInRecord: AudioRecord? = null
    private val bargeInRecordLock = Any()
    @Volatile private var bargeInArmed = false
    private var ttsPlayStartedAtMs = 0L
    private val bargeInRing = PcmRingBuffer(BARGE_IN_SAMPLE_RATE * BARGE_IN_PREROLL_MS / 1000)
    /** Last VAD pre-roll snapshot (PCM shorts); retained for logging / future hub STT flush. */
    @Volatile private var lastBargeInPreroll: ShortArray? = null
    /** Pre-created recognizer so barge-in startListening avoids cold create cost. */
    private var warmedSpeechRecognizer: SpeechRecognizer? = null
    private var hubSttJob: Job? = null
    private var hubSttTranscribeJob: Job? = null
    @Volatile private var hubSttRecording = false
    @Volatile private var hubSttDiscarded = false
    val isHubSttRecording: Boolean get() = hubSttRecording
    val isHubSttBusy: Boolean get() =
        hubSttRecording || hubSttTranscribeJob?.isActive == true

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "Audio focus lost ($change); stopping TTS for mic handoff")
                // Do not auto-arm STT here — caller (barge-in / tap) owns that transition.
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
        private const val BARGE_IN_GRACE_MS = 350L
        /**
         * Platform SpeechRecognizer cannot ingest prepended PCM, so we cannot truly
         * "replay" pre-roll. Keep handoff near zero so STT opens while the user is
         * still mid-onset (paired with earlier VAD + ring buffer for future hub STT).
         */
        private const val BARGE_IN_ARM_STT_DELAY_MS = 0L
        private const val BARGE_IN_SAMPLE_RATE = 16_000
        /** ~1s of 16-bit mono PCM kept while duck+VAD listen (for flush / future hub STT). */
        private const val BARGE_IN_PREROLL_MS = 1000
        /** Absolute PCM RMS floor (16-bit) after ducking; relative check uses noise floor. */
        private const val BARGE_IN_ABS_RMS = 700.0
        private const val BARGE_IN_REL_MULT = 2.2
        /** Fire sooner so leading words are still being spoken when STT arms. */
        private const val BARGE_IN_HOT_FRAMES = 2
        /** Natural end-of-TTS → listen handoff (not barge-in). */
        private const val POST_TTS_LISTEN_DELAY_MS = 150L
        /** ~12s of 16-bit/16kHz mono — stays under Binder 1MB after base64. */
        private const val MAX_STT_PCM_BYTES = 16_000 * 2 * 12
        /** End Hub STT utterance after this much trailing silence (energy VAD; Silero is Sprint 5). */
        private const val HUB_STT_SILENCE_END_MS = 1100
        private const val HUB_STT_NO_SPEECH_MS = 8_000
        private const val HUB_STT_MAX_MS = 12_000
        private const val HUB_STT_SPEECH_RMS = 700.0
        private const val PLATFORM_STT_GET_AUDIO = "android.speech.extra.GET_AUDIO"
        private const val PLATFORM_STT_GET_AUDIO_FORMAT = "android.speech.extra.GET_AUDIO_FORMAT"
        private const val PLATFORM_STT_AUDIO_RESULT = "android.speech.extra.AUDIO"
    }

    /**
     * Circular PCM short buffer (~[BARGE_IN_PREROLL_MS] at 16 kHz). Filled while VAD
     * AudioRecord runs during ducked TTS. Hub STT prepends this preroll; platform
     * SpeechRecognizer still cannot ingest it.
     */
    private class PcmRingBuffer(private val capacitySamples: Int) {
        private val data = ShortArray(capacitySamples)
        private var writePos = 0
        private var size = 0

        fun clear() {
            writePos = 0
            size = 0
        }

        fun push(src: ShortArray, n: Int) {
            if (n <= 0 || capacitySamples <= 0) return
            var remaining = n
            var srcOff = 0
            while (remaining > 0) {
                val chunk = minOf(remaining, capacitySamples - writePos)
                System.arraycopy(src, srcOff, data, writePos, chunk)
                writePos = (writePos + chunk) % capacitySamples
                srcOff += chunk
                remaining -= chunk
                size = minOf(capacitySamples, size + chunk)
            }
        }

        fun snapshot(): ShortArray {
            if (size == 0) return ShortArray(0)
            val out = ShortArray(size)
            val start = if (size == capacitySamples) writePos else 0
            val first = minOf(size, capacitySamples - start)
            System.arraycopy(data, start, out, 0, first)
            if (first < size) {
                System.arraycopy(data, 0, out, first, size - first)
            }
            return out
        }

        fun bufferedMs(sampleRate: Int): Int {
            if (sampleRate <= 0) return 0
            return (size * 1000L / sampleRate).toInt()
        }
    }

    private fun cancelPending() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
    }

    private fun notifyPlayback(state: TtsPlaybackState) {
        playbackState = state
        val cb = onPlaybackStateChanged
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb?.invoke(state)
        } else {
            mainHandler.post { cb?.invoke(state) }
        }
    }

    private fun finishPlayback(onDone: (() -> Unit)?) {
        stopBargeInMonitor()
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

    private fun applyBargeInDuck(player: MediaPlayer?) {
        if (player == null) return
        // Full volume while speaking — speak-over/duck deferred with duplex.
        try { player.setVolume(1f, 1f) } catch (_: Exception) {}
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
        // Interim product rule: no speak-over while Piper plays.
        // Smooth duplex needs AEC + continuous ASR; until then tap-to-stop only
        // (bargeInToListen / overlay tap). Avoids STT hearing TTS echo.
        stopBargeInMonitor()
        try { mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
    }

    private fun releaseBargeInRecord() {
        // Keep leading onset PCM for Inspector Keep-user-voice audit when onBufferReceived is empty.
        if (lastBargeInPreroll == null || lastBargeInPreroll?.isEmpty() == true) {
            val snap = bargeInRing.snapshot()
            if (snap.isNotEmpty()) lastBargeInPreroll = snap
        }
        synchronized(bargeInRecordLock) {
            val record = bargeInRecord
            bargeInRecord = null
            if (record != null) {
                try { record.stop() } catch (_: Exception) {}
                try { record.release() } catch (_: Exception) {}
            }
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

    private fun stopBargeInMonitor(releaseRecord: Boolean = true) {
        bargeInArmed = false
        bargeInMonitorJob?.cancel()
        bargeInMonitorJob = null
        if (releaseRecord) releaseBargeInRecord()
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
     * Low-latency energy VAD while TTS plays. MediaPlayer (AudioTrack) and AudioRecord can
     * coexist; SpeechRecognizer is started only after we release the player + abandon focus.
     * Keeps a ~1s PCM ring buffer during duck+VAD so leading onset audio is retained (for
     * logging / future hub STT). Platform SpeechRecognizer still starts with an empty buffer,
     * so we fire VAD earlier and arm STT with ~0ms delay to minimize dropped leading words.
     */
    private fun startBargeInMonitor() {
        if (!isContinuousMode) return
        stopBargeInMonitor()
        bargeInArmed = true
        bargeInRing.clear()
        lastBargeInPreroll = null
        if (!hubSttAvailable()) warmSpeechRecognizerIfNeeded()
        bargeInMonitorJob = scope.launch(Dispatchers.IO) {
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(BARGE_IN_SAMPLE_RATE, channelConfig, encoding)
            if (minBuf <= 0) {
                Log.w(TAG, "Barge-in AudioRecord minBuf invalid: $minBuf")
                return@launch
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
                Log.w(TAG, "Barge-in AudioRecord permission denied: ${e.message}")
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "Barge-in AudioRecord create failed: ${e.message}")
                return@launch
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "Barge-in AudioRecord not initialized")
                try { record.release() } catch (_: Exception) {}
                return@launch
            }
            synchronized(bargeInRecordLock) {
                if (!bargeInArmed) {
                    try { record.release() } catch (_: Exception) {}
                    return@launch
                }
                bargeInRecord = record
            }
            val buf = ShortArray((minBuf / 2).coerceAtLeast(320))
            var noiseFloor = 400.0
            var hot = 0
            var triggered = false
            try {
                // Grace: calibrate noise/echo floor while TTS is audible but do not fire yet.
                // Still fill the ring so post-grace onset has continuity.
                record.startRecording()
                val graceDeadline = System.currentTimeMillis() + BARGE_IN_GRACE_MS
                while (isActive && bargeInArmed && isTtsPlaying && System.currentTimeMillis() < graceDeadline) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) {
                        bargeInRing.push(buf, n)
                        val rms = pcmRms(buf, n)
                        noiseFloor = (noiseFloor * 0.85) + (rms * 0.15)
                    }
                }
                Log.i(TAG, "Barge-in VAD armed (noiseFloor=%.0f prerollMs=%d)".format(
                    noiseFloor, bargeInRing.bufferedMs(BARGE_IN_SAMPLE_RATE)
                ))
                while (isActive && bargeInArmed && isTtsPlaying) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    bargeInRing.push(buf, n)
                    val rms = pcmRms(buf, n)
                    noiseFloor = (noiseFloor * 0.98) + (rms * 0.02)
                    val threshold = maxOf(BARGE_IN_ABS_RMS, noiseFloor * BARGE_IN_REL_MULT)
                    if (rms >= threshold) {
                        hot++
                        if (hot >= BARGE_IN_HOT_FRAMES) {
                            lastBargeInPreroll = bargeInRing.snapshot()
                            val prerollMs = bargeInRing.bufferedMs(BARGE_IN_SAMPLE_RATE)
                            Log.i(
                                TAG,
                                "Barge-in VAD speech detected rms=%.0f thr=%.0f prerollMs=%d".format(
                                    rms, threshold, prerollMs
                                )
                            )
                            triggered = true
                            bargeInArmed = false
                            break
                        }
                    } else {
                        hot = 0
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Barge-in VAD loop error: ${e.message}")
            } finally {
                // Keep AudioRecord alive until bargeInToListen frees the mic for STT —
                // avoids a dead gap between VAD trip and recognizer start.
                if (!triggered) {
                    releaseBargeInRecord()
                }
            }
            if (triggered) {
                withContext(Dispatchers.Main) {
                    // Player may still be marked playing; hand off to STT.
                    if (isTtsPlaying || playbackState == TtsPlaybackState.PLAYING || playbackState == TtsPlaybackState.LOADING) {
                        bargeInToListen()
                    } else {
                        releaseBargeInRecord()
                    }
                }
            }
        }
    }

    private fun pcmRms(buf: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) {
            val v = buf[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / n.coerceAtLeast(1))
    }

    /**
     * speaking → (VAD or tap) → cancel TTS → abandon player focus → arm STT.
     * Keeps continuous voice mode on so the listen window opens immediately.
     * Does not wait for TTS echo silence — cancels playback and opens the mic ASAP.
     */
    fun bargeInToListen() {
        val prerollMs = lastBargeInPreroll?.let { it.size * 1000L / BARGE_IN_SAMPLE_RATE } ?: 0L
        val alreadyListening = speechRecognizer != null || hubSttRecording
        Log.i(
            TAG,
            "bargeInToListen: stop TTS, abandon focus, arm STT " +
                "(prerollMs=$prerollMs alreadyListening=$alreadyListening delayMs=$BARGE_IN_ARM_STT_DELAY_MS)"
        )
        stopBargeInMonitor(releaseRecord = false)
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
        releaseBargeInRecord()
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
        if (hubSttAvailable()) {
            startHubSttListening()
            return
        }
        startPlatformListening()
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
        releaseBargeInRecord()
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
                        if (isContinuousMode && isTtsPlaying &&
                            (error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        ) {
                            mainHandler.postDelayed({
                                if (isContinuousMode && isTtsPlaying && speechRecognizer == null) {
                                    startListening()
                                }
                            }, 200L)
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
                        lastBargeInPreroll = null
                        bargeInRing.clear()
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
                                stopBargeInMonitor()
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
            // No sidecar AudioRecord here — SpeechRecognizer must own the mic exclusively.
        } catch (e: Exception) {
            unmuteSystemBeep()
            Log.e(TAG, "Failed to start speech recognizer: ${e.message}")
        }
    }

    private fun stopListeningInternal() {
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
        lastBargeInPreroll = null
        bargeInRing.clear()
    }

    /**
     * Mic-stop / silence: keep captured PCM and let Whisper finish.
     * Do not cancel [hubSttTranscribeJob].
     */
    fun endHubUtterance() {
        hubSttDiscarded = false
        hubSttRecording = false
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
        lastBargeInPreroll = null
        bargeInRing.clear()
    }

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        // Synth text ≠ display text: strip markdown/symbols before Piper/platform TTS.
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
        // Do not replace ttsJob — beginUtterance already launched the consumer.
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
            // Inbox closed mid-utterance (finishSpeakQueue raced) — keep text for platform fallback.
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
        stopBargeInMonitor()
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
                    val payload = synthNeuralChunk(client, chunk, preferredVoice, myGeneration)
                    if (myGeneration != ttsGeneration) return@launch
                    if (payload != null) {
                        wavQueue.send(payload)
                    } else {
                        Log.w(TAG, "No audio payload for chunk $index; degrading remainder to platform TTS")
                        // Drain remaining inbox text so later enqueueSpeakChunk is not dropped.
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
                    stopBargeInMonitor()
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
                stopBargeInMonitor()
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
                stopBargeInMonitor()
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
        stopBargeInMonitor()
        synchronized(this) { stopSpeakingLocked() }
        abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.IDLE)
    }

    fun pauseSpeaking() {
        stopBargeInMonitor()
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
        // Do not bump ttsGeneration / tear down neural queue — answer stream may start soon.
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
            // Soft focus; ignore failure — ack is best-effort filler, not the answer.
            requestTtsAudioFocus()
            textToSpeech?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (e: Exception) {
            Log.w(TAG, "playQuickAck failed: ${e.message}")
        }
    }

    /**
     * Test harness method: allows injecting simulated voice prompt without human speech.
     */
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
     * Sprint 1 harness: Chat → Hub TTS fixture WAV → Hub `prompt(STT)`.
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

    private fun startHubSttListening() {
        discardHubSttRecord()
        stopListeningInternal()
        val preroll = lastBargeInPreroll ?: bargeInRing.snapshot()
        lastBargeInPreroll = null
        bargeInRing.clear()
        releaseBargeInRecord()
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
                        mainHandler.post { onSpeechPartial?.invoke("…") }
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
        val preroll = lastBargeInPreroll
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

    private fun shortsToLeBytes(src: ShortArray): ByteArray {
        val out = ByteArray(src.size * 2)
        var j = 0
        for (s in src) {
            val v = s.toInt()
            out[j++] = (v and 0xff).toByte()
            out[j++] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun isRiffWav(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    private fun wrapPcm16MonoWav(pcm: ByteArray, sampleRate: Int = BARGE_IN_SAMPLE_RATE): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0
        header[20] = 1; header[21] = 0
        header[22] = 1; header[23] = 0
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = 2; header[33] = 0
        header[34] = 16; header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (pcm.size and 0xff).toByte()
        header[41] = ((pcm.size shr 8) and 0xff).toByte()
        header[42] = ((pcm.size shr 16) and 0xff).toByte()
        header[43] = ((pcm.size shr 24) and 0xff).toByte()
        return header + pcm
    }

    /**
     * Platform SpeechRecognizer never hits Hub STT. Push an STT-shaped audit row
     * (transcript + optional WAV) so Inspector can show user voice for new turns.
     */
    private fun submitPlatformSttAudit(transcript: String, durationMs: Long, wavBytes: ByteArray?) {
        if (transcript.isBlank() && (wavBytes == null || wavBytes.size < 44)) return
        val client = hubClientProvider?.invoke()
        if (client == null) {
            Log.w(TAG, "Platform STT audit skipped — BindXClient not bound")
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
        releaseBargeInRecord()
        try {
            mediaPlayer?.release()
            mediaPlayer = null
        } catch (_: Exception) {}
        try {
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
    }
}
