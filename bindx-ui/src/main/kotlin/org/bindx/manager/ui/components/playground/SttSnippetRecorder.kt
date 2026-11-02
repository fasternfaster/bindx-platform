package org.bindx.manager.ui.components.playground

import android.net.Uri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.audio.AudioDecoder

// Snippet recording, sample clip, and file import for SttPlaygroundState (split from SttPlaygroundHarness.kt, Sprint 26).

// Helper: Start Snippet Recording
internal fun SttPlaygroundState.startSnippetRecording() {
    val selectedModel = selectedModel
    val bindxClient = bindxClient
    if (!hasMicPermission) {
        requestMicPermission()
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
                        transcribeAudioWav(wav, decoded?.durationSeconds ?: 1.0, selectedModel, bindxClient)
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
internal fun SttPlaygroundState.stopSnippetRecording() {
    if (!isRecording) return
    if (selectedModel.id == "platform-speech-recognizer") {
        isRecording = false
        isTranscribing = false
        liveRmsLevel = 0f
        statusHint = "Complete"
        updateTelemetry(lastTelemetry.copy(isRunning = false))
        try {
            platformRecognizer?.stopListening()
        } catch (_: Exception) {}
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
internal fun SttPlaygroundState.onAudioFilePicked(uri: Uri?) {
    if (uri != null) {
        stopAll()
        resetAudio()
        statusHint = "Analyzing audio file…"
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val meta = AudioDecoder.extractMetadata(context, uri)
                val decoded = AudioDecoder.decodeAudioUri(context, uri, maxDurationMs = 30_000L)
                if (decoded != null && decoded.wavBytes.isNotEmpty()) {
                    // Playback plays the whole picked file (not just the first 30 s decoded here).
                    val longFile = meta != null && meta.chunkCount > 1
                    val cached = if (longFile) {
                        val ext = android.webkit.MimeTypeMap.getSingleton()
                            .getExtensionFromMimeType(context.contentResolver.getType(uri)) ?: "audio"
                        File(context.cacheDir, "stt_picked_full_${System.currentTimeMillis()}.$ext").also { out ->
                            val input = context.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("Cannot reopen ${uri.lastPathSegment} for playback")
                            input.use { src -> out.outputStream().use { src.copyTo(it) } }
                        }
                    } else {
                        File(context.cacheDir, "stt_picked_${System.currentTimeMillis()}.wav").apply { writeBytes(decoded.wavBytes) }
                    }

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
internal fun SttPlaygroundState.loadSampleSpeechAsset() {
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
