package org.bindx.chat.audio

import android.content.Context
import android.media.AudioRecord
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bindx.client.AudioStreamEvent
import org.bindx.client.BindXClient
import org.bindx.client.vad.SileroVad
import org.bindx.client.vad.SileroVadGate
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality

/**
 * Silero barge-in monitor while neural TTS plays (SPOKE-04.3 / SPOKE-06.1).
 * Extracted from [AudioAssistant] for INFRA-03 — behavior unchanged.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class BargeInMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hubClientProvider: (() -> BindXClient?)?,
    private val host: Host,
) {
    interface Host {
        val isContinuousMode: Boolean
        val isTtsPlaying: Boolean

        /** TTS flag is set, or playback state is PLAYING or LOADING. */
        val ttsOrLoading: Boolean
        val auditSessionId: String?
        fun voipSession(): VoipAudioSession?
        fun hubSttAvailable(): Boolean
        fun warmSpeechRecognizerIfNeeded()
        fun setNominatingDuck(active: Boolean)
        fun bargeInToListen()
    }

    private val TAG = "SpokeAudioAssistant"

    private var bargeInMonitorJob: Job? = null
    private var bargeInRecord: AudioRecord? = null
    private val bargeInRecordLock = Any()

    @Volatile private var bargeInArmed = false
    internal val bargeInRing = PcmRingBuffer(BARGE_IN_SAMPLE_RATE * BARGE_IN_PREROLL_MS / 1000)

    /** Last VAD pre-roll snapshot (PCM shorts); retained for logging / future hub STT flush. */
    @Volatile internal var lastBargeInPreroll: ShortArray? = null

    @Volatile internal var lastBargeConfirmText: String? = null

    /** PCM captured during barge-confirm while TTS still plays (fills trip to listen gap). */
    private val bargeConfirmBridgeLock = Any()
    private val bargeConfirmBridge = ArrayList<Short>()

    @Volatile private var bargeConfirmInFlight = false

    /** Silero-forwarded PCM since nomination started (real user speech, not raw mic ring). */
    private val nominationSpeechLock = Any()
    private val nominationSpeech = ArrayList<Short>()

    internal fun releaseBargeInRecord() {
        // Keep leading onset PCM for Inspector Keep-user-voice audit when onBufferReceived is empty.
        if (lastBargeInPreroll == null || lastBargeInPreroll?.isEmpty() == true) {
            val snap = bargeInRing.snapshot()
            if (snap.isNotEmpty()) lastBargeInPreroll = snap
        }
        synchronized(bargeInRecordLock) {
            val record = bargeInRecord
            bargeInRecord = null
            if (record != null) {
                try {
                    record.stop()
                } catch (_: Exception) {}
                try {
                    record.release()
                } catch (_: Exception) {}
            }
        }
    }

    internal fun stopBargeInMonitor(releaseRecord: Boolean = true) {
        bargeInArmed = false
        bargeInMonitorJob?.cancel()
        bargeInMonitorJob = null
        try {
            host.voipSession()?.onPcmCaptured = null
        } catch (_: Exception) {}
        if (releaseRecord) releaseBargeInRecord()
    }

    /**
     * Silero VAD on VoIP post-AEC PCM while TTS plays (SPOKE-04.3 / SPOKE-06.1).
     * No second AudioRecord: shares VoipAudioSession mic drain via onPcmCaptured.
     */
    internal fun startBargeInMonitor() {
        if (!host.isContinuousMode) return
        if (bargeInArmed && bargeInMonitorJob?.isActive == true) {
            Log.d(TAG, "Barge-in already armed; keeping monitor across TTS chunk")
            return
        }
        stopBargeInMonitor()
        bargeInArmed = true
        bargeInRing.clear()
        lastBargeInPreroll = null
        if (!host.hubSttAvailable()) host.warmSpeechRecognizerIfNeeded()
        val session = host.voipSession()
        if (session == null || !session.isOpen) {
            Log.w(TAG, "Barge-in Silero: no open VoIP session; tap-to-stop only")
            return
        }
        bargeInMonitorJob = scope.launch(Dispatchers.IO) {
            val vad = try {
                SileroVad.create(context.applicationContext)
            } catch (e: Exception) {
                Log.e(TAG, "SileroVad open failed: ${e.message}", e)
                return@launch
            }
            // Nominate easily for duck + speech buffer; trip only after enough nominated speech.
            val gate = SileroVadGate(
                vad,
                speechThreshold = 0.35f,
                bargeSustainMs = 280L,
                ttsOnsetIgnoreMs = 150L,
            )
            gate.markTtsPlaying(true)
            val graceDeadline = System.currentTimeMillis() + BARGE_IN_GRACE_MS
            val tripLock = Any()
            var triggered = false
            synchronized(nominationSpeechLock) { nominationSpeech.clear() }
            var nominationQuietMs = 0
            session.onPcmCaptured = pcm@{ samples, n ->
                if (!bargeInArmed || !host.isTtsPlaying || triggered || n <= 0) return@pcm
                bargeInRing.push(samples, n)
                if (System.currentTimeMillis() < graceDeadline) return@pcm
                val chunk = if (n == samples.size) samples else samples.copyOf(n)
                val frameMs = chunk.size * 1000 / BARGE_IN_SAMPLE_RATE
                val forwarded = gate.acceptPcm16(chunk)
                if (forwarded) {
                    nominationQuietMs = 0
                    synchronized(nominationSpeechLock) {
                        // First speech: seed with ring lookback so phrase head survives Silero lag.
                        if (nominationSpeech.isEmpty()) {
                            val snap = bargeInRing.snapshot()
                            val lead = (BARGE_IN_SAMPLE_RATE * 800 / 1000).coerceAtMost(snap.size)
                            val start = snap.size - lead
                            for (i in start until snap.size) nominationSpeech.add(snap[i])
                        } else {
                            for (i in 0 until chunk.size) nominationSpeech.add(chunk[i])
                        }
                    }
                } else {
                    nominationQuietMs += frameMs
                    // Only wipe after sustained quiet — brief dips were killing barge entirely.
                    if (nominationQuietMs >= 600) {
                        synchronized(nominationSpeechLock) { nominationSpeech.clear() }
                        nominationQuietMs = 0
                    }
                }
                if (!bargeConfirmInFlight) {
                    val nominating = gate.stats.speechRunMs >= 80L
                    if (nominating) {
                        host.setNominatingDuck(true)
                    } else {
                        host.setNominatingDuck(false)
                    }
                }
                if (!gate.stats.bargeTriggered) return@pcm
                // Trip on real Silero speech run — NOT ring-seed length (seed is TTS-heavy).
                val speechRunMs = gate.stats.speechRunMs
                if (speechRunMs < BARGE_MIN_NOMINATION_MS) return@pcm
                synchronized(tripLock) {
                    if (triggered) return@pcm
                    triggered = true
                }
                val nomSnap = synchronized(nominationSpeechLock) {
                    nominationSpeech.toShortArray().also { nominationSpeech.clear() }
                }
                lastBargeInPreroll = nomSnap
                Log.i(
                    TAG,
                    "Silero barge-in trip (speechRunMs=%d nominationBufMs=%d ringMs=%d bargeLatencyMs=%d fwd=%d/%d)".format(
                        speechRunMs,
                        nomSnap.size * 1000L / BARGE_IN_SAMPLE_RATE,
                        bargeInRing.bufferedMs(BARGE_IN_SAMPLE_RATE),
                        gate.stats.bargeLatencyMs,
                        gate.stats.chunksForwarded,
                        gate.stats.chunksSeen,
                    ),
                )
                if (VoiceCapture.isEnabled(context)) {
                    VoiceCapture.beginTurn(context, host.auditSessionId ?: "")
                    VoiceCapture.event(
                        "barge_trip",
                        mapOf(
                            "speechRunMs" to speechRunMs,
                            "nominationBufMs" to nomSnap.size * 1000L / BARGE_IN_SAMPLE_RATE,
                            "bargeLatencyMs" to gate.stats.bargeLatencyMs,
                        ),
                    )
                    if (nomSnap.isNotEmpty()) {
                        VoiceCapture.writeWav("barge_nomination.wav", shortsToLeBytes(nomSnap))
                    }
                }
                // Do NOT cut TTS yet. Confirm nominated speech via STT test inference.
                bargeConfirmInFlight = true
                synchronized(bargeConfirmBridgeLock) { bargeConfirmBridge.clear() }
                // Keep Silero alive: bridge only user-speech frames (not TTS bleed).
                session.onPcmCaptured = bridge@{ samples, n ->
                    if (n <= 0 || !bargeConfirmInFlight) return@bridge
                    val chunk = if (n == samples.size) samples else samples.copyOf(n)
                    if (!gate.acceptPcm16(chunk)) return@bridge
                    synchronized(bargeConfirmBridgeLock) {
                        for (i in 0 until chunk.size) bargeConfirmBridge.add(chunk[i])
                    }
                }
                scope.launch(Dispatchers.IO) {
                    delay(BARGE_CONFIRM_EXTRA_MS)
                    val trip = lastBargeInPreroll ?: ShortArray(0)
                    val bridgeNow = synchronized(bargeConfirmBridgeLock) {
                        bargeConfirmBridge.toShortArray()
                    }
                    val confirmPcm = if (bridgeNow.isEmpty()) trip else trip + bridgeNow
                    Log.i(
                        TAG,
                        "Barge confirm audio tripSamples=${trip.size} bridgeSamples=${bridgeNow.size} totalMs=${confirmPcm.size * 1000L / BARGE_IN_SAMPLE_RATE}",
                    )
                    val confirmed = confirmBargePrerollWords(confirmPcm)
                    withContext(Dispatchers.Main) {
                        val bridgeSnap = synchronized(bargeConfirmBridgeLock) {
                            bargeConfirmBridge.toShortArray().also { bargeConfirmBridge.clear() }
                        }
                        bargeConfirmInFlight = false
                        if (confirmed != null && host.ttsOrLoading) {
                            Log.i(
                                TAG,
                                "Barge confirm PASS words='${confirmed.take(80)}' bridgeSamples=${bridgeSnap.size} — stopping TTS",
                            )
                            VoiceCapture.event(
                                "barge_confirm_pass",
                                mapOf("text" to confirmed, "bridgeSamples" to bridgeSnap.size),
                            )
                            lastBargeConfirmText = confirmed
                            val trip = lastBargeInPreroll ?: ShortArray(0)
                            lastBargeInPreroll = if (bridgeSnap.isEmpty()) trip else trip + bridgeSnap
                            try {
                                session.flushPlayback()
                            } catch (_: Exception) {}
                            host.bargeInToListen()
                        } else {
                            Log.i(TAG, "Barge confirm REJECT (silence/bleed) — TTS continues")
                            VoiceCapture.event("barge_confirm_reject")
                            lastBargeInPreroll = null
                            host.setNominatingDuck(false)
                            session.onPcmCaptured = null
                            if (host.ttsOrLoading) {
                                bargeInArmed = false
                                startBargeInMonitor()
                            }
                        }
                    }
                }
            }
            Log.i(TAG, "Barge-in Silero VAD armed on VoIP post-AEC PCM")
            try {
                while (isActive && bargeInArmed && host.isTtsPlaying && !triggered) delay(50)
                // Confirm bridge still uses this Silero gate — wait for PASS/REJECT before close.
                if (triggered && bargeConfirmInFlight) {
                    try {
                        withTimeout(3_500L) {
                            while (bargeConfirmInFlight && isActive) delay(40)
                        }
                    } catch (_: Exception) {
                        Log.w(TAG, "Barge confirm wait timed out; closing Silero")
                    }
                }
            } finally {
                session.onPcmCaptured = null
                try {
                    vad.close()
                } catch (_: Exception) {}
                Log.i(TAG, "Barge-in Silero stop (triggered=%s fwd=%d/%d firstFwdMs=%d)".format(triggered, gate.stats.chunksForwarded, gate.stats.chunksSeen, gate.stats.firstForwardLatencyMs))
            }
        }
    }

    /**
     * Confirmation STT on barge preroll (test inference). Mic/TTS stay up.
     * Returns transcript when real words are present; null for silence/bleed.
     * Audited under sessionId "...|barge_confirm" so Inspector can filter non-turns.
     */
    private suspend fun confirmBargePrerollWords(prerollRaw: ShortArray): String? {
        if (prerollRaw.isEmpty()) return null
        // Use raw trip+bridge for confirm — speech-gating here was wiping user words under TTS.
        val client = hubClientProvider?.invoke()
        if (client == null) {
            Log.w(TAG, "Barge confirm: BindXClient not bound")
            return null
        }
        val pcm = silencePadBytes(HUB_STT_LEADING_PAD_MS) + shortsToLeBytes(prerollRaw)
        val confirmSession = host.auditSessionId
        // Chunk ~200ms @ 16k mono s16le so Runtime streaming STT audits the test inference
        // even when the transcript is blank (silence / TTS bleed).
        val frame = 6400 // 200ms * 16000 * 2
        var seq = 0L
        val chunkFlow = kotlinx.coroutines.flow.flow {
            var off = 0
            while (off < pcm.size) {
                val end = (off + frame).coerceAtMost(pcm.size)
                val slice = pcm.copyOfRange(off, end)
                val isLast = end >= pcm.size
                emit(
                    AudioChunk(
                        pcmData = slice,
                        isLast = isLast,
                        sequenceNumber = seq++,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
                off = end
            }
            if (pcm.isEmpty()) {
                emit(
                    AudioChunk(
                        pcmData = ByteArray(0),
                        isLast = true,
                        sequenceNumber = seq++,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
        val request = InferenceRequest(
            requestId = java.util.UUID.randomUUID().toString(),
            sessionId = confirmSession,
            prompt = "",
            systemPrompt = "barge_confirm",
            modality = Modality.STT,
            executionMode = ExecutionMode.INTERACTIVE,
        )
        var finalText = ""
        val t0 = System.currentTimeMillis()
        try {
            client.streamAudioEvents(chunkFlow, request).collect { event ->
                when (event) {
                    is AudioStreamEvent.FinalTranscript -> finalText = event.text.trim()

                    is AudioStreamEvent.Error -> {
                        Log.w(TAG, "Barge confirm stream error ${event.code}: ${event.message}")
                    }

                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Barge confirm STT failed: ${e.message}")
            return null
        }
        val dur = System.currentTimeMillis() - t0
        Log.i(TAG, "TEST_BARGE_CONFIRM: session=$confirmSession dur=${dur}ms transcript='${finalText.take(80)}'")
        if (finalText.isBlank()) return null
        if (!finalText.any { it.isLetter() }) return null
        val words = finalText.split(Regex("\\s+")).filter { it.any(Char::isLetter) }
        if (words.size < BARGE_MIN_CONFIRM_WORDS) {
            Log.i(TAG, "Barge confirm REJECT too few words (${words.size}): '$finalText'")
            return null
        }
        return finalText
    }

    private companion object {
        private const val BARGE_IN_SAMPLE_RATE = AudioAssistant.BARGE_IN_SAMPLE_RATE
        private const val HUB_STT_LEADING_PAD_MS = AudioAssistant.HUB_STT_LEADING_PAD_MS
        private const val BARGE_IN_GRACE_MS = 350L

        /** ~1s of 16-bit mono PCM kept while duck+VAD listen (for flush / future hub STT). */
        private const val BARGE_IN_PREROLL_MS = 3000

        /** After Silero trip, keep capturing this long before confirm STT (1-2 words). */
        private const val BARGE_CONFIRM_EXTRA_MS = 700L

        /** Min Silero-forwarded speech before trip (captures phrase head like "what about the"). */
        private const val BARGE_MIN_NOMINATION_MS = 700L

        /** Confirm STT must yield at least this many letter-words (rejects bleed hallucinations). */
        private const val BARGE_MIN_CONFIRM_WORDS = 2
    }
}
