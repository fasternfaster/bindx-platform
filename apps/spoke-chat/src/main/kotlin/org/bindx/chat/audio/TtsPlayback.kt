package org.bindx.chat.audio

import android.media.MediaPlayer
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.client.BindXClient
import org.bindx.core.InferenceStatus
import org.bindx.runtime.common.audio.SpeechWords
import org.bindx.runtime.common.audio.WavCodec
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

/**
 * Neural (Piper) and platform TTS playback for Spoke.
 * Extracted from [AudioAssistant] for INFRA-03 — behavior unchanged.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class TtsPlayback(
    internal val context: android.content.Context,
    internal val scope: CoroutineScope,
    internal val hubClientProvider: (() -> BindXClient?)?,
    internal val host: Host,
) {
    interface Host {
        /** Same lock [AudioAssistant] uses for barge-in / partial-result stop. */
        val lock: Any
        val isContinuousMode: Boolean
        val auditSessionId: String?
        fun onError(message: String)
        fun stopBargeInMonitor()
        fun onTtsPlaybackStarted()
        fun requestTtsAudioFocus(): Boolean
        fun abandonTtsAudioFocus()
        fun applyBargeInDuck(player: MediaPlayer?)
        fun applyPlaybackAudioAttributes(player: MediaPlayer)
        fun ensureVoipSession(): VoipSessionManager?
        fun startListeningAfterDelay()
        fun postToMain(block: () -> Unit)

        /** Forward Hub IPC-01.2 InferenceStatus into parking — never invent from local playback state; first stream token may deduce GENERATING ahead of code 4. */
        fun onHubStatusUpdate(statusCode: Int, detailMessage: String?) {}

        /** A BindX read-aloud failed; the UI must say so (no platform fallback). Called on the main thread. */
        fun onReadAloudFailed(message: String) {}
    }

    internal val TAG = "SpokeAudioAssistant"

    companion object {
        internal const val INTER_SENTENCE_PAUSE_MS = 300L

        /** Cap Auto-Speak streaming speed at 1.0x to prevent audio buffer underflow. */
        internal fun autoSpeakEffectiveSpeed(userSpeed: Float): Float =
            minOf(TtsRuleOptions.clampSpeed(userSpeed), TtsRuleOptions.DEFAULT_SPEED)

        internal fun utteranceCacheFileName(
            cleanText: String,
            preferredVoice: String?,
            options: TtsRuleOptions?,
        ): String {
            val rawKey = "${preferredVoice.orEmpty()}|${options?.preset.orEmpty()}|${options?.voicePrompt.orEmpty()}|$cleanText"
            val hash = try {
                val md = java.security.MessageDigest.getInstance("MD5")
                val digest = md.digest(rawKey.toByteArray(Charsets.UTF_8))
                digest.joinToString("") { "%02x".format(it) }
            } catch (_: Exception) {
                rawKey.hashCode().toString()
            }
            return "utt_$hash.wav"
        }

        internal fun shouldApplyInterSentencePause(voice: String?): Boolean {
            if (voice == null) return true
            return !voice.contains("phonon", ignoreCase = true) && !Lfm3Voices.isLfm3(voice)
        }

        internal fun groupChunksForSynthesis(
            chunks: List<String>,
            firstChunkMaxChars: Int = 180,
            subsequentMaxChars: Int = firstChunkMaxChars,
        ): List<String> {
            if (chunks.size <= 1) return chunks
            val grouped = mutableListOf<String>()
            var current = StringBuilder()
            var currentPiper = true

            for (chunk in chunks) {
                val isPiper = SpeechTextSanitizer.isPiperSupported(chunk)
                val limit = if (grouped.isEmpty()) firstChunkMaxChars else subsequentMaxChars
                if (current.isEmpty()) {
                    current.append(chunk)
                    currentPiper = isPiper
                } else if (isPiper == currentPiper && current.length + 1 + chunk.length <= limit) {
                    current.append(" ").append(chunk)
                } else {
                    grouped.add(current.toString())
                    current = StringBuilder(chunk)
                    currentPiper = isPiper
                }
            }
            if (current.isNotEmpty()) {
                grouped.add(current.toString())
            }
            return grouped
        }
    }

    var onPlaybackStateChanged: ((TtsPlaybackState) -> Unit)? = null

    /** Fired when active playback speed, its Auto-Speak 1x cap, or live streaming state changes. */
    var onPlaybackSpeedChanged: ((speed: Float, isAutoSpeakCapped: Boolean, isAutoSpeakStreaming: Boolean) -> Unit)? = null

    /** Fired from [stopSpeaking], not from a chunk finishing or from [beginUtterance]. */
    var onPlaybackCancelled: (() -> Unit)? = null
    var playbackState: TtsPlaybackState = TtsPlaybackState.IDLE
        private set
    var activePlaybackSpeed: Float = TtsRuleOptions.DEFAULT_SPEED
        internal set
    var isAutoSpeakSpeedCapped: Boolean = false
        internal set

    @Volatile internal var isStreamingGenerationActive: Boolean = false

    @Volatile internal var userTargetSpeed: Float = TtsRuleOptions.DEFAULT_SPEED
    internal var isTtsPlaying: Boolean = false
    internal var mediaPlayer: MediaPlayer? = null
    internal val platformSpeaking: Boolean
        get() = textToSpeech?.isSpeaking == true

    internal var textToSpeech: TextToSpeech? = null
    internal var ttsJob: Job? = null
    internal var synthProducerJob: Job? = null
    internal var liveWav: StreamingWavPlayer? = null
    private val livePcmAccumulator = java.io.ByteArrayOutputStream()
    private var livePcmSampleRate: Int = 24000

    /** Bumps on every speak()/stopSpeaking() so stale jobs never play audio. */
    internal var ttsGeneration: Long = 0L

    /** Inbox of sanitized sentence chunks for the current utterance (prefetch producer). */
    internal var chunkInbox: Channel<String>? = null

    /** Chunks that arrived before beginUtterance opened the inbox (or after close). */
    private val pendingSpeakChunks = ArrayDeque<String>()

    /** Speech text accepted but not yet inside a synth call. */
    private val unsentChars = java.util.concurrent.atomic.AtomicInteger(0)

    /** Characters still in the sentence buffer, not yet passed to [enqueueSpeakChunk]. */
    internal var sentenceHoldChars: () -> Int = { 0 }

    internal fun unsentSpeechChars(): Int = unsentChars.get().coerceAtLeast(0) + sentenceHoldChars()

    /** Complete chunks already queued for synthesis, excluding unfinished tokens in the sentence buffer. */
    internal fun readyUnsentSpeechChars(): Int = unsentChars.get().coerceAtLeast(0)

    private fun holdUnsent(text: String) {
        if (text.isNotEmpty()) unsentChars.addAndGet(text.length)
    }

    internal fun releaseUnsent(text: String) {
        if (text.isEmpty()) return
        unsentChars.updateAndGet { (it - text.length).coerceAtLeast(0) }
    }
    internal var isTtsInitialized = false
    internal var isTtsPaused = false
    internal var lastSpeakText: String? = null
    internal var lastPreferredVoice: String? = null

    /** lastSpeakText is already the key speak() looks up, so finish must not sanitize it again. */
    private var liveCacheKeyReady = false
    @Volatile internal var streamingCacheText: String? = null
    @Volatile internal var streamingCacheOptions: TtsRuleOptions? = null
    internal var lastOnDone: (() -> Unit)? = null
    internal var lastWavFile: File? = null

    /** Installed before [TextToSpeech.stop] so a restart is not reported as the end of playback. */
    private val ignoredUtteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) {}
        override fun onError(utteranceId: String?) {}
    }

    internal fun getUtteranceCacheFile(
        cleanText: String,
        preferredVoice: String?,
        options: TtsRuleOptions?,
    ): File {
        val cacheDir = File(context.cacheDir, "tts_utterance_cache").apply { mkdirs() }
        return File(cacheDir, utteranceCacheFileName(cleanText, preferredVoice, options))
    }

    internal fun pruneUtteranceCacheIfNeeded() {
        try {
            val cacheDir = File(context.cacheDir, "tts_utterance_cache")
            if (!cacheDir.exists()) return
            val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return
            if (files.size > 50) {
                files.sortedBy { it.lastModified() }
                    .take(files.size - 40)
                    .forEach { it.delete() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pruneUtteranceCache failed: ${e.message}")
        }
    }

    internal fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray = WavCodec.createWavHeader(pcm.size, sampleRate, 1, 16) + pcm

    init {
        initTts()
    }

    internal fun notifyPlayback(state: TtsPlaybackState) {
        playbackState = state
        when (state) {
            TtsPlaybackState.PLAYING -> VoiceCapture.event("tts_play_start")

            TtsPlaybackState.IDLE, TtsPlaybackState.PAUSED -> VoiceCapture.event(
                "tts_play_end",
                mapOf("state" to state.name),
            )

            else -> Unit
        }
        val cb = onPlaybackStateChanged
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb?.invoke(state)
        } else {
            host.postToMain { cb?.invoke(state) }
        }
    }

    internal fun notifyPlaybackSpeed(speed: Float, capped: Boolean) {
        activePlaybackSpeed = speed
        isAutoSpeakSpeedCapped = capped
        val streaming = isStreamingGenerationActive
        val cb = onPlaybackSpeedChanged
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb?.invoke(speed, capped, streaming)
        } else {
            host.postToMain { cb?.invoke(speed, capped, streaming) }
        }
    }

    internal fun restoreUserPlaybackSpeed() {
        val saved = lastPreferredVoice?.let {
            runCatching { TtsOptionsPrefs.load(context, it).speed }.getOrNull()
        } ?: TtsRuleOptions.DEFAULT_SPEED
        notifyPlaybackSpeed(TtsRuleOptions.clampSpeed(saved), false)
    }

    /** Adjusts playback speed in-place on the active player without restarting the utterance. */
    fun setLivePlaybackSpeed(speed: Float) {
        val clamped = TtsRuleOptions.clampSpeed(speed)
        userTargetSpeed = clamped
        val capActive = isStreamingGenerationActive
        val effective = if (capActive) autoSpeakEffectiveSpeed(clamped) else clamped
        notifyPlaybackSpeed(effective, capActive && clamped > TtsRuleOptions.DEFAULT_SPEED)
        synchronized(host.lock) {
            liveWav?.setPlaybackSpeed(effective)
            try {
                textToSpeech?.setSpeechRate(effective)
            } catch (_: Exception) {
            }
        }
    }

    internal fun liftAutoSpeakSpeedCapIfNeeded() {
        if (isStreamingGenerationActive) return
        val target = userTargetSpeed
        if (isAutoSpeakSpeedCapped || kotlin.math.abs(activePlaybackSpeed - target) > 0.005f) {
            notifyPlaybackSpeed(target, false)
            synchronized(host.lock) {
                liveWav?.setPlaybackSpeed(target)
                try {
                    textToSpeech?.setSpeechRate(target)
                } catch (_: Exception) {
                }
            }
        } else {
            notifyPlaybackSpeed(activePlaybackSpeed, false)
        }
    }

    internal fun finishPlayback(onDone: (() -> Unit)?) {
        host.stopBargeInMonitor()
        isStreamingGenerationActive = false
        isTtsPlaying = false
        isTtsPaused = false
        host.abandonTtsAudioFocus()
        restoreUserPlaybackSpeed()
        notifyPlayback(TtsPlaybackState.IDLE)
        onDone?.invoke()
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

    fun speak(text: String, preferredVoice: String? = null, onDone: (() -> Unit)? = null) {
        // Synth text != display text: strip markdown/symbols before Piper/platform TTS according to tuned rules.
        val ttsOptions = preferredVoice?.let { TtsOptionsPrefs.load(context, it) }
        if (ttsOptions?.acronyms == true) SpeechWords.ensure(context)
        val cleanText = SpeechTextSanitizer.sanitizeForSpeech(text, ttsOptions)

        if (cleanText.isEmpty()) {
            onDone?.invoke()
            return
        }

        val userSpeed = TtsRuleOptions.clampSpeed(ttsOptions?.speed ?: TtsRuleOptions.DEFAULT_SPEED)
        isStreamingGenerationActive = false
        userTargetSpeed = userSpeed
        notifyPlaybackSpeed(userSpeed, false)

        val cacheFile = getUtteranceCacheFile(cleanText, preferredVoice, ttsOptions)
        if (cacheFile.exists() && cacheFile.length() > 44) {
            Log.i(TAG, "Utterance cache hit (${cacheFile.length()} bytes): ${cacheFile.name} for voice=$preferredVoice")
            lastSpeakText = cleanText
            lastPreferredVoice = preferredVoice
            lastOnDone = onDone
            isTtsPaused = false
            host.stopBargeInMonitor()
            val myGeneration = synchronized(host.lock) {
                ++ttsGeneration
                stopSpeakingLocked(bumpGeneration = false, clearCache = true)
                ttsGeneration
            }
            host.abandonTtsAudioFocus()
            notifyPlayback(TtsPlaybackState.LOADING)
            ttsJob = scope.launch {
                try {
                    lastWavFile = cacheFile
                    if (myGeneration != ttsGeneration) return@launch
                    val decoded = if (!host.isContinuousMode) {
                        VoipSessionManager.decodeWavPcm16Mono(cacheFile.readBytes())
                    } else {
                        null
                    }
                    if (decoded != null) {
                        val (pcm, rate) = decoded
                        val player = StreamingWavPlayer(scope, initialSpeed = userSpeed) {
                            if (myGeneration != ttsGeneration) return@StreamingWavPlayer false
                            host.requestTtsAudioFocus()
                            isTtsPlaying = true
                            isTtsPaused = false
                            notifyPlayback(TtsPlaybackState.PLAYING)
                            host.onTtsPlaybackStarted()
                            true
                        }.also { liveWav = it }
                        var completed = false
                        try {
                            val sliceSize = 3840
                            var off = 0
                            while (off < pcm.size && myGeneration == ttsGeneration) {
                                val end = minOf(off + sliceSize, pcm.size)
                                player.pushPcm(rate, pcm.copyOfRange(off, end))
                                off = end
                            }
                            if (myGeneration == ttsGeneration) {
                                player.awaitDrained()
                                completed = true
                            }
                        } finally {
                            if (!completed) {
                                player.release()
                                if (liveWav === player) liveWav = null
                            }
                        }
                        if (myGeneration == ttsGeneration) {
                            finishPlayback(onDone)
                        }
                    } else {
                        playWavAndAwait(cacheFile, onDone, myGeneration)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (myGeneration != ttsGeneration) return@launch
                    failReadAloud(preferredVoice, "cached audio could not be played (${e.message})", onDone)
                }
            }
            return
        }

        val isPhonon = preferredVoice?.contains("phonon", ignoreCase = true) == true
        val firstLimit = if (isPhonon) 120 else 180
        val subsequentLimit = if (isPhonon) 130 else 180
        val rawChunks = SpeechTextSanitizer.splitSentencesAndScripts(cleanText).ifEmpty { listOf(cleanText) }
        val chunks = groupChunksForSynthesis(rawChunks, firstLimit, subsequentLimit)
        beginUtterance(preferredVoice, onDone, seedText = cleanText, cleanUtteranceText = cleanText, ttsOptions = ttsOptions, effectiveSpeed = userSpeed)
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
        val userSpeed = preferredVoice?.let {
            runCatching { TtsOptionsPrefs.load(context, it).speed }.getOrNull()
        } ?: TtsRuleOptions.DEFAULT_SPEED
        val clampedUser = TtsRuleOptions.clampSpeed(userSpeed)
        isStreamingGenerationActive = true
        userTargetSpeed = clampedUser
        val effectiveSpeed = autoSpeakEffectiveSpeed(clampedUser)
        notifyPlaybackSpeed(effectiveSpeed, clampedUser > TtsRuleOptions.DEFAULT_SPEED)
        beginUtterance(preferredVoice, onDone, seedText = null, effectiveSpeed = effectiveSpeed)
    }

    fun enqueueSpeakChunk(text: String) {
        val clean = SpeechTextSanitizer.sanitizeForSpeech(text)
        if (clean.isEmpty()) return
        lastSpeakText = listOfNotNull(lastSpeakText?.takeIf { it.isNotBlank() }, clean).joinToString(" ")
        val fragments = SpeechTextSanitizer.segmentByScript(clean).ifEmpty { listOf(clean) }
        val inbox = chunkInbox
        if (inbox != null) {
            for (fragment in fragments) {
                holdUnsent(fragment)
                val sent = inbox.trySend(fragment)
                if (sent.isSuccess) {
                    Log.i(TAG, "TTS enqueue chunk '${fragment.take(40)}'")
                } else {
                    // Inbox closed mid-utterance (finishSpeakQueue raced) — keep text for platform fallback.
                    Log.w(TAG, "enqueueSpeakChunk inbox closed; buffering '${fragment.take(40)}'")
                    synchronized(pendingSpeakChunks) { pendingSpeakChunks.addLast(fragment) }
                }
            }
            return
        }
        // No active utterance yet: buffer. VoiceCoordinator.beginStreamingSpeak / finishSpeakQueue
        // will open the inbox and flush, or fall back to platform TTS.
        Log.w(TAG, "enqueueSpeakChunk no inbox yet; buffering '${clean.take(40)}'")
        synchronized(pendingSpeakChunks) {
            for (fragment in fragments) {
                holdUnsent(fragment)
                pendingSpeakChunks.addLast(fragment)
            }
        }
    }

    fun pushLivePcm(sampleRate: Int, pcm: ByteArray) {
        synchronized(host.lock) {
            var player = liveWav
            if (player == null) {
                livePcmAccumulator.reset()
                livePcmSampleRate = sampleRate
                player = StreamingWavPlayer(scope, initialSpeed = activePlaybackSpeed) {
                    host.requestTtsAudioFocus()
                    isTtsPlaying = true
                    isTtsPaused = false
                    notifyPlayback(TtsPlaybackState.PLAYING)
                    host.onTtsPlaybackStarted()
                    true
                }
                liveWav = player
            }
            if (sampleRate > 0) livePcmSampleRate = sampleRate
            try {
                livePcmAccumulator.write(pcm)
            } catch (_: Exception) {}
            player.pushPcm(sampleRate, pcm)
        }
    }

    /**
     * Remember the bubble text so the PCM already played can be replayed by [speak].
     * The key is sanitize(sanitize(display)) with the same model id and options speak() uses.
     * No-op unless a live player is open and the chunk inbox is not (mixed audio, not Piper).
     */
    fun prepareLiveCache(displayText: String, preferredVoice: String?) {
        if ((liveWav == null && chunkInbox == null) || displayText.isBlank()) return
        val options = preferredVoice?.let { TtsOptionsPrefs.load(context, it) }
        if (options?.acronyms == true) SpeechWords.ensure(context)
        val collapsed = SpeechTextSanitizer.sanitizeForSpeech(displayText)
        val key = SpeechTextSanitizer.sanitizeForSpeech(collapsed, options)
        if (key.isBlank()) return
        streamingCacheText = key
        streamingCacheOptions = options
        if (chunkInbox == null) {
            lastSpeakText = key
            lastPreferredVoice = preferredVoice
            liveCacheKeyReady = true
        }
    }

    fun finishSpeakQueue() {
        isStreamingGenerationActive = false
        liftAutoSpeakSpeedCapIfNeeded()
        val keyReady = liveCacheKeyReady
        liveCacheKeyReady = false
        val live = liveWav
        if (live != null && chunkInbox == null) {
            // Mixed audio mode: live stream player was directly pushed with PCM. Drain and finish.
            val currentVoice = lastPreferredVoice
            val currentText = lastSpeakText
            val ttsOptions = currentVoice?.let { TtsOptionsPrefs.load(context, it) }
            val pcmBytes = synchronized(host.lock) { livePcmAccumulator.toByteArray() }
            val rate = livePcmSampleRate
            scope.launch {
                live.awaitDrained()
                synchronized(host.lock) {
                    if (liveWav === live) {
                        liveWav = null
                        live.release()
                        livePcmAccumulator.reset()
                    }
                }
                if (pcmBytes.isNotEmpty() && !currentText.isNullOrBlank()) {
                    try {
                        val cleanText = if (keyReady) currentText else SpeechTextSanitizer.sanitizeForSpeech(currentText, ttsOptions)
                        if (cleanText.isNotBlank()) {
                            val targetFile = getUtteranceCacheFile(cleanText, currentVoice, ttsOptions)
                            val wavBytes = wrapWav(pcmBytes, rate)
                            val tmpFile = File.createTempFile("utt_save_", ".tmp", context.cacheDir)
                            tmpFile.writeBytes(wavBytes)
                            if (tmpFile.renameTo(targetFile)) {
                                Log.i(TAG, "Saved mixed audio utterance WAV cache: " + targetFile.name + " (" + wavBytes.size + " bytes)")
                                lastWavFile = targetFile
                                pruneUtteranceCacheIfNeeded()
                            } else {
                                targetFile.writeBytes(wavBytes)
                                tmpFile.delete()
                                lastWavFile = targetFile
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed saving mixed audio cache: " + e.message)
                    }
                }
                finishPlayback(lastOnDone)
            }
            return
        }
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

    internal fun flushPendingSpeakChunks() {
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

    /** Stops the utterance and tells the UI why. Never speaks the text with the platform voice instead. */
    internal fun failReadAloud(preferredVoice: String?, cause: String?, onDone: (() -> Unit)?) {
        val message = ReadAloudPolicy.message(preferredVoice, cause)
        Log.e(TAG, "TEST_TTS_READ_ALOUD_FAILED $message")
        host.postToMain { host.onReadAloudFailed(message) }
        finishPlayback(onDone)
    }

    /** Cancel playback, drop the cached WAV, and return to idle. */
    fun stopSpeaking() {
        isStreamingGenerationActive = false
        host.stopBargeInMonitor()
        synchronized(host.lock) { stopSpeakingLocked() }
        host.abandonTtsAudioFocus()
        restoreUserPlaybackSpeed()
        notifyPlayback(TtsPlaybackState.IDLE)
        onPlaybackCancelled?.invoke()
    }

    /** Cancel active TTS playback, flush in-flight synthesized chunks, and return to idle (VOICE-04.1). */
    fun stopPlayback() = stopSpeaking()

    /** Freeze the current player and keep the cached WAV so [resumeSpeaking] can continue it. */
    fun pauseSpeaking() {
        host.stopBargeInMonitor()
        synchronized(host.lock) {
            val live = liveWav
            if (live != null && live.started) {
                live.pause()
                isTtsPlaying = false
                isTtsPaused = true
                notifyPlayback(TtsPlaybackState.PAUSED)
                return
            }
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
                try {
                    textToSpeech?.stop()
                } catch (_: Exception) {}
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

    /**
     * Continue a paused [MediaPlayer] from the pause point.
     * If nothing is paused, speak [lastSpeakText] again from the start.
     */
    fun resumeSpeaking() {
        if (!isStreamingGenerationActive) {
            liftAutoSpeakSpeedCapIfNeeded()
        }
        synchronized(host.lock) {
            val live = liveWav
            if (isTtsPaused && live != null && live.started) {
                try {
                    host.requestTtsAudioFocus()
                    live.resume()
                    isTtsPlaying = true
                    isTtsPaused = false
                    notifyPlayback(TtsPlaybackState.PLAYING)
                    host.onTtsPlaybackStarted()
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "Live wav resume failed: ${e.message}")
                }
            }
            val player = mediaPlayer
            if (isTtsPaused && player != null) {
                try {
                    host.requestTtsAudioFocus()
                    host.applyBargeInDuck(player)
                    player.start()
                    isTtsPlaying = true
                    isTtsPaused = false
                    notifyPlayback(TtsPlaybackState.PLAYING)
                    host.onTtsPlaybackStarted()
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "MediaPlayer resume failed: ${e.message}")
                }
            }
        }
        val text = lastSpeakText ?: return
        speak(text, lastPreferredVoice, lastOnDone)
    }

    /**
     * Replay the cached WAV from the beginning (message replay).
     * Unlike [resumeSpeaking], this ignores the pause point.
     * If no WAV is cached, speak [lastSpeakText] again.
     */
    fun restartSpeaking(onDone: (() -> Unit)? = null) {
        if (onDone != null) lastOnDone = onDone
        val done = lastOnDone
        val text = lastSpeakText ?: return
        speak(text, lastPreferredVoice, done)
    }

    fun cachedUtteranceMatches(text: String): Boolean = lastSpeakText == SpeechTextSanitizer.sanitizeForSpeech(text)

    internal fun stopSpeakingLocked(bumpGeneration: Boolean = true, clearCache: Boolean = true) {
        isTtsPlaying = false
        isTtsPaused = false
        if (bumpGeneration) ttsGeneration++ // invalidate any in-flight collect/play
        ttsJob?.cancel()
        ttsJob = null
        synthProducerJob?.cancel()
        synthProducerJob = null
        val live = liveWav
        liveWav = null
        live?.release()
        livePcmAccumulator.reset()
        streamingCacheText = null
        streamingCacheOptions = null
        try {
            chunkInbox?.close()
        } catch (_: Exception) {}
        chunkInbox = null
        synchronized(pendingSpeakChunks) { pendingSpeakChunks.clear() }
        unsentChars.set(0)
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            try {
                player.setOnCompletionListener(null)
                player.setOnErrorListener(null)
                player.stop()
                player.reset()
                player.release()
            } catch (_: Exception) {}
        }
        try {
            textToSpeech?.setOnUtteranceProgressListener(ignoredUtteranceListener)
            textToSpeech?.stop()
        } catch (_: Exception) {}
        if (clearCache) {
            val f = lastWavFile
            if (f != null && f.parentFile?.name != "tts_utterance_cache") {
                f.delete()
            }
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
            host.requestTtsAudioFocus()
            textToSpeech?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (e: Exception) {
            Log.w(TAG, "playQuickAck failed: ${e.message}")
        }
    }

    fun release() {
        try {
            liveWav?.release()
            liveWav = null
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
            mediaPlayer = null
        } catch (_: Exception) {}
        try {
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
    }
}
