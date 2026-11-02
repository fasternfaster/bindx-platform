package org.bindx.manager.ui.components.playground

import android.Manifest
import android.net.Uri
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.bindx.client.BindXClient
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel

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
    val state = remember(context) {
        SttPlaygroundState(
            context = context,
            coroutineScope = coroutineScope,
            initialModel = selectedModel,
        )
    }
    state.selectedModel = selectedModel
    state.bindxClient = bindxClient
    state.onTelemetryUpdate = onTelemetryUpdate

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        state.hasMicPermission = isGranted
        if (!isGranted) {
            Toast.makeText(context, "Microphone permission is required for voice capture.", Toast.LENGTH_SHORT).show()
        }
    }
    state.requestMicPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }

    DisposableEffect(context) {
        val recognizer = if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else {
            null
        }
        state.platformRecognizer = recognizer
        onDispose {
            try {
                recognizer?.destroy()
            } catch (_: Exception) {}
        }
    }

    val audioFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        state.onAudioFilePicked(uri)
    }
    state.pickAudioFile = { audioFilePickerLauncher.launch("audio/*") }

    DisposableEffect(selectedModel.id) {
        onDispose {
            state.stopAll()
        }
    }

    state.SttPlaygroundSections(modifier)
}

// Extension to scale Composable
private fun Modifier.scale(scale: Float): Modifier = this.then(
    Modifier.size((scale * 48).dp),
)
