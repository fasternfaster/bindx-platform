package org.bindx.manager.ui.components.playground

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.DiffusionProgress
import org.bindx.core.ExecutionMode
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer

enum class ImageDimensionPreset(val label: String, val width: Int, val height: Int) {
    SQUARE_512("512 × 512", 512, 512),
    PORTRAIT_512_768("512 × 768", 512, 768),
    LANDSCAPE_768_512("768 × 512", 768, 512),
    SQUARE_768("768 × 768", 768, 768),
    SQUARE_1024("1024 × 1024", 1024, 1024),
}

object ImagePlaygroundDefaults {
    const val STEPS_MIN = 1
    const val STEPS_MAX = 100
    const val DEFAULT_STEPS = 15
    const val LCM_STEPS = 4
    const val SINGLE_STEP = 1

    const val CFG_MIN = 1.0f
    const val CFG_MAX = 15.0f
    const val DEFAULT_CFG = 7.5f
    const val DISTILLED_CFG = 1.0f

    const val DEFAULT_SEED = -1L
    const val DEFAULT_NEGATIVE_PROMPT = "blurry, low quality, distorted, bad anatomy"

    val SAMPLE_PROMPTS = listOf(
        "A serene Japanese mountain shrine at sunset, cherry blossoms drifting in golden hour light, cinematic composition, 8k",
        "Cyberpunk neon street alley in rainy Tokyo at night, reflective puddles, volumetric fog, detailed architecture",
        "Close-up portrait of an astronaut helmet reflecting a vibrant spiral galaxy, photorealistic, studio lighting",
        "Cozy isometric medieval alchemist workshop with glowing potions, warm candlelight, intricate wooden shelves, digital art",
        "Minimalist Scandinavian cabin beside a crystal clear alpine lake, morning mist, pine forest, architectural photography",
    )

    fun isSingleStepModel(modelId: String, displayName: String = ""): Boolean {
        val lower = "${modelId.lowercase(Locale.US)} ${displayName.lowercase(Locale.US)}"
        return lower.contains("sdxs") || lower.contains("turbo")
    }

    fun isLcmModel(modelId: String, displayName: String = ""): Boolean = "${modelId.lowercase(Locale.US)} ${displayName.lowercase(Locale.US)}".contains("lcm")

    fun defaultStepsForModel(modelId: String, displayName: String = ""): Int = when {
        isSingleStepModel(modelId, displayName) -> SINGLE_STEP
        isLcmModel(modelId, displayName) -> LCM_STEPS
        else -> DEFAULT_STEPS
    }

    fun defaultCfgForModel(modelId: String, displayName: String = ""): Float = when {
        isSingleStepModel(modelId, displayName) || isLcmModel(modelId, displayName) -> DISTILLED_CFG
        else -> DEFAULT_CFG
    }

    fun coerceSteps(steps: Int): Int = steps.coerceIn(STEPS_MIN, STEPS_MAX)

    fun coerceCfg(cfg: Float): Float = (round(cfg * 10f) / 10f).coerceIn(CFG_MIN, CFG_MAX)

    fun buildRequestParams(
        steps: Int,
        cfgScale: Float,
        seed: Long,
        negativePrompt: String,
        inspectAllSteps: Boolean = false,
    ): ImageGenerationParams = ImageGenerationParams(
        steps = coerceSteps(steps),
        cfgScale = coerceCfg(cfgScale),
        seed = if (seed > 0L) seed else -1L,
        negativePrompt = negativePrompt.trim().ifBlank { null },
        inspectAllSteps = inspectAllSteps,
        seedRandom = seed <= 0L,
    )

    fun formatSpecsLine(
        width: Int,
        height: Int,
        byteSize: Long,
        durationMs: Long,
        mimeType: String = GeneratedImage.MIME_PNG,
    ): String {
        val format = if (mimeType.contains("jpeg", ignoreCase = true) || mimeType.contains("jpg", ignoreCase = true)) "JPEG" else "PNG"
        val kb = (byteSize / 1024L).coerceAtLeast(1L)
        return if (durationMs > 0L) {
            String.format(Locale.US, "⏱️ %.1fs • %d×%d %s • %d KB", durationMs / 1000.0, width, height, format, kb)
        } else {
            String.format(Locale.US, "%d×%d %s • %d KB", width, height, format, kb)
        }
    }

    fun formatAppliedDetails(
        applied: ImageGenerationParams?,
        width: Int,
        height: Int,
        fallbackSteps: Int,
        fallbackCfg: Float,
        fallbackSeed: Long,
        fallbackNegative: String,
    ): List<String> = buildList {
        val steps = applied?.steps?.takeIf { it > 0 } ?: fallbackSteps
        val cfg = applied?.cfgScale?.takeIf { it > 0f } ?: fallbackCfg
        val seed = applied?.seed?.takeIf { it != 0L } ?: fallbackSeed
        val isRandom = applied?.seedRandom ?: (fallbackSeed <= 0L)
        val neg = applied?.negativePrompt ?: fallbackNegative.ifBlank { null }

        add("Steps: $steps")
        add(String.format(Locale.US, "CFG Scale: %.1f", cfg))
        add(
            if (seed <= 0L) {
                "Seed: Random (-1)"
            } else if (isRandom) {
                "Seed: $seed (random)"
            } else {
                "Seed: $seed"
            },
        )
        add("Dimensions: $width × $height")
        add("Negative Prompt: ${neg?.ifBlank { "(none)" } ?: "(none)"}")
        if (applied?.inspectAllSteps == true) {
            add("Inspect All Steps: ON")
        }
    }

    fun importGeneratedImageBytes(image: GeneratedImage): ByteArray? {
        val fd = image.imageFd
        return try {
            val input: InputStream? = when {
                fd != null -> ParcelFileDescriptor.AutoCloseInputStream(fd)
                image.filePath.isNotBlank() && File(image.filePath).canRead() -> FileInputStream(image.filePath)
                else -> null
            }
            input?.use { it.readBytes() }?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            try {
                fd?.close()
            } catch (_: Exception) {}
        }
    }
}

@Composable
fun ImagePlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val defaultSteps = remember(selectedModel.id, selectedModel.displayName) {
        ImagePlaygroundDefaults.defaultStepsForModel(selectedModel.id, selectedModel.displayName)
    }
    val defaultCfg = remember(selectedModel.id, selectedModel.displayName) {
        ImagePlaygroundDefaults.defaultCfgForModel(selectedModel.id, selectedModel.displayName)
    }

    var promptText by remember { mutableStateOf(ImagePlaygroundDefaults.SAMPLE_PROMPTS.first()) }
    var negativePrompt by remember { mutableStateOf(ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT) }
    var steps by remember(selectedModel.id, selectedModel.displayName) { mutableFloatStateOf(defaultSteps.toFloat()) }
    var cfgScale by remember(selectedModel.id, selectedModel.displayName) { mutableFloatStateOf(defaultCfg) }
    var seed by remember(selectedModel.id) { mutableLongStateOf(ImagePlaygroundDefaults.DEFAULT_SEED) }
    var dimensionPreset by remember { mutableStateOf(ImageDimensionPreset.SQUARE_512) }
    var dialsExpanded by remember { mutableStateOf(true) }

    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var statusHint by remember { mutableStateOf("Ready to generate") }
    var ackBannerMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var diffusionProgress by remember { mutableStateOf<DiffusionProgress?>(null) }
    var sessionPeakRss by remember { mutableLongStateOf(0L) }

    // Preview & final image states
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isIntermediatePreview by remember { mutableStateOf(false) }
    var finalImageWidth by remember { mutableIntStateOf(512) }
    var finalImageHeight by remember { mutableIntStateOf(512) }
    var finalImageByteSize by remember { mutableLongStateOf(0L) }
    var finalDurationMs by remember { mutableLongStateOf(0L) }
    var finalMimeType by remember { mutableStateOf(GeneratedImage.MIME_PNG) }
    var appliedParams by remember { mutableStateOf<ImageGenerationParams?>(null) }
    var detailsExpanded by remember { mutableStateOf(false) }
    var showFullscreenViewer by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
        }
    }

    fun stopGeneration() {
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

    fun generateImage() {
        val cleanPrompt = promptText.trim()
        if (cleanPrompt.isBlank() || isGenerating) return

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        ackBannerMessage = null
        diffusionProgress = null
        appliedParams = null
        isGenerating = true
        isIntermediatePreview = false
        statusHint = "Submitting diffusion request…"

        val reqParams = ImagePlaygroundDefaults.buildRequestParams(
            steps = steps.toInt(),
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
        )

        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstStepTime = 0L
            var completedSteps = 0

            val request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = cleanPrompt,
                modality = Modality.TEXT_TO_IMAGE,
                preferredModelId = selectedModel.id,
                executionMode = ExecutionMode.INTERACTIVE,
                allowCloudFallback = false,
                imageParams = reqParams,
            )

            onTelemetryUpdate(
                PlaygroundTelemetry(
                    peakRssMb = sessionPeakRss,
                    isRunning = true,
                ),
            )

            try {
                bindxClient.streamEvents(request)
                    .catch { e ->
                        errorMessage = "Image generation failed: ${e.message}"
                        statusHint = "Failed"
                        isGenerating = false
                        onTelemetryUpdate(PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = false))
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.StatusUpdate -> {
                                val readable = when (event.statusCode) {
                                    InferenceStatus.LOADING_WEIGHTS -> "Loading diffusion weights…"
                                    InferenceStatus.COMPILING_SHADERS -> "Compiling NPU/GPU graph…"
                                    InferenceStatus.WARMING_UP -> "Warming up pipeline…"
                                    InferenceStatus.GENERATING -> "Denoising latents…"
                                    InferenceStatus.WORKER_ALIVE -> "Denoising latents…"
                                    else -> "Processing…"
                                }
                                statusHint = readable
                            }

                            is InferenceEvent.ParamsAcknowledged -> {
                                val msg = event.ack.message.takeIf { it.isNotBlank() }
                                if (msg != null) {
                                    ackBannerMessage = msg
                                }
                            }

                            is InferenceEvent.DiffusionStep -> {
                                val now = System.currentTimeMillis()
                                if (firstStepTime == 0L) {
                                    firstStepTime = now
                                }
                                val prog = event.progress
                                completedSteps = prog.step
                                diffusionProgress = prog
                                statusHint = "Denoising… ${prog.percent}% (step ${prog.step}/${prog.totalSteps})"

                                val elapsed = (now - startTime).coerceAtLeast(1L)
                                val ttft = (firstStepTime - startTime).coerceAtLeast(1L)
                                val stepsPerSec = (prog.step * 1000.0) / elapsed
                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }

                                onTelemetryUpdate(
                                    PlaygroundTelemetry(
                                        ttftMs = ttft,
                                        tokPerSec = stepsPerSec,
                                        totalTokens = prog.step,
                                        durationMs = elapsed,
                                        peakRssMb = sessionPeakRss,
                                        isRunning = true,
                                    ),
                                )
                            }

                            is InferenceEvent.PreviewFrame -> {
                                val preview = event.preview
                                val decoded = withContext(Dispatchers.Default) {
                                    BitmapFactory.decodeByteArray(preview.bytes, 0, preview.bytes.size)
                                }
                                if (decoded != null) {
                                    previewBitmap = decoded
                                    isIntermediatePreview = true
                                    finalImageWidth = preview.width.takeIf { it > 0 } ?: decoded.width
                                    finalImageHeight = preview.height.takeIf { it > 0 } ?: decoded.height
                                    finalImageByteSize = preview.bytes.size.toLong()
                                    finalMimeType = preview.mimeType
                                }
                            }

                            is InferenceEvent.ImageReady -> {
                                val image = event.image
                                val now = System.currentTimeMillis()
                                val elapsed = (now - startTime).coerceAtLeast(1L)
                                val loaded = withContext(Dispatchers.IO) {
                                    val bytes = ImagePlaygroundDefaults.importGeneratedImageBytes(image)
                                    if (bytes != null) {
                                        val dir = File(context.filesDir, "generated_images").apply { mkdirs() }
                                        val savedFile = File(dir, "playground_${System.currentTimeMillis()}.png")
                                        runCatching { savedFile.writeBytes(bytes) }
                                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                        Triple(bmp, bytes.size.toLong(), image.mimeType)
                                    } else {
                                        null
                                    }
                                }

                                if (loaded?.first != null) {
                                    previewBitmap = loaded.first
                                    isIntermediatePreview = false
                                    finalImageWidth = image.width.takeIf { it > 0 } ?: loaded.first!!.width
                                    finalImageHeight = image.height.takeIf { it > 0 } ?: loaded.first!!.height
                                    finalImageByteSize = image.byteSize.takeIf { it > 0L } ?: loaded.second
                                    finalDurationMs = elapsed
                                    finalMimeType = loaded.third
                                    appliedParams = image.appliedParams
                                    statusHint = "Image generated ($finalImageWidth×$finalImageHeight)"
                                } else {
                                    errorMessage = "Generated image payload could not be decoded."
                                }
                            }

                            is InferenceEvent.Complete -> {
                                val now = System.currentTimeMillis()
                                val stats = event.stats
                                val finalElapsed = if (stats != null && stats.durationMs > 0L) {
                                    stats.durationMs
                                } else if (event.durationMs > 0L) {
                                    event.durationMs
                                } else {
                                    (now - startTime).coerceAtLeast(1L)
                                }
                                val finalTtft = if (stats != null && stats.ttftMs > 0L) {
                                    stats.ttftMs
                                } else if (firstStepTime > 0L) {
                                    firstStepTime - startTime
                                } else {
                                    finalElapsed
                                }
                                val totalStepsDone = appliedParams?.steps?.takeIf { it > 0 }
                                    ?: diffusionProgress?.totalSteps?.takeIf { it > 0 }
                                    ?: completedSteps.takeIf { it > 0 }
                                    ?: steps.toInt()
                                val stepsPerSec = if (finalElapsed > 0L) {
                                    (totalStepsDone * 1000.0) / finalElapsed
                                } else {
                                    0.0
                                }

                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }

                                finalDurationMs = finalElapsed
                                isGenerating = false
                                diffusionProgress = null
                                if (errorMessage == null) {
                                    statusHint = "Complete (${String.format(Locale.US, "%.1fs", finalElapsed / 1000.0)})"
                                }

                                onTelemetryUpdate(
                                    PlaygroundTelemetry(
                                        ttftMs = finalTtft,
                                        tokPerSec = stepsPerSec,
                                        totalTokens = totalStepsDone,
                                        durationMs = finalElapsed,
                                        peakRssMb = sessionPeakRss,
                                        isRunning = false,
                                    ),
                                )
                            }

                            is InferenceEvent.Error -> {
                                errorMessage = "Diffusion error (${event.code}): ${event.message}"
                                statusHint = "Error"
                                isGenerating = false
                                diffusionProgress = null
                                onTelemetryUpdate(PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = false))
                            }

                            else -> Unit
                        }
                    }
            } finally {
                isGenerating = false
            }
        }
    }

    val currentSpecsLine = remember(
        previewBitmap,
        finalImageWidth,
        finalImageHeight,
        finalImageByteSize,
        finalDurationMs,
        finalMimeType,
    ) {
        if (previewBitmap != null) {
            ImagePlaygroundDefaults.formatSpecsLine(
                width = finalImageWidth,
                height = finalImageHeight,
                byteSize = finalImageByteSize,
                durationMs = finalDurationMs,
                mimeType = finalMimeType,
            )
        } else {
            ""
        }
    }

    val appliedDetailLines = remember(
        appliedParams,
        finalImageWidth,
        finalImageHeight,
        steps,
        cfgScale,
        seed,
        negativePrompt,
    ) {
        ImagePlaygroundDefaults.formatAppliedDetails(
            applied = appliedParams,
            width = finalImageWidth,
            height = finalImageHeight,
            fallbackSteps = steps.toInt(),
            fallbackCfg = cfgScale,
            fallbackSeed = seed,
            fallbackNegative = negativePrompt,
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Sample Prompts Strip
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Sample Prompts",
                        color = Color(0xFFAAAAAA),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = statusHint,
                        color = if (isGenerating) Color(0xFFEC4899) else Color(0xFF888888),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(ImagePlaygroundDefaults.SAMPLE_PROMPTS.size) { idx ->
                        val sample = ImagePlaygroundDefaults.SAMPLE_PROMPTS[idx]
                        val isSelected = promptText == sample
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isGenerating) {
                                    promptText = sample
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) Color(0xFFEC4899).copy(alpha = 0.22f) else Color(0xFF222222),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) Color(0xFFEC4899) else Color(0xFF333333),
                            ),
                        ) {
                            Text(
                                text = "Sample ${idx + 1}",
                                color = if (isSelected) Color(0xFFF472B6) else Color(0xFFCCCCCC),
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Text Prompt Input Composer
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Image Prompt",
                        color = Color(0xFFAAAAAA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (promptText.isNotBlank() && !isGenerating) {
                        TextButton(
                            onClick = { promptText = "" },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(24.dp),
                        ) {
                            Text(
                                text = "Clear",
                                color = Color(0xFFEC4899),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    enabled = !isGenerating,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    placeholder = {
                        Text(
                            text = "Describe the image to synthesize on-device…",
                            color = Color(0xFF666666),
                            fontSize = 13.sp,
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFFEC4899),
                        unfocusedBorderColor = Color(0xFF333333),
                        focusedContainerColor = Color(0xFF1E1E1E),
                        unfocusedContainerColor = Color(0xFF1E1E1E),
                        disabledContainerColor = Color(0xFF181818),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        disabledTextColor = Color(0xFF999999),
                    ),
                    shape = RoundedCornerShape(10.dp),
                )
            }

            // Collapsible Generation Settings Card (Inference Steps, CFG Scale, Dimensions, Seed, Negative Prompt)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2E2E2E)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dialsExpanded = !dialsExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = Color(0xFFEC4899),
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Generation Settings",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Icon(
                            imageVector = if (dialsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle Generation Settings",
                            tint = Color(0xFF888888),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    AnimatedVisibility(visible = dialsExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // 1. Inference Steps Dial (1..100)
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Inference Steps",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${steps.toInt()} (default: $defaultSteps)",
                                        color = Color(0xFFEC4899),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = {
                                            steps = ImagePlaygroundDefaults.coerceSteps(steps.toInt() - 1).toFloat()
                                        },
                                        enabled = !isGenerating && steps.toInt() > ImagePlaygroundDefaults.STEPS_MIN,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease Steps", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                    Slider(
                                        value = steps,
                                        onValueChange = { steps = round(it) },
                                        enabled = !isGenerating,
                                        valueRange = ImagePlaygroundDefaults.STEPS_MIN.toFloat()..ImagePlaygroundDefaults.STEPS_MAX.toFloat(),
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFFEC4899),
                                            activeTrackColor = Color(0xFFEC4899),
                                            inactiveTrackColor = Color(0xFF333333),
                                        ),
                                    )
                                    IconButton(
                                        onClick = {
                                            steps = ImagePlaygroundDefaults.coerceSteps(steps.toInt() + 1).toFloat()
                                        },
                                        enabled = !isGenerating && steps.toInt() < ImagePlaygroundDefaults.STEPS_MAX,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase Steps", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }

                            // 2. Guidance / CFG Scale Dial (1.0..15.0)
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "CFG Guidance Scale",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1f (default: %.1f)", cfgScale, defaultCfg),
                                        color = Color(0xFF80D8FF),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = {
                                            cfgScale = ImagePlaygroundDefaults.coerceCfg(cfgScale - 0.5f)
                                        },
                                        enabled = !isGenerating && cfgScale > ImagePlaygroundDefaults.CFG_MIN,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease CFG", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                    Slider(
                                        value = cfgScale,
                                        onValueChange = { cfgScale = ImagePlaygroundDefaults.coerceCfg(it) },
                                        enabled = !isGenerating,
                                        valueRange = ImagePlaygroundDefaults.CFG_MIN..ImagePlaygroundDefaults.CFG_MAX,
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFF80D8FF),
                                            activeTrackColor = Color(0xFF80D8FF),
                                            inactiveTrackColor = Color(0xFF333333),
                                        ),
                                    )
                                    IconButton(
                                        onClick = {
                                            cfgScale = ImagePlaygroundDefaults.coerceCfg(cfgScale + 0.5f)
                                        },
                                        enabled = !isGenerating && cfgScale < ImagePlaygroundDefaults.CFG_MAX,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase CFG", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }

                            // 3. Dimensions Selector
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Dimensions",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (dimensionPreset == ImageDimensionPreset.SQUARE_512) {
                                            "512 × 512 (Native NPU Profile)"
                                        } else {
                                            "${dimensionPreset.label} (Clamped to 512×512 on fixed NPU graphs)"
                                        },
                                        color = if (dimensionPreset == ImageDimensionPreset.SQUARE_512) Color(0xFF00E676) else Color(0xFFFFB74D),
                                        fontSize = 10.sp,
                                    )
                                }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(ImageDimensionPreset.entries.size) { idx ->
                                        val preset = ImageDimensionPreset.entries[idx]
                                        val selected = dimensionPreset == preset
                                        FilterChip(
                                            selected = selected,
                                            onClick = { if (!isGenerating) dimensionPreset = preset },
                                            enabled = !isGenerating,
                                            label = { Text(preset.label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFFEC4899).copy(alpha = 0.25f),
                                                selectedLabelColor = Color(0xFFF472B6),
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = selected,
                                                borderColor = Color(0xFF3A3A3A),
                                                selectedBorderColor = Color(0xFFEC4899),
                                            ),
                                        )
                                    }
                                }
                            }

                            // 4. Generation Seed Input & Randomize
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Seed",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (seed <= 0L) "Random (-1)" else "$seed",
                                        color = Color(0xFF00E676),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = if (seed <= 0L) "-1" else seed.toString(),
                                        onValueChange = { raw ->
                                            val trimmed = raw.trim()
                                            if (trimmed == "-1" || trimmed == "-" || trimmed.isEmpty()) {
                                                seed = -1L
                                            } else {
                                                val parsed = trimmed.filter { it.isDigit() }.take(18).toLongOrNull()
                                                if (parsed != null) seed = parsed
                                            }
                                        },
                                        enabled = !isGenerating,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Color(0xFF00E676),
                                            unfocusedBorderColor = Color(0xFF3A3A3A),
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White,
                                            focusedContainerColor = Color(0xFF141414),
                                            unfocusedContainerColor = Color(0xFF141414),
                                        ),
                                    )
                                    OutlinedButton(
                                        onClick = { seed = (100_000L..999_999_999L).random() },
                                        enabled = !isGenerating,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        Icon(Icons.Default.Casino, contentDescription = "Pick Fixed Seed", tint = Color(0xFF80D8FF), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Roll", fontSize = 11.sp, color = Color(0xFF80D8FF))
                                    }
                                    OutlinedButton(
                                        onClick = { seed = -1L },
                                        enabled = !isGenerating && seed > 0L,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = "Random (-1)", tint = Color(0xFF00E676), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Random", fontSize = 11.sp, color = Color(0xFF00E676))
                                    }
                                }
                            }

                            // 5. Negative Prompt
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Negative Prompt",
                                    color = Color(0xFFDDDDDD),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                OutlinedTextField(
                                    value = negativePrompt,
                                    onValueChange = { negativePrompt = it },
                                    enabled = !isGenerating,
                                    maxLines = 2,
                                    placeholder = {
                                        Text(
                                            text = ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT,
                                            color = Color(0xFF666666),
                                            fontSize = 12.sp,
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Color(0xFFEC4899),
                                        unfocusedBorderColor = Color(0xFF3A3A3A),
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedContainerColor = Color(0xFF141414),
                                        unfocusedContainerColor = Color(0xFF141414),
                                    ),
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = {
                                        steps = defaultSteps.toFloat()
                                        cfgScale = defaultCfg
                                        seed = ImagePlaygroundDefaults.DEFAULT_SEED
                                        dimensionPreset = ImageDimensionPreset.SQUARE_512
                                        negativePrompt = ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT
                                    },
                                    enabled = !isGenerating,
                                ) {
                                    Text("Reset Dials", color = Color(0xFFFFB74D), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Generate / Stop Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { generateImage() },
                    enabled = promptText.isNotBlank() && !isGenerating,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFEC4899),
                        contentColor = Color.Black,
                        disabledContainerColor = Color(0xFF2A2A2A),
                        disabledContentColor = Color(0xFF555555),
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isGenerating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Color.Black,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = diffusionProgress?.let { "Generating ${it.percent}% (${it.step}/${it.totalSteps})" }
                                ?: "Generating Image…",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Generate Image", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                if (isGenerating) {
                    OutlinedButton(
                        onClick = { stopGeneration() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                        border = BorderStroke(1.dp, Color(0xFFEF4444)),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel", fontSize = 12.sp)
                    }
                }
            }

            // Progress Bar during Denoising
            if (isGenerating && diffusionProgress != null) {
                val prog = diffusionProgress!!
                LinearProgressIndicator(
                    progress = { (prog.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = Color(0xFFEC4899),
                    trackColor = Color(0xFF2A2A2A),
                )
            }

            // Hub Ack Notice Banner (IMG-01.2.3)
            if (ackBannerMessage != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF1E293B),
                    border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Hub adjusted parameters: $ackBannerMessage",
                            color = Color(0xFFBAE6FD),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Error Banner
            if (errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFEF4444).copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = errorMessage ?: "",
                            color = Color(0xFFFCA5A5),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // High-Resolution Image Preview Card (IMG-02.7 / ENG-13.2)
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
                border = BorderStroke(
                    1.dp,
                    if (previewBitmap != null && !isIntermediatePreview) Color(0xFFEC4899).copy(alpha = 0.5f) else Color(0xFF333333),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 260.dp, max = 360.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF121212))
                            .clickable(enabled = previewBitmap != null) {
                                showFullscreenViewer = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap!!.asImageBitmap(),
                                contentDescription = promptText.ifBlank { "Generated Image" },
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )

                            if (isIntermediatePreview) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xCC000000),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp),
                                ) {
                                    Text(
                                        text = diffusionProgress?.let { "Step ${it.step}/${it.totalSteps} Preview" } ?: "VAE Step Preview",
                                        color = Color(0xFFF472B6),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = null,
                                    tint = Color(0xFF444444),
                                    modifier = Modifier.size(44.dp),
                                )
                                Text(
                                    text = if (isGenerating) statusHint else "High-Resolution Image Preview",
                                    color = Color(0xFF888888),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Adjust inference steps, CFG scale, dimensions, or seed above and tap Generate Image.",
                                    color = Color(0xFF555555),
                                    fontSize = 11.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                    }

                    if (previewBitmap != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = promptText.trim(),
                            fontSize = 12.sp,
                            color = Color(0xFFECEFF1),
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = currentSpecsLine,
                                fontSize = 11.sp,
                                color = Color(0xFF90A4AE),
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { detailsExpanded = !detailsExpanded },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = "Applied Diffusion Parameters",
                                        tint = Color(0xFF80D8FF),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        previewBitmap?.let { BitmapGalleryActions.copyToClipboard(context, it) }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy Image",
                                        tint = Color(0xFFB0BEC5),
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        previewBitmap?.let { BitmapGalleryActions.saveToGallery(context, it, "bindx_playground") }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Save to Gallery",
                                        tint = Color(0xFF00E676),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = detailsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, start = 4.dp, end = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                appliedDetailLines.forEach { line ->
                                    Text(
                                        text = line,
                                        fontSize = 11.sp,
                                        color = Color(0xFFB0BEC5),
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fullscreen Pinch-to-Zoom Image Viewer Overlay
        if (showFullscreenViewer && previewBitmap != null) {
            FullscreenImageViewer(
                bitmap = previewBitmap!!,
                alt = promptText.trim(),
                specs = currentSpecsLine,
                onDismiss = { showFullscreenViewer = false },
                onSave = {
                    previewBitmap?.let { BitmapGalleryActions.saveToGallery(context, it, "bindx_playground") }
                },
                onCopy = {
                    previewBitmap?.let { BitmapGalleryActions.copyToClipboard(context, it) }
                },
            )
        }
    }
}
