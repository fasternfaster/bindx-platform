package org.bindx.manager.ui.components.playground

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.bindx.client.BindXClient
import org.bindx.core.AudioChunk
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.AudioMetadata
import org.bindx.runtime.common.audio.DecodedAudio
import org.bindx.runtime.common.audio.MicAudioRecorder

// State for the STT playground (split from SttPlaygroundHarness.kt, Sprint 26).
// Fields that were `remember` state stay snapshot state, so the UI recomposes the same way.

internal class SttPlaygroundState(
    internal val context: Context,
    internal val coroutineScope: CoroutineScope,
    initialModel: PlaygroundModel,
) {
    internal var selectedModel: PlaygroundModel = initialModel
    internal var bindxClient: BindXClient? = null
    internal var onTelemetryUpdate: (PlaygroundTelemetry) -> Unit = {}
    internal var requestMicPermission: () -> Unit = {}
    internal var pickAudioFile: () -> Unit = {}

    internal var inputMode by mutableStateOf(SttInputMode.SNIPPET)

    // From the daemon's (or the platform recognizer's) reported mode, not the model name.
    internal val isStreamingStt: Boolean
        get() = selectedModel.sttMode.equals(org.bindx.client.HubSttMode.STREAMING.json, ignoreCase = true)

    internal var hasMicPermission by mutableStateOf(
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED,
    )

    internal val micRecorder = MicAudioRecorder()
    internal var isRecording by mutableStateOf(false)
    internal var recordingDurationSec by mutableIntStateOf(0)
    internal var liveRmsLevel by mutableFloatStateOf(0f)

    internal var currentAudioBytes by mutableStateOf<ByteArray?>(null)
    internal var currentDecodedAudio by mutableStateOf<DecodedAudio?>(null)
    internal var cachedAudioFile by mutableStateOf<File?>(null)
    internal var autoPlayKey by mutableIntStateOf(0)

    internal var selectedFileName by mutableStateOf<String?>(null)
    internal var selectedFileUri by mutableStateOf<Uri?>(null)
    internal var selectedFileMetadata by mutableStateOf<AudioMetadata?>(null)
    internal var currentChunkProgress by mutableStateOf<String?>(null)

    internal var platformRecognizer by mutableStateOf<SpeechRecognizer?>(null)

    internal var isTranscribing by mutableStateOf(false)
    internal var transcriptText by mutableStateOf("")
    internal var partialToken by mutableStateOf("")
    internal var statusHint by mutableStateOf("Ready to transcribe")
    internal var errorMessage by mutableStateOf<String?>(null)
    internal var sessionPeakRss by mutableLongStateOf(0L)
    internal var transcriptionJob by mutableStateOf<Job?>(null)
    internal var autoTranscribeSnippet by mutableStateOf(true)

    internal var activeStreamT0 by mutableLongStateOf(0L)
    internal var activeStreamFirstTokenTime by mutableLongStateOf(0L)
    internal var activeStreamTokens by mutableIntStateOf(0)
    internal var lastTelemetry by mutableStateOf(PlaygroundTelemetry())

    internal var streamingJob by mutableStateOf<Job?>(null)
    internal val audioChunksFlow = MutableSharedFlow<AudioChunk>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
}

internal fun SttPlaygroundState.updateTelemetry(telemetry: PlaygroundTelemetry) {
    lastTelemetry = telemetry
    onTelemetryUpdate(telemetry)
}

// Helper: Reset Audio Selection
internal fun SttPlaygroundState.resetAudio() {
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
internal fun SttPlaygroundState.stopAll(keepTelemetry: Boolean = false) {
    isRecording = false
    micRecorder.stopRecording()
    try {
        platformRecognizer?.stopListening()
    } catch (_: Exception) {}
    streamingJob?.cancel()
    streamingJob = null
    transcriptionJob?.cancel()
    transcriptionJob = null
    isTranscribing = false
    liveRmsLevel = 0f
    statusHint = "Stopped"
    if (keepTelemetry) {
        updateTelemetry(lastTelemetry.copy(isRunning = false))
    } else {
        updateTelemetry(PlaygroundTelemetry(isRunning = false))
    }
}

internal fun SttPlaygroundState.formatTimestamp(ms: Long): String {
    val totalSec = ms / 1000
    val minutes = totalSec / 60
    val seconds = totalSec % 60
    return String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
}
