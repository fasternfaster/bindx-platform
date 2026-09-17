package org.bindx.chat.viewmodel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.bindx.client.BindXClient
import org.bindx.chat.audio.AudioAssistant
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.ui.components.LiveVoiceState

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

    var audioAssistant: AudioAssistant? = null
        private set

    var ttsPlaybackState by mutableStateOf(TtsPlaybackState.IDLE)
        private set

    /** Current Spoke Chat conversation id for Hub audit linkage (TEXT_LLM + TTS). */
    private var sessionIdProvider: (() -> String?)? = null

    fun initialize(
        hubClientProvider: (() -> BindXClient?)? = null,
        sessionIdProvider: (() -> String?)? = null,
        hubSttEnabled: () -> Boolean = { true },
        onPromptCaptured: (String) -> Unit
    ) {
        this.sessionIdProvider = sessionIdProvider
        audioAssistant = AudioAssistant(
            context = context,
            hubClientProvider = hubClientProvider,
            onSpeechResult = { text ->
                isListening = false
                userVoiceTranscript = text
                if (text.isNotBlank()) {
                    if (showVoiceOverlay) {
                        enterThinkingWithAck()
                    }
                    onPromptCaptured(text)
                }
            },
            onSpeechPartial = { partial ->
                userVoiceTranscript = partial
            },
            onRmsChanged = { rmsdB ->
                rmsLevel = (rmsdB + 2f).coerceIn(0f, 10f)
            },
            onError = { _ ->
                isListening = false
                if (showVoiceOverlay) {
                    voiceState = LiveVoiceState.LISTENING
                }
            }
        )
        audioAssistant?.onPlaybackStateChanged = { state ->
            ttsPlaybackState = state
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
            if (showVoiceOverlay) {
                voiceState = LiveVoiceState.THINKING
                startTranscribeTick()
            }
        }
        audioAssistant?.preferHubStt = hubSttEnabled
    }

    /** Optional host hook (e.g. clear message-level TTS playing id). */
    var onBargeIn: (() -> Unit)? = null

    fun toggleVoiceListening(
        isHubInstalled: Boolean,
        hasMicPermission: Boolean,
        requestPermission: () -> Unit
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
        voiceState = LiveVoiceState.LISTENING
        userVoiceTranscript = ""
        aiVoiceTranscript = ""
        workingHint = ""
        syncAuditSessionId()
        audioAssistant?.isContinuousMode = true
        isListening = true
        audioAssistant?.startListening()
    }

    /**
     * Voice THINKING: compact working hint only.
     * Spoken ack comes from the LLM via VOICE_MODE_SYSTEM_HINT (same Piper voice) ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â
     * do not play a platform-TTS "Okay." which sounds like a different speaker.
     */
    fun enterThinkingWithAck(ackPhrase: String = "Okay.") {
        stopTranscribeTick()
        voiceState = LiveVoiceState.THINKING
        workingHint = "Preparing your answerÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦"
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

    fun stopVoiceMode() {
        if (audioAssistant?.isHubSttBusy == true) {
            audioAssistant?.endHubUtterance()
            isListening = false
            voiceState = LiveVoiceState.THINKING
            startTranscribeTick()
            return
        }
        stopTranscribeTick()
        audioAssistant?.isContinuousMode = false
        audioAssistant?.stopSpeaking()
        isListening = false
        showVoiceOverlay = false
        workingHint = ""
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
        syncAuditSessionId()
        when {
            audioAssistant?.isHubSttRecording == true || isListening -> {
                audioAssistant?.endHubUtterance()
                isListening = false
                voiceState = LiveVoiceState.THINKING
                startTranscribeTick()
            }
            audioAssistant?.isHubSttBusy == true -> {
                // Already transcribing ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â do not reopen mic or drop the job.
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
        workingHint = "Transcribing on-deviceÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦"
        isListening = false
        audioAssistant?.isContinuousMode = false
        audioAssistant?.stopSpeaking()
        audioAssistant?.stopListening()
        syncAuditSessionId()
        audioAssistant?.testHubSttFromText(phrase, preferredVoice)
    }

    /** After answer TTS: re-arm listen in live voice; tests close the overlay. */
    fun onAnswerSpeakFinished() {
        if (showVoiceOverlay && audioAssistant?.isContinuousMode == true) {
            stopTranscribeTick()
            workingHint = ""
            aiVoiceTranscript = ""
            voiceState = LiveVoiceState.LISTENING
            isListening = true
            audioAssistant?.startListening()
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
                workingHint = "Transcribing on-deviceÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ ${transcribeTickSec}s"
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private fun startTranscribeTick() {
        mainHandler.removeCallbacks(transcribeTickRunnable)
        transcribeTickSec = 0
        workingHint = "Transcribing on-deviceÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦"
        mainHandler.postDelayed(transcribeTickRunnable, 1000L)
    }

    private fun stopTranscribeTick() {
        mainHandler.removeCallbacks(transcribeTickRunnable)
    }

    private fun syncAuditSessionId() {
        audioAssistant?.auditSessionId = sessionIdProvider?.invoke()
    }

    fun syncAuditSessionForTest() {
        syncAuditSessionId()
    }

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        syncAuditSessionId()
        streamingUtterance = false
        if (preferredVoice != null) lastPreferredVoice = preferredVoice
        workingHint = ""
        audioAssistant?.speak(text, preferredVoice ?: lastPreferredVoice, onDone)
    }

    private var streamingUtterance = false
    private var lastPreferredVoice: String? = null

    fun beginStreamingSpeak(preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        syncAuditSessionId()
        streamingUtterance = true
        if (preferredVoice != null) lastPreferredVoice = preferredVoice
        workingHint = ""
        voiceState = LiveVoiceState.SPEAKING
        audioAssistant?.beginStreamingSpeak(preferredVoice ?: lastPreferredVoice) {
            streamingUtterance = false
            onDone?.invoke()
        }
    }

    fun enqueueSpeak(text: String) {
        // Auto-begin if a sentence arrives before beginStreamingSpeak (race with first delta).
        if (!streamingUtterance) {
            beginStreamingSpeak(preferredVoice = lastPreferredVoice)
        }
        audioAssistant?.enqueueSpeakChunk(text)
    }

    fun endStreamingSpeak() {
        audioAssistant?.finishSpeakQueue()
        // Keep streamingUtterance true until playback onDone clears it via beginStreamingSpeak callback.
    }

    val isStreamingSpeak: Boolean get() = streamingUtterance

    fun onPause() {
        if (audioAssistant?.isHubSttBusy == true) return
        audioAssistant?.pause()
        isListening = false
        if (showVoiceOverlay) {
            voiceState = LiveVoiceState.LISTENING
        }
    }

    fun onStop() {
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
