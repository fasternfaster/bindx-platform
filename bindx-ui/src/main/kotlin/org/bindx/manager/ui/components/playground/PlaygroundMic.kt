package org.bindx.manager.ui.components.playground

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.runtime.common.audio.MicAudioRecorder
import org.bindx.runtime.common.ui.chat.ComposerMic

private const val TAG = "PlaygroundMic"

/** The clips staged for the next Playground turn and the recording in progress. */
class PlaygroundMicState internal constructor() {
    val clips = mutableStateListOf<PlaygroundAudio.Clip>()
    var isRecording by mutableStateOf(false)
        internal set
    var elapsedSec by mutableIntStateOf(0)
        internal set

    /** Live mic level, 0..10, for the snippet capture waveform. */
    var rmsLevel by mutableFloatStateOf(0f)
        internal set
    internal var toggleAction: () -> Unit = {}
    internal var cancelAction: () -> Unit = {}

    /** Tap to record, tap again to stop. Asks for RECORD_AUDIO first when it is not granted. */
    fun toggle() = toggleAction()

    fun remove(id: String) {
        clips.removeAll { it.id == id }
    }

    /** Stops any recording without keeping it and drops every staged clip. */
    fun discardAll() {
        cancelAction()
        clips.clear()
    }

    /** The staged clips for the turn being sent; the strip is empty afterwards. */
    fun takeAll(): List<PlaygroundAudio.Clip> {
        val out = clips.toList()
        clips.clear()
        return out
    }
}

/**
 * Mic for a Playground prompt box: 16 kHz mono through [MicAudioRecorder], one clip per recording,
 * stopped by a tap or at [PlaygroundAudio.RECORDER_CAP_MS]. A denied permission, a recorder that will not
 * start or an unusable recording goes to [onError]; nothing is retried or substituted.
 */
@Composable
fun rememberPlaygroundMic(onError: (String) -> Unit): PlaygroundMicState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { PlaygroundMicState() }
    val recorder = remember { MicAudioRecorder(maxRecordingDurationMs = PlaygroundAudio.RECORDER_CAP_MS) }
    val reportError by rememberUpdatedState(onError)

    fun finish() {
        if (!state.isRecording) return
        val wav = recorder.stopRecording()
        state.isRecording = false
        state.rmsLevel = 0f
        try {
            val clip = PlaygroundAudio.clipFromWav(wav)
            state.clips += clip
            Log.i(TAG, "TEST_PLAYGROUND_MIC_CLIP ms=${clip.durationMs} samples=${clip.samples.size} staged=${state.clips.size}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "TEST_PLAYGROUND_MIC_FAIL ${e.message}")
            reportError("Recording not usable: ${e.message}")
        }
    }

    fun start() {
        PlaygroundAudio.addProblem(state.clips.size)?.let {
            reportError(it)
            return
        }
        val started = recorder.startRecording(
            scope = scope,
            onRms = { state.rmsLevel = it },
            onAutoStop = { scope.launch(Dispatchers.Main) { finish() } },
        )
        if (!started) {
            Log.w(TAG, "TEST_PLAYGROUND_MIC_FAIL AudioRecord did not start")
            reportError("The microphone did not start (AudioRecord failed to initialize).")
            return
        }
        state.isRecording = true
        state.elapsedSec = 0
        scope.launch {
            val t0 = System.currentTimeMillis()
            while (state.isRecording) {
                delay(200)
                state.elapsedSec = ((System.currentTimeMillis() - t0) / 1000).toInt()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            start()
        } else {
            Log.w(TAG, "TEST_PLAYGROUND_MIC_FAIL RECORD_AUDIO denied")
            reportError("Microphone permission denied. Allow it for BindX in Settings to record audio for this model.")
        }
    }

    state.toggleAction = {
        when {
            state.isRecording -> finish()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> start()
            else -> permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    state.cancelAction = {
        if (state.isRecording) {
            recorder.cancel()
            state.isRecording = false
            state.rmsLevel = 0f
        }
    }
    DisposableEffect(recorder) {
        onDispose { recorder.cancel() }
    }
    return state
}

/** The composer's mic for the Playground: tap to record, tap to stop; each recording becomes one clip chip. */
fun PlaygroundMicState.composerMic(enabled: Boolean): ComposerMic = ComposerMic(
    onToggle = { toggle() },
    rmsLevel = rmsLevel,
    elapsedMs = elapsedSec * 1000L,
    capSec = (PlaygroundAudio.RECORDER_CAP_MS / 1000).toInt(),
    enabled = enabled,
    capLabel = "Recording clip",
)

/** Removable chips for the staged clips. The live recording time is on the snippet capture's button. */
@Composable
fun PlaygroundAudioChips(state: PlaygroundMicState, modifier: Modifier = Modifier) {
    if (state.clips.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        state.clips.forEachIndexed { index, clip ->
            InputChip(
                selected = false,
                onClick = { state.remove(clip.id) },
                label = {
                    Text(
                        "Clip ${index + 1} \u00b7 ${String.format(java.util.Locale.US, "%.1f", clip.durationMs / 1000.0)} s",
                        fontSize = 11.sp,
                    )
                },
                leadingIcon = { Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(14.dp)) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Remove clip ${index + 1}", modifier = Modifier.size(14.dp)) },
            )
        }
    }
}
