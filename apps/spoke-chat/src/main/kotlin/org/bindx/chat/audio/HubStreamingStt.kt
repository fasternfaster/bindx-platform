package org.bindx.chat.audio

import android.content.Context
import android.util.Log
import org.bindx.audio.duplex.PcmRingBuffer
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.pcmRms
import org.bindx.audio.duplex.shortsToLeBytes
import org.bindx.audio.duplex.silencePadBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.AudioStreamEvent
import org.bindx.client.BindXClient
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.client.vad.SileroVad
import org.bindx.client.vad.SileroVadGate
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest

/**
 * Sherpa streaming STT on the VoIP mic (HubSttMode.STREAMING).
 * Extracted from [AudioAssistant] for INFRA-03 — behavior unchanged.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class HubStreamingStt(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hubClientProvider: (() -> BindXClient?)?,
    private val host: Host,
) {
    interface Host {
        val auditSessionId: String?
        var hubRecording: Boolean
        var hubDiscarded: Boolean
        var speechStartTime: Long
        var bargePreroll: ShortArray?
        var bargeConfirmText: String?
        fun clearBargeRing()
        fun onError(message: String)
        fun onSpeechPartial(text: String)
        fun onSpeechResult(text: String)
        /** STT worker/model loading — UI should show Getting ready... (no mic yet). */
        fun onSttGettingReady()
        /** STT ready — open mic / accept speech. */
        fun onSttReady()
        /** IPC-01.2-ish phases mirrored into parking (Ready←WARMING, Partial←GENERATING). */
        fun onHubStatusUpdate(statusCode: Int, detailMessage: String?) {}
        fun discardHubSttRecord()
        fun stopListeningInternal()
        fun destroyWarmedSpeechRecognizer()
        fun ensureVoipSession(): VoipSessionManager?
        fun voipSession(): VoipSessionManager?
        fun hubSttAvailable(): Boolean
        fun startBatchListening()
        fun startPlatformListening()
        fun beginSttCapture()
        fun appendSttPcm(bytes: ByteArray)
        /** Hold-for-review dictation: VAD gates chunk send only; never auto-closes the mic. */
        fun autoEndpointOnSilence(): Boolean = true
        fun onRms(level: Float) {}
        fun finalizeSttCaptureWav(): ByteArray? = null
    }

    private val TAG = "SpokeAudioAssistant"
    internal var streamJob: Job? = null
    internal var pcmChannel: Channel<ByteArray>? = null

    @Volatile internal var utteranceDelivered: Boolean = false

    @Volatile internal var lastPartial: String? = null

    /**
     * Step 2.6 streaming path: VoIP post-AEC PCM → Silero gate → BindXClient.streamAudioEvents (Sherpa).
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
            try {
                vad.close()
            } catch (_: Exception) {}
        }
    }

    fun start() {
        utteranceDelivered = false
        lastPartial = null
        host.discardHubSttRecord()
        stop()
        host.stopListeningInternal()
        host.destroyWarmedSpeechRecognizer()
        val session = host.ensureVoipSession()
        if (session == null || !session.isOpen) {
            Log.e(TAG, "Streaming Hub STT: VoIP session failed; falling back to batch if available")
            if (host.hubSttAvailable()) {
                host.startBatchListening()
            } else {
                Log.w(TAG, "Streaming Hub STT VoIP failed and Hub STT unavailable; degrading to platform SpeechRecognizer")
                host.startPlatformListening()
            }
            // Leave Getting ready... — batch/platform mic is live.
            scope.launch(Dispatchers.Main) { host.onSttReady() }
            return
        }
        // Getting-ready phase: do NOT arm mic or push chunks until STT onReady.
        host.hubDiscarded = false
        host.hubRecording = false
        host.speechStartTime = System.currentTimeMillis()
        scope.launch(Dispatchers.Main) {
            host.onSttGettingReady()
            host.onHubStatusUpdate(
                InferenceStatus.LOADING_WEIGHTS,
                InferenceStatusDetail.encode(Modality.STT, ""),
            )
        }
        val opened = Channel<ByteArray>(capacity = Channel.BUFFERED)
        pcmChannel = opened
        val prerollRaw = host.bargePreroll ?: ShortArray(0)
        val fromBargeListen = host.bargeConfirmText != null || prerollRaw.isNotEmpty()
        host.bargePreroll = null
        host.clearBargeRing()
        VoiceCapture.ensureTurn(context, host.auditSessionId ?: "")
        VoiceCapture.event(
            "stt_arm",
            mapOf(
                "delayMs" to BARGE_IN_ARM_STT_DELAY_MS,
                "prerollRawSamples" to prerollRaw.size,
                "gatedUntilReady" to true,
            ),
        )
        streamJob = scope.launch(Dispatchers.IO) {
            val client = hubClientProvider?.invoke()
            if (client == null) {
                host.hubRecording = false
                withContext(Dispatchers.Main) { host.onError("BindXClient not bound") }
                return@launch
            }
            val continuousCapture = !host.autoEndpointOnSilence()
            // Hold-for-review does not need Silero; continuous PCM streams until user stop.
            val vad = if (continuousCapture) {
                null
            } else {
                try {
                    SileroVad.create(context.applicationContext)
                } catch (e: Exception) {
                    Log.e(TAG, "SileroVad open failed for streaming STT: ${e.message}", e)
                    host.hubRecording = false
                    withContext(Dispatchers.Main) { host.onError(e.message ?: "Silero VAD failed") }
                    return@launch
                }
            }
            val gate = if (vad != null) {
                SileroVadGate(
                    vad,
                    // Be sure the user stopped: long hangover so last syllable is not clipped.
                    endHangoverMs = if (fromBargeListen) 1500L else 1200L,
                ).also { it.markTtsPlaying(false) }
            } else {
                null
            }
            var sawSpeech = false
            var firstPartialAt = -1L
            var energySilenceMs = 0
            var onsetAt = System.currentTimeMillis()
            val minUtteranceMs = if (fromBargeListen) 2500L else 1500L
            var micArmed = false
            fun closeStreamingUtterance(reason: String) {
                if (!host.hubRecording) return
                host.hubRecording = false
                session.onPcmCaptured = null
                val padSamples = (BARGE_IN_SAMPLE_RATE * HUB_STT_TRAILING_PAD_MS / 1000).toInt().coerceAtLeast(0)
                if (padSamples > 0) {
                    val pad = ShortArray(padSamples)
                    val padBytes = shortsToLeBytes(pad)
                    host.appendSttPcm(padBytes)
                    VoiceCapture.appendLane4Pcm(padBytes)
                    opened.trySend(padBytes)
                }
                // Persist clip for hold-for-review / Inspector playback before PCM channel closes.
                host.finalizeSttCaptureWav()
                Log.i(TAG, "Streaming STT close ($reason) padMs=$HUB_STT_TRAILING_PAD_MS")
                opened.close()
            }
            val onsetLookback = PcmRingBuffer(BARGE_IN_SAMPLE_RATE * HUB_STT_ONSET_LOOKBACK_MS / 1000)
            var onsetSeeded = prerollRaw.isNotEmpty() // barge preroll already carries onset
            fun armMicAfterReady() {
                if (micArmed) return
                micArmed = true
                host.beginSttCapture()
                host.hubRecording = true
                onsetAt = System.currentTimeMillis()
                // Leading silence so Sherpa does not drop the first word — only after ready.
                run {
                    val lead = silencePadBytes(HUB_STT_LEADING_PAD_MS)
                    if (lead.isNotEmpty()) {
                        host.appendSttPcm(lead)
                        VoiceCapture.appendLane4Pcm(lead)
                        opened.trySend(lead)
                    }
                }
                if (prerollRaw.isNotEmpty()) {
                    // Barge path already includes live bridge speech — do not speech-gate again (chops mid-phrase).
                    val speechPreroll = if (fromBargeListen || continuousCapture) prerollRaw else speechGatedPreroll(prerollRaw)
                    if (speechPreroll.isNotEmpty()) {
                        val bytes = shortsToLeBytes(speechPreroll)
                        host.appendSttPcm(bytes)
                        opened.trySend(bytes)
                        VoiceCapture.writeWav("barge_preroll_gated.wav", bytes)
                        VoiceCapture.appendLane4Pcm(bytes)
                        VoiceCapture.event(
                            "preroll_prepend",
                            mapOf(
                                "samples" to speechPreroll.size,
                                "rawSamples" to prerollRaw.size,
                                "fromBarge" to fromBargeListen,
                            ),
                        )
                        Log.i(
                            TAG,
                            "Streaming Hub STT prepended speech preroll samples=${speechPreroll.size} (raw=${prerollRaw.size} fromBarge=$fromBargeListen)",
                        )
                    } else {
                        VoiceCapture.event("preroll_gated_empty", mapOf("rawSamples" to prerollRaw.size))
                        Log.i(TAG, "Streaming Hub STT preroll empty after speech gate (raw=${prerollRaw.size})")
                    }
                }
                // Hold-for-review: continuousCapture (outer) — VAD off; Sherpa handles silence.
                session.onPcmCaptured = pcm@{ samples, n ->
                    if (!host.hubRecording || host.hubDiscarded || n <= 0) return@pcm
                    val chunk = if (n == samples.size) samples else samples.copyOf(n)
                    val frameMs = chunk.size * 1000 / BARGE_IN_SAMPLE_RATE
                    val rms = pcmRms(chunk, chunk.size)
                    // Immediate level meter; quieter speech still moves the waveform.
                    val rmsUi = ((rms / 1200.0).toFloat() * 8f).coerceIn(0f, 10f) - 2f
                    host.onRms(rmsUi)
                    onsetLookback.push(chunk, chunk.size)
                    if (continuousCapture) {
                        sawSpeech = true
                        energySilenceMs = 0
                        if (!onsetSeeded) {
                            onsetSeeded = true
                            val look = onsetLookback.snapshot()
                            if (look.isNotEmpty()) {
                                val lookBytes = shortsToLeBytes(look)
                                host.appendSttPcm(lookBytes)
                                VoiceCapture.appendLane4Pcm(lookBytes)
                                opened.trySend(lookBytes)
                                Log.i(TAG, "Streaming STT continuous onset lookback samples=${look.size}")
                            }
                        }
                        val bytes = shortsToLeBytes(chunk)
                        host.appendSttPcm(bytes)
                        VoiceCapture.appendLane4Pcm(bytes)
                        if (!opened.trySend(bytes).isSuccess) {
                            Log.w(TAG, "Streaming STT PCM channel full; dropping frame")
                        }
                        return@pcm
                    }
                    val forward = gate!!.acceptPcm16(chunk)
                    if (forward) {
                        sawSpeech = true
                        if (rms < HUB_STT_SPEECH_RMS) {
                            energySilenceMs += frameMs
                        } else {
                            energySilenceMs = 0
                        }
                        // Hangover quiet: wait on Silero timer but do NOT write silence into STT/WAV.
                        val writeAudio = rms >= HUB_STT_SPEECH_RMS || !onsetSeeded
                        if (writeAudio) {
                            if (!onsetSeeded) {
                                onsetSeeded = true
                                val look = onsetLookback.snapshot()
                                if (look.isNotEmpty()) {
                                    val lookBytes = shortsToLeBytes(look)
                                    host.appendSttPcm(lookBytes)
                                    VoiceCapture.appendLane4Pcm(lookBytes)
                                    opened.trySend(lookBytes)
                                    Log.i(TAG, "Streaming STT onset lookback samples=${look.size}")
                                }
                            } else {
                                val bytes = shortsToLeBytes(chunk)
                                host.appendSttPcm(bytes)
                                VoiceCapture.appendLane4Pcm(bytes)
                                if (!opened.trySend(bytes).isSuccess) {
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
                    } else if (sawSpeech && gate!!.stats.chunksForwarded > 0) {
                        energySilenceMs = 0
                        if (System.currentTimeMillis() - onsetAt < minUtteranceMs) {
                            return@pcm
                        }
                        closeStreamingUtterance("silero_hangover")
                    }
                }
                Log.i(TAG, "Streaming Hub STT listening on VoIP+Silero (post-ready)")
                scope.launch(Dispatchers.Main) { host.onSttReady() }
            }
            try {
                var seq = 0L
                // After silence hangover closes the PCM channel, emit explicit isLast so Runtime finalizes.
                val chunkFlow = kotlinx.coroutines.flow.flow {
                    for (bytes in opened) {
                        emit(
                            AudioChunk(
                                pcmData = bytes,
                                sequenceNumber = seq++,
                                timestampMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                    emit(
                        AudioChunk(
                            pcmData = ByteArray(0),
                            isLast = true,
                            sequenceNumber = seq++,
                            timestampMs = System.currentTimeMillis(),
                        ),
                    )
                }

                val request = InferenceRequest(
                    requestId = java.util.UUID.randomUUID().toString(),
                    sessionId = host.auditSessionId,
                    prompt = "",
                    modality = Modality.STT,
                    executionMode = ExecutionMode.INTERACTIVE,
                )
                client.streamAudioEvents(chunkFlow, request).collect { event ->
                    when (event) {
                        is AudioStreamEvent.Ready -> {
                            Log.i(TAG, "Streaming Hub STT ready - arming mic")
                            VoiceCapture.event("stt_ready")
                            withContext(Dispatchers.Main) {
                                host.onHubStatusUpdate(
                                    InferenceStatus.WARMING_UP,
                                    InferenceStatusDetail.encode(Modality.STT, ""),
                                )
                            }
                            armMicAfterReady()
                        }
                        is AudioStreamEvent.PartialToken -> {
                            if (event.text.isNotBlank()) {
                                lastPartial = event.text.trim()
                                if (firstPartialAt < 0) {
                                    firstPartialAt = System.currentTimeMillis()
                                    Log.i(
                                        TAG,
                                        "TEST_STT_PARTIAL_LATENCY: durationMs=${firstPartialAt - onsetAt}",
                                    )
                                    withContext(Dispatchers.Main) {
                                        host.onHubStatusUpdate(
                                            InferenceStatus.GENERATING,
                                            InferenceStatusDetail.encode(Modality.STT, ""),
                                        )
                                    }
                                }
                                VoiceCapture.event("partial", mapOf("text" to event.text))
                                withContext(Dispatchers.Main) { host.onSpeechPartial(event.text) }
                            }
                        }

                        is AudioStreamEvent.FinalTranscript -> {
                            host.hubRecording = false
                            host.finalizeSttCaptureWav()
                            val streamed = event.text.trim()
                            val confirmSeed = host.bargeConfirmText?.trim().orEmpty()
                            host.bargeConfirmText = null
                            val merged = when {
                                streamed.isBlank() -> confirmSeed
                                confirmSeed.isBlank() -> streamed
                                streamed.startsWith(confirmSeed, ignoreCase = true) -> streamed
                                else -> (confirmSeed + " " + streamed).trim()
                            }
                            // If Final is a clipped prefix of the live partial, keep the richer partial.
                            val partial = lastPartial?.trim().orEmpty()
                            val text = when {
                                partial.isEmpty() -> merged
                                merged.isBlank() -> partial
                                partial.startsWith(merged, ignoreCase = true) && partial.length > merged.length -> partial
                                merged.startsWith(partial, ignoreCase = true) -> merged
                                partial.split(Regex("\\s+")).size >= merged.split(Regex("\\s+")).size + 2 -> partial
                                else -> merged
                            }
                            lastPartial = null
                            Log.i(TAG, "Streaming Hub STT final: '${text.take(80)}'")
                            VoiceCapture.event("final", mapOf("text" to text, "confirmSeed" to confirmSeed))
                            VoiceCapture.endTurn(context, "final")
                            if (text.isNotBlank()) {
                                withContext(Dispatchers.Main) {
                                    host.onHubStatusUpdate(InferenceStatus.IDLE, InferenceStatusDetail.encode(Modality.STT, ""))
                                    utteranceDelivered = true
                                    host.onSpeechPartial(text)
                                    host.onSpeechResult(text)
                                }
                            } else {
                                withContext(Dispatchers.Main) {
                                    host.onHubStatusUpdate(InferenceStatus.IDLE, InferenceStatusDetail.encode(Modality.STT, ""))
                                    host.onError("No speech recognized.")
                                }
                            }
                        }

                        is AudioStreamEvent.Error -> {
                            host.hubRecording = false
                            Log.e(TAG, "Streaming Hub STT error ${event.code}: ${event.message}")
                            VoiceCapture.event(
                                "stt_error",
                                mapOf("code" to event.code, "message" to event.message),
                            )
                            VoiceCapture.endTurn(context, "error")
                            withContext(Dispatchers.Main) {
                                host.onHubStatusUpdate(InferenceStatus.IDLE, InferenceStatusDetail.encode(Modality.STT, ""))
                                host.onError(event.message.ifBlank { "Hub streaming STT failed." })
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Streaming Hub STT failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    host.onError(e.message ?: "Hub streaming STT failed.")
                }
            } finally {
                session.onPcmCaptured = null
                try {
                    vad?.close()
                } catch (_: Exception) {}
                host.hubRecording = false
                try {
                    opened.close()
                } catch (_: Exception) {}
                VoiceCapture.event("stt_stop")
                VoiceCapture.endTurn(context, "stream_closed")
                Log.i(TAG, "TEST_SPEECH_RECOGNIZER_INVOCATIONS: 0")
            }
        }
    }

    fun stop() {
        host.hubRecording = false
        streamJob?.cancel()
        streamJob = null
        try {
            pcmChannel?.close()
        } catch (_: Exception) {}
        pcmChannel = null
        try {
            host.voipSession()?.onPcmCaptured = null
        } catch (_: Exception) {}
    }

    private companion object {
        private const val BARGE_IN_ARM_STT_DELAY_MS = AudioAssistant.BARGE_IN_ARM_STT_DELAY_MS
        private const val BARGE_IN_SAMPLE_RATE = AudioAssistant.BARGE_IN_SAMPLE_RATE
        private const val HUB_STT_LEADING_PAD_MS = AudioAssistant.HUB_STT_LEADING_PAD_MS
        private const val HUB_STT_TRAILING_PAD_MS = AudioAssistant.HUB_STT_TRAILING_PAD_MS
        private const val HUB_STT_ONSET_LOOKBACK_MS = AudioAssistant.HUB_STT_ONSET_LOOKBACK_MS
        private const val HUB_STT_ENERGY_END_MS = AudioAssistant.HUB_STT_ENERGY_END_MS
        private const val HUB_STT_SPEECH_RMS = AudioAssistant.HUB_STT_SPEECH_RMS
    }
}
