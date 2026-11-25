package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.bindx.client.BindXClient
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel

@Composable
fun ImagePlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val state = remember(context) {
        ImagePlaygroundState(
            context = context,
            coroutineScope = coroutineScope,
            initialModel = selectedModel,
        )
    }
    state.selectedModel = selectedModel
    state.bindxClient = bindxClient
    state.onTelemetryUpdate = onTelemetryUpdate

    val stepsKey = selectedModel.id to selectedModel.displayName
    if (state.stepsResetKey != stepsKey) {
        state.stepsResetKey = stepsKey
        state.steps = ImagePlaygroundDefaults.defaultStepsForModel(
            selectedModel.id,
            selectedModel.displayName,
        ).toFloat()
        state.cfgScale = ImagePlaygroundDefaults.defaultCfgForModel(
            selectedModel.id,
            selectedModel.displayName,
        )
    }
    if (state.seedResetKey != selectedModel.id) {
        state.seedResetKey = selectedModel.id
        state.seed = ImagePlaygroundDefaults.DEFAULT_SEED
    }

    DisposableEffect(Unit) {
        onDispose {
            state.activeJob?.cancel()
        }
    }

    state.ImagePlaygroundSections(modifier)
}
