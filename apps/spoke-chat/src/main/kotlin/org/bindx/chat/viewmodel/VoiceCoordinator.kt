package org.bindx.chat.viewmodel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.bindx.chat.audio.AudioAssistant
import org.bindx.chat.audio.ReadAloudPolicy
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.audio.VoiceInferenceFailure
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.client.BindXClient
import org.bindx.client.HubSttMode
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality

class VoiceCoordinator(private val context: Context) {

    var showVoiceOverlay by mutableStateOf(false)
    var voiceState by mutableStateOf(LiveVoiceState.LISTENING)
    var rmsLevel by mutableFloatStateOf(0f)
    var userVoiceTranscript by mutableStateOf("")
    var aiVoiceTranscript by mutableStateOf("")

    /** Compact status while LLM works; never dump full CoT paragraphs into the overlay. */
    var workingHint by mutableStateOf("")
    var isListening by mutableStateOf(false)
        private set

    /** Gboard-style composer dictation (stage-for-review). Not Live Voice overlay. */
    var isDictating by mutableStateOf(false)
        private set

    /**
     * True between the lane's LOADING_WEIGHTS / WARMING_UP status and its onReady, so the composer can say
     * Initializing instead of drawing a waveform that cannot hear anything yet. `&& isDictating` keeps a
     * missed onReady - a cancel, a crash, a worker death - from leaving that label up after the session ended.
     */
    var sttWarming by mutableStateOf(false)
        private set
    val sttInitializing: Boolean get() = sttWarming && isDictating
    var isTranscribingDictation by mutableStateOf(false)
        private set

    /**
     * Set when the user cancels a dictation transcription; cleared when a new dictation or Live Voice starts.
     * A result or error that still arrives for the cancelled dictation is dropped here, so it can neither
     * reach the composer nor be sent as a prompt (the coordinator is idle again by then).
     */
    private var dictationCancelled = false

    private val TAG = "SpokeVoiceCoordinator"

    /** Elapsed ms while batch/dictation mic is open (for scrubber). */
    var dictationElapsedMs by mutableStateOf(0L)
        private set

    var onDictationStaged: ((text: String, wavBytes: ByteArray?) -> Unit)? = null

    /** Dictation ended with an error (no text staged); the composer drops its live partial. */
    var onDictationFailed: ((message: String) -> Unit)? = null

    /** A BindX read-aloud failed; the screen says why (no platform voice instead). */
    var onReadAloudFailed: ((message: String) -> Unit)? = null

    /** Speech-in failed while the live voice overlay is up (silence excluded). */
    var onVoiceSpeechInFailed: ((message: String) -> Unit)? = null

    /** Live partial while dictating (composer preview). */
    var onDictationPartial: ((text: String) -> Unit)? = null

    var audioAssistant: AudioAssistant? = null
        private set

    var ttsPlaybackState by mutableStateOf(TtsPlaybackState.IDLE)
        private set

    var activePlaybackSpeed by mutableFloatStateOf(org.bindx.runtime.common.ui.TtsRuleOptions.DEFAULT_SPEED)
        private set

    var isAutoSpeakSpeedCapped by mutableStateOf(false)
        private set

    var isAutoSpeakStreaming by mutableStateOf(false)
        private set

    /** Current Spoke Chat conversation id for Hub audit linkage (TEXT_LLM + TTS). */
    private var sessionIdProvider: (() -> String?)? = null

    /** Speech-out model the picker has selected. A blank speak request uses this, not the platform voice. */
    private var selectedTtsVoice: () -> String? = { null }

    /** Generated speech still in the sentence buffers, not yet handed to playback. */
    private var sentenceHoldCharsProvider: () -> Int = { 0 }

    fun bindSentenceHoldChars(provider: () -> Int) {
        sentenceHoldCharsProvider = provider
        audioAssistant?.sentenceHoldChars = provider
    }

    fun bindSelectedTtsVoice(provider: () -> String?) {
        selectedTtsVoice = provider
    }

    fun currentSelectedTtsVoice(): String? = selectedTtsVoice()

    fun initialize(
        hubClientProvider: (() -> BindXClient?)? = null,
        sessionIdProvider: (() -> String?)? = null,
        hubSttEnabled: () -> Boolean = { true },
        hubSttMode: () -> HubSttMode = { HubSttMode.NONE },
        preferredSttModelId: () -> String? = { null },
        preferCaptureOnly: () -> Boolean = { false },
        onPromptCaptured: (String) -> Unit,
    ) {
        this.sessionIdProvider = sessionIdProvider
        audioAssistant = AudioAssistant(
            context = context,
            hubClientProvider = hubClientProvider,
            onSpeechResult = result@{ text ->
                if (dictationCancelled && !showVoiceOverlay) {
                    Log.i(TAG, "TEST_DICTATION_LATE_RESULT_DROPPED chars=${text.length}")
                    return@result
                }
                isListening = false
                stopDictationTicker()
                userVoiceTranscript = text
                if (isDictating || isTranscribingDictation) {
                    isDictating = false
                    isTranscribingDictation = false
                    audioAssistant?.autoEndpointOnSilence = { true }
                    val wav = audioAssistant?.consumeLastCaptureWav()
                    // Linked Gemma / capture-only may yield blank transcript but a valid WAV clip.
                    if (text.isNotBlank() || (wav != null && wav.size > 44)) {
                        onDictationStaged?.invoke(text, wav)
                    }
                } else if (text.isNotBlank()) {
                    if (showVoiceOverlay) {
                        enterThinkingWithAck()
                    }
                    onPromptCaptured(text)
                }
            },
            onSpeechPartial = { partial ->
                if (partial.isNotBlank() && aiVoiceTranscript.isNotBlank()) {
                    // New user speech — clear prior AI line from the live overlay.
                    aiVoiceTranscript = ""
                }
                userVoiceTranscript = partial
                if ((isDictating || isTranscribingDictation) && partial.isNotBlank()) {
                    onDictationPartial?.invoke(partial)
                }
            },
            onRmsChanged = { rmsdB ->
                rmsLevel = (rmsdB + 2f).coerceIn(0f, 10f)
            },
            onError = failure@{ message ->
                if (dictationCancelled && !showVoiceOverlay) {
                    Log.i(TAG, "TEST_DICTATION_LATE_ERROR_DROPPED $message")
                    return@failure
                }
                isListening = false
                stopDictationTicker()
                if (isDictating || isTranscribingDictation) {
                    isDictating = false
                    isTranscribingDictation = false
                    audioAssistant?.autoEndpointOnSilence = { true }
                    onDictationFailed?.invoke(message)
                }
                if (showVoiceOverlay) {
                    if (org.bindx.chat.audio.SpeechInFailure.shouldShowInVoiceLoop(message)) onVoiceSpeechInFailed?.invoke(message)
                    voiceState = LiveVoiceState.LISTENING
                }
            },
        )
        audioAssistant?.sentenceHoldChars = sentenceHoldCharsProvider
        audioAssistant?.onReadAloudFailed = { message -> onReadAloudFailed?.invoke(message) }
        audioAssistant?.onPlaybackSpeedChanged = { speed, capped, streaming ->
            activePlaybackSpeed = speed
            isAutoSpeakSpeedCapped = capped
            isAutoSpeakStreaming = streaming
        }
        audioAssistant?.onPlaybackStateChanged = { state ->
            val previous = ttsPlaybackState
            ttsPlaybackState = state
            when {
                // A paused player leaves the Hub request in GENERATING. Drop that phase until resume.
                state == TtsPlaybackState.PAUSED ->
                    onHubStatusUpdate?.invoke(InferenceStatus.IDLE, InferenceStatusDetail.encode(Modality.TTS, ""))

                state == TtsPlaybackState.PLAYING && previous == TtsPlaybackState.PAUSED &&
                    audioAssistant?.synthInFlight() == true ->
                    onHubStatusUpdate?.invoke(
                        InferenceStatus.GENERATING,
                        InferenceStatusDetail.encode(Modality.TTS, ""),
                    )
            }
        }
        // stopPlayback closes the chunk inbox and does not run the utterance onDone callback.
        // Without this, the next answer keeps the flag, never opens a neural inbox, and the
        // buffered sentences finish on the platform voice (the selected Phonon voice is dropped).
        audioAssistant?.onPlaybackCancelled = {
            streamingUtterance = false
        }
        audioAssistant?.onBargeInListening = {
            streamingUtterance = false
            isListening = true
            if (showVoiceOverlay) {
                voiceState = LiveVoiceState.LISTENING
            }
            onBargeIn?.invoke()
        }
        audioAssistant?.onTranscribing = {
            isListening = false
            if (isDictating) {
                isDictating = false
                isTranscribingDictation = true
                stopDictationTicker()
            }
            if (showVoiceOverlay) {
                voiceState = LiveVoiceState.THINKING
                startTranscribeTick()
            }
        }
        audioAssistant?.onSttGettingReady = {
            isListening = false
            sttWarming = true
            if (showVoiceOverlay) {
                voiceState = LiveVoiceState.GETTING_READY
                workingHint = "Getting ready..."
            }
        }
        audioAssistant?.onSttReady = {
            isListening = true
            sttWarming = false
            if (isDictating) {
                startDictationTicker()
            }
            if (showVoiceOverlay) {
                voiceState = LiveVoiceState.LISTENING
                workingHint = ""
            }
        }
        audioAssistant?.preferHubStt = hubSttEnabled
        audioAssistant?.preferHubSttMode = hubSttMode
        audioAssistant?.preferredSttModelId = {
            preferredSttModelId()?.takeUnless { it.isBlank() || it.startsWith("platform:") }
        }
        audioAssistant?.preferCaptureOnly = preferCaptureOnly
        audioAssistant?.onHubStatusUpdate = { code, detail ->
            onHubStatusUpdate?.invoke(code, detail)
        }
    }

    /** Hub STT InferenceStatus for parking chrome (from BindX status callbacks). */
    var onHubStatusUpdate: ((statusCode: Int, detailMessage: String?) -> Unit)? = null

    /** Optional host hook (e.g. clear message-level TTS playing id). */
    var onBargeIn: (() -> Unit)? = null

    fun toggleDictation(
        isHubInstalled: Boolean,
        hasMicPermission: Boolean,
        requestPermission: () -> Unit,
    ) {
        if (showVoiceOverlay) {
            // Live Voice owns the mic while the overlay is up.
            toggleMic()
            return
        }
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return
        }
        if (!hasMicPermission) {
            requestPermission()
            return
        }
        when {
            isDictating || audioAssistant?.isHubSttRecording == true -> {
                // Stop capture; keep audio so transcription can finish (stage-for-review).
                audioAssistant?.isContinuousMode = false
                audioAssistant?.endHubUtterance()
                isListening = false
                isDictating = false
                isTranscribingDictation = true
                stopDictationTicker()
            }

            isTranscribingDictation || audioAssistant?.isHubSttBusy == true -> cancelDictationTranscription()

            else -> startDictation()
        }
    }

    /**
     * Cancel the dictation transcription (Sprint 22 Task 15, tap the pulsing transcribing mic or the status line).
     * The IPC call is cancelled (the daemon stops the worker, which restores the chat KV or closes LiteRT's
     * second conversation), the recording is thrown away, and dictation is idle at once so the user can record
     * again. The composer is not touched. A late result is dropped (see [dictationCancelled]).
     */
    fun cancelDictationTranscription() {
        dictationCancelled = true
        audioAssistant?.cancelTranscription()
        audioAssistant?.autoEndpointOnSilence = { true }
        isListening = false
        isDictating = false
        isTranscribingDictation = false
        stopDictationTicker()
        Log.i(TAG, "TEST_DICTATION_CANCELLED")
    }

    fun startDictation() {
        dictationCancelled = false
        // Gboard-style: no overlay, no barge-in, no auto-send.
        audioAssistant?.isContinuousMode = false
        // VAD gates chunk send only — mic stays open until user taps stop.
        audioAssistant?.autoEndpointOnSilence = { false }
        isDictating = true
        isTranscribingDictation = false
        dictationElapsedMs = 0L
        userVoiceTranscript = ""
        syncAuditSessionId()
        isListening = false
        audioAssistant?.startListening()
        // Platform / batch may call onSttReady immediately; streaming waits for load.
        if (audioAssistant?.isHubSttRecording == true) {
            isListening = true
            startDictationTicker()
        }
    }

    private var dictationTicker: Runnable? = null

    private fun startDictationTicker() {
        stopDictationTicker()
        val started = System.currentTimeMillis() - dictationElapsedMs
        val tick = object : Runnable {
            override fun run() {
                if (!isDictating && audioAssistant?.isHubSttRecording != true) return
                dictationElapsedMs = (System.currentTimeMillis() - started).coerceAtLeast(0L)
                mainHandler.postDelayed(this, 200L)
            }
        }
        dictationTicker = tick
        mainHandler.post(tick)
    }

    /**
     * Every way a dictation can end runs through here - finished, cancelled, refused, worker death - which is
     * why the initializing flag clears here and not beside onReady alone: a session that never became ready
     * (a pack that is not the resident one, a load that failed) would otherwise leave the composer saying
     * Initializing with a dead lane underneath it.
     */
    private fun stopDictationTicker() {
        sttWarming = false
        dictationTicker?.let { mainHandler.removeCallbacks(it) }
        dictationTicker = null
    }

    fun toggleVoiceListening(
        isHubInstalled: Boolean,
        hasMicPermission: Boolean,
        requestPermission: () -> Unit,
    ) {
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return
        }
        if (showVoiceOverlay) {
            stopVoiceMode()
        } else {
            if (hasMicPermission) {
                startVoiceMode(isHubInstalled)
            } else {
                requestPermission()
            }
        }
    }

    fun startVoiceMode(isHubInstalled: Boolean) {
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return
        }
        showVoiceOverlay = true
        // Streaming STT may take ~3s to load; show Getting ready... until onSttReady.
        voiceState = LiveVoiceState.GETTING_READY
        userVoiceTranscript = ""
        aiVoiceTranscript = ""
        workingHint = "Getting ready..."
        syncAuditSessionId()
        audioAssistant?.isContinuousMode = true
        isListening = false
        audioAssistant?.startListening()
    }

    /**
     * Voice THINKING: compact working hint only.
     * Spoken ack comes from the LLM via VOICE_MODE_SYSTEM_HINT (same Piper voice) —
     * do not play a platform-TTS "Okay." which sounds like a different speaker.
     */
    fun enterThinkingWithAck(ackPhrase: String = "Okay.") {
        stopTranscribeTick()
        voiceState = LiveVoiceState.THINKING
        workingHint = "Preparing your answer…"
        // ackPhrase retained for API compat; intentionally not spoken via platform TTS.
    }

    fun updateWorkingHint(hint: String) {
        if (showVoiceOverlay && voiceState == LiveVoiceState.THINKING) {
            workingHint = hint
        }
    }

    fun clearWorkingHint() {
        workingHint = ""
    }

    /** Immediately halt active TTS playback and cancel pending audio chunks (VOICE-04.1). */
    fun stopPlayback() {
        audioAssistant?.stopPlayback()
    }

    /** Adjusts playback speed in-place on the active player without restarting playback. */
    fun setLivePlaybackSpeed(speed: Float) {
        audioAssistant?.setLivePlaybackSpeed(speed)
    }

    fun stopVoiceMode() {
        // Stop always leaves voice mode. If Lane 4 STT is active (incl. post-barge),
        // soft-end so Final can save the user turn into chat history.
        stopTranscribeTick()
        audioAssistant?.isContinuousMode = false
        audioAssistant?.stopPlayback()
        val sttBusy = audioAssistant?.isHubSttBusy == true || audioAssistant?.isHubSttRecording == true
        if (sttBusy) {
            // Wait for the transcript and keep the turn. forceStop would throw that audio away.
            audioAssistant?.softEndHubVoiceForHistory()
        } else {
            audioAssistant?.forceStopHubVoice()
        }
        isListening = false
        showVoiceOverlay = false
        workingHint = ""
        voiceState = LiveVoiceState.LISTENING
        audioAssistant?.stopListening()
        android.util.Log.i("SpokeChat", "TEST_CHAT_VOICE_CLOSED")
    }

    fun interruptPlayback() {
        // Tap barge-in: cancel TTS, abandon player focus, immediately arm STT.
        streamingUtterance = false
        workingHint = ""
        syncAuditSessionId()
        audioAssistant?.bargeInToListen()
        isListening = true
        voiceState = LiveVoiceState.LISTENING
    }

    fun toggleMic() {
        dictationCancelled = false
        syncAuditSessionId()
        when {
            audioAssistant?.isHubSttRecording == true || isListening -> {
                // Close the live stream and keep the audio so the transcript can finish.
                audioAssistant?.endHubUtterance()
                isListening = false
                voiceState = LiveVoiceState.THINKING
                startTranscribeTick()
            }

            audioAssistant?.isHubSttBusy == true -> {
                // Already transcribing — do not reopen mic or drop the job.
                voiceState = LiveVoiceState.THINKING
                startTranscribeTick()
            }

            else -> {
                audioAssistant?.isContinuousMode = true
                isListening = true
                voiceState = LiveVoiceState.LISTENING
                workingHint = ""
                audioAssistant?.startListening()
            }
        }
    }

    fun injectStreamingSpeechFixture(wavPath: String? = null) {
        audioAssistant?.injectStreamingSpeechFixture(wavPath)
    }

    fun injectSpeechInFixture(wavPath: String, modelId: String?) {
        audioAssistant?.injectSpeechInFixture(wavPath, modelId)
    }

    fun simulateVoiceTurn(prompt: String, isHubInstalled: Boolean) {
        startVoiceMode(isHubInstalled)
        audioAssistant?.simulateVoiceTurn(prompt)
    }

    fun testHubSttTurn(phrase: String, isHubInstalled: Boolean, preferredVoice: String? = null) {
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return
        }
        // Stay in voice mode so the LLM *answer* auto-speaks (CoT never goes to TTS).
        // THINKING + no AudioRecord: overlay is not a live mic.
        showVoiceOverlay = true
        voiceState = LiveVoiceState.THINKING
        userVoiceTranscript = ""
        aiVoiceTranscript = ""
        workingHint = "Transcribing on-device…"
        isListening = false
        audioAssistant?.isContinuousMode = false
        audioAssistant?.stopSpeaking()
        audioAssistant?.stopListening()
        syncAuditSessionId()
        audioAssistant?.testHubSttFromText(phrase, preferredVoice)
    }

    /** After answer TTS: re-arm listen in live voice; tests close the overlay. */

    /** TEXT_LLM onError while voice overlay is up: show failure and re-arm listen (no THINKING freeze). */
    fun onBindXInferenceFailed(errorMessage: String) {
        stopTranscribeTick()
        workingHint = ""
        aiVoiceTranscript = VoiceInferenceFailure.overlayMessage(errorMessage)
        android.util.Log.e("SpokeChat", "TEST_CHAT_LLM_ERROR: $aiVoiceTranscript")
        if (VoiceInferenceFailure.shouldRearmListen(showVoiceOverlay, audioAssistant?.isContinuousMode == true)) {
            voiceState = LiveVoiceState.LISTENING
            isListening = true
            audioAssistant?.startListening()
        } else if (showVoiceOverlay) {
            voiceState = LiveVoiceState.LISTENING
            isListening = false
        }
    }
    fun onAnswerSpeakFinished() {
        if (showVoiceOverlay && audioAssistant?.isContinuousMode == true) {
            // AudioAssistant already re-arms mic via startListeningAfterDelay — do not
            // call startListening again (that double-opened Lane 4 and raced STT).
            // Keep aiVoiceTranscript visible until the user starts speaking again.
            stopTranscribeTick()
            workingHint = ""
            voiceState = LiveVoiceState.LISTENING
            isListening = true
        } else {
            stopVoiceMode()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var transcribeTickSec = 0
    private val transcribeTickRunnable = object : Runnable {
        override fun run() {
            transcribeTickSec++
            if (showVoiceOverlay && voiceState == LiveVoiceState.THINKING) {
                workingHint = "Transcribing on-device… ${transcribeTickSec}s"
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private fun startTranscribeTick() {
        mainHandler.removeCallbacks(transcribeTickRunnable)
        transcribeTickSec = 0
        workingHint = "Transcribing on-device…"
        mainHandler.postDelayed(transcribeTickRunnable, 1000L)
    }

    private fun stopTranscribeTick() {
        mainHandler.removeCallbacks(transcribeTickRunnable)
    }

    fun syncAuditSessionId() {
        audioAssistant?.auditSessionId = sessionIdProvider?.invoke()
    }

    fun syncAuditSessionForTest() {
        syncAuditSessionId()
    }

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        syncAuditSessionId()
        streamingUtterance = false
        workingHint = ""
        audioAssistant?.speak(text, resolveSpeakVoice(preferredVoice), onDone)
    }

    private var streamingUtterance = false
    private var lastPreferredVoice: String? = null

    fun beginStreamingSpeak(preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        syncAuditSessionId()
        streamingUtterance = true
        workingHint = ""
        voiceState = LiveVoiceState.SPEAKING
        audioAssistant?.beginStreamingSpeak(resolveSpeakVoice(preferredVoice)) {
            streamingUtterance = false
            onDone?.invoke()
        }
    }

    fun enqueueSpeak(text: String) {
        // Auto-begin if a sentence arrives before beginStreamingSpeak (race with first delta).
        // Pass a blank id so the begin call reads the picker, not a voice captured on an older turn.
        if (!streamingUtterance) {
            beginStreamingSpeak(preferredVoice = null)
        }
        audioAssistant?.enqueueSpeakChunk(text)
    }

    fun pushLivePcm(sampleRate: Int, pcm: ByteArray) {
        if (!streamingUtterance) {
            syncAuditSessionId()
            streamingUtterance = true
            workingHint = ""
            voiceState = LiveVoiceState.SPEAKING
        }
        audioAssistant?.pushLivePcm(sampleRate, pcm)
    }

    /** Blank request → the model selected now. Remembers it so a later resume still has an id. */
    private fun resolveSpeakVoice(requested: String?): String? {
        val voice = ReadAloudPolicy.speakModelId(requested, selectedTtsVoice())
            ?: lastPreferredVoice?.takeIf { it.isNotBlank() }
        if (!voice.isNullOrBlank()) lastPreferredVoice = voice
        return voice
    }

    fun endStreamingSpeak(spokenText: String? = null) {
        if (!spokenText.isNullOrBlank()) {
            audioAssistant?.prepareLiveCache(spokenText, resolveSpeakVoice(null))
        }
        audioAssistant?.finishSpeakQueue()
        // Keep streamingUtterance true until playback onDone clears it via beginStreamingSpeak callback.
    }

    val isStreamingSpeak: Boolean get() = streamingUtterance

    /** Camera and the document picker leave the activity. The overlay stays up. */
    private var holdingVoiceForCapture = false
    private var resumeVoiceAfterCapture = false
    private var wasListeningBeforeCapture = false

    fun noteLeavingForCapture() {
        if (!showVoiceOverlay) return
        holdingVoiceForCapture = true
        wasListeningBeforeCapture = isListening
        android.util.Log.i("SpokeChat", "TEST_SPOKE_07_VOICE_HELD")
    }

    fun cancelLeavingForCapture() {
        holdingVoiceForCapture = false
        resumeVoiceAfterCapture = false
        wasListeningBeforeCapture = false
    }

    fun resumeAfterCapture() {
        val resume = resumeVoiceAfterCapture || holdingVoiceForCapture
        val listen = wasListeningBeforeCapture
        holdingVoiceForCapture = false
        resumeVoiceAfterCapture = false
        wasListeningBeforeCapture = false
        if (!resume || !showVoiceOverlay) return
        android.util.Log.i("SpokeChat", "TEST_SPOKE_07_VOICE_RESUMED listen=$listen")
        if (!listen) return
        audioAssistant?.isContinuousMode = true
        voiceState = LiveVoiceState.LISTENING
        isListening = true
        audioAssistant?.startListening()
    }

    fun onPause() {
        if (audioAssistant?.isHubSttBusy == true) return
        audioAssistant?.pause()
        isListening = false
        if (showVoiceOverlay) {
            voiceState = LiveVoiceState.LISTENING
        }
    }

    fun onStop() {
        if (holdingVoiceForCapture && showVoiceOverlay) {
            holdingVoiceForCapture = false
            resumeVoiceAfterCapture = true
            isListening = false
            return
        }
        if (audioAssistant?.isHubSttBusy == true) {
            audioAssistant?.endHubUtterance()
            isListening = false
            return
        }
        stopVoiceMode()
    }

    fun release() {
        audioAssistant?.release()
    }
}
