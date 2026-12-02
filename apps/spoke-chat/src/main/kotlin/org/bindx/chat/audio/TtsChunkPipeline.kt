package org.bindx.chat.audio

import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.audio.duplex.StreamingBase64Decoder
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.WavPcmExtractor
import org.bindx.chat.audio.TtsPlayback.Companion.INTER_SENTENCE_PAUSE_MS
import org.bindx.chat.audio.TtsPlayback.Companion.shouldApplyInterSentencePause
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

// Utterance chunk pipeline for TtsPlayback (split from TtsPlayback.kt, Sprint 26).

internal fun TtsPlayback.beginUtterance(
    preferredVoice: String?,
    onDone: (() -> Unit)?,
    seedText: String?,
    cleanUtteranceText: String? = null,
    ttsOptions: TtsRuleOptions? = null,
    effectiveSpeed: Float = TtsRuleOptions.DEFAULT_SPEED,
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

    val isPlatform = preferredVoice == SpeechInCatalog.PLATFORM_TTS_ID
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
            consumeChunksAndPlay(inbox, client, preferredVoice, onDone, myGeneration, cleanUtteranceText, ttsOptions, effectiveSpeed)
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

internal sealed interface PlaybackItem {
    data class Audio(val dataUri: String, val chunkText: String = "", val playedLive: Boolean = false) : PlaybackItem
    data class Fallback(val text: String) : PlaybackItem
    data class Failed(val message: String) : PlaybackItem
}

internal data class SynthChunk(val dataUri: String, val playedLive: Boolean)

/**
 * Producer synths the next sentence while the consumer plays the current WAV
 * (serial OrtSession.run on the hub; prefetch hides MediaPlayer prepare).
 */
internal suspend fun TtsPlayback.consumeChunksAndPlay(
    chunks: ReceiveChannel<String>,
    client: BindXClient?,
    preferredVoice: String?,
    onDone: (() -> Unit)?,
    myGeneration: Long,
    cleanUtteranceText: String? = null,
    ttsOptions: TtsRuleOptions? = null,
    effectiveSpeed: Float = TtsRuleOptions.DEFAULT_SPEED,
) {
    val playQueue = Channel<PlaybackItem>(capacity = 2)
    val pcmAccumulator = ByteArrayOutputStream()
    var detectedSampleRate = 24000
    var anyFallback = false
    // Speaker-button playback starts on the first audio token. Voice mode keeps the VoIP track.
    val live: StreamingWavPlayer? = if (host.isContinuousMode) {
        null
    } else {
        StreamingWavPlayer(scope, initialSpeed = effectiveSpeed) {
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
    val producerDone = java.util.concurrent.atomic.AtomicBoolean(false)
    val paceJob = if (live != null && client != null) {
        scope.launch {
            try {
                while (isActive && myGeneration == ttsGeneration) {
                    if (live.paused) {
                        client.reportSpeechPace(-1, -1)
                    } else {
                        val queued = live.queuedAudioMs()
                        client.reportSpeechPace(queued, readyUnsentSpeechChars())
                        if (live.started) {
                            val baseSpeed = if (isStreamingGenerationActive) {
                                TtsPlayback.autoSpeakEffectiveSpeed(userTargetSpeed)
                            } else {
                                userTargetSpeed
                            }
                            val moreAudioExpected = isStreamingGenerationActive || !producerDone.get()
                            val currentSpeed = live.currentPlaybackSpeed()
                            val nextSpeed = SpeechPace.adaptivePlaybackSpeed(
                                currentSpeed = currentSpeed,
                                targetSpeed = baseSpeed,
                                queuedAudioMs = queued,
                                moreAudioExpected = moreAudioExpected,
                            )
                            if (kotlin.math.abs(nextSpeed - currentSpeed) >= 0.005f) {
                                live.setPlaybackSpeed(nextSpeed)
                            }
                        }
                    }
                    delay(SpeechPace.REPORT_INTERVAL_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    } else {
        null
    }
    val producer = scope.launch {
        var index = 0
        try {
            for (chunk in chunks) {
                ensureActive()
                if (myGeneration != ttsGeneration) return@launch
                while (SpeechPace.holdNextChunk(live?.queuedAudioMs() ?: -1, index > 0, Lfm3Voices.isLfm3(preferredVoice))) {
                    ensureActive()
                    if (myGeneration != ttsGeneration) return@launch
                    delay(SpeechPace.REPORT_INTERVAL_MS)
                }
                releaseUnsent(chunk)
                index++
                Log.i(TAG, "TTS chunk $index synth: '${chunk.take(40)}...'")
                val isSupported = SpeechTextSanitizer.isPiperSupported(chunk)
                val payload = if (isSupported) {
                    try {
                        synthNeuralChunk(client, chunk, preferredVoice, myGeneration, live, effectiveSpeed)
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
            producerDone.set(true)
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
        paceJob?.cancel()
        try {
            client?.reportSpeechPace(-1, -1)
        } catch (_: Exception) {
        }
        producer.cancel()
        if (!completed) {
            live?.release()
            if (liveWav === live) liveWav = null
        }
        if (synthProducerJob === producer) {
            synthProducerJob = null
        }
    }
    val cacheText = cleanUtteranceText?.takeIf { it.isNotBlank() } ?: streamingCacheText
    val cacheOpts = ttsOptions ?: streamingCacheOptions
    if (myGeneration == ttsGeneration && !anyFallback && pcmAccumulator.size() > 0 && !cacheText.isNullOrBlank()) {
        try {
            val fullPcm = pcmAccumulator.toByteArray()
            val fullWav = wrapWav(fullPcm, detectedSampleRate)
            val targetFile = getUtteranceCacheFile(cacheText, preferredVoice, cacheOpts)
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

internal fun TtsPlayback.isSentenceEnding(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return false
    val last = trimmed.last()
    return last == '.' || last == '?' || last == '!' || last == '…' || last == '。' || last == '！' || last == '？' || last == ':' || last == ';'
}

internal suspend fun TtsPlayback.synthNeuralChunk(
    client: BindXClient?,
    chunk: String,
    preferredVoice: String?,
    myGeneration: Long,
    live: StreamingWavPlayer?,
    effectiveSpeed: Float = TtsRuleOptions.DEFAULT_SPEED,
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
        allowWebApi = false,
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
        withContext(Dispatchers.Main) {
            host.onHubStatusUpdate(InferenceStatus.IDLE, InferenceStatusDetail.encode(Modality.TTS, ""))
        }
    }
    val fullPayload = audioBuffer.toString()
    if (myGeneration != ttsGeneration) return null
    hubError?.let { throw ReadAloudException(it) }
    if (!fullPayload.startsWith("data:audio")) throw ReadAloudException(ReadAloudPolicy.NO_AUDIO)
    return SynthChunk(fullPayload, playedLive)
}
