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
            platform.warm()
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
    @Volatile private var hubSttRecording = false
    @Volatile private var hubSttDiscarded = false
    val isHubSttRecording: Boolean get() = hubSttRecording
    val isHubSttBusy: Boolean get() =
        hubSttRecording || hubBatch.transcribeJob?.isActive == true || stream.streamJob?.isActive == true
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
        override fun destroyWarmedSpeechRecognizer() { platform.destroyWarmed() }
        override fun ensureVoipSession(): VoipAudioSession? = this@AudioAssistant.ensureVoipSession()
        override fun voipSession(): VoipAudioSession? = this@AudioAssistant.voipSession
        override fun hubSttAvailable(): Boolean = this@AudioAssistant.hubSttAvailable()
        override fun startBatchListening() { this@AudioAssistant.hubBatch.start() }
        override fun beginSttCapture() { this@AudioAssistant.beginSttCapture() }
        override fun appendSttPcm(bytes: ByteArray) { this@AudioAssistant.appendSttPcm(bytes) }
    }
    private val stream: HubStreamingStt = HubStreamingStt(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = streamHost,
    )


    private val batchHost: HubBatchStt.Host = object : HubBatchStt.Host {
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
        override fun bargeRingSnapshot(): ShortArray = barge.bargeInRing.snapshot()
        override fun clearBargeRing() { barge.bargeInRing.clear() }
        override fun releaseBargeRecord() { barge.releaseBargeInRecord() }
        override fun onError(message: String) { onError?.invoke(message) }
        override fun onSpeechPartial(text: String) { this@AudioAssistant.onSpeechPartial?.invoke(text) }
        override fun onSpeechResult(text: String) { this@AudioAssistant.onSpeechResult(text) }
        override fun onTranscribing() { this@AudioAssistant.onTranscribing?.invoke() }
        override fun onRms(level: Float) { this@AudioAssistant.onRmsChanged?.invoke(level) }
        override fun postToMain(block: () -> Unit) { mainHandler.post(block) }
        override fun discardHubSttRecord() { this@AudioAssistant.discardHubSttRecord() }
        override fun stopListeningInternal() { this@AudioAssistant.stopListeningInternal() }
        override fun beginSttCapture() { this@AudioAssistant.beginSttCapture() }
        override fun appendSttPcm(bytes: ByteArray) { this@AudioAssistant.appendSttPcm(bytes) }
        override fun finalizeSttCaptureWav(): ByteArray? = this@AudioAssistant.finalizeSttCaptureWav()
        override fun captureHasPcm(): Boolean = synchronized(sttPcmLock) { sttPcmChunks.isNotEmpty() }
    }
    private val hubBatch: HubBatchStt = HubBatchStt(
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = batchHost,
    )
    private val platformHost: PlatformSpeechRecognizer.Host = object : PlatformSpeechRecognizer.Host {
        override val lock: Any get() = this@AudioAssistant
        override var isContinuousMode: Boolean
            get() = this@AudioAssistant.isContinuousMode
            set(value) { this@AudioAssistant.isContinuousMode = value }
        override var speechStartTime: Long
            get() = this@AudioAssistant.speechStartTime
            set(value) { this@AudioAssistant.speechStartTime = value }
        override var lastResultAudioUri: android.net.Uri?
            get() = this@AudioAssistant.lastResultAudioUri
            set(value) { this@AudioAssistant.lastResultAudioUri = value }
        override var bargePreroll: ShortArray?
            get() = barge.lastBargeInPreroll
            set(value) { barge.lastBargeInPreroll = value }
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override val ttsPlaying: Boolean get() = tts.isTtsPlaying
        override val ttsEngineSpeaking: Boolean get() = tts.platformSpeaking
        override fun onError(message: String) { onError?.invoke(message) }
        override fun onSpeechPartial(text: String) { this@AudioAssistant.onSpeechPartial?.invoke(text) }
        override fun onSpeechResult(text: String) { this@AudioAssistant.onSpeechResult(text) }
        override fun onRms(level: Float) { this@AudioAssistant.onRmsChanged?.invoke(level) }
        override fun postToMain(block: () -> Unit) { mainHandler.post(block) }
        override fun postDelayed(block: () -> Unit, delayMs: Long) { mainHandler.postDelayed(block, delayMs) }
        override fun cancelPending() { this@AudioAssistant.cancelPending() }
        override fun releaseVoipSession() { this@AudioAssistant.releaseVoipSession() }
        override fun releaseBargeRecord() { barge.releaseBargeInRecord() }
        override fun stopBargeMonitor() { barge.stopBargeInMonitor() }
        override fun stopSpeakingLockedForBarge() {
            synchronized(this@AudioAssistant) {
                tts.stopSpeakingLocked(bumpGeneration = true, clearCache = true)
            }
        }
        override fun abandonAudioFocus() { this@AudioAssistant.abandonTtsAudioFocus() }
        override fun notifyPlaybackIdle() { tts.notifyPlayback(TtsPlaybackState.IDLE) }
        override fun stopSpeaking() { this@AudioAssistant.stopSpeaking() }
        override fun clearBargeRing() { barge.bargeInRing.clear() }
        override fun appendSttPcm(bytes: ByteArray) { this@AudioAssistant.appendSttPcm(bytes) }
        override fun beginSttCapture() { this@AudioAssistant.beginSttCapture() }
        override fun finalizeSttCaptureWav(): ByteArray? = this@AudioAssistant.finalizeSttCaptureWav()
        override fun stopListeningInternal() { this@AudioAssistant.stopListeningInternal() }
        override fun startListening() { this@AudioAssistant.startListening() }
    }
    private val platform: PlatformSpeechRecognizer = PlatformSpeechRecognizer(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = platformHost,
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
        internal const val HUB_STT_SILENCE_END_MS = 1500
        /** Silence PCM appended before isLast so Sherpa can finish last words. */
        internal const val HUB_STT_LEADING_PAD_MS = 400
        internal const val HUB_STT_TRAILING_PAD_MS = 400
        /** Raw lookback prepended on first Silero forward so onset words are not dropped. */
        internal const val HUB_STT_ONSET_LOOKBACK_MS = 600
        /** Energy silence can end utterance even if Silero stays open on noise. */
        internal const val HUB_STT_ENERGY_END_MS = 3200
        internal const val HUB_STT_NO_SPEECH_MS = 8_000
        internal const val HUB_STT_MAX_MS = 12_000
        internal const val HUB_STT_SPEECH_RMS = 700.0
    }


    private fun cancelPending() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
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









    /**
     * speaking â†’ (VAD or tap) â†’ cancel TTS â†’ abandon player focus â†’ arm STT.
     * Keeps continuous voice mode on so the listen window opens immediately.
     * Does not wait for TTS echo silence â€” cancels playback and opens the mic ASAP.
     */
    fun bargeInToListen() {
        val prerollMs = barge.lastBargeInPreroll?.let { it.size * 1000L / BARGE_IN_SAMPLE_RATE } ?: 0L
        val alreadyListening = platform.hasSession || hubSttRecording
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
        if (hubBatch.transcribeJob?.isActive == true) {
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
                hubBatch.start()
            }
            HubSttMode.NONE -> {
                if (hubSttAvailable()) {
                    // Legacy preferHubStt without mode Ã¢â€ â€™ batch Whisper path (kept).
                    hubBatch.start()
                } else {
                    platform.start()
                }
            }
        }
    }

    private fun hubSttAvailable(): Boolean =
        preferHubStt() && hubClientProvider?.invoke()?.hasCapability(Modality.STT) == true


    private fun stopListeningInternal() {
        stream.stop()
        cancelPending()
        platform.stop()
    }

    fun stopListening() {
        isContinuousMode = false
        if (hubSttRecording) {
            endHubUtterance()
        } else {
            discardHubSttRecord()
        }
        stopListeningInternal()
        platform.destroyWarmed()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
        releaseVoipSession()
        abandonTtsAudioFocus()
    }

    /**
     * Mic-stop / silence: keep captured PCM and let Whisper finish.
     * Do not cancel [hubBatch.transcribeJob].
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
        try { hubBatch.transcribeJob?.cancel() } catch (_: Exception) {}
        hubBatch.transcribeJob = null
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
        val batch = hubBatch.transcribeJob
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
        platform.destroyWarmed()
        stopSpeaking()
        barge.lastBargeInPreroll = null
        barge.bargeInRing.clear()
    }














    private fun startListeningAfterDelay() {
        cancelPending()
        if (!hubSttAvailable()) platform.warm()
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
        platform.submitAudit(text, 0L, null)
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
            hubBatch.transcribe(payload, fromTest = true)
        }
    }








    /** Stop the recorder only. Never cancel an in-flight final Whisper job. */
    private fun discardHubSttRecord() {
        hubSttDiscarded = true
        hubSttRecording = false
        stream.stop()
        hubBatch.listenJob?.cancel()
        hubBatch.listenJob = null
        if (hubBatch.transcribeJob?.isActive != true) {
            synchronized(sttPcmLock) { sttPcmChunks.clear() }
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


    fun release() {
        releaseVoipSession()

        hubBatch.transcribeJob?.cancel()
        discardHubSttRecord()
        pause()
        platform.destroyWarmed()
        barge.releaseBargeInRecord()
        tts.release()
    }
}
