package org.bindx.manager.ui.components.playground

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.AudioStreamEvent
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.AudioMetadata
import org.bindx.runtime.common.audio.DecodedAudio
import org.bindx.runtime.common.audio.MicAudioRecorder
import org.bindx.runtime.common.ui.audio.AudioWaveformVisualizer

enum class SttInputMode(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    SNIPPET("Snippet Record", Icons.Default.Mic),
    FILE("Audio File", Icons.Default.AudioFile),
    STREAM("Live Stream", Icons.Default.GraphicEq),
}

@Composable
fun SttPlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var inputMode by remember { mutableStateOf(SttInputMode.SNIPPET) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        hasMicPermission = isGranted
        if (!isGranted) {
            Toast.makeText(context, "Microphone permission is required for voice capture.", Toast.LENGTH_SHORT).show()
        }
    }

    // Audio Recorder instance
    val micRecorder = remember { MicAudioRecorder() }
    var isRecording by remember { mutableStateOf(false) }
    var recordingDurationSec by remember { mutableIntStateOf(0) }
    var liveRmsLevel by remember { mutableFloatStateOf(0f) }

    // Selected / Recorded Audio Data
    var currentAudioBytes by remember { mutableStateOf<ByteArray?>(null) }
    var currentDecodedAudio by remember { mutableStateOf<DecodedAudio?>(null) }
    var cachedAudioFile by remember { mutableStateOf<File?>(null) }
    var autoPlayKey by remember { mutableIntStateOf(0) }

    // File Picker Details
    var selectedFileName by remember { mutableStateOf<String?>(null) }
    var selectedFileUri by remember { mutableStateOf<Uri?>(null) }
    var selectedFileMetadata by remember { mutableStateOf<AudioMetadata?>(null) }
    var currentChunkProgress by remember { mutableStateOf<String?>(null) }

    // Platform SpeechRecognizer instance
    var platformRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    DisposableEffect(context) {
        val recognizer = if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else {
            null
        }
        platformRecognizer = recognizer
        onDispose {
            try {
                recognizer?.destroy()
            } catch (_: Exception) {}
        }
    }

    // STT Transcription State
    var isTranscribing by remember { mutableStateOf(false) }
    var transcriptText by remember { mutableStateOf("") }
    var partialToken by remember { mutableStateOf("") }
    var statusHint by remember { mutableStateOf("Ready to transcribe") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var sessionPeakRss by remember { mutableLongStateOf(0L) }
    var transcriptionJob by remember { mutableStateOf<Job?>(null) }
    var autoTranscribeSnippet by remember { mutableStateOf(true) }

    // Streaming STT channel
    var streamingJob by remember { mutableStateOf<Job?>(null) }
    val audioChunksFlow = remember {
        MutableSharedFlow<AudioChunk>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }

    // Helper: Reset Audio Selection
    fun resetAudio() {
        currentAudioBytes = null
        currentDecodedAudio = null
        cachedAudioFile = null
        selectedFileName = null
        selectedFileUri = null
        selectedFileMetadata = null
        currentChunkProgress = null
        liveRmsLevel = 0f
    }

    // Helper: Stop in-flight recording or transcribing
    fun stopAll() {
        if (isRecording) {
            micRecorder.stopRecording()
            isRecording = false
        }
        try {
            platformRecognizer?.stopListening()
            platformRecognizer?.cancel()
        } catch (_: Exception) {}
        streamingJob?.cancel()
        streamingJob = null
        transcriptionJob?.cancel()
        transcriptionJob = null
        isTranscribing = false
        liveRmsLevel = 0f
        statusHint = "Stopped"
        onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
    }

    fun formatTimestamp(ms: Long): String {
        val totalSec = ms / 1000
        val minutes = totalSec / 60
        val seconds = totalSec % 60
        return String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
    }

    // Transcribe Audio Byte Array (WAV) via BindX Service
    fun transcribeAudioWav(wavBytes: ByteArray, audioDurationSec: Double) {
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
        onTelemetryUpdate(PlaygroundTelemetry(isRunning = true))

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
                            onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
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
                                    onTelemetryUpdate(
                                        PlaygroundTelemetry(
                                            ttftMs = ttft,
                                            tokPerSec = if (elapsedMs > 0) (tokenCount.toDouble() * 1000.0) / elapsedMs else 0.0,
                                            totalTokens = tokenCount.coerceAtLeast(event.completionTokens).coerceAtLeast(1),
                                            durationMs = elapsedMs,
                                            peakRssMb = sessionPeakRss,
                                            isRunning = false,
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
                                    onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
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
    fun transcribeAllChunks(uri: Uri, meta: AudioMetadata) {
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
        onTelemetryUpdate(PlaygroundTelemetry(isRunning = true))

        transcriptionJob = coroutineScope.launch(Dispatchers.IO) {
            val totalStart = System.currentTimeMillis()
            var totalTokensAccum = 0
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
                    onTelemetryUpdate(
                        PlaygroundTelemetry(
                            ttftMs = currentElapsed,
                            durationMs = currentElapsed,
                            totalTokens = totalTokensAccum,
                            tokPerSec = (totalTokensAccum.toDouble() * 1000.0) / currentElapsed,
                            peakRssMb = sessionPeakRss,
                            isRunning = chunkIdx < meta.chunkCount - 1,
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

    // Helper: Platform SpeechRecognizer streaming
    fun startStreamingPlatformStt() {
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
        statusHint = "Listening (Platform)…"
        transcriptText = ""
        partialToken = ""
        val t0 = System.currentTimeMillis()
        var firstTokenTime = 0L
        onTelemetryUpdate(PlaygroundTelemetry(isRunning = true))

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                statusHint = "Listening…"
            }

            override fun onBeginningOfSpeech() {
                if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
                statusHint = "Recognizing…"
            }

            override fun onRmsChanged(rmsdB: Float) {
                liveRmsLevel = (rmsdB / 10f).coerceIn(0f, 1f)
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                statusHint = "Processing…"
            }

            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                    SpeechRecognizer.ERROR_CLIENT -> "Client side error"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Insufficient permissions"
                    SpeechRecognizer.ERROR_NETWORK -> "Network error"
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                    SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RecognitionService busy"
                    SpeechRecognizer.ERROR_SERVER -> "Server error"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
                    else -> "Platform recognizer error $error"
                }
                errorMessage = msg
                statusHint = "Error"
                isRecording = false
                isTranscribing = false
                liveRmsLevel = 0f
                onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull() ?: ""
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                val ttft = if (firstTokenTime > 0L) firstTokenTime - t0 else elapsed
                val words = text.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                val tokPerSec = (words.toDouble() * 1000.0) / elapsed
                val currentRss = getProcessRssMb(context)
                if (currentRss > sessionPeakRss) sessionPeakRss = currentRss

                transcriptText = text
                statusHint = "Complete"
                isRecording = false
                isTranscribing = false
                liveRmsLevel = 0f
                onTelemetryUpdate(
                    PlaygroundTelemetry(
                        ttftMs = ttft,
                        durationMs = elapsed,
                        totalTokens = words,
                        tokPerSec = tokPerSec,
                        peakRssMb = sessionPeakRss,
                        isRunning = false,
                    ),
                )
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull() ?: ""
                if (text.isNotBlank()) {
                    if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
                    val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    val ttft = firstTokenTime - t0
                    val words = text.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                    val tokPerSec = (words.toDouble() * 1000.0) / elapsed
                    val currentRss = getProcessRssMb(context)
                    if (currentRss > sessionPeakRss) sessionPeakRss = currentRss

                    transcriptText = text
                    partialToken = text
                    onTelemetryUpdate(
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

    // Helper: Start Snippet Recording
    fun startSnippetRecording() {
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        if (selectedModel.id == "platform-speech-recognizer") {
            startStreamingPlatformStt()
            return
        }

        stopAll()
        resetAudio()
        errorMessage = null
        recordingDurationSec = 0
        isRecording = true
        statusHint = "Recording snippet…"

        val started = micRecorder.startRecording(
            scope = coroutineScope,
            onRms = { rms -> liveRmsLevel = rms },
            onAutoStop = {
                coroutineScope.launch(Dispatchers.Main) {
                    if (isRecording) {
                        val wav = micRecorder.stopRecording()
                        isRecording = false
                        currentAudioBytes = wav
                        val decoded = AudioDecoder.decodeWav(wav)
                        currentDecodedAudio = decoded
                        val cached = File(context.cacheDir, "stt_snippet_${System.currentTimeMillis()}.wav")
                        cached.writeBytes(wav)
                        cachedAudioFile = cached
                        autoPlayKey++
                        statusHint = "Recorded (${decoded?.durationMs?.div(1000.0) ?: 0.0}s)"
                        if (autoTranscribeSnippet) {
                            transcribeAudioWav(wav, decoded?.durationSeconds ?: 1.0)
                        }
                    }
                }
            },
        )

        if (!started) {
            isRecording = false
            errorMessage = "Failed to initialize microphone AudioRecord."
            return
        }

        // Live recording timer
        coroutineScope.launch {
            val startMs = System.currentTimeMillis()
            while (isRecording) {
                delay(200)
                recordingDurationSec = ((System.currentTimeMillis() - startMs) / 1000).toInt()
            }
        }
    }

    // Helper: Stop Snippet Recording
    fun stopSnippetRecording() {
        if (!isRecording) return
        if (selectedModel.id == "platform-speech-recognizer") {
            platformRecognizer?.stopListening()
            return
        }
        val wav = micRecorder.stopRecording()
        isRecording = false
        currentAudioBytes = wav
        val decoded = AudioDecoder.decodeWav(wav)
        currentDecodedAudio = decoded
        val cached = File(context.cacheDir, "stt_snippet_${System.currentTimeMillis()}.wav")
        cached.writeBytes(wav)
        cachedAudioFile = cached
        autoPlayKey++
        statusHint = "Recorded snippet (${String.format(java.util.Locale.US, "%.1f", decoded?.durationSeconds ?: 0.0)}s)"

        if (autoTranscribeSnippet && wav.isNotEmpty()) {
            transcribeAudioWav(wav, decoded?.durationSeconds ?: 1.0)
        }
    }

    // File Picker Launcher (.wav / .m4a / audio/*)
    val audioFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            stopAll()
            resetAudio()
            statusHint = "Analyzing audio file…"
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val meta = AudioDecoder.extractMetadata(context, uri)
                    val decoded = AudioDecoder.decodeAudioUri(context, uri, maxDurationMs = 30_000L)
                    if (decoded != null && decoded.wavBytes.isNotEmpty()) {
                        val cached = File(context.cacheDir, "stt_picked_${System.currentTimeMillis()}.wav")
                        cached.writeBytes(decoded.wavBytes)

                        withContext(Dispatchers.Main) {
                            selectedFileUri = uri
                            selectedFileMetadata = meta
                            currentAudioBytes = decoded.wavBytes
                            currentDecodedAudio = decoded
                            cachedAudioFile = cached
                            val name = uri.lastPathSegment ?: "audio_file"
                            selectedFileName = if (meta != null && meta.chunkCount > 1) {
                                "$name (${meta.chunkCount} chunks • ${String.format(java.util.Locale.US, "%.1f", meta.durationSeconds)}s)"
                            } else {
                                name
                            }
                            autoPlayKey++
                            statusHint = if (meta != null && meta.chunkCount > 1) {
                                "Loaded ${meta.chunkCount} chunks (${String.format(java.util.Locale.US, "%.1f", meta.durationSeconds)}s)"
                            } else {
                                "Loaded audio (${String.format(java.util.Locale.US, "%.1f", decoded.durationSeconds)}s)"
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            errorMessage = "Unable to decode audio format. Please provide a valid .wav, .mp3, or .m4a file."
                            statusHint = "Decode failed"
                        }
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        errorMessage = "Audio import error: ${t.message}"
                        statusHint = "Error"
                    }
                }
            }
        }
    }

    // Helper: Load Bundled Sample Audio Asset
    fun loadSampleSpeechAsset() {
        stopAll()
        resetAudio()
        statusHint = "Loading sample speech fixture…"
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val bytes = context.assets.open("sample_speech.wav").use { it.readBytes() }
                val decoded = AudioDecoder.decodeWav(bytes)
                if (decoded != null) {
                    val cached = File(context.cacheDir, "stt_sample_speech.wav")
                    cached.writeBytes(bytes)
                    withContext(Dispatchers.Main) {
                        currentAudioBytes = bytes
                        currentDecodedAudio = decoded
                        cachedAudioFile = cached
                        selectedFileName = "sample_speech.wav"
                        autoPlayKey++
                        statusHint = "Loaded sample (${String.format(java.util.Locale.US, "%.1f", decoded.durationSeconds)}s)"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    errorMessage = "Failed to load bundled sample: ${e.message}"
                }
            }
        }
    }

    // Helper: Toggle Live Streaming Microphone
    fun toggleLiveStreaming() {
        if (streamingJob != null || (selectedModel.id == "platform-speech-recognizer" && isRecording)) {
            stopAll()
            return
        }

        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
        onTelemetryUpdate(PlaygroundTelemetry(isRunning = true))

        var seq = 0L
        val t0 = System.currentTimeMillis()
        var firstTokenTime = 0L
        var tokenCount = 0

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
                                if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
                                currentPartial = event.text.trim()
                                val combined = if (committedTranscript.isBlank()) currentPartial else "$committedTranscript $currentPartial"
                                val words = combined.split("\\s+".toRegex()).filter { it.isNotBlank() }.size
                                tokenCount = words
                                withContext(Dispatchers.Main) {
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
                                withContext(Dispatchers.Main) {
                                    transcriptText = committedTranscript
                                    partialToken = ""
                                    statusHint = "Complete"
                                    stopAll()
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

    DisposableEffect(selectedModel.id) {
        onDispose {
            stopAll()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── Input Mode Selector Bar ──
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF1E242B),
            border = BorderStroke(1.dp, Color(0xFF2C3948)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SttInputMode.entries.forEach { mode ->
                    val isSelected = inputMode == mode
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Color(0xFF00E676) else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                stopAll()
                                inputMode = mode
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = mode.icon,
                                contentDescription = null,
                                tint = if (isSelected) Color.Black else Color(0xFFAAAAAA),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = mode.label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) Color.Black else Color.White,
                            )
                        }
                    }
                }
            }
        }

        // Permission Warning Banner if missing
        if (!hasMicPermission && inputMode != SttInputMode.FILE) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2D1B1B)),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MicOff,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Microphone access is required to record voice audio.",
                            color = Color(0xFFFFCDD2),
                            fontSize = 11.sp,
                        )
                    }
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Grant", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ── Active Mode Controls ──
        when (inputMode) {
            SttInputMode.SNIPPET -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF30363D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Snippet Capture (16 kHz Mono)",
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Auto-transcribe",
                                    color = Color(0xFF888888),
                                    fontSize = 11.sp,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Switch(
                                    checked = autoTranscribeSnippet,
                                    onCheckedChange = { autoTranscribeSnippet = it },
                                    modifier = Modifier.scale(0.7f),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color(0xFF00E676),
                                        checkedTrackColor = Color(0xFF1B3828),
                                    ),
                                )
                            }
                        }

                        // Waveform Visualizer
                        AudioWaveformVisualizer(
                            rmsLevel = liveRmsLevel,
                            isActive = isRecording,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            activeColor = Color(0xFF00E676),
                        )

                        // Action Buttons: Record / Stop
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    if (isRecording) {
                                        stopSnippetRecording()
                                    } else {
                                        startSnippetRecording()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isRecording) Color(0xFFEF4444) else Color(0xFF00E676),
                                    contentColor = Color.Black,
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isRecording) "Stop (${recordingDurationSec}s / 30s)" else "Record Snippet",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                )
                            }

                            if (currentAudioBytes != null && !isRecording) {
                                Button(
                                    onClick = {
                                        currentAudioBytes?.let {
                                            transcribeAudioWav(it, currentDecodedAudio?.durationSeconds ?: 1.0)
                                        }
                                    },
                                    enabled = !isTranscribing,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF3B82F6),
                                        contentColor = Color.White,
                                        disabledContainerColor = Color(0xFF2A2A2A),
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    if (isTranscribing) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Transcribing…", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Translate,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Transcribe", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SttInputMode.FILE -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF30363D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Select Audio File (.wav or .m4a)",
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            SuggestionChip(
                                onClick = { loadSampleSpeechAsset() },
                                label = { Text("Sample Speech", fontSize = 10.sp, color = Color(0xFF00E676)) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = Color(0xFF1B3828),
                                ),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.4f)),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { audioFilePickerLauncher.launch("audio/*") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF238636),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Choose File", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }

                            if (isTranscribing) {
                                Button(
                                    onClick = { stopAll() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFFEF4444),
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else if (currentAudioBytes != null) {
                                if (selectedFileMetadata != null && selectedFileMetadata!!.chunkCount > 1 && selectedFileUri != null) {
                                    Button(
                                        onClick = {
                                            selectedFileUri?.let { uri ->
                                                selectedFileMetadata?.let { meta ->
                                                    transcribeAllChunks(uri, meta)
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF8B5CF6),
                                            contentColor = Color.White,
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Icon(Icons.Default.AutoMode, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("All Chunks (${selectedFileMetadata!!.chunkCount})", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Button(
                                    onClick = {
                                        currentAudioBytes?.let {
                                            transcribeAudioWav(it, currentDecodedAudio?.durationSeconds ?: 1.0)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF3B82F6),
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (selectedFileMetadata != null && selectedFileMetadata!!.chunkCount > 1) "1st Chunk (30s)" else "Transcribe File",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        if (currentChunkProgress != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF8B5CF6).copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, Color(0xFF8B5CF6).copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        color = Color(0xFFA78BFA),
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = currentChunkProgress!!,
                                        color = Color(0xFFA78BFA),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        if (selectedFileName != null && currentDecodedAudio != null) {
                            val decoded = currentDecodedAudio!!
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF0D1117),
                                border = BorderStroke(1.dp, Color(0xFF21262D)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = selectedFileName ?: "audio_file",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${decoded.sampleRate}Hz • ${decoded.channels}ch • ${String.format(java.util.Locale.US, "%.1f", decoded.durationSeconds)}s",
                                        color = Color(0xFF00E676),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SttInputMode.STREAM -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF30363D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Continuous Live Microphone Streaming",
                            color = Color(0xFFAAAAAA),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )

                        AudioWaveformVisualizer(
                            rmsLevel = liveRmsLevel,
                            isActive = isRecording,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            activeColor = Color(0xFF3B82F6),
                        )

                        Button(
                            onClick = { toggleLiveStreaming() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRecording) Color(0xFFEF4444) else Color(0xFF3B82F6),
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isRecording) "Stop Streaming" else "Start Live Streaming Mic",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }

        // ── Audio Preview Card (reusing PlaygroundAudioPlayerCard) ──
        if (cachedAudioFile != null && cachedAudioFile!!.exists()) {
            key(autoPlayKey) {
                val decodedWav = remember(currentDecodedAudio) {
                    currentDecodedAudio?.let {
                        DecodedWav(
                            pcmData = it.pcmData,
                            sampleRate = it.sampleRate,
                            channels = it.channels,
                            bitsPerSample = it.bitsPerSample,
                        )
                    }
                }
                PlaygroundAudioPlayerCard(
                    audioFile = cachedAudioFile,
                    decodedWav = decodedWav,
                    autoPlay = false,
                )
            }
        }

        // ── Transcription Result Card ──
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1F26)),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF2C3948)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ShortText,
                            contentDescription = null,
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Transcription Output",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                isTranscribing -> Color(0xFF3B82F6).copy(alpha = 0.2f)
                                isRecording -> Color(0xFFEF4444).copy(alpha = 0.2f)
                                transcriptText.isNotBlank() -> Color(0xFF00E676).copy(alpha = 0.2f)
                                else -> Color(0xFF2A2A2A)
                            },
                        ) {
                            Text(
                                text = statusHint,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    isTranscribing -> Color(0xFF60A5FA)
                                    isRecording -> Color(0xFFF87171)
                                    transcriptText.isNotBlank() -> Color(0xFF00E676)
                                    else -> Color(0xFF888888)
                                },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }

                        if (transcriptText.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("BindX STT Transcript", transcriptText))
                                    Toast.makeText(context, "Transcript copied", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = Color(0xFFAAAAAA),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    transcriptText = ""
                                    partialToken = ""
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "Clear",
                                    tint = Color(0xFFAAAAAA),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                // Transcript Text Content
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF101418),
                    border = BorderStroke(1.dp, Color(0xFF20262E)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 90.dp),
                ) {
                    Box(modifier = Modifier.padding(10.dp)) {
                        if (transcriptText.isBlank() && !isTranscribing) {
                            Text(
                                text = "Speak or select an audio file to transcribe speech into text.",
                                color = Color(0xFF55606E),
                                fontSize = 12.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            )
                        } else {
                            Text(
                                text = transcriptText.ifBlank { "Listening…" },
                                color = Color(0xFFE2E8F0),
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }

        // ── Error Banner ──
        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF331414),
                border = BorderStroke(1.dp, Color(0xFFEF4444)),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = errorMessage!!,
                        color = Color(0xFFFF8A80),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

// Extension to scale Composable
private fun Modifier.scale(scale: Float): Modifier = this.then(
    Modifier.size((scale * 48).dp),
)
