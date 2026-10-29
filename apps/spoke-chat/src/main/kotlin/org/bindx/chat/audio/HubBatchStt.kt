package org.bindx.chat.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.audio.duplex.pcmRms
import org.bindx.audio.duplex.shortsToLeBytes
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

/**
 * Batch Hub STT: record one utterance, then Whisper via `streamEvents(STT)`.
 * Streaming Sherpa lives in [HubStreamingStt]. Extracted from [AudioAssistant] for INFRA-03.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class HubBatchStt(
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
        fun bargeRingSnapshot(): ShortArray
        fun clearBargeRing()
        fun releaseBargeRecord()
        fun onError(message: String)
        fun onSpeechPartial(text: String)
        fun onSpeechResult(text: String)
        fun onTranscribing()
        fun onRms(level: Float)
        fun postToMain(block: () -> Unit)
        fun discardHubSttRecord()
        fun stopListeningInternal()
        fun beginSttCapture()
        fun appendSttPcm(bytes: ByteArray)
        fun finalizeSttCaptureWav(): ByteArray?
        fun captureHasPcm(): Boolean
        fun preferredSttModelId(): String? = null

        /** When false, keep recording until user stop or max duration (dictation). */
        fun autoEndpointOnSilence(): Boolean = true

        /** IPC-01.2 Hub InferenceStatus for parking chrome (LOADING/WARMING/GENERATING/IDLE). */
        fun onHubStatusUpdate(statusCode: Int, detailMessage: String?) {}
    }

    private val TAG = "SpokeAudioAssistant"

    /** In-flight mic capture. [discardHubSttRecord] cancels this and leaves a running Whisper job alone. */
    internal var listenJob: Job? = null

    /** In-flight Whisper STT. Not cancelled when the mic stops. */
    internal var transcribeJob: Job? = null

    /** Ticket of the running transcription; [cancelTranscription] retires it so late results are dropped. */
    internal val gate = TranscriptionGate()

    /**
     * Cancel the running transcription (Whisper batch or linked speech-in) from the main thread. The ticket is
     * retired first, so nothing this transcription posts afterwards reaches the host. Cancelling the job closes
     * the streamEvents flow, and the SDK sends cancelInference(requestId) to the daemon, which stops the
     * worker's generation. Returns true when a transcription was running.
     */
    fun cancelTranscription(): Boolean {
        val wasRunning = gate.cancel()
        host.hubDiscarded = true
        host.hubRecording = false
        listenJob?.cancel()
        listenJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        host.onHubStatusUpdate(0, null)
        Log.i(TAG, "TEST_STT_THROWAWAY_CANCELLED wasRunning=$wasRunning")
        return wasRunning
    }

    /** Post [block] on the main thread only if [ticket] is still live (null: not gated). */
    private suspend fun deliver(ticket: Long?, block: () -> Unit) = withContext(Dispatchers.Main) {
        if (ticket == null || gate.admits(ticket)) {
            if (ticket != null) gate.close(ticket)
            block()
        } else {
            Log.i(TAG, "TEST_STT_LATE_RESULT_DROPPED ticket=$ticket")
        }
    }

    /**
     * Record a full utterance on a private AudioRecord, then transcribe it.
     * [HubStreamingStt.start] is the live Sherpa path; this is the Whisper fallback.
     */

    /**
     * Hold-for-review / linked multimodal speech-in: continuous PCM until user stop.
     * No Whisper — stages dictation.wav for Gemma (or Inspector) without platform STT.
     * Platform SpeechRecognizer auto-endpoints early and often yields empty WAV.
     */
    fun startCaptureOnly(transcribeWithLinkedModel: Boolean) {
        host.discardHubSttRecord()
        host.stopListeningInternal()
        val preroll = host.bargePreroll ?: host.bargeRingSnapshot()
        host.bargePreroll = null
        host.clearBargeRing()
        host.releaseBargeRecord()
        host.beginSttCapture()
        if (preroll.isNotEmpty()) {
            host.appendSttPcm(shortsToLeBytes(preroll))
            Log.i(TAG, "Capture-only prepended preroll ${preroll.size} samples")
        }
        host.hubDiscarded = false
        host.hubRecording = true
        host.speechStartTime = System.currentTimeMillis()
        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val heard = recordHubUtterance(continuous = true)
                if (host.hubDiscarded || !isActive) return@launch
                val wav = host.finalizeSttCaptureWav()
                host.hubRecording = false
                withContext(Dispatchers.Main) { host.onTranscribing() }
                val ok = wav != null && wav.size > 44
                val dur = (System.currentTimeMillis() - host.speechStartTime).coerceAtLeast(1L)
                Log.i(TAG, "Capture-only done heard=$heard wav=${wav?.size ?: 0}B dur=${dur}ms")
                if (ok && transcribeWithLinkedModel) {
                    // Integrated speech-in: the recording goes by itself to the linked text model for a transcript.
                    transcribeLinked(wav!!, dur)
                    return@launch
                }
                submitCaptureOnlyAudit(wav, ok, dur)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        // Blank transcript: composer keeps typed text; WAV stages via consumeLastCaptureWav.
                        host.onSpeechResult("")
                    } else {
                        host.onError("No speech audio captured.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.hubRecording = false
                Log.e(TAG, "Capture-only failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    host.onError(e.message ?: "Dictation capture failed.")
                }
            }
        }
    }

    fun start() {
        host.discardHubSttRecord()
        host.stopListeningInternal()
        val preroll = host.bargePreroll ?: host.bargeRingSnapshot()
        host.bargePreroll = null
        host.clearBargeRing()
        host.releaseBargeRecord()
        host.beginSttCapture()
        if (preroll.isNotEmpty()) {
            host.appendSttPcm(shortsToLeBytes(preroll))
            Log.i(TAG, "Hub STT prepended preroll ${preroll.size} samples")
        }
        host.hubDiscarded = false
        host.hubRecording = true
        host.speechStartTime = System.currentTimeMillis()
        // Dictation / VAD-off: keep full hold duration until user stop (same as Sherpa continuous).
        val continuous = !host.autoEndpointOnSilence()
        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val heard = recordHubUtterance(continuous = continuous)
                if (host.hubDiscarded || !isActive) return@launch
                val wav = host.finalizeSttCaptureWav()
                host.hubRecording = false
                if (wav == null || wav.size <= 44) {
                    Log.w(TAG, "Hub STT captured empty WAV (heard=$heard continuous=$continuous)")
                    withContext(Dispatchers.Main) {
                        host.onError("No speech recognized.")
                    }
                    return@launch
                }
                val payload = "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
                withContext(Dispatchers.Main) { host.onTranscribing() }
                transcribeJob = scope.launch(Dispatchers.IO) {
                    transcribe(payload, fromTest = false, partialOnly = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.hubRecording = false
                Log.e(TAG, "Hub STT listen failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    host.onError(e.message ?: "Hub speech recognition failed.")
                }
            }
        }
    }

    /**
     * Record PCM into [host] until user stop (continuous) or energy silence (live).
     *
     * Uses [MediaRecorder.AudioSource.MIC] — not VOICE_RECOGNITION — because OEM recognition
     * sources often hardware-endpoint or starve the buffer after ~1s when no SpeechRecognizer
     * is attached (Whisper batch + linked Gemma capture-only).
     */
    private fun recordHubUtterance(continuous: Boolean): Boolean {
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(BARGE_IN_SAMPLE_RATE, channelConfig, encoding)
        if (minBuf <= 0) {
            Log.w(TAG, "Hub STT AudioRecord minBuf invalid: $minBuf")
            return false
        }
        val bufBytes = (minBuf * 2).coerceAtLeast(BARGE_IN_SAMPLE_RATE / 5 * 2) // ≥100ms
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                BARGE_IN_SAMPLE_RATE,
                channelConfig,
                encoding,
                bufBytes,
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
            try {
                record.release()
            } catch (_: Exception) {}
            return false
        }
        val buf = ShortArray((bufBytes / 2).coerceAtLeast(320))
        var heardSpeech = host.captureHasPcm()
        var signaledSpeech = heardSpeech
        var silenceMs = 0
        var consecutiveErrors = 0
        val started = System.currentTimeMillis()
        try {
            record.startRecording()
            Log.i(
                TAG,
                "Hub STT AudioRecord listening continuous=$continuous source=MIC",
            )
            while (host.hubRecording && !Thread.currentThread().isInterrupted) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 8) {
                        Log.w(TAG, "Hub STT AudioRecord read failed repeatedly (n=$n); ending capture")
                        break
                    }
                    continue
                }
                consecutiveErrors = 0
                host.appendSttPcm(shortsToLeBytes(buf.copyOf(n)))
                val rms = pcmRms(buf, n)
                val rmsUi = ((rms / 1200.0).toFloat() * 8f).coerceIn(0f, 10f) - 2f
                host.postToMain { host.onRms(rmsUi) }
                val frameMs = n * 1000 / BARGE_IN_SAMPLE_RATE
                val elapsed = System.currentTimeMillis() - started
                if (rms >= HUB_STT_SPEECH_RMS) {
                    heardSpeech = true
                    silenceMs = 0
                    if (!signaledSpeech) {
                        signaledSpeech = true
                        host.postToMain { host.onSpeechPartial("…") }
                    }
                } else if (!continuous && heardSpeech) {
                    silenceMs += frameMs
                    if (silenceMs >= HUB_STT_SILENCE_END_MS) {
                        Log.i(TAG, "Hub STT silence endpoint after ${elapsed}ms")
                        break
                    }
                } else if (!continuous && !heardSpeech && elapsed >= HUB_STT_NO_SPEECH_MS) {
                    Log.i(TAG, "Hub STT no-speech timeout ${elapsed}ms")
                    break
                }
                // Continuous (dictation / linked): never silence-endpoint — only user stop or max.
                if (elapsed >= HUB_STT_MAX_MS) {
                    Log.i(TAG, "Hub STT max utterance ${elapsed}ms continuous=$continuous")
                    break
                }
            }
            val held = System.currentTimeMillis() - started
            Log.i(TAG, "Hub STT record loop end continuous=$continuous held=${held}ms heard=$heardSpeech")
        } catch (e: Exception) {
            Log.w(TAG, "Hub STT record loop: ${e.message}")
        } finally {
            try {
                record.stop()
            } catch (_: Exception) {}
            try {
                record.release()
            } catch (_: Exception) {}
        }
        return heardSpeech || continuous
    }

    suspend fun transcribe(dataUri: String, fromTest: Boolean, partialOnly: Boolean = false) {
        val ticket = if (partialOnly) null else gate.open()
        val client = hubClientProvider?.invoke()
        if (client == null) {
            if (partialOnly) return
            val msg = "BindXClient not bound"
            Log.e(TAG, "TEST_CHAT_STT_FAILED: $msg")
            deliver(ticket) { host.onError(msg) }
            return
        }
        val session = host.auditSessionId
        val t0 = System.currentTimeMillis()
        val buf = StringBuilder()
        var failed: String? = null
        var sawToken = false
        try {
            // streamEvents (not token-only prompt) so LOADING/WARMING/GENERATING reach parking chrome.
            val request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                sessionId = session,
                prompt = dataUri,
                modality = Modality.STT,
                preferredModelId = host.preferredSttModelId(),
                executionMode = ExecutionMode.INTERACTIVE,
                allowCloudFallback = false,
                textParams = TextGenerationParams(maxTokens = 1024),
            )
            client.streamEvents(request).collect { event ->
                when (event) {
                    is InferenceEvent.StatusUpdate -> {
                        withContext(Dispatchers.Main) {
                            host.onHubStatusUpdate(event.statusCode, event.detailMessage)
                        }
                    }

                    is InferenceEvent.Token -> {
                        buf.append(event.text)
                        if (!sawToken && event.text.isNotBlank()) {
                            sawToken = true
                            // Lane 2 token can race ahead of Lane 1 status code 4 — deduce GENERATING.
                            withContext(Dispatchers.Main) {
                                host.onHubStatusUpdate(
                                    InferenceStatus.GENERATING,
                                    InferenceStatusDetail.encode(Modality.STT, ""),
                                )
                            }
                        }
                    }

                    is InferenceEvent.Error -> failed = event.message

                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
            if (partialOnly) return
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
            if (partialOnly) return
            val msg = e.message ?: "Hub STT failed"
            if (msg.contains("cancelled", ignoreCase = true)) {
                Log.w(TAG, "Hub STT collect cancelled: $msg")
                return
            }
            Log.e(TAG, if (fromTest) "TEST_CHAT_STT_FAILED: $msg" else "Hub STT failed: $msg")
            deliver(ticket) { host.onError(msg) }
            return
        }
        if (failed != null) {
            withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
            if (partialOnly) return
            Log.e(TAG, if (fromTest) "TEST_CHAT_STT_FAILED: $failed" else "Hub STT failed: $failed")
            val message = failed!!
            deliver(ticket) { host.onError(message) }
            return
        }
        val transcript = buf.toString().trim()
        val dur = System.currentTimeMillis() - t0
        if (transcript.isBlank()) {
            withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
            if (partialOnly) return
            val msg = "empty transcript after ${dur}ms"
            Log.e(TAG, "TEST_CHAT_STT_FAILED: $msg")
            deliver(ticket) { host.onError("No speech recognized.") }
            return
        }
        if (partialOnly) {
            Log.i(TAG, "Hub STT partial (${dur}ms): '$transcript'")
            withContext(Dispatchers.Main) {
                host.onHubStatusUpdate(0, null)
                host.onSpeechPartial(transcript)
            }
            return
        }
        Log.i(
            TAG,
            "TEST_CHAT_STT_SUCCESS: session=$session dur=${dur}ms transcript='$transcript'",
        )
        deliver(ticket) {
            host.onHubStatusUpdate(0, null)
            host.onSpeechPartial(transcript)
            host.onSpeechResult(transcript)
        }
    }

    /**
     * Integrated speech-in (Sprint 22 Task 15): [wav] goes to the linked text model as a silent STT
     * transcription with thinking off ([SpeechInTranscription]). The transcript reaches the composer through
     * [Host.onSpeechResult] like a separate STT model's; a failure reaches [Host.onError] and nothing is staged.
     * One STT audit row records the recording and the transcript (the daemon writes none for a silent turn).
     */
    private suspend fun transcribeLinked(wav: ByteArray, captureMs: Long, modelOverride: String? = null) {
        val ticket = gate.open()
        val modelId = (modelOverride ?: host.preferredSttModelId())?.takeIf { it.isNotBlank() }
        val client = hubClientProvider?.invoke()
        val problem = when {
            modelId == null -> "Integrated speech-in has no text model to transcribe with."
            client == null -> "BindXClient not bound"
            else -> null
        }
        if (problem != null) {
            Log.e(TAG, "TEST_STT_THROWAWAY_FAIL $problem")
            recordTranscriptionAudit(wav, modelId, null, problem, captureMs)
            deliver(ticket) { host.onError(problem) }
            return
        }
        val requestId = UUID.randomUUID().toString()
        val t0 = System.currentTimeMillis()
        val buf = StringBuilder()
        var failed: String? = null
        try {
            val clips = SpeechInTranscription.clips(wav)
            Log.i(
                TAG,
                "TEST_STT_THROWAWAY_REQUEST requestId=$requestId model=$modelId clips=${clips.size} " +
                    "wav=${wav.size}B thinking=off prompt='${SpeechInTranscription.PROMPT}'",
            )
            val request = org.bindx.core.AudioMemoryHelper.attachAudio(
                SpeechInTranscription.request(requestId, modelId!!),
                clips,
            )
            client!!.streamEvents(request).collect { event ->
                when (event) {
                    is InferenceEvent.StatusUpdate -> withContext(Dispatchers.Main) {
                        host.onHubStatusUpdate(event.statusCode, event.detailMessage)
                    }

                    is InferenceEvent.Token -> buf.append(event.text)
                    is InferenceEvent.Error -> failed = event.message
                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            Log.i(TAG, "TEST_STT_THROWAWAY_CANCELLED requestId=$requestId model=$modelId")
            throw e
        } catch (e: Exception) {
            failed = e.message ?: "Speech-in transcription failed."
        }
        if (!gate.admits(ticket)) {
            Log.i(TAG, "TEST_STT_LATE_RESULT_DROPPED requestId=$requestId model=$modelId")
            return
        }
        withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
        val ms = System.currentTimeMillis() - t0
        val transcript = if (failed != null) null else try {
            SpeechInTranscription.transcript(buf.toString())
        } catch (e: IllegalArgumentException) {
            failed = e.message
            null
        } catch (e: IllegalStateException) {
            failed = e.message
            null
        }
        if (transcript == null) {
            val msg = failed ?: "Speech-in transcription failed."
            Log.e(TAG, "TEST_STT_THROWAWAY_FAIL requestId=$requestId model=$modelId ms=$ms $msg")
            recordTranscriptionAudit(wav, modelId, null, msg, captureMs + ms)
            deliver(ticket) { host.onError(msg) }
            return
        }
        Log.i(TAG, "TEST_STT_THROWAWAY_SUCCESS requestId=$requestId model=$modelId ms=$ms chars=${transcript.length}")
        recordTranscriptionAudit(wav, modelId, transcript, null, captureMs + ms)
        deliver(ticket) {
            host.onSpeechPartial(transcript)
            host.onSpeechResult(transcript)
        }
    }

    /**
     * Test harness (TEST_SPEECH_IN_FIXTURE): [wav] takes the same integrated speech-in IPC path as a mic
     * recording, to the linked model or to [modelId] when set.
     */
    fun transcribeLinkedFixture(wav: ByteArray, modelId: String?) {
        scope.launch(Dispatchers.IO) { transcribeLinked(wav, 1L, modelId) }
    }

    private suspend fun recordTranscriptionAudit(
        wav: ByteArray,
        modelId: String?,
        transcript: String?,
        error: String?,
        durationMs: Long,
    ) {
        val client = hubClientProvider?.invoke() ?: return
        val route = SpeechInTranscription.ROUTE + " (" + (modelId ?: "no model") + ")" + if (error != null) " [failed]" else ""
        try {
            client.recordSpokeAudit(
                prompt = "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP),
                responseText = transcript ?: "[ERROR] $error",
                modality = Modality.STT,
                sessionId = host.auditSessionId,
                routeUsed = route,
                durationMs = durationMs,
                promptTokens = 0,
                completionTokens = 1,
                timestampMs = host.speechStartTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            )
            Log.i(TAG, "STT transcription audit session=${host.auditSessionId} wav=${wav.size}B route=$route")
        } catch (e: Exception) {
            Log.w(TAG, "STT transcription audit failed: ${e.message}")
        }
    }

    private suspend fun submitCaptureOnlyAudit(wav: ByteArray?, ok: Boolean, durationMs: Long) {
        val client = hubClientProvider?.invoke() ?: return
        val session = host.auditSessionId
        val centerHint = host.preferredSttModelId()?.takeIf { it.isNotBlank() }
        val route = if (centerHint != null) {
            "Dictation capture · linked speech-in ($centerHint)"
        } else {
            "Dictation capture · continuous PCM"
        }
        try {
            val prompt = if (wav != null && wav.size > 44) {
                "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
            } else {
                ""
            }
            client.recordSpokeAudit(
                prompt = prompt,
                responseText = if (ok) "[Dictation audio staged — linked speech-in]" else "[ERROR] empty dictation capture",
                modality = Modality.STT,
                sessionId = session,
                routeUsed = route + (if (ok) "" else " [failed]"),
                durationMs = durationMs,
                promptTokens = 0,
                completionTokens = 1,
                timestampMs = host.speechStartTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            )
            Log.i(TAG, "Capture-only audit session=$session wav=${wav?.size ?: 0}B route=$route")
        } catch (e: Exception) {
            Log.w(TAG, "Capture-only audit failed: ${e.message}")
        }
    }

    private companion object {
        private const val BARGE_IN_SAMPLE_RATE = AudioAssistant.BARGE_IN_SAMPLE_RATE
        private const val HUB_STT_SPEECH_RMS = AudioAssistant.HUB_STT_SPEECH_RMS
        private const val HUB_STT_SILENCE_END_MS = AudioAssistant.HUB_STT_SILENCE_END_MS
        private const val HUB_STT_NO_SPEECH_MS = AudioAssistant.HUB_STT_NO_SPEECH_MS
        private const val HUB_STT_MAX_MS = AudioAssistant.HUB_STT_MAX_MS
    }
}
