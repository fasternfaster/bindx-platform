package org.bindx.manager.ui.components.playground

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.AudioStreamEvent
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry

// Platform recognizer and live streaming for SttPlaygroundState (split from SttPlaygroundHarness.kt, Sprint 26).

// Helper: Platform SpeechRecognizer streaming
// Helper: Platform SpeechRecognizer streaming
internal fun SttPlaygroundState.startStreamingPlatformStt() {
    if (!hasMicPermission) {
        requestMicPermission()
        return
    }
    val recognizer = platformRecognizer
    if (recognizer == null) {
        errorMessage = "Platform SpeechRecognizer is not available on this device."
        return
    }
    stopAll()
    resetAudio()
    errorMessage = null
    isRecording = true
    isTranscribing = true
    recordingDurationSec = 0
    statusHint = "Listening (Platform)…"
    transcriptText = ""
    partialToken = ""
    val t0 = System.currentTimeMillis()
    var firstTokenTime = 0L
    val accumulatedTranscript = StringBuilder()
    updateTelemetry(PlaygroundTelemetry(isRunning = true))

    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, org.bindx.runtime.common.audio.PlatformFileSpeechRecognizer.PARTIAL_RESULTS)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
    }

    // Live timer coroutine (capped at 30s in snippet mode)
    coroutineScope.launch {
        val startMs = System.currentTimeMillis()
        while (isRecording) {
            kotlinx.coroutines.delay(200)
            recordingDurationSec = ((System.currentTimeMillis() - startMs) / 1000).toInt()
            if (inputMode == SttInputMode.SNIPPET && recordingDurationSec >= 30) {
                isRecording = false
                isTranscribing = false
                liveRmsLevel = 0f
                statusHint = "Complete"
                updateTelemetry(lastTelemetry.copy(isRunning = false))
                try {
                    recognizer.stopListening()
                } catch (_: Exception) {}
                break
            }
        }
    }

    recognizer.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (isRecording) statusHint = "Listening…"
        }

        override fun onBeginningOfSpeech() {
            if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
            if (isRecording) statusHint = "Recognizing…"
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (isRecording) {
                // Android rmsdB is typically -2.0 to 10.0 dB.
                // Map to 0.0 .. 10.0 scale for AudioWaveformVisualizer
                val normalized = if (rmsdB > -2f) ((rmsdB + 2f) / 12f * 10f) else 0f
                liveRmsLevel = normalized.coerceIn(0f, 10f)
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            if (isRecording) statusHint = "Processing…"
        }

        override fun onError(error: Int) {
            // If stopped by user, ignore error
            if (!isRecording) return

            // Silence timeout or no match: continue listening until user taps Stop
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                if (isRecording) {
                    try {
                        recognizer.startListening(intent)
                    } catch (_: Exception) {}
                }
                return
            }

            if (error == SpeechRecognizer.ERROR_CLIENT) {
                if (isRecording) {
                    try {
                        recognizer.startListening(intent)
                    } catch (_: Exception) {}
                }
                return
            }

            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Insufficient permissions"
                SpeechRecognizer.ERROR_NETWORK -> "Network error"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RecognitionService busy"
                SpeechRecognizer.ERROR_SERVER -> "Server error"
                else -> "Platform recognizer error $error"
            }
            errorMessage = msg
            statusHint = "Error"
            isRecording = false
            isTranscribing = false
            liveRmsLevel = 0f
            updateTelemetry(lastTelemetry.copy(isRunning = false))
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = matches?.firstOrNull() ?: ""
            if (text.isNotBlank()) {
                if (accumulatedTranscript.isNotEmpty()) accumulatedTranscript.append(" ")
                accumulatedTranscript.append(text)
                transcriptText = accumulatedTranscript.toString()
            }

            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            val ttft = if (firstTokenTime > 0L) firstTokenTime - t0 else elapsed
            val words = transcriptText.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
            val tokPerSec = (words.toDouble() * 1000.0) / elapsed
            val currentRss = getProcessRssMb(context)
            if (currentRss > sessionPeakRss) sessionPeakRss = currentRss

            updateTelemetry(
                PlaygroundTelemetry(
                    ttftMs = ttft,
                    durationMs = elapsed,
                    totalTokens = words,
                    tokPerSec = tokPerSec,
                    peakRssMb = sessionPeakRss,
                    isRunning = isRecording,
                ),
            )

            if (isRecording) {
                statusHint = "Listening…"
                try {
                    recognizer.startListening(intent)
                } catch (_: Exception) {}
            } else {
                statusHint = "Complete"
                isRecording = false
                isTranscribing = false
                liveRmsLevel = 0f
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = matches?.firstOrNull() ?: ""
            if (text.isNotBlank()) {
                if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
                val currentCombined = if (accumulatedTranscript.isEmpty()) text else "$accumulatedTranscript $text"
                transcriptText = currentCombined
                partialToken = text

                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                val ttft = firstTokenTime - t0
                val words = currentCombined.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                val tokPerSec = (words.toDouble() * 1000.0) / elapsed
                val currentRss = getProcessRssMb(context)
                if (currentRss > sessionPeakRss) sessionPeakRss = currentRss

                updateTelemetry(
                    PlaygroundTelemetry(
                        ttftMs = ttft,
                        durationMs = elapsed,
                        totalTokens = words,
                        tokPerSec = tokPerSec,
                        peakRssMb = sessionPeakRss,
                        isRunning = true,
                    ),
                )
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    })
    recognizer.startListening(intent)
}

// Helper: Toggle Live Streaming Microphone
internal fun SttPlaygroundState.toggleLiveStreaming() {
    val selectedModel = selectedModel
    val bindxClient = bindxClient
    if (streamingJob != null || (selectedModel.id == "platform-speech-recognizer" && isRecording)) {
        if (selectedModel.id == "platform-speech-recognizer") {
            stopSnippetRecording()
        } else {
            val now = System.currentTimeMillis()
            val elapsed = (now - activeStreamT0).coerceAtLeast(1L)
            val ttft = if (activeStreamFirstTokenTime > 0L) activeStreamFirstTokenTime - activeStreamT0 else elapsed
            val words = transcriptText.split("\\s+".toRegex()).filter { it.isNotBlank() }.size.coerceAtLeast(activeStreamTokens)
            val currentRss = getProcessRssMb(context)
            if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
            updateTelemetry(
                PlaygroundTelemetry(
                    ttftMs = ttft,
                    durationMs = elapsed,
                    totalTokens = words,
                    tokPerSec = if (elapsed > 0 && words > 0) (words.toDouble() * 1000.0) / elapsed else 0.0,
                    peakRssMb = sessionPeakRss,
                    isRunning = false,
                ),
            )
            stopAll(keepTelemetry = true)
        }
        return
    }

    if (!hasMicPermission) {
        requestMicPermission()
        return
    }

    if (selectedModel.id == "platform-speech-recognizer") {
        startStreamingPlatformStt()
        return
    }

    stopAll()
    errorMessage = null
    transcriptText = ""
    isTranscribing = true
    isRecording = true
    statusHint = "Streaming microphone to STT engine…"
    activeStreamT0 = System.currentTimeMillis()
    activeStreamFirstTokenTime = 0L
    activeStreamTokens = 0
    updateTelemetry(PlaygroundTelemetry(isRunning = true))

    var seq = 0L

    // Live duration ticker coroutine for telemetry drawer
    coroutineScope.launch {
        while (isRecording && isTranscribing) {
            delay(500)
            if (isRecording && isTranscribing) {
                val now = System.currentTimeMillis()
                val elapsed = (now - activeStreamT0).coerceAtLeast(1L)
                val ttft = if (activeStreamFirstTokenTime > 0L) activeStreamFirstTokenTime - activeStreamT0 else 0L
                val words = activeStreamTokens
                val liveTps = if (elapsed > 0 && words > 0) (words.toDouble() * 1000.0) / elapsed else 0.0
                val currentRss = getProcessRssMb(context)
                if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
                updateTelemetry(
                    PlaygroundTelemetry(
                        ttftMs = ttft,
                        durationMs = elapsed,
                        totalTokens = words,
                        tokPerSec = liveTps,
                        peakRssMb = sessionPeakRss,
                        isRunning = true,
                    ),
                )
            }
        }
    }

    // Start mic recording pushing chunks into flow
    micRecorder.startRecording(
        scope = coroutineScope,
        onRms = { rms -> liveRmsLevel = rms },
        onChunk = { chunk ->
            audioChunksFlow.tryEmit(
                AudioChunk(
                    pcmData = chunk,
                    sequenceNumber = seq++,
                    isLast = false,
                ),
            )
        },
    )

    streamingJob = coroutineScope.launch(Dispatchers.IO) {
        var committedTranscript = ""
        var currentPartial = ""
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "",
            modality = Modality.STT,
            preferredModelId = selectedModel.id,
            executionMode = ExecutionMode.INTERACTIVE,
        )

        try {
            bindxClient?.streamAudioEvents(audioChunksFlow, request)
                ?.catch { e ->
                    withContext(Dispatchers.Main) {
                        errorMessage = "Streaming STT error: ${e.message}"
                        stopAll()
                    }
                }
                ?.collect { event ->
                    when (event) {
                        is AudioStreamEvent.PartialToken -> {
                            val now = System.currentTimeMillis()
                            if (activeStreamFirstTokenTime == 0L) {
                                activeStreamFirstTokenTime = now
                            }
                            currentPartial = event.text.trim()
                            val combined = if (committedTranscript.isBlank()) currentPartial else "$committedTranscript $currentPartial"
                            val words = combined.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                            activeStreamTokens = words
                            val elapsed = (now - activeStreamT0).coerceAtLeast(1L)
                            val ttft = activeStreamFirstTokenTime - activeStreamT0
                            val currentRss = getProcessRssMb(context)
                            if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
                            val liveTps = if (elapsed > 0) (words.toDouble() * 1000.0) / elapsed else 0.0

                            val telem = PlaygroundTelemetry(
                                ttftMs = ttft,
                                durationMs = elapsed,
                                totalTokens = words,
                                tokPerSec = liveTps,
                                peakRssMb = sessionPeakRss,
                                isRunning = true,
                            )

                            withContext(Dispatchers.Main) {
                                updateTelemetry(telem)
                                partialToken = currentPartial
                                transcriptText = combined
                                statusHint = "Transcribing…"
                            }
                        }

                        is AudioStreamEvent.FinalTranscript -> {
                            val finalSeg = event.text.trim()
                            if (finalSeg.isNotBlank()) {
                                committedTranscript = if (committedTranscript.isBlank()) finalSeg else "$committedTranscript $finalSeg"
                            }
                            currentPartial = ""
                            val words = committedTranscript.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                            activeStreamTokens = words
                            val now = System.currentTimeMillis()
                            val elapsed = (now - activeStreamT0).coerceAtLeast(1L)
                            val ttft = if (activeStreamFirstTokenTime > 0L) activeStreamFirstTokenTime - activeStreamT0 else elapsed
                            val currentRss = getProcessRssMb(context)
                            if (currentRss > sessionPeakRss) sessionPeakRss = currentRss

                            val telem = PlaygroundTelemetry(
                                ttftMs = ttft,
                                durationMs = elapsed,
                                totalTokens = words,
                                tokPerSec = if (elapsed > 0) (words.toDouble() * 1000.0) / elapsed else 0.0,
                                peakRssMb = sessionPeakRss,
                                isRunning = false,
                            )

                            withContext(Dispatchers.Main) {
                                updateTelemetry(telem)
                                transcriptText = committedTranscript
                                partialToken = ""
                                statusHint = "Complete"
                                stopAll(keepTelemetry = true)
                            }
                        }

                        is AudioStreamEvent.StatusUpdate -> {
                            val readable = when (event.statusCode) {
                                InferenceStatus.LOADING_WEIGHTS -> "Loading weights…"
                                InferenceStatus.COMPILING_SHADERS -> "Compiling shaders…"
                                InferenceStatus.WARMING_UP -> "Warming up…"
                                InferenceStatus.GENERATING -> "Transcribing…"
                                InferenceStatus.WORKER_ALIVE -> "Transcribing…"
                                InferenceStatus.IDLE -> "Ready"
                                else -> if (event.detailMessage.startsWith("v=")) "Transcribing…" else event.detailMessage.ifBlank { "Streaming audio…" }
                            }
                            withContext(Dispatchers.Main) {
                                statusHint = readable
                            }
                        }

                        is AudioStreamEvent.Error -> {
                            withContext(Dispatchers.Main) {
                                errorMessage = "Streaming error: ${event.message}"
                                stopAll()
                            }
                        }

                        else -> Unit
                    }
                }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                errorMessage = "Streaming session failed: ${e.message}"
                stopAll()
            }
        }
    }
}
