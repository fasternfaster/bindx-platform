package org.bindx.chat.audio

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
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
import java.io.File
import java.util.Locale
import kotlin.math.sqrt
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import org.bindx.audio.duplex.BargeInCoordinator
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.pcmRms
import org.bindx.audio.duplex.shortsToLeBytes
import org.bindx.client.AudioStreamEvent
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality

enum class TtsPlaybackState {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
}

/** Fields and callbacks that streaming and batch Hub STT both write on [AudioAssistant]. */
internal interface HubSttHostShared {
    val auditSessionId: String?
    var hubRecording: Boolean
    var hubDiscarded: Boolean
    var speechStartTime: Long
    var bargePreroll: ShortArray?
    fun clearBargeRing()
    fun onError(message: String)
    fun onSpeechPartial(text: String)
    fun onSpeechResult(text: String)

    /** Forward Hub IPC-01.2 InferenceStatus into parking. Never invent a status from Ready, Final, or the mic. A first Partial may deduce GENERATING ahead of code 4. */
    fun onHubStatusUpdate(statusCode: Int, detailMessage: String?)
    fun discardHubSttRecord()
    fun stopListeningInternal()
    fun beginSttCapture()
    fun appendSttPcm(bytes: ByteArray)

    /** When false, dictation keeps the mic open until the user stops it. */
    fun autoEndpointOnSilence(): Boolean
    fun onRms(level: Float)
    fun finalizeSttCaptureWav(): ByteArray?
}

class AudioAssistant(
    private val context: Context,
    private val hubClientProvider: (() -> BindXClient?)? = null,
    private val onSpeechResult: (String) -> Unit,
    private val onSpeechPartial: ((String) -> Unit)? = null,
    private val onRmsChanged: ((Float) -> Unit)? = null,
    private val onError: ((String) -> Unit)? = null,
) {
    private val TAG = "SpokeAudioAssistant"

    /** Fired after barge-in cancels TTS and schedules STT (tap or VAD). */
    var onBargeInListening: (() -> Unit)? = null

    /** Final utterance handed to Hub Whisper — overlay should show transcribing. */
    var onTranscribing: (() -> Unit)? = null

    /** Streaming STT model/worker loading — UI shows Getting ready... (mic not open yet). */
    var onSttGettingReady: (() -> Unit)? = null

    /** Streaming STT ready — mic may open / user may speak. */
    var onSttReady: (() -> Unit)? = null

    /** Hub InferenceStatus (IPC-01.2) for STT parking chrome. */
    var onHubStatusUpdate: ((statusCode: Int, detailMessage: String?) -> Unit)? = null

    /** A BindX read-aloud failed (fail fast, no platform voice): the UI shows [message]. */
    var onReadAloudFailed: ((message: String) -> Unit)? = null

    /** Live VoIP session. [VoipSessionHolder.ensure] opens it; [VoipSessionHolder.release] closes it. */
    private val voip = VoipSessionHolder(context)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val ttsHost: TtsPlayback.Host = object : TtsPlayback.Host {
        override val lock: Any get() = this@AudioAssistant
        override val isContinuousMode: Boolean get() = this@AudioAssistant.isContinuousMode
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override fun onError(message: String) {
            onError?.invoke(message)
        }
        override fun stopBargeInMonitor() {
            barge.stopBargeInMonitor()
        }
        override fun onTtsPlaybackStarted() {
            this@AudioAssistant.onTtsPlaybackStarted()
        }
        override fun requestTtsAudioFocus(): Boolean = this@AudioAssistant.requestTtsAudioFocus()
        override fun abandonTtsAudioFocus() {
            this@AudioAssistant.abandonTtsAudioFocus()
        }
        override fun applyBargeInDuck(player: MediaPlayer?) {
            this@AudioAssistant.applyBargeInDuck(player)
        }
        override fun applyPlaybackAudioAttributes(player: MediaPlayer) {
            this@AudioAssistant.applyPlaybackAudioAttributes(player)
        }
        override fun ensureVoipSession(): VoipSessionManager? = this@AudioAssistant.ensureVoipSession()
        override fun startListeningAfterDelay() {
            this@AudioAssistant.startListeningAfterDelay()
        }
        override fun postToMain(block: () -> Unit) {
            mainHandler.post(block)
        }
        override fun onHubStatusUpdate(statusCode: Int, detailMessage: String?) {
            this@AudioAssistant.onHubStatusUpdate?.invoke(statusCode, detailMessage)
        }
        override fun onReadAloudFailed(message: String) {
            this@AudioAssistant.onReadAloudFailed?.invoke(message)
        }
    }
    private val tts: TtsPlayback = TtsPlayback(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = ttsHost,
    )

    /** Characters of generated speech still sitting in the sentence buffer. */
    var sentenceHoldChars: () -> Int = { 0 }
        set(value) {
            field = value
            tts.sentenceHoldChars = value
        }

    var onPlaybackStateChanged: ((TtsPlaybackState) -> Unit)?
        get() = tts.onPlaybackStateChanged
        set(value) {
            tts.onPlaybackStateChanged = value
        }

    var onPlaybackSpeedChanged: ((speed: Float, isAutoSpeakCapped: Boolean, isAutoSpeakStreaming: Boolean) -> Unit)?
        get() = tts.onPlaybackSpeedChanged
        set(value) {
            tts.onPlaybackSpeedChanged = value
        }

    var onPlaybackCancelled: (() -> Unit)?
        get() = tts.onPlaybackCancelled
        set(value) {
            tts.onPlaybackCancelled = value
        }
    val playbackState: TtsPlaybackState get() = tts.playbackState

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) = tts.speak(text, preferredVoice, onDone)

    fun setLivePlaybackSpeed(speed: Float) = tts.setLivePlaybackSpeed(speed)

    fun beginStreamingSpeak(preferredVoice: String? = null, onDone: (() -> Unit)? = null) = tts.beginStreamingSpeak(preferredVoice, onDone)

    fun enqueueSpeakChunk(text: String) = tts.enqueueSpeakChunk(text)

    fun pushLivePcm(sampleRate: Int, pcm: ByteArray) = tts.pushLivePcm(sampleRate, pcm)

    fun prepareLiveCache(displayText: String, preferredVoice: String?) = tts.prepareLiveCache(displayText, preferredVoice)

    fun finishSpeakQueue() = tts.finishSpeakQueue()

    /** Cancel playback, drop the cached WAV, and return to idle. */
    fun stopSpeaking() = tts.stopSpeaking()

    /** Immediately halt active TTS playback and cancel pending audio chunks (VOICE-04.1). */
    fun stopPlayback() = tts.stopSpeaking()

    /** Freeze the current player and keep the cached WAV so it can resume. */
    fun pauseSpeaking() = tts.pauseSpeaking()

    /** True while a neural chunk is still inside the Hub TTS request. Playback can outlive it. */
    fun synthInFlight(): Boolean = tts.ttsJob?.isActive == true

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
    fun restartSpeaking(onDone: (() -> Unit)? = null) = tts.restartSpeaking(onDone)

    fun cachedUtteranceMatches(text: String): Boolean = tts.cachedUtteranceMatches(text)

    fun playQuickAck(phrase: String = "Okay.") = tts.playQuickAck(phrase)

    private var speechStartTime = 0L
    var isContinuousMode = false

    /** Spoke conversation id — must match TEXT_LLM audit sessionId. */
    var auditSessionId: String? = null

    /** When false, Chat uses platform SpeechRecognizer even if Hub has Whisper. */
    var preferHubStt: () -> Boolean = { true }

    /** Streaming Sherpa vs batch Whisper; NONE falls back to platform SpeechRecognizer. */
    var preferHubSttMode: () -> HubSttMode = { HubSttMode.NONE }

    /** Prefer this Whisper/Sherpa model id on Hub prompt(STT). */
    var preferredSttModelId: () -> String? = { null }

    /** Linked multimodal speech-in (Gemma): continuous PCM, no platform/Whisper STT. */
    var preferCaptureOnly: () -> Boolean = { false }

    /**
     * When false (Gboard-style dictation), VAD/energy silence only gates chunk send —
     * the mic stays open until the user taps stop. Live Voice keeps auto-endpoint.
     */
    var autoEndpointOnSilence: () -> Boolean = { true }

    private val sttCapture = SttCapture(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null

    private val ttsFocus = TtsAudioFocus(
        context,
        object : TtsAudioFocus.Host {
            override fun stopSpeaking() {
                this@AudioAssistant.stopSpeaking()
            }
            override fun setMediaPlayerVolume(gain: Float) {
                try {
                    tts.mediaPlayer?.setVolume(gain, gain)
                } catch (_: Exception) {}
            }
            override fun setVoipVolume(gain: Float) {
                try {
                    voip.current?.setPlaybackVolume(gain)
                } catch (_: Exception) {}
            }
        },
    )
    private var ttsPlayStartedAtMs = 0L
    private val bargeHost = object : BargeInCoordinator.Host {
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
        override fun voipSession(): VoipSessionManager? = voip.current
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
    private val barge = BargeInCoordinator(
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
    private inner class HubSttHostSharedImpl : HubSttHostShared {
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override var hubRecording: Boolean
            get() = hubSttRecording
            set(value) {
                hubSttRecording = value
            }
        override var hubDiscarded: Boolean
            get() = hubSttDiscarded
            set(value) {
                hubSttDiscarded = value
            }
        override var speechStartTime: Long
            get() = this@AudioAssistant.speechStartTime
            set(value) {
                this@AudioAssistant.speechStartTime = value
            }
        override var bargePreroll: ShortArray?
            get() = barge.lastBargeInPreroll
            set(value) {
                barge.lastBargeInPreroll = value
            }
        override fun clearBargeRing() {
            barge.bargeInRing.clear()
        }
        override fun onError(message: String) {
            this@AudioAssistant.onError?.invoke(message)
        }
        override fun onSpeechPartial(text: String) {
            this@AudioAssistant.onSpeechPartial?.invoke(text)
        }
        override fun onSpeechResult(text: String) {
            this@AudioAssistant.onSpeechResult(text)
        }
        override fun onHubStatusUpdate(statusCode: Int, detailMessage: String?) {
            this@AudioAssistant.onHubStatusUpdate?.invoke(statusCode, detailMessage)
        }
        override fun discardHubSttRecord() {
            this@AudioAssistant.discardHubSttRecord()
        }
        override fun stopListeningInternal() {
            this@AudioAssistant.stopListeningInternal()
        }
        override fun beginSttCapture() {
            this@AudioAssistant.beginSttCapture()
        }
        override fun appendSttPcm(bytes: ByteArray) {
            this@AudioAssistant.appendSttPcm(bytes)
        }
        override fun autoEndpointOnSilence(): Boolean = this@AudioAssistant.autoEndpointOnSilence()
        override fun onRms(level: Float) {
            this@AudioAssistant.onRmsChanged?.invoke(level)
        }
        override fun finalizeSttCaptureWav(): ByteArray? = this@AudioAssistant.finalizeSttCaptureWav()
    }

    private val hubSttShared = HubSttHostSharedImpl()
    private val streamHost: HubStreamingStt.Host = object : HubStreamingStt.Host, HubSttHostShared by hubSttShared {
        override fun preferredSttModelId(): String? = this@AudioAssistant.preferredSttModelId()

        override var bargeConfirmText: String?
            get() = barge.lastBargeConfirmText
            set(value) {
                barge.lastBargeConfirmText = value
            }
        override fun onSttGettingReady() {
            this@AudioAssistant.onSttGettingReady?.invoke()
        }
        override fun onSttReady() {
            this@AudioAssistant.onSttReady?.invoke()
        }
        override fun destroyWarmedSpeechRecognizer() {
            platform.destroyWarmed()
        }
        override fun ensureVoipSession(): VoipSessionManager? = this@AudioAssistant.ensureVoipSession()
        override fun voipSession(): VoipSessionManager? = voip.current
        override fun releaseVoipSession() = this@AudioAssistant.releaseVoipSession()
        override fun hubSttAvailable(): Boolean = this@AudioAssistant.hubSttAvailable()
        override fun startBatchListening() {
            this@AudioAssistant.hubBatch.start()
        }
        override fun startPlatformListening() {
            this@AudioAssistant.platform.start()
        }
    }
    private val stream: HubStreamingStt = HubStreamingStt(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = streamHost,
    )

    private val batchHost: HubBatchStt.Host = object : HubBatchStt.Host, HubSttHostShared by hubSttShared {
        override fun bargeRingSnapshot(): ShortArray = barge.bargeInRing.snapshot()
        override fun releaseBargeRecord() {
            barge.releaseBargeInRecord()
        }
        override fun onTranscribing() {
            this@AudioAssistant.onTranscribing?.invoke()
        }
        override fun postToMain(block: () -> Unit) {
            mainHandler.post(block)
        }
        override fun captureHasPcm(): Boolean = sttCapture.hasPcm()
        override fun preferredSttModelId(): String? = this@AudioAssistant.preferredSttModelId()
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
            set(value) {
                this@AudioAssistant.isContinuousMode = value
            }
        override var speechStartTime: Long
            get() = this@AudioAssistant.speechStartTime
            set(value) {
                this@AudioAssistant.speechStartTime = value
            }
        override var lastResultAudioUri: android.net.Uri?
            get() = sttCapture.lastResultAudioUri
            set(value) {
                sttCapture.lastResultAudioUri = value
            }
        override var bargePreroll: ShortArray?
            get() = barge.lastBargeInPreroll
            set(value) {
                barge.lastBargeInPreroll = value
            }
        override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
        override val ttsPlaying: Boolean get() = tts.isTtsPlaying
        override val ttsEngineSpeaking: Boolean get() = tts.platformSpeaking
        override fun onError(message: String) {
            onError?.invoke(message)
        }
        override fun onSpeechPartial(text: String) {
            this@AudioAssistant.onSpeechPartial?.invoke(text)
        }
        override fun onSpeechResult(text: String) {
            this@AudioAssistant.onSpeechResult(text)
        }
        override fun onRms(level: Float) {
            this@AudioAssistant.onRmsChanged?.invoke(level)
        }
        override fun postToMain(block: () -> Unit) {
            mainHandler.post(block)
        }
        override fun postDelayed(block: () -> Unit, delayMs: Long) {
            mainHandler.postDelayed(block, delayMs)
        }
        override fun cancelPending() {
            this@AudioAssistant.cancelPending()
        }
        override fun releaseVoipSession() {
            this@AudioAssistant.releaseVoipSession()
        }
        override fun releaseBargeRecord() {
            barge.releaseBargeInRecord()
        }
        override fun stopBargeMonitor() {
            barge.stopBargeInMonitor()
        }
        override fun stopSpeakingLockedForBarge() {
            synchronized(this@AudioAssistant) {
                tts.stopSpeakingLocked(bumpGeneration = true, clearCache = true)
            }
        }
        override fun abandonAudioFocus() {
            this@AudioAssistant.abandonTtsAudioFocus()
        }
        override fun notifyPlaybackIdle() {
            tts.notifyPlayback(TtsPlaybackState.IDLE)
        }
        override fun stopSpeaking() {
            this@AudioAssistant.stopSpeaking()
        }
        override fun clearBargeRing() {
            barge.bargeInRing.clear()
        }
        override fun appendSttPcm(bytes: ByteArray) {
            this@AudioAssistant.appendSttPcm(bytes)
        }
        override fun beginSttCapture() {
            this@AudioAssistant.beginSttCapture()
        }
        override fun finalizeSttCaptureWav(): ByteArray? = this@AudioAssistant.finalizeSttCaptureWav()
        override fun stopListeningInternal() {
            this@AudioAssistant.stopListeningInternal()
        }
        override fun startListening() {
            this@AudioAssistant.startListening()
        }
    }
    private val platform: PlatformSpeechRecognizer = PlatformSpeechRecognizer(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        host = platformHost,
    )
    private val voiceStopHost: VoiceModeStop.Host = object : VoiceModeStop.Host {
        override var continuous: Boolean
            get() = isContinuousMode
            set(value) {
                isContinuousMode = value
            }
        override var recording: Boolean
            get() = hubSttRecording
            set(value) {
                hubSttRecording = value
            }
        override var discarded: Boolean
            get() = hubSttDiscarded
            set(value) {
                hubSttDiscarded = value
            }
        override fun discardRecord() {
            discardHubSttRecord()
        }
        override fun stopSession() {
            stopListeningInternal()
        }
        override fun abandonFocus() {
            abandonTtsAudioFocus()
        }
        override fun clearNomination() {
            setNominatingDuck(false)
        }
        override fun onPartial(text: String) {
            onSpeechPartial?.invoke(text)
        }
        override fun onResult(text: String) {
            onSpeechResult(text)
        }
        override fun finalizeCapture(): ByteArray? = this@AudioAssistant.finalizeSttCaptureWav()
    }
    private val voiceStop: VoiceModeStop = VoiceModeStop(
        context = context,
        scope = scope,
        stream = stream,
        hubBatch = hubBatch,
        voip = voip,
        barge = barge,
        platform = platform,
        host = voiceStopHost,
    )
    private val voiceTests: VoiceTestHarness = VoiceTestHarness(
        context = context,
        scope = scope,
        hubClientProvider = hubClientProvider,
        stream = stream,
        voip = voip,
        hubBatch = hubBatch,
        platform = platform,
        tts = tts,
        host = object : VoiceTestHarness.Host {
            override var continuous: Boolean
                get() = isContinuousMode
                set(value) {
                    isContinuousMode = value
                }
            override var recording: Boolean
                get() = hubSttRecording
                set(value) {
                    hubSttRecording = value
                }
            override val auditSessionId: String? get() = this@AudioAssistant.auditSessionId
            override fun stopSpeaking() {
                this@AudioAssistant.stopSpeaking()
            }
            override fun stopListening() {
                this@AudioAssistant.stopListening()
            }
            override fun onPartial(text: String) {
                onSpeechPartial?.invoke(text)
            }
            override fun onResult(text: String) {
                onSpeechResult(text)
            }
            override fun onRms(db: Float) {
                onRmsChanged?.invoke(db)
            }
        },
    )
    companion object {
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

        /** Natural end-of-TTS → listen handoff (not barge-in). */
        private const val POST_TTS_LISTEN_DELAY_MS = 350L

        /** End Hub STT utterance after this much trailing silence (energy VAD; Silero is Sprint 14). */
        internal const val HUB_STT_SILENCE_END_MS = 1500

        /** Silence PCM appended before isLast so Sherpa can finish last words. */
        internal const val HUB_STT_LEADING_PAD_MS = 400
        internal const val HUB_STT_TRAILING_PAD_MS = 400

        /** Raw lookback prepended on first Silero forward so onset words are not dropped. */
        internal const val HUB_STT_ONSET_LOOKBACK_MS = 600

        /** Energy silence can end utterance even if Silero stays open on noise. */
        internal const val HUB_STT_ENERGY_END_MS = 3200
        internal const val HUB_STT_NO_SPEECH_MS = 8_000
        internal const val HUB_STT_MAX_MS = 30_000
        internal const val HUB_STT_SPEECH_RMS = 700.0
    }

    private fun cancelPending() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
    }

    /** Take assistant focus. Already held, granted, or a failed-open request all return true. */
    private fun requestTtsAudioFocus(): Boolean = ttsFocus.request()

    /** Release assistant focus. Does not arm the microphone. */
    private fun abandonTtsAudioFocus() = ttsFocus.abandon()

    private fun applyPlaybackAudioAttributes(player: MediaPlayer) = ttsFocus.applyPlaybackAttributes(player)

    /** Reapply the gain [setNominatingDuck] remembered. Does not change the remembered flag. */
    private fun applyBargeInDuck(player: MediaPlayer?) = ttsFocus.applyBargeDuck(player)

    /** Remember a Silero nomination and lower TTS. Passing false restores full gain. */
    private fun setNominatingDuck(active: Boolean) = ttsFocus.setNominatingDuck(active)

    /** Open the VoIP session, or return the one that is already open. */
    private fun ensureVoipSession(): VoipSessionManager? = voip.ensure()

    /** Close the VoIP session so the device recognizer can own the microphone. */
    private fun releaseVoipSession() = voip.release()

    private fun onTtsPlaybackStarted() {
        ttsPlayStartedAtMs = System.currentTimeMillis()
        // Step 2.5: Silero v5 (with context window) on VoIP post-AEC PCM.
        barge.startBargeInMonitor()
        try {
            tts.mediaPlayer?.setVolume(1f, 1f)
        } catch (_: Exception) {}
    }

    /**
     * speaking → (VAD or tap) → cancel TTS → abandon player focus → arm STT.
     * Keeps continuous voice mode on so the listen window opens immediately.
     * Does not wait for TTS echo silence — cancels playback and opens the mic ASAP.
     */
    fun bargeInToListen() {
        val prerollMs = barge.lastBargeInPreroll?.let { it.size * 1000L / BARGE_IN_SAMPLE_RATE } ?: 0L
        val alreadyListening = platform.hasSession || hubSttRecording
        Log.i(
            TAG,
            "bargeInToListen: stop TTS, abandon focus, arm STT " +
                "(prerollMs=$prerollMs alreadyListening=$alreadyListening delayMs=$BARGE_IN_ARM_STT_DELAY_MS)",
        )
        VoiceCapture.event(
            "barge_in_to_listen",
            mapOf(
                "prerollMs" to prerollMs,
                "alreadyListening" to alreadyListening,
                "delayMs" to BARGE_IN_ARM_STT_DELAY_MS,
            ),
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
        // Skip while getting-ready OR listening (hubRecording may still be false during load).
        if (stream.streamJob?.isActive == true) {
            Log.i(TAG, "Streaming Hub STT session in flight; skip re-open")
            return
        }
        when (preferHubSttMode()) {
            HubSttMode.STREAMING -> {
                Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: mode=MODE_IN_COMMUNICATION usesHubStt=true sttMode=streaming")
                stream.start()
            }

            HubSttMode.BATCH -> {
                // Linked multimodal should not Whisper; VAD-off dictation keeps full hold via continuous MIC.
                if (preferCaptureOnly()) {
                    Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: sttMode=capture_only (linked speech-in under BATCH)")
                    hubBatch.startCaptureOnly(transcribeWithLinkedModel = true)
                } else {
                    Log.i(
                        TAG,
                        "TEST_VOICE_LOOP_ENGAGED: usesHubStt=true sttMode=batch continuous=${!autoEndpointOnSilence()}",
                    )
                    hubBatch.start()
                }
                onSttReady?.invoke()
            }

            HubSttMode.NONE -> {
                // Hold-for-review / linked Gemma: never use platform STT (early stop + empty WAV + Sys badge).
                if (preferCaptureOnly() || !autoEndpointOnSilence()) {
                    Log.i(TAG, "TEST_VOICE_LOOP_ENGAGED: sttMode=capture_only (dictation/linked speech-in)")
                    hubBatch.startCaptureOnly(transcribeWithLinkedModel = preferCaptureOnly())
                    onSttReady?.invoke()
                } else if (hubSttAvailable()) {
                    // Hub STT preferred but no streaming mode advertised → batch Whisper path.
                    hubBatch.start()
                    onSttReady?.invoke()
                } else {
                    platform.start()
                    onSttReady?.invoke()
                }
            }
        }
    }

    private fun hubSttAvailable(): Boolean = preferHubStt() && hubClientProvider?.invoke()?.hasCapability(Modality.STT) == true

    private fun stopListeningInternal() {
        stream.stop()
        cancelPending()
        platform.stop()
    }

    /**
     * Stop the microphone and leave continuous mode.
     * An open Hub utterance is finished with [endHubUtterance]. Otherwise the buffer is discarded.
     */
    fun stopListening() = voiceStop.stopListening()

    /**
     * Close the live PCM stream and keep the audio so Sherpa or Whisper can finish.
     * Does not cancel an in-flight Whisper job.
     */
    fun endHubUtterance() = voiceStop.endUtterance()

    /** Leave voice mode and throw away audio that has not been transcribed. */
    fun forceStopHubVoice() = voiceStop.forceStop()

    /**
     * Cancel a dictation transcription (Sprint 22 Task 15). The Hub transcription is cancelled first (its
     * ticket is retired, so a late result is dropped, and the IPC call is cancelled), then any recorder or
     * recognizer still open is stopped and the recording is thrown away.
     */
    fun cancelTranscription() {
        hubBatch.cancelTranscription()
        voiceStop.forceStop()
        stopListeningInternal()
        lastCaptureWav = null
        sttCapture.clearChunks()
    }

    /**
     * Leave voice mode but wait for the transcript.
     * If it never arrives, barge-confirm or partial text is still written into chat.
     */
    fun softEndHubVoiceForHistory() = voiceStop.softEndForHistory()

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

    /** Feed a WAV into the live Sherpa PCM path. Bundled speech_fixture.wav unless [wavPath] is set. */
    fun injectStreamingSpeechFixture(wavPath: String? = null) = voiceTests.injectStreamingSpeechFixture(wavPath)

    /** Send the 16 kHz mono PCM16 WAV at [wavPath] through integrated speech-in (linked model or [modelId]). */
    fun injectSpeechInFixture(wavPath: String, modelId: String?) = hubBatch.transcribeLinkedFixture(java.io.File(wavPath).readBytes(), modelId)

    /** Deliver [text] as a finished device-recognizer turn. Does not open the microphone. */
    fun simulateVoiceTurn(text: String) = voiceTests.simulateVoiceTurn(text)

    /**
     * Speak [text] with Hub TTS, then send that WAV to Hub STT.
     * Does not use the device recognizer.
     */
    fun testHubSttFromText(text: String, preferredVoice: String? = null) = voiceTests.testHubSttFromText(text, preferredVoice)

    /** Stop the recorder only. Never cancel an in-flight final Whisper job. */
    private fun discardHubSttRecord() {
        hubSttDiscarded = true
        hubSttRecording = false
        stream.stop()
        hubBatch.listenJob?.cancel()
        hubBatch.listenJob = null
        if (hubBatch.transcribeJob?.isActive != true) {
            sttCapture.clearChunks()
        }
    }

    /** Drop buffered PCM and any recognizer URI. [SttCapture.clearChunks] leaves the URI. */
    private fun beginSttCapture() {
        lastCaptureWav = null
        sttCapture.begin()
    }

    private fun appendSttPcm(bytes: ByteArray) = sttCapture.append(bytes)

    /** Wrap the capture as WAV. Barge preroll is prepended and is not cleared here. */
    private var lastCaptureWav: ByteArray? = null

    private fun finalizeSttCaptureWav(): ByteArray? {
        val wav = sttCapture.finalizeWav(barge.lastBargeInPreroll)
        // Idempotent: a second finalize after chunks were drained must not wipe the clip.
        // Prefer the longer snapshot so a post-stop short tail cannot replace the full hold.
        if (wav != null && wav.size > 44) {
            val prev = lastCaptureWav
            if (prev == null || wav.size >= prev.size) {
                lastCaptureWav = wav
            }
        }
        return lastCaptureWav
    }

    /** Dictation hold-for-review consumes the last captured clip once. */
    fun consumeLastCaptureWav(): ByteArray? {
        val wav = lastCaptureWav
        lastCaptureWav = null
        return wav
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
