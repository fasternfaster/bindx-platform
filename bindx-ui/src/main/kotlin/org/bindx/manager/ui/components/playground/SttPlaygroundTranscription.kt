package org.bindx.manager.ui.components.playground

import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.AudioMetadata

// File transcription for SttPlaygroundState (split from SttPlaygroundHarness.kt, Sprint 26).

// Transcribe Audio Byte Array (WAV) via BindX Service
internal fun SttPlaygroundState.transcribeAudioWav(
    wavBytes: ByteArray,
    audioDurationSec: Double,
    selectedModel: PlaygroundModel = this.selectedModel,
    bindxClient: BindXClient? = this.bindxClient,
) {
    if (bindxClient == null) {
        errorMessage = "BindX daemon service is not connected."
        return
    }
    if (wavBytes.isEmpty()) {
        errorMessage = "No audio data to transcribe."
        return
    }

    transcriptionJob?.cancel()
    errorMessage = null
    isTranscribing = true
    statusHint = "Submitting audio to daemon…"
    partialToken = ""
    transcriptText = ""
    updateTelemetry(PlaygroundTelemetry(isRunning = true))

    transcriptionJob = coroutineScope.launch(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        var firstTokenTime = 0L
        var tokenCount = 0
        val fullTranscript = StringBuilder()
        val dataUri = AudioDecoder.encodeWavToDataUri(wavBytes)

        var request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = dataUri,
            modality = Modality.STT,
            preferredModelId = selectedModel.id,
            executionMode = ExecutionMode.INTERACTIVE,
            textParams = TextGenerationParams(maxTokens = 1024),
        )
        if (dataUri.length > 64 * 1024) {
            request = org.bindx.core.TextPipeHelper.createPipedRequest(request)
        }

        try {
            bindxClient.streamEvents(request)
                .catch { e ->
                    withContext(Dispatchers.Main) {
                        errorMessage = "STT stream error: ${e.message}"
                        isTranscribing = false
                        statusHint = "Failed"
                        updateTelemetry(PlaygroundTelemetry(isRunning = false))
                    }
                }
                .collect { event ->
                    when (event) {
                        is InferenceEvent.StatusUpdate -> {
                            val readable = when (event.statusCode) {
                                InferenceStatus.LOADING_WEIGHTS -> "Loading weights…"
                                InferenceStatus.COMPILING_SHADERS -> "Compiling shaders…"
                                InferenceStatus.WARMING_UP -> "Warming up…"
                                InferenceStatus.GENERATING -> "Transcribing…"
                                InferenceStatus.WORKER_ALIVE -> "Transcribing…"
                                InferenceStatus.IDLE -> "Ready"
                                else -> if (event.detailMessage.startsWith("v=")) "Transcribing…" else event.detailMessage.ifBlank { "Processing audio…" }
                            }
                            withContext(Dispatchers.Main) {
                                statusHint = readable
                            }
                        }

                        is InferenceEvent.Token -> {
                            val now = System.currentTimeMillis()
                            if (firstTokenTime == 0L) {
                                firstTokenTime = now
                            }
                            tokenCount++
                            fullTranscript.append(event.text)
                            withContext(Dispatchers.Main) {
                                partialToken = event.text
                                transcriptText = fullTranscript.toString()
                                statusHint = "Transcribing…"
                            }
                        }

                        is InferenceEvent.Complete -> {
                            val now = System.currentTimeMillis()
                            val elapsedMs = now - t0
                            val ttft = if (firstTokenTime > 0L) firstTokenTime - t0 else elapsedMs

                            val currentRss = getProcessRssMb(context)
                            if (currentRss > sessionPeakRss) {
                                sessionPeakRss = currentRss
                            }

                            withContext(Dispatchers.Main) {
                                updateTelemetry(
                                    PlaygroundTelemetry(
                                        ttftMs = ttft,
                                        tokPerSec = if (elapsedMs > 0) (tokenCount.toDouble() * 1000.0) / elapsedMs else 0.0,
                                        totalTokens = tokenCount.coerceAtLeast(event.completionTokens).coerceAtLeast(1),
                                        durationMs = elapsedMs,
                                        peakRssMb = sessionPeakRss,
                                        isRunning = false,
                                        speech = SpeechRtf.runtime(event.stats, audioMs = (audioDurationSec * 1000.0).toLong(), totalMs = elapsedMs),
                                    ),
                                )
                                statusHint = "Complete"
                            }
                        }

                        is InferenceEvent.Error -> {
                            withContext(Dispatchers.Main) {
                                errorMessage = "STT error: ${event.message}"
                                isTranscribing = false
                                statusHint = "Error"
                                updateTelemetry(PlaygroundTelemetry(isRunning = false))
                            }
                        }

                        else -> Unit
                    }
                }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                errorMessage = "Transcription failed: ${e.message}"
                statusHint = "Failed"
            }
        } finally {
            withContext(Dispatchers.Main) {
                isTranscribing = false
                if (statusHint != "Complete" && statusHint != "Failed") {
                    statusHint = "Finished"
                }
            }
        }
    }
}

// Transcribe All Chunks for Long Audio (e.g. Podcasts / Long Recordings)
internal fun SttPlaygroundState.transcribeAllChunks(uri: Uri, meta: AudioMetadata) {
    val selectedModel = selectedModel
    val bindxClient = bindxClient
    if (bindxClient == null) {
        errorMessage = "BindX daemon service is not connected."
        return
    }

    transcriptionJob?.cancel()
    errorMessage = null
    isTranscribing = true
    transcriptText = ""
    partialToken = ""
    statusHint = "Starting chunked transcription (0/${meta.chunkCount})…"
    updateTelemetry(PlaygroundTelemetry(isRunning = true))

    transcriptionJob = coroutineScope.launch(Dispatchers.IO) {
        val totalStart = System.currentTimeMillis()
        var totalTokensAccum = 0
        val chunkRtfs = mutableListOf<SpeechRtf>()
        val aggregated = StringBuilder()

        for (chunkIdx in 0 until meta.chunkCount) {
            if (!isTranscribing) break

            val startMs = chunkIdx * 30_000L
            val endMs = ((chunkIdx + 1) * 30_000L).coerceAtMost(meta.durationMs)
            val startLabel = formatTimestamp(startMs)
            val endLabel = formatTimestamp(endMs)
            val chunkHeader = "[$startLabel - $endLabel]"

            withContext(Dispatchers.Main) {
                currentChunkProgress = "Chunk ${chunkIdx + 1}/${meta.chunkCount} ($startLabel - $endLabel)"
                statusHint = "Transcribing chunk ${chunkIdx + 1}/${meta.chunkCount}…"
            }

            val chunkAudio = AudioDecoder.decodeAudioChunk(context, uri, startMs, 30_000L)
            if (chunkAudio == null || chunkAudio.wavBytes.isEmpty()) {
                continue
            }

            val chunkWav = chunkAudio.wavBytes
            val dataUri = AudioDecoder.encodeWavToDataUri(chunkWav)
            var request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = dataUri,
                modality = Modality.STT,
                preferredModelId = selectedModel.id,
                executionMode = ExecutionMode.INTERACTIVE,
                textParams = TextGenerationParams(maxTokens = 1024),
            )
            if (dataUri.length > 64 * 1024) {
                request = org.bindx.core.TextPipeHelper.createPipedRequest(request)
            }

            val chunkText = StringBuilder()
            val chunkStart = System.currentTimeMillis()

            try {
                bindxClient.streamEvents(request)
                    .catch { e ->
                        withContext(Dispatchers.Main) {
                            errorMessage = "Error on chunk ${chunkIdx + 1}: ${e.message}"
                        }
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.Token -> {
                                chunkText.append(event.text)
                                withContext(Dispatchers.Main) {
                                    partialToken = event.text
                                }
                            }

                            is InferenceEvent.Complete -> chunkRtfs += SpeechRtf.runtime(
                                event.stats,
                                audioMs = endMs - startMs,
                                totalMs = System.currentTimeMillis() - chunkStart,
                            )

                            is InferenceEvent.Error -> {
                                withContext(Dispatchers.Main) {
                                    errorMessage = "Chunk error: ${event.message}"
                                }
                            }

                            else -> Unit
                        }
                    }
            } catch (e: Exception) {
                android.util.Log.e("SttPlaygroundHarness", "Chunk $chunkIdx failed: ${e.message}")
            }

            val trimmed = chunkText.toString().trim()
            if (trimmed.isNotBlank()) {
                val words = trimmed.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                totalTokensAccum += words
                if (aggregated.isNotEmpty()) aggregated.append("\n\n")
                aggregated.append("$chunkHeader $trimmed")
                withContext(Dispatchers.Main) {
                    transcriptText = aggregated.toString()
                }
            }

            val currentElapsed = (System.currentTimeMillis() - totalStart).coerceAtLeast(1L)
            val currentRss = getProcessRssMb(context)
            if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
            withContext(Dispatchers.Main) {
                updateTelemetry(
                    PlaygroundTelemetry(
                        ttftMs = currentElapsed,
                        durationMs = currentElapsed,
                        totalTokens = totalTokensAccum,
                        tokPerSec = (totalTokensAccum.toDouble() * 1000.0) / currentElapsed,
                        peakRssMb = sessionPeakRss,
                        isRunning = chunkIdx < meta.chunkCount - 1,
                        speech = SpeechRtf.sum(chunkRtfs).copy(totalMs = currentElapsed),
                    ),
                )
            }
        }

        withContext(Dispatchers.Main) {
            isTranscribing = false
            currentChunkProgress = null
            statusHint = "Complete (${meta.chunkCount} chunks)"
        }
    }
}
