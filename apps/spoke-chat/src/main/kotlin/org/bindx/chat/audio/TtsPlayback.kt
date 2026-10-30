package org.bindx.chat.audio

import android.media.MediaPlayer
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.bindx.audio.duplex.StreamingBase64Decoder
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.WavPcmExtractor
import org.bindx.audio.duplex.concreteWavSizes
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.audio.SpeechWords
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

/**
 * Neural (Piper) and platform TTS playback for Spoke.
 * Extracted from [AudioAssistant] for INFRA-03 — behavior unchanged.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class TtsPlayback(
    private val context: android.content.Context,
    private val scope: CoroutineScope,
    private val hubClientProvider: (() -> BindXClient?)?,
    private val host: Host,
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

    private val TAG = "SpokeAudioAssistant"

    companion object {
        internal const val INTER_SENTENCE_PAUSE_MS = 300L

        internal fun shouldApplyInterSentencePause(voice: String?): Boolean {
            if (voice == null) return true
            return !voice.contains("phonon", ignoreCase = true)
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
    var playbackState: TtsPlaybackState = TtsPlaybackState.IDLE
        private set
    internal var isTtsPlaying: Boolean = false
    internal var mediaPlayer: MediaPlayer? = null
    internal val platformSpeaking: Boolean
        get() = textToSpeech?.isSpeaking == true

    private var textToSpeech: TextToSpeech? = null
    private var ttsJob: Job? = null
    private var synthProducerJob: Job? = null
    private var liveWav: StreamingWavPlayer? = null

    /** Bumps on every speak()/stopSpeaking() so stale jobs never play audio. */
    private var ttsGeneration: Long = 0L

    /** Inbox of sanitized sentence chunks for the current utterance (prefetch producer). */
    private var chunkInbox: Channel<String>? = null

    /** Chunks that arrived before beginUtterance opened the inbox (or after close). */
    private val pendingSpeakChunks = ArrayDeque<String>()
    private var isTtsInitialized = false
    private var isTtsPaused = false
    private var lastSpeakText: String? = null
    internal var lastPreferredVoice: String? = null
    private var lastOnDone: (() -> Unit)? = null
    private var lastWavFile: File? = null

    /** Installed before [TextToSpeech.stop] so a restart is not reported as the end of playback. */
    private val ignoredUtteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) {}
        override fun onError(utteranceId: String?) {}
    }

    private fun getUtteranceCacheFile(
        cleanText: String,
        preferredVoice: String?,
        options: TtsRuleOptions?,
    ): File {
        val cacheDir = File(context.cacheDir, "tts_utterance_cache").apply { mkdirs() }
        val rawKey = "${preferredVoice.orEmpty()}|${options?.preset.orEmpty()}|${options?.voicePrompt.orEmpty()}|$cleanText"
        val hash = try {
            val md = java.security.MessageDigest.getInstance("MD5")
            val digest = md.digest(rawKey.toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            rawKey.hashCode().toString()
        }
        return File(cacheDir, "utt_$hash.wav")
    }

    private fun pruneUtteranceCacheIfNeeded() {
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

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size
        val out = ByteArray(44 + dataSize)
        fun putStr(o: Int, s: String) {
            for (i in s.indices) out[o + i] = s[i].code.toByte()
        }
        fun putInt(o: Int, v: Int) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
            out[o + 2] = ((v shr 16) and 0xff).toByte()
            out[o + 3] = ((v shr 24) and 0xff).toByte()
        }
        fun putShort(o: Int, v: Int) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
        }
        putStr(0, "RIFF")
        putInt(4, 36 + dataSize)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, sampleRate)
        putInt(28, sampleRate * 2)
        putShort(32, 2)
        putShort(34, 16)
        putStr(36, "data")
        putInt(40, dataSize)
        System.arraycopy(pcm, 0, out, 44, dataSize)
        return out
    }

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

    private fun finishPlayback(onDone: (() -> Unit)?) {
        host.stopBargeInMonitor()
        isTtsPlaying = false
        isTtsPaused = false
        host.abandonTtsAudioFocus()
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
                    playWavAndAwait(cacheFile, onDone, myGeneration)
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
        beginUtterance(preferredVoice, onDone, seedText = cleanText, cleanUtteranceText = cleanText, ttsOptions = ttsOptions)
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
        val fragments = SpeechTextSanitizer.segmentByScript(clean).ifEmpty { listOf(clean) }
        val inbox = chunkInbox
        if (inbox != null) {
            for (fragment in fragments) {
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
                pendingSpeakChunks.addLast(fragment)
            }
        }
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

    private fun beginUtterance(
        preferredVoice: String?,
        onDone: (() -> Unit)?,
        seedText: String?,
        cleanUtteranceText: String? = null,
        ttsOptions: TtsRuleOptions? = null,
    ) {
        lastSpeakText = seedText
        lastPreferredVoice = preferredVoice
        lastOnDone = onDone
        isTtsPaused = false

        // Single-flight: drop barge-in monitor + prior player focus before a new utterance.
        // Bump the generation before stop so the interrupted utterance cannot report idle.
        host.stopBargeInMonitor()
        val myGeneration = synchronized(host.lock) {
            ++ttsGeneration
            stopSpeakingLocked(bumpGeneration = false, clearCache = true)
            ttsGeneration
        }
        host.abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.LOADING)

        val client = hubClientProvider?.invoke()
        val hasOnDeviceTts = try {
            client?.hasCapability(Modality.TTS) == true
        } catch (e: Exception) {
            Log.e(TAG, "hasCapability(TTS) check threw: ${e.message}", e)
            false
        }
        Log.i(TAG, "utterance start: client=$client, hasOnDeviceTts=$hasOnDeviceTts, voice=$preferredVoice, gen=$myGeneration")

        val isPlatform = SpeechInCatalog.isPlatformTts(preferredVoice)
        val route = ReadAloudPolicy.route(preferredVoice, isPlatform, hasOnDeviceTts)
        if (route == ReadAloudPolicy.Route.FAIL) {
            chunkInbox = null
            failReadAloud(preferredVoice, ReadAloudPolicy.NO_HUB, onDone)
            return
        }
        if (route == ReadAloudPolicy.Route.PLATFORM) {
            chunkInbox = null
            val text = seedText
            if (!text.isNullOrBlank()) {
                speakWithPlatformTts(text, onDone)
            } else {
                // Streaming without Piper / on platform: finishSpeakQueue will play lastSpeakText.
                Log.i(TAG, "Platform voice selected or no on-device TTS; will use platform engine when queue finishes")
            }
            return
        }

        val inbox = Channel<String>(Channel.UNLIMITED)
        chunkInbox = inbox
        flushPendingSpeakChunks()
        ttsJob = scope.launch {
            try {
                consumeChunksAndPlay(inbox, client, preferredVoice, onDone, myGeneration, cleanUtteranceText, ttsOptions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (myGeneration != ttsGeneration) return@launch
                synchronized(host.lock) {
                    try {
                        mediaPlayer?.stop()
                        mediaPlayer?.reset()
                        mediaPlayer?.release()
                    } catch (_: Exception) {}
                    mediaPlayer = null
                }
                failReadAloud(preferredVoice, e.message, onDone)
            }
        }
    }

    private sealed interface PlaybackItem {
        data class Audio(val dataUri: String, val chunkText: String = "", val playedLive: Boolean = false) : PlaybackItem
        data class Fallback(val text: String) : PlaybackItem
        data class Failed(val message: String) : PlaybackItem
    }

    private data class SynthChunk(val dataUri: String, val playedLive: Boolean)

    /** Stops the utterance and tells the UI why. Never speaks the text with the platform voice instead. */
    private fun failReadAloud(preferredVoice: String?, cause: String?, onDone: (() -> Unit)?) {
        val message = ReadAloudPolicy.message(preferredVoice, cause)
        Log.e(TAG, "TEST_TTS_READ_ALOUD_FAILED $message")
        host.postToMain { host.onReadAloudFailed(message) }
        finishPlayback(onDone)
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
        myGeneration: Long,
        cleanUtteranceText: String? = null,
        ttsOptions: TtsRuleOptions? = null,
    ) {
        val playQueue = Channel<PlaybackItem>(capacity = 2)
        val pcmAccumulator = ByteArrayOutputStream()
        var detectedSampleRate = 24000
        var anyFallback = false
        // Speaker-button playback starts on the first audio token. Voice mode keeps the VoIP track.
        val live: StreamingWavPlayer? = if (host.isContinuousMode) {
            null
        } else {
            StreamingWavPlayer(scope) {
                if (myGeneration != ttsGeneration) return@StreamingWavPlayer false
                host.requestTtsAudioFocus()
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                host.onTtsPlaybackStarted()
                Log.i(TAG, "TTS live playback started")
                true
            }.also { liveWav = it }
        }
        val producer = scope.launch {
            var index = 0
            try {
                for (chunk in chunks) {
                    ensureActive()
                    if (myGeneration != ttsGeneration) return@launch
                    index++
                    Log.i(TAG, "TTS chunk $index synth: '${chunk.take(40)}...'")
                    val isSupported = SpeechTextSanitizer.isPiperSupported(chunk)
                    val payload = if (isSupported) {
                        try {
                            synthNeuralChunk(client, chunk, preferredVoice, myGeneration, live)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Fail fast: no platform voice for a failed BindX chunk.
                            Log.e(TAG, "TTS chunk $index synth failed: ${e.message}")
                            if (myGeneration == ttsGeneration) playQueue.send(PlaybackItem.Failed(e.message ?: ReadAloudPolicy.NO_AUDIO))
                            return@launch
                        }
                    } else {
                        Log.i(TAG, "TTS chunk $index has non-Latin script ('${chunk.take(30)}...'); routing directly to platform TTS fallback")
                        null
                    }
                    if (myGeneration != ttsGeneration) return@launch
                    if (payload != null) {
                        playQueue.send(PlaybackItem.Audio(payload.dataUri, chunk, payload.playedLive))
                    } else {
                        // Only a non-Latin chunk reaches here (routed to the platform voice with a notice).
                        playQueue.send(PlaybackItem.Fallback(chunk))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "TTS producer failed: ${e.message}")
            } finally {
                playQueue.close()
            }
        }
        synthProducerJob = producer
        var played = 0
        var lastItemWasSentenceEnd = false
        var fallbackNotified = false
        var completed = false
        try {
            for (item in playQueue) {
                currentCoroutineContext().ensureActive()
                if (myGeneration != ttsGeneration) return
                if (played > 0 && lastItemWasSentenceEnd && shouldApplyInterSentencePause(preferredVoice)) {
                    kotlinx.coroutines.delay(INTER_SENTENCE_PAUSE_MS)
                    if (myGeneration != ttsGeneration) return
                }
                when (item) {
                    is PlaybackItem.Audio -> {
                        played++
                        lastItemWasSentenceEnd = isSentenceEnding(item.chunkText)
                        Log.i(TAG, "TTS play chunk $played (prefetch may already be synthing next)")
                        try {
                            val base64Data = item.dataUri.substringAfter("base64,")
                            val audioBytes = Base64.decode(base64Data, Base64.DEFAULT)
                            val decoded = VoipSessionManager.decodeWavPcm16Mono(audioBytes)
                            if (decoded != null) {
                                val (rawPcm, rate) = decoded
                                detectedSampleRate = rate
                                if (pcmAccumulator.size() > 0 && lastItemWasSentenceEnd && shouldApplyInterSentencePause(preferredVoice)) {
                                    val silenceBytes = ByteArray((rate * 2 * 0.15).toInt())
                                    pcmAccumulator.write(silenceBytes)
                                }
                                pcmAccumulator.write(rawPcm)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Accumulating chunk PCM failed: ${e.message}")
                        }
                        if (item.playedLive) {
                            Log.i(TAG, "TTS chunk $played already on the live track")
                        } else {
                            playWavDataUri(item.dataUri, null, myGeneration, awaitCompletion = true)
                        }
                    }

                    is PlaybackItem.Failed -> {
                        if (myGeneration == ttsGeneration) failReadAloud(preferredVoice, item.message, onDone)
                        return
                    }

                    is PlaybackItem.Fallback -> {
                        anyFallback = true
                        if (myGeneration == ttsGeneration) {
                            if (!fallbackNotified) {
                                fallbackNotified = true
                                val detectedLang = SpeechTextSanitizer.detectLanguageLocale(item.text).displayLanguage.takeIf { it.isNotBlank() } ?: "non-English"
                                host.postToMain {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Using system TTS for $detectedLang speech",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            played++
                            lastItemWasSentenceEnd = isSentenceEnding(item.text)
                            Log.i(TAG, "TTS play fallback chunk $played via platform TextToSpeech ('${item.text.take(30)}...')")
                            speakChunkWithPlatformTtsAndAwait(item.text, myGeneration)
                        }
                    }
                }
            }
            if (myGeneration == ttsGeneration) {
                live?.awaitDrained()
                completed = true
            }
        } finally {
            producer.cancel()
            if (!completed) {
                live?.release()
                if (liveWav === live) liveWav = null
            }
            if (synthProducerJob === producer) {
                synthProducerJob = null
            }
        }
        if (myGeneration == ttsGeneration && !anyFallback && pcmAccumulator.size() > 0 && !cleanUtteranceText.isNullOrBlank()) {
            try {
                val fullPcm = pcmAccumulator.toByteArray()
                val fullWav = wrapWav(fullPcm, detectedSampleRate)
                val targetFile = getUtteranceCacheFile(cleanUtteranceText, preferredVoice, ttsOptions)
                val tmpFile = File.createTempFile("utt_save_", ".tmp", context.cacheDir)
                tmpFile.writeBytes(fullWav)
                if (tmpFile.renameTo(targetFile)) {
                    Log.i(TAG, "Saved full utterance WAV cache: ${targetFile.name} (${fullWav.size} bytes)")
                    lastWavFile = targetFile
                    pruneUtteranceCacheIfNeeded()
                } else {
                    targetFile.writeBytes(fullWav)
                    tmpFile.delete()
                    lastWavFile = targetFile
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed saving utterance WAV cache: ${e.message}")
            }
        }
        if (myGeneration == ttsGeneration) {
            finishPlayback(onDone)
            if (host.isContinuousMode) host.startListeningAfterDelay()
        }
    }

    private fun isSentenceEnding(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val last = trimmed.last()
        return last == '.' || last == '?' || last == '!' || last == '…' || last == '。' || last == '！' || last == '？' || last == ':' || last == ';'
    }

    private suspend fun speakChunkWithPlatformTtsAndAwait(text: String, generation: Long) {
        if (generation != ttsGeneration) return
        val tts = textToSpeech ?: return
        if (!isTtsInitialized) return

        // Adapt language based on character script (VOICE-04)
        val locale = SpeechTextSanitizer.detectLanguageLocale(text)
        try {
            val avail = tts.isLanguageAvailable(locale)
            if (avail >= TextToSpeech.LANG_AVAILABLE) {
                tts.language = locale
            } else {
                tts.language = Locale.US
            }
        } catch (_: Exception) {}

        suspendCancellableCoroutine { cont ->
            val utteranceId = "chunk_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}"
            val listener = object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (id == utteranceId) {
                        isTtsPlaying = true
                        isTtsPaused = false
                        notifyPlayback(TtsPlaybackState.PLAYING)
                        host.onTtsPlaybackStarted()
                    }
                }

                override fun onDone(id: String?) {
                    if (id == utteranceId && cont.isActive) {
                        cont.resume(Unit)
                    }
                }

                override fun onError(id: String?) {
                    if (id == utteranceId && cont.isActive) {
                        cont.resume(Unit)
                    }
                }
            }
            tts.setOnUtteranceProgressListener(listener)
            cont.invokeOnCancellation {
                try {
                    tts.stop()
                } catch (_: Exception) {}
            }
            host.requestTtsAudioFocus()
            val res = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (res != TextToSpeech.SUCCESS && cont.isActive) {
                cont.resume(Unit)
            }
        }
    }

    private suspend fun synthNeuralChunk(
        client: BindXClient?,
        chunk: String,
        preferredVoice: String?,
        myGeneration: Long,
        live: StreamingWavPlayer?,
    ): SynthChunk? {
        if (client == null) return null
        val audioBuffer = StringBuilder()
        var sawToken = false
        var playedLive = false
        var hubError: String? = null
        val decoder = StreamingBase64Decoder()
        val extractor = WavPcmExtractor()
        // streamEvents so Hub LOADING/WARMING/GENERATING reach parking (IPC-01.2).
        val voiceOptions = preferredVoice?.let { TtsOptionsPrefs.load(context, it) }
        val voicePrompt = Lfm3Voices.promptFor(preferredVoice, voiceOptions?.voicePrompt?.takeIf { it.isNotBlank() })
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = host.auditSessionId,
            prompt = chunk,
            systemPrompt = voicePrompt,
            modality = Modality.TTS,
            preferredModelId = preferredVoice,
            executionMode = ExecutionMode.INTERACTIVE,
            allowCloudFallback = false,
            textParams = TextGenerationParams(maxTokens = 1024),
        )
        fun feed(bytes: ByteArray) {
            if (live == null || bytes.isEmpty() || myGeneration != ttsGeneration) return
            val pcm = extractor.push(bytes)
            if (extractor.sampleRate <= 0) return
            if (live.pushPcm(extractor.sampleRate, pcm)) playedLive = true
        }
        try {
            client.streamEvents(request).collect { event ->
                currentCoroutineContext().ensureActive()
                if (myGeneration != ttsGeneration) return@collect
                when (event) {
                    is InferenceEvent.StatusUpdate -> {
                        withContext(Dispatchers.Main) {
                            host.onHubStatusUpdate(event.statusCode, event.detailMessage)
                        }
                    }

                    is InferenceEvent.Token -> {
                        audioBuffer.append(event.text)
                        feed(decoder.append(event.text))
                        if (!sawToken && event.text.isNotBlank()) {
                            sawToken = true
                            // Hub stream token can race ahead of Lane 1 status code 4 — deduce GENERATING.
                            withContext(Dispatchers.Main) {
                                host.onHubStatusUpdate(
                                    InferenceStatus.GENERATING,
                                    InferenceStatusDetail.encode(Modality.TTS, ""),
                                )
                            }
                        }
                    }

                    is InferenceEvent.Error -> {
                        Log.w(TAG, "TTS streamEvents error: ${event.message}")
                        hubError = event.message
                    }

                    else -> Unit
                }
            }
            if (myGeneration == ttsGeneration) feed(decoder.finish())
        } finally {
            withContext(Dispatchers.Main) { host.onHubStatusUpdate(0, null) }
        }
        val fullPayload = audioBuffer.toString()
        if (myGeneration != ttsGeneration) return null
        hubError?.let { throw ReadAloudException(it) }
        if (!fullPayload.startsWith("data:audio")) throw ReadAloudException(ReadAloudPolicy.NO_AUDIO)
        return SynthChunk(fullPayload, playedLive)
    }

    private suspend fun playWavDataUri(
        dataUri: String,
        onDone: (() -> Unit)?,
        generation: Long = ttsGeneration,
        awaitCompletion: Boolean = false,
    ) {
        if (generation != ttsGeneration) {
            Log.i(TAG, "Skip playWav for stale gen=$generation current=$ttsGeneration")
            return
        }
        try {
            val base64Data = dataUri.substringAfter("base64,")
            val audioBytes = concreteWavSizes(Base64.decode(base64Data, Base64.DEFAULT))
            if (audioBytes.size < 44) {
                throw IllegalStateException("TTS WAV too small (${audioBytes.size} bytes); refusing to play (possible OOM/corrupt synth)")
            }
            val tempFile = File.createTempFile("tts_neural_", ".wav", context.cacheDir)
            tempFile.writeBytes(audioBytes)

            if (generation != ttsGeneration) {
                tempFile.delete()
                return
            }

            lastWavFile?.takeIf { it != tempFile && it.parentFile?.name != "tts_utterance_cache" }?.delete()
            lastWavFile = tempFile
            Log.i(TAG, "Playing on-device neural WAV audio (${audioBytes.size} bytes)")
            Log.i(
                TAG,
                "TEST_CHAT_TTS_SUCCESS: session=$host.auditSessionId bytes=${audioBytes.size}",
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
     * Play a WAV file through the VoIP [AudioTrack] (VOICE-01). Returns false to fall back to MediaPlayer.
     */
    private suspend fun playWavViaVoipTrack(file: File, generation: Long): Boolean {
        if (generation != ttsGeneration) return true
        // Transcript speaker-icon replay must stay on MediaPlayer (VOICE-01 replay isolation).
        if (!host.isContinuousMode) return false
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            Log.w(TAG, "read WAV failed: ${e.message}")
            return false
        }
        val decoded = VoipSessionManager.decodeWavPcm16Mono(bytes) ?: return false
        val (rawPcm, rate) = decoded
        val pcm = if (rate == VoipSessionManager.SAMPLE_RATE) {
            rawPcm
        } else {
            Log.i(TAG, "Resampling TTS WAV $rate Hz -> ${VoipSessionManager.SAMPLE_RATE} Hz for VoIP AudioTrack")
            VoipSessionManager.resamplePcm16Mono(rawPcm, rate)
        }
        val session = try {
            host.ensureVoipSession()
        } catch (e: Exception) {
            Log.w(TAG, "ensureVoipSession threw: ${e.message}")
            null
        } ?: return false
        return withContext(Dispatchers.IO) {
            try {
                host.requestTtsAudioFocus()
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                host.onTtsPlaybackStarted()
                Log.i(TAG, "Playing neural TTS via VoIP AudioTrack (${pcm.size} bytes PCM)")
                val written = session.writePcm16(pcm)
                if (written <= 0) {
                    Log.w(TAG, "AudioTrack write failed ($written)")
                    return@withContext false
                }
                // Brief settle so the last buffer drains completely through the speaker
                kotlinx.coroutines.delay(200)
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
                host.abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                onDone.invoke()
                if (host.isContinuousMode) host.startListeningAfterDelay()
            }
            return
        }
        suspendCancellableCoroutine { cont ->
            try {
                mediaPlayer?.release()
            } catch (_: Exception) {}
            val player = MediaPlayer()
            mediaPlayer = player
            host.applyPlaybackAudioAttributes(player)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                if (generation != ttsGeneration) return@setOnCompletionListener
                // Keep isTtsPlaying across mid-utterance sentence chunks so VAD stays armed.
                // Final onDone tears down focus / monitor.
                if (onDone != null) {
                    isTtsPlaying = false
                    isTtsPaused = false
                    host.stopBargeInMonitor()
                    host.abandonTtsAudioFocus()
                    notifyPlayback(TtsPlaybackState.IDLE)
                    onDone.invoke()
                    if (host.isContinuousMode) host.startListeningAfterDelay()
                }
                if (cont.isActive) cont.resume(Unit)
            }
            player.setOnErrorListener { _, what, extra ->
                if (generation != ttsGeneration) return@setOnErrorListener true
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                finishPlayback(onDone)
                if (cont.isActive) cont.resume(Unit)
                true
            }
            cont.invokeOnCancellation {
                try {
                    player.setOnCompletionListener(null)
                    player.setOnErrorListener(null)
                    player.stop()
                    player.reset()
                    player.release()
                } catch (_: Exception) {}
                if (mediaPlayer === player) mediaPlayer = null
            }
            try {
                host.requestTtsAudioFocus()
                player.prepare()
                host.applyBargeInDuck(player)
                player.start()
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                host.onTtsPlaybackStarted()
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
        host.requestTtsAudioFocus()
        mediaPlayer = MediaPlayer().apply {
            host.applyPlaybackAudioAttributes(this)
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                if (generation != ttsGeneration) return@setOnCompletionListener
                host.stopBargeInMonitor()
                isTtsPlaying = false
                isTtsPaused = false
                host.abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                onDone?.invoke()
                if (host.isContinuousMode) {
                    host.startListeningAfterDelay()
                }
            }
            setOnErrorListener { _, _, _ ->
                if (generation != ttsGeneration) return@setOnErrorListener true
                finishPlayback(onDone)
                true
            }
            prepare()
            host.applyBargeInDuck(this)
            start()
        }
        isTtsPlaying = true
        isTtsPaused = false
        notifyPlayback(TtsPlaybackState.PLAYING)
        host.onTtsPlaybackStarted()
    }

    private fun speakWithPlatformTts(cleanText: String, onDone: (() -> Unit)?) {
        val generation = ttsGeneration
        synchronized(host.lock) {
            try {
                mediaPlayer?.stop()
                mediaPlayer?.reset()
                mediaPlayer?.release()
            } catch (_: Exception) {}
            mediaPlayer = null
        }

        if (!isTtsInitialized || textToSpeech == null) {
            host.onError("Text-to-speech engine is not ready.")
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
                if (generation != ttsGeneration) return
                isTtsPlaying = true
                isTtsPaused = false
                notifyPlayback(TtsPlaybackState.PLAYING)
                host.onTtsPlaybackStarted()
                val latency = System.currentTimeMillis() - t0
                Log.i(TAG, "Platform TextToSpeech playback started (audio generation latency: ${latency}ms)")
            }

            override fun onDone(id: String?) {
                if (generation != ttsGeneration) return
                host.stopBargeInMonitor()
                isTtsPlaying = false
                isTtsPaused = false
                host.abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                Log.i(TAG, "Platform TextToSpeech playback completed.")
                onDone?.invoke()
                if (host.isContinuousMode) {
                    host.startListeningAfterDelay()
                }
            }

            override fun onError(id: String?) {
                if (generation != ttsGeneration) return
                Log.w(TAG, "Platform TextToSpeech playback encountered an error.")
                finishPlayback(onDone)
            }
        })

        host.requestTtsAudioFocus()
        textToSpeech?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    /** Cancel playback, drop the cached WAV, and return to idle. */
    fun stopSpeaking() {
        host.stopBargeInMonitor()
        synchronized(host.lock) { stopSpeakingLocked() }
        host.abandonTtsAudioFocus()
        notifyPlayback(TtsPlaybackState.IDLE)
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
        try {
            chunkInbox?.close()
        } catch (_: Exception) {}
        chunkInbox = null
        synchronized(pendingSpeakChunks) { pendingSpeakChunks.clear() }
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
