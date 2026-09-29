package org.bindx.manager.ui.components

/**
 * Interactive prototype for model-dropdown status chrome (IPC-01 / ENG-02 preview).
 *
 * TEMPORARY: entry lives under Manager Tune settings only so Lev can iterate visuals.
 * Not product Model Manager surface - remove once chrome lands in the real selector.
 *
 * How to open:
 * 1. Launch BindX Manager (`org.bindx.manager`)
 * 2. Tap the Tune (settings) icon in the top app bar
 * 3. Tap "Model status chrome prototype"
 *
 * Compose Preview: [StatusChromePrototypePreview]
 */
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.bindx.manager.R

/** Match loading / generating spinner stroke for chevrons and related chrome. */
private val ChromeStroke = 2.2.dp
private val IdleIconTint = Color(0xFF7A828C)
private val IdleHalo = Color(0xFF2A2F36)
private val SwapGreen = Color(0xFF35E58A)
private val MatrixGreen = Color(0xFF39FF88)

enum class ModelChromeStatus(val displayName: String) {
    IDLE("IDLE"),
    LOADING_WEIGHTS("LOADING_WEIGHTS"),
    COMPILING_SHADERS("COMPILING_SHADERS"),
    WARMING_UP("WARMING_UP"),
    GENERATING("GENERATING"),
    UNLOADING("UNLOADING"),
    SWAPPING("SWAPPING"),
}

enum class PrototypeModality(
    val displayName: String,
    val iconRes: Int,
    val tint: Color,
) {
    TEXT("Text", R.drawable.ic_task_text, Color(0xFFFFB74D)),
    IMAGE("Image", R.drawable.ic_task_image, Color(0xFFF06292)),
    STT("Speech input", R.drawable.ic_task_stt, Color(0xFF64B5F6)),
    TTS("Speech output", R.drawable.ic_task_tts, Color(0xFF4DD0A7)),
    VISION("Vision", R.drawable.ic_task_vision, Color(0xFFB39DDB)),
}

private enum class OrbTone {
    ACTIVE,
    IDLE,
    UNLOADING,
}

private val modelNames =
    listOf(
        "Qwen2.5 1.5B Instruct",
        "SmolLM2 1.7B Instruct",
        "Stable Diffusion 1.5",
        "Whisper Small English",
        "Piper Lessac Medium",
    )

data class SwapChevronTuning(
    val count: Int = 3,
    val stepMs: Int = 260,
    val spacingDp: Float = 6f,
    val holdFraction: Float = 0.42f,
)

@Composable
fun StatusChromePrototypeEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1D2632)),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(38.dp).clip(CircleShape).background(Color(0xFF263B54)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.DeveloperMode,
                    contentDescription = null,
                    tint = Color(0xFF8BBEFF),
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text("Model status chrome prototype", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(
                    "Temporary preview - not product Model Manager",
                    color = Color(0xFF9CA7B5),
                    fontSize = 11.sp,
                )
            }
            Icon(
                Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = Color(0xFF8BBEFF),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusChromePrototypeScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var status by remember { mutableStateOf(ModelChromeStatus.IDLE) }
    var dualResident by remember { mutableStateOf(false) }
    var fromModality by remember { mutableStateOf(PrototypeModality.TEXT) }
    var toModality by remember { mutableStateOf(PrototypeModality.IMAGE) }
    var fromModel by remember { mutableStateOf(modelNames[0]) }
    var toModel by remember { mutableStateOf(modelNames[2]) }

    var chevronCount by remember { mutableFloatStateOf(3f) }
    var chevronStepMs by remember { mutableFloatStateOf(260f) }
    var chevronSpacing by remember { mutableFloatStateOf(6f) }
    var chevronHold by remember { mutableFloatStateOf(0.42f) }
    var pixelStyle by remember { mutableStateOf(false) }

    val tuning =
        SwapChevronTuning(
            count = chevronCount.roundToInt().coerceIn(3, 4),
            stepMs = chevronStepMs.roundToInt().coerceIn(120, 700),
            spacingDp = chevronSpacing.coerceIn(3f, 12f),
            holdFraction = chevronHold.coerceIn(0.2f, 0.7f),
        )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Model status chrome", fontWeight = FontWeight.SemiBold)
                        Text("Temporary interactive prototype", color = Color(0xFF9EA4AD), fontSize = 11.sp)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1E1E1E)),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "LIVE MODEL SELECTOR",
                        color = Color(0xFF8D96A3),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                    )
                    ModelSelectorChromeDemo(
                        status = status,
                        dualResident = dualResident,
                        fromModality = fromModality,
                        toModality = toModality,
                        fromModel = fromModel,
                        toModel = toModel,
                        tuning = tuning,
                        pixelStyle = pixelStyle,
                        onModelSelected = { fromModel = it },
                    )
                    Text(
                        "Fixed 80dp selector; icon-only chrome (no phase words); outer slot never resizes.",
                        color = Color(0xFF868D96),
                        fontSize = 11.sp,
                    )
                }
            }

            item {
                PrototypeControlCard(title = "Runtime state") {
                    StatusControls(selected = status, onSelected = { status = it })
                }
            }

            item {
                PrototypeControlCard(title = "Swap chevron tuning") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Green >>> pulse for SWAPPING - match spinner stroke (${ChromeStroke.value}dp).",
                            color = Color(0xFF969DA7),
                            fontSize = 11.sp,
                        )
                        TuningSlider(
                            label = "Count",
                            valueLabel = "${tuning.count}",
                            value = chevronCount,
                            valueRange = 3f..4f,
                            steps = 0,
                            onValueChange = { chevronCount = it },
                        )
                        TuningSlider(
                            label = "Step timing",
                            valueLabel = "${tuning.stepMs} ms",
                            value = chevronStepMs,
                            valueRange = 120f..700f,
                            steps = 28,
                            onValueChange = { chevronStepMs = it },
                        )
                        TuningSlider(
                            label = "Spacing",
                            valueLabel = "${"%.1f".format(tuning.spacingDp)} dp",
                            value = chevronSpacing,
                            valueRange = 3f..12f,
                            steps = 17,
                            onValueChange = { chevronSpacing = it },
                        )
                        TuningSlider(
                            label = "Pulse hold",
                            valueLabel = "${(tuning.holdFraction * 100).roundToInt()}%",
                            value = chevronHold,
                            valueRange = 0.2f..0.7f,
                            steps = 9,
                            onValueChange = { chevronHold = it },
                        )
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Experiment") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pixel disintegrate", color = Color.White, fontWeight = FontWeight.Medium)
                            Text(
                                "Alternate SWAPPING / UNLOADING: matrix-green pixels rise or fall apart",
                                color = Color(0xFF969DA7),
                                fontSize = 11.sp,
                            )
                        }
                        Switch(checked = pixelStyle, onCheckedChange = { pixelStyle = it })
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Residency") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dual-resident", color = Color.White, fontWeight = FontWeight.Medium)
                            Text("Keep both modality icons visible", color = Color(0xFF969DA7), fontSize = 11.sp)
                        }
                        Switch(checked = dualResident, onCheckedChange = { dualResident = it })
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Modalities") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ModalityPicker("From / active", fromModality) { fromModality = it }
                        ModalityPicker("To / second", toModality) { toModality = it }
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Model names") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ModelNamePicker("From / primary", fromModel) { fromModel = it }
                        ModelNamePicker("To / secondary", toModel) { toModel = it }
                    }
                }
            }

            item {
                Text(
                    "Prototype only - local Compose state. Temporary settings entry; do not expand into Model Manager product.",
                    color = Color(0xFF737A84),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun TuningSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = Color(0xFFC4CAD2), fontSize = 12.sp)
            Text(valueLabel, color = Color(0xFF8BBEFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
        )
    }
}

@Composable
private fun ModelSelectorChromeDemo(
    status: ModelChromeStatus,
    dualResident: Boolean,
    fromModality: PrototypeModality,
    toModality: PrototypeModality,
    fromModel: String,
    toModel: String,
    tuning: SwapChevronTuning,
    pixelStyle: Boolean,
    onModelSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = if (status == ModelChromeStatus.SWAPPING) toModel else fromModel
    val supportingName =
        when {
            status == ModelChromeStatus.SWAPPING -> "${fromModality.displayName} - ${toModality.displayName}"
            dualResident -> toModel
            else -> fromModality.displayName
        }

    Box {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable { expanded = true },
            color = Color(0xFF20242A),
            tonalElevation = 4.dp,
            shadowElevation = 6.dp,
            shape = RoundedCornerShape(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModelStatusChrome(
                    status = status,
                    dualResident = dualResident,
                    fromModality = fromModality,
                    toModality = toModality,
                    tuning = tuning,
                    pixelStyle = pixelStyle,
                )
                Column(
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        selectedName,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        supportingName,
                        color = Color(0xFF9299A3),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Choose model",
                        tint = Color(0xFFB7BDC6),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Color(0xFF282C32)),
        ) {
            modelNames.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        onModelSelected(name)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelStatusChrome(
    status: ModelChromeStatus,
    dualResident: Boolean,
    fromModality: PrototypeModality,
    toModality: PrototypeModality,
    tuning: SwapChevronTuning,
    pixelStyle: Boolean,
) {
    val transition = rememberInfiniteTransition(label = "status chrome")
    val rotation by
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing)),
            label = "ring rotation",
        )
    val pulse by
        transition.animateFloat(
            initialValue = 0.62f,
            targetValue = 1f,
            animationSpec =
                infiniteRepeatable(
                    tween(820, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "soft pulse",
        )
    val cycleMs = (tuning.stepMs * tuning.count).coerceAtLeast(360)
    val swapTransition = rememberInfiniteTransition(label = "swap-" + cycleMs + "-" + tuning.count)
    val swapProgress by
        swapTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(cycleMs, easing = LinearEasing)),
            label = "swap sequence",
        )
    val pixelProgress by
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing)),
            label = "pixel dissolve",
        )

    Box(
        modifier = Modifier.width(112.dp).height(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (status == ModelChromeStatus.SWAPPING) {
            if (pixelStyle) {
                PixelSwapChrome(
                    fromModality = fromModality,
                    toModality = toModality,
                    progress = pixelProgress,
                )
            } else {
                key(tuning.count, tuning.stepMs, tuning.spacingDp, tuning.holdFraction) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        ModalityOrb(fromModality, tone = OrbTone.ACTIVE, modifier = Modifier.size(34.dp))
                        Box(
                            modifier = Modifier.width(44.dp).height(38.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            SwapChevrons(
                                tuning = tuning,
                                progress = swapProgress,
                            )
                        }
                        ModalityOrb(toModality, tone = OrbTone.ACTIVE, modifier = Modifier.size(34.dp))
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                StatusModalitySlot(
                    modality = fromModality,
                    status = status,
                    rotation = rotation,
                    pulse = pulse,
                    pixelProgress = pixelProgress,
                    pixelStyle = pixelStyle,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    if (dualResident) {
                        StatusModalitySlot(
                            modality = toModality,
                            status = ModelChromeStatus.IDLE,
                            rotation = rotation,
                            pulse = pulse,
                            pixelProgress = pixelProgress,
                            pixelStyle = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusModalitySlot(
    modality: PrototypeModality,
    status: ModelChromeStatus,
    rotation: Float,
    pulse: Float,
    pixelProgress: Float,
    pixelStyle: Boolean,
) {
    val tone =
        when (status) {
            ModelChromeStatus.IDLE -> OrbTone.IDLE
            ModelChromeStatus.UNLOADING -> OrbTone.UNLOADING
            else -> OrbTone.ACTIVE
        }

    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        // Rings sit behind the orb (around the perimeter).
        when (status) {
            ModelChromeStatus.LOADING_WEIGHTS ->
                ActivityRing(color = Color(0xFF70B7FF), rotation = rotation, sweep = 105f)

            ModelChromeStatus.GENERATING ->
                ActivityRing(
                    color = SwapGreen,
                    rotation = rotation,
                    sweep = 245f,
                    glow = true,
                )

            else -> Unit
        }

        if (!(status == ModelChromeStatus.UNLOADING && pixelStyle)) {
            ModalityOrb(
                modality = modality,
                tone = tone,
                modifier =
                    Modifier
                        .size(34.dp)
                        .graphicsLayer {
                            val animatedScale =
                                when (status) {
                                    ModelChromeStatus.LOADING_WEIGHTS -> 0.96f + pulse * 0.04f
                                    ModelChromeStatus.UNLOADING -> 0.94f + (1f - pulse) * 0.04f
                                    else -> 1f
                                }
                            val animatedAlpha =
                                when (status) {
                                    ModelChromeStatus.UNLOADING -> 0.55f + pulse * 0.25f
                                    else -> 1f
                                }
                            scaleX = animatedScale
                            scaleY = animatedScale
                            alpha = animatedAlpha
                        },
            )
        }

        // Front / around effects - drawn after the orb so they read on top.
        when (status) {
            ModelChromeStatus.COMPILING_SHADERS -> CompilerSparkles(rotation = rotation)

            ModelChromeStatus.WARMING_UP -> WarmingWaves(pulse = pulse)

            ModelChromeStatus.UNLOADING -> {
                if (pixelStyle) {
                    PixelDisintegrate(
                        modality = modality,
                        progress = pixelProgress,
                        rising = false,
                    )
                } else {
                    UnloadingCascade(pulse = pulse)
                }
            }

            else -> Unit
        }
    }
}

@Composable
private fun ModalityOrb(
    modality: PrototypeModality,
    tone: OrbTone = OrbTone.ACTIVE,
    modifier: Modifier = Modifier,
) {
    val iconTint =
        when (tone) {
            OrbTone.ACTIVE -> modality.tint
            OrbTone.IDLE -> IdleIconTint
            OrbTone.UNLOADING -> IdleIconTint.copy(alpha = 0.85f)
        }
    val halo =
        when (tone) {
            OrbTone.ACTIVE -> modality.tint.copy(alpha = 0.14f)
            OrbTone.IDLE -> IdleHalo
            OrbTone.UNLOADING -> Color(0xFF3A414A).copy(alpha = 0.9f)
        }

    Box(
        modifier =
            modifier
                .clip(CircleShape)
                .background(Color(0xFF15181C))
                .drawBehind { drawCircle(halo) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(modality.iconRes),
            contentDescription = modality.displayName,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ActivityRing(
    color: Color,
    rotation: Float,
    sweep: Float,
    glow: Boolean = false,
) {
    Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotation }) {
        if (glow) {
            drawArc(
                color = color.copy(alpha = 0.16f),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = sweep,
            useCenter = false,
            style = Stroke(width = ChromeStroke.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** Soft orbiting compile dots in front of / around the icon - no hard edge blink. */
@Composable
private fun CompilerSparkles(rotation: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val radius = 17.5.dp.toPx()
        val count = 5
        repeat(count) { index ->
            val angleDeg = rotation + index * (360f / count)
            val angle = Math.toRadians(angleDeg.toDouble())
            val x = center.x + (cos(angle) * radius).toFloat()
            val y = center.y + (sin(angle) * radius).toFloat()
            // Continuous sine envelope - Apple-smooth, no discrete phase snap.
            val wave = ((sin(angle + index * 0.7) + 1.0) * 0.5).toFloat()
            val alpha = 0.28f + wave * 0.55f
            val r = (1.1f + wave * 1.1f).dp.toPx()
            drawCircle(
                color = Color(0xFFC4B0FF).copy(alpha = alpha),
                radius = r,
                center = Offset(x, y),
            )
        }
    }
}

/** Seat-warmer / bacon heat slices drawn in front around the icon - no fire. */
@Composable
private fun WarmingWaves(pulse: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round)
        val alphaBase = 0.35f + pulse * 0.45f
        // Left and right flanking slices so they read around/over the orb edges.
        val lanes = listOf(-11.5f, -6.5f, 6.5f, 11.5f)
        lanes.forEachIndexed { index, dx ->
            val phase = pulse + index * 0.12f
            val lift = (sin(phase.toDouble() * PI).toFloat() * 1.5f).dp.toPx()
            val x = center.x + dx.dp.toPx()
            val path =
                Path().apply {
                    moveTo(x, center.y + 14.dp.toPx() - lift)
                    cubicTo(
                        x - 3.2.dp.toPx(),
                        center.y + 8.dp.toPx(),
                        x + 3.2.dp.toPx(),
                        center.y + 2.dp.toPx(),
                        x,
                        center.y - 4.dp.toPx() + lift * 0.4f,
                    )
                    cubicTo(
                        x - 3.2.dp.toPx(),
                        center.y - 10.dp.toPx(),
                        x + 3.2.dp.toPx(),
                        center.y - 14.dp.toPx(),
                        x,
                        center.y - 16.dp.toPx() - lift * 0.2f,
                    )
                }
            drawPath(
                path,
                Color(0xFFFFA64D).copy(alpha = alphaBase * (0.75f + (index % 2) * 0.15f)),
                style = stroke,
            )
        }
    }
}

/** Descending cascade in front of a grayed icon - clearly not idle. */
@Composable
private fun UnloadingCascade(pulse: Float) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = Stroke(width = ChromeStroke.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val drop = (1f - pulse) * 5.dp.toPx()
        // Soft descending chevrons stacked under the icon.
        repeat(3) { index ->
            val y = center.y + 2.dp.toPx() + index * 5.5.dp.toPx() + drop * (0.4f + index * 0.2f)
            val alpha = (0.75f - index * 0.18f) * (0.55f + pulse * 0.45f)
            val half = 5.dp.toPx() - index * 0.6.dp.toPx()
            drawLine(
                color = Color(0xFFAAB2BE).copy(alpha = alpha),
                start = Offset(center.x - half, y - 3.dp.toPx()),
                end = Offset(center.x, y),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color(0xFFAAB2BE).copy(alpha = alpha),
                start = Offset(center.x + half, y - 3.dp.toPx()),
                end = Offset(center.x, y),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Sequential green >>> chevrons - timing/spacing/count tuned via sliders. */
@Composable
private fun SwapChevrons(
    tuning: SwapChevronTuning,
    progress: Float,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val count = tuning.count
        val spacing = tuning.spacingDp.dp.toPx()
        val stroke = ChromeStroke.toPx()
        val chevronW = 5.5.dp.toPx()
        val chevronH = 9.dp.toPx()
        val totalWidth = (count - 1) * spacing
        val startX = center.x - totalWidth / 2f

        repeat(count) { index ->
            // Sequential pulse: each chevron peaks one step after the previous.
            val local = (progress * count - index).mod(count.toFloat())
            val unit = local.coerceIn(0f, 1f)
            val hold = tuning.holdFraction.coerceIn(0.15f, 0.75f)
            val alpha =
                when {
                    unit < hold / 2f -> 0.22f + (unit / (hold / 2f)) * 0.78f
                    unit < hold -> 1f
                    unit < hold + 0.35f -> 1f - ((unit - hold) / 0.35f) * 0.78f
                    else -> 0.22f
                }
            val x = startX + index * spacing
            val color = SwapGreen.copy(alpha = alpha)
            // Draw `>` as two strokes meeting at the tip.
            drawLine(
                color = color,
                start = Offset(x - chevronW / 2f, center.y - chevronH / 2f),
                end = Offset(x + chevronW / 2f, center.y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(x - chevronW / 2f, center.y + chevronH / 2f),
                end = Offset(x + chevronW / 2f, center.y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Alternate swap: old icon pixelates up (matrix green), new constructs. */
@Composable
private fun PixelSwapChrome(
    fromModality: PrototypeModality,
    toModality: PrototypeModality,
    progress: Float,
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            // First half: dissolve old upward; second half: hold empty-ish.
            if (progress < 0.55f) {
                PixelDisintegrate(
                    modality = fromModality,
                    progress = (progress / 0.55f).coerceIn(0f, 1f),
                    rising = true,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            // Second half: construct new from bottom.
            if (progress >= 0.4f) {
                PixelDisintegrate(
                    modality = toModality,
                    progress = ((progress - 0.4f) / 0.6f).coerceIn(0f, 1f),
                    rising = true,
                    constructing = true,
                )
            }
        }
    }
}

/**
 * Matrix-green pixel dissolve / construct over a modality glyph.
 * [rising] true = bottom→top dissolve (swap old); false = fall-apart unload.
 * [constructing] inverts the mask so pixels assemble into the icon.
 */
@Composable
private fun PixelDisintegrate(
    modality: PrototypeModality,
    progress: Float,
    rising: Boolean,
    constructing: Boolean = false,
) {
    val cols = 7
    val rows = 7
    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
        // Dim base glyph under the pixels.
        Icon(
            painter = painterResource(modality.iconRes),
            contentDescription = null,
            tint = IdleIconTint.copy(alpha = if (constructing) progress * 0.85f else (1f - progress) * 0.7f),
            modifier = Modifier.size(20.dp),
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cell = size.minDimension / cols
            val inset = (size.minDimension - cell * cols) / 2f
            repeat(rows) { row ->
                repeat(cols) { col ->
                    val rowFactor =
                        if (rising) {
                            1f - (row + 1).toFloat() / rows
                        } else {
                            row.toFloat() / (rows - 1).coerceAtLeast(1)
                        }
                    val threshold = rowFactor
                    val appear =
                        if (constructing) {
                            progress >= threshold - 0.08f
                        } else {
                            progress < threshold + 0.12f
                        }
                    if (!appear) return@repeat

                    val drift =
                        if (constructing) {
                            (1f - progress) * 10.dp.toPx() * (1f - rowFactor)
                        } else if (rising) {
                            progress * 12.dp.toPx() * (0.4f + rowFactor)
                        } else {
                            progress * 14.dp.toPx() * (0.3f + (1f - rowFactor))
                        }
                    val yDir = if (rising && !constructing) -1f else 1f
                    val alpha =
                        if (constructing) {
                            ((progress - threshold + 0.08f) / 0.25f).coerceIn(0.15f, 0.95f)
                        } else {
                            (1f - (progress - threshold + 0.05f).coerceAtLeast(0f) * 2.2f).coerceIn(0.12f, 0.9f)
                        }
                    val jitter = ((col * 13 + row * 7) % 5) * 0.35.dp.toPx()
                    drawRect(
                        color = MatrixGreen.copy(alpha = alpha),
                        topLeft =
                            Offset(
                                inset + col * cell + 0.6.dp.toPx(),
                                inset + row * cell + 0.6.dp.toPx() + yDir * drift + jitter * (if (constructing) -1 else 1),
                            ),
                        size =
                            Size(
                                cell - 1.2.dp.toPx(),
                                cell - 1.2.dp.toPx(),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun PrototypeControlCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1D2025)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            HorizontalDivider(color = Color(0xFF30343A))
            content()
        }
    }
}

@Composable
private fun StatusControls(
    selected: ModelChromeStatus,
    onSelected: (ModelChromeStatus) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ModelChromeStatus.entries.chunked(2).forEach { rowStatuses ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowStatuses.forEach { status ->
                    FilterChip(
                        selected = status == selected,
                        onClick = { onSelected(status) },
                        label = {
                            Text(
                                status.displayName,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (rowStatuses.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ModalityPicker(
    label: String,
    selected: PrototypeModality,
    onSelected: (PrototypeModality) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Color(0xFF969DA7), fontSize = 11.sp)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    painter = painterResource(selected.iconRes),
                    contentDescription = null,
                    tint = selected.tint,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(selected.displayName, modifier = Modifier.weight(1f), color = Color.White)
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(Color(0xFF282C32)),
            ) {
                PrototypeModality.entries.forEach { modality ->
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(
                                painter = painterResource(modality.iconRes),
                                contentDescription = null,
                                tint = modality.tint,
                            )
                        },
                        text = { Text(modality.displayName) },
                        onClick = {
                            onSelected(modality)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelNamePicker(
    label: String,
    selected: String,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Color(0xFF969DA7), fontSize = 11.sp)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    selected,
                    modifier = Modifier.weight(1f),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(Color(0xFF282C32)),
            ) {
                modelNames.forEach { name ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = {
                            onSelected(name)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF121212)
@Composable
private fun StatusChromePrototypePreview() {
    MaterialTheme {
        StatusChromePrototypeScreen(onBack = {})
    }
}
