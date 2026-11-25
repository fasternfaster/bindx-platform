package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImageDimensionPreset
import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.bindx.client.BindXClient
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel

// Image playground state (split from ImagePlaygroundHarness.kt, Sprint 26).

internal class ImagePlaygroundState(
    internal val context: Context,
    internal val coroutineScope: CoroutineScope,
    initialModel: PlaygroundModel,
) {
    internal var selectedModel: PlaygroundModel = initialModel
    internal var bindxClient: BindXClient? = null
    internal var onTelemetryUpdate: (PlaygroundTelemetry) -> Unit = {}

    internal var stepsResetKey: Pair<String, String> = initialModel.id to initialModel.displayName
    internal var seedResetKey: String = initialModel.id

    internal val defaultSteps: Int
        get() = ImagePlaygroundDefaults.defaultStepsForModel(selectedModel.id, selectedModel.displayName)

    internal val defaultCfg: Float
        get() = ImagePlaygroundDefaults.defaultCfgForModel(selectedModel.id, selectedModel.displayName)

    internal var promptText by mutableStateOf(ImagePlaygroundDefaults.SAMPLE_PROMPTS.first())
    internal var negativePrompt by mutableStateOf(ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT)
    internal var steps by mutableFloatStateOf(
        ImagePlaygroundDefaults.defaultStepsForModel(initialModel.id, initialModel.displayName).toFloat(),
    )
    internal var cfgScale by mutableFloatStateOf(
        ImagePlaygroundDefaults.defaultCfgForModel(initialModel.id, initialModel.displayName),
    )
    internal var seed by mutableLongStateOf(ImagePlaygroundDefaults.DEFAULT_SEED)
    internal var dimensionPreset by mutableStateOf(ImageDimensionPreset.SQUARE_512)
    internal var dialsExpanded by mutableStateOf(true)

    internal var isGenerating by mutableStateOf(false)
    internal var activeJob by mutableStateOf<Job?>(null)
    internal var statusHint by mutableStateOf("Ready to generate")
    internal var ackBannerMessage by mutableStateOf<String?>(null)
    internal var errorMessage by mutableStateOf<String?>(null)
    internal var diffusionProgress by mutableStateOf<DiffusionProgress?>(null)
    internal var sessionPeakRss by mutableLongStateOf(0L)

    internal var previewBitmap by mutableStateOf<Bitmap?>(null)
    internal var isIntermediatePreview by mutableStateOf(false)
    internal var finalImageWidth by mutableIntStateOf(512)
    internal var finalImageHeight by mutableIntStateOf(512)
    internal var finalImageByteSize by mutableLongStateOf(0L)
    internal var finalDurationMs by mutableLongStateOf(0L)
    internal var finalMimeType by mutableStateOf(GeneratedImage.MIME_PNG)
    internal var appliedParams by mutableStateOf<ImageGenerationParams?>(null)
    internal var detailsExpanded by mutableStateOf(false)
    internal var showFullscreenViewer by mutableStateOf(false)
}

internal fun ImagePlaygroundState.stopGeneration() {
    activeJob?.cancel()
    activeJob = null
    isGenerating = false
    statusHint = "Generation cancelled"
    onTelemetryUpdate(
        PlaygroundTelemetry(
            durationMs = finalDurationMs,
            peakRssMb = sessionPeakRss,
            isRunning = false,
        ),
    )
}
