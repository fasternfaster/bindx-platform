package org.bindx.manager.ui.components

/**
 * Interactive prototype for model-dropdown status chrome (IPC-01 / ENG-02 preview).
 *
 * Voxel morph is the primary design (ported from bindx-open
 * `docs/prototypes/status-chrome/pixel_morph_transition.html`). Prior chevron-pulse,
 * bacon-heat, and orbiting-dots experiments are superseded.
 *
 * TEMPORARY Tune lab for knobs. Product chrome is ModelStatusParkingStrip on the Spoke chat
 * top bar (outside the model-name dropdown). Legend/tap explainer = Future only.
 *
 * How to open:
 * 1. Launch BindX Manager (`org.bindx.manager`)
 * 2. Tap the Tune (settings) icon in the top app bar
 * 3. Tap "Model status chrome prototype"
 *
 * Compose Preview: [StatusChromePrototypePreview]
 */
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.random.Random
import org.bindx.manager.R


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

private val modelNames =
    listOf(
        "Qwen2.5 1.5B Instruct",
        "SmolLM2 1.7B Instruct",
        "Stable Diffusion 1.5",
        "Whisper Small English",
        "Piper Lessac Medium",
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
                    "Temporary preview - voxel morph lab",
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
    val context = LocalContext.current

    var status by remember { mutableStateOf(ModelChromeStatus.SWAPPING) }
    var fromModality by remember { mutableStateOf(PrototypeModality.IMAGE) }
    var toModality by remember { mutableStateOf(PrototypeModality.VISION) }
    var fromModel by remember { mutableStateOf(modelNames[2]) }
    var toModel by remember { mutableStateOf(modelNames[0]) }

    // Multi-resident parking strip (product chrome). Lab can seed 1-5 slots.
    var parkingSlots by remember {
        mutableStateOf(
            listOf(
                ResidentModalitySlot(
                    modality = ParkingModality.IMAGE,
                    modelName = modelNames[2],
                    status = ModelChromeStatus.SWAPPING,
                    swapPartner = ParkingModality.VISION,
                    progress = 0f,
                ),
                ResidentModalitySlot(
                    modality = ParkingModality.VISION,
                    modelName = modelNames[0],
                    status = ModelChromeStatus.SWAPPING,
                    swapPartner = ParkingModality.IMAGE,
                    progress = 0f,
                ),
            ),
        )
    }

    // --- Global knobs (see VoxelMorphKnobs KDoc for HTML names) ---
    /** cycleDurationSec default 2.5 */
    var cycleDurationSec by remember { mutableFloatStateOf(2.5f) }
    /** chaos default 1.2 */
    var chaos by remember { mutableFloatStateOf(1.2f) }
    /** gridSize default 32 (phone); HTML uses 48 */
    var gridSize by remember { mutableFloatStateOf(32f) }
    /** trails / photon bloom default true */
    var trails by remember { mutableStateOf(true) }
    /** disintegrationMode default COLUMN */
    var disintegrationMode by remember { mutableStateOf(DisintegrationMode.COLUMN) }
    /** swapLayout default SIDE_BY_SIDE */
    var swapLayout by remember { mutableStateOf(SwapLayout.SIDE_BY_SIDE) }
    /** flightColorMode default MORPH */
    var flightColorMode by remember { mutableStateOf(FlightColorMode.MORPH) }
    /** static tint when flight is STATIC */
    var flightStaticColor by remember { mutableStateOf(Color(0xFF22D3EE)) }
    /** showBoundingBox debug default false */
    var showBoundingBox by remember { mutableStateOf(false) }

    // --- Playback ---
    var isPlaying by remember { mutableStateOf(true) }
    var direction by remember { mutableIntStateOf(1) }
    var progress by remember { mutableFloatStateOf(0f) }
    var nowMs by remember { mutableLongStateOf(0L) }
    var seed by remember { mutableIntStateOf(1) }

    // --- GENERATING ---
    /** spinnerRadiusPct default 115 */
    var spinnerRadiusPct by remember { mutableFloatStateOf(115f) }
    /** spinnerTailDeg default 220 */
    var spinnerTailDeg by remember { mutableFloatStateOf(220f) }
    /** spinnerStrokeWidth default 14 */
    var spinnerStrokeWidth by remember { mutableFloatStateOf(14f) }
    /** spinnerDir default +1 */
    var spinnerDir by remember { mutableIntStateOf(1) }

    // --- WARMING_UP ---
    /** laserColorMode default WHITE */
    var laserColorMode by remember { mutableStateOf(LaserColorMode.WHITE) }
    /** laserCustomColor when CUSTOM */
    var laserCustomColor by remember { mutableStateOf(Color(0xFF22D3EE)) }

    // --- COMPILING_SHADERS ---
    /** previewScale default DEFAULT */
    var previewScale by remember { mutableStateOf(PreviewScalePreset.DEFAULT) }
    /** forceLowRes20 default false */
    var forceLowRes20 by remember { mutableStateOf(false) }

    val knobs =
        VoxelMorphKnobs(
            cycleDurationSec = cycleDurationSec,
            chaos = chaos,
            gridSize = gridSize.roundToInt().coerceIn(16, 64).let { (it / 4) * 4 }.coerceAtLeast(16),
            trails = trails,
            disintegrationMode = disintegrationMode,
            swapLayout = swapLayout,
            flightColorMode = flightColorMode,
            flightStaticColor = flightStaticColor,
            showBoundingBox = showBoundingBox,
            spinnerRadiusPct = spinnerRadiusPct,
            spinnerTailDeg = spinnerTailDeg,
            spinnerStrokeWidth = spinnerStrokeWidth,
            spinnerDir = spinnerDir,
            laserColorMode = laserColorMode,
            laserCustomColor = laserCustomColor,
            previewScale = previewScale,
            forceLowRes20 = forceLowRes20,
        )

    val effectiveGrid = knobs.effectiveGridSize

    val sourcePixels =
        remember(fromModality, effectiveGrid, seed) {
            val drawn = rasterizeDrawable(context, fromModality.iconRes, effectiveGrid)
            if (drawn.isNotEmpty()) {
                drawn
            } else {
                rasterizePathFallback(fallbackPathFor(fromModality), effectiveGrid)
            }
        }
    val targetPixels =
        remember(toModality, effectiveGrid, seed) {
            val drawn = rasterizeDrawable(context, toModality.iconRes, effectiveGrid)
            if (drawn.isNotEmpty()) {
                drawn
            } else {
                rasterizePathFallback(fallbackPathFor(toModality), effectiveGrid)
            }
        }
    val particles =
        remember(sourcePixels, targetPixels, disintegrationMode, chaos, seed) {
            buildParticleSystem(
                sourcePixels = sourcePixels,
                targetPixels = targetPixels,
                mode = disintegrationMode,
                chaos = chaos,
                rng = Random(seed),
            )
        }

    LaunchedEffect(isPlaying, cycleDurationSec, status, direction) {
        var last = 0L
        while (true) {
            withFrameMillis { frame ->
                nowMs = frame
                if (!isPlaying) {
                    last = frame
                    return@withFrameMillis
                }
                if (last == 0L) {
                    last = frame
                    return@withFrameMillis
                }
                val delta = ((frame - last) / 1000f).coerceIn(0f, 0.05f)
                last = frame
                val dur = cycleDurationSec.coerceIn(0.8f, 8f)
                when (status) {
                    ModelChromeStatus.IDLE -> progress = 0f
                    ModelChromeStatus.SWAPPING -> {
                        var next = progress + (delta / dur) * direction
                        if (next >= 1f) {
                            next = 1f
                            direction = -1
                        } else if (next <= 0f) {
                            next = 0f
                            direction = 1
                        }
                        progress = next
                    }
                    else -> progress = (progress + delta / dur) % 1f
                }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Model status chrome", fontWeight = FontWeight.SemiBold)
                        Text("Voxel morph lab (temporary)", color = Color(0xFF9EA4AD), fontSize = 11.sp)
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "LARGE STAGE",
                    color = Color(0xFF8D96A3),
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth().height(280.dp),
                    color = Color(0xFF020408),
                    shape = RoundedCornerShape(16.dp),
                    tonalElevation = 2.dp,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
                        drawVoxelMorphStage(
                            status = status,
                            knobs = knobs,
                            progress = progress,
                            nowMs = nowMs,
                            sourcePixels = sourcePixels,
                            targetPixels = targetPixels,
                            particles = particles,
                            sourceTint = fromModality.tint,
                            targetTint = toModality.tint,
                            activeIsSource = true,
                        )
                    }
                }
                Text(
                    "${status.displayName}  |  voxels=${particles.size}  |  grid=${effectiveGrid}x$effectiveGrid  |  ${(progress * 100).roundToInt()}%",
                    color = Color(0xFF7A8490),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            item {
                Text(
                    "PRODUCT CHROME (parking outside dropdown)",
                    color = Color(0xFF8D96A3),
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(6.dp))
                ModelSelectorChromeDemo(
                    status = status,
                    fromModality = fromModality,
                    toModality = toModality,
                    fromModel = fromModel,
                    toModel = toModel,
                    knobs = knobs,
                    progress = progress,
                    nowMs = nowMs,
                    sourcePixels = sourcePixels,
                    targetPixels = targetPixels,
                    particles = particles,
                    onModelSelected = { fromModel = it },
                    parkingSlots =
                        remember(status, fromModality, toModality, fromModel, toModel, progress, parkingSlots) {
                            mergeLabParking(
                                parkingSlots = parkingSlots,
                                status = status,
                                from = fromModality,
                                to = toModality,
                                fromModel = fromModel,
                                toModel = toModel,
                                progress = progress,
                            )
                        },
                )
                Text(
                    "Parking strip outside dropdown (1-5 slots, slide-apart corridors). No phase words.",
                    color = Color(0xFF868D96),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            item {
                PrototypeControlCard(title = "Runtime state") {
                    StatusControls(selected = status, onSelected = { status = it })
                }
            }

            item {
                PrototypeControlCard(title = "Parking strip (multi-resident)") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Seed up to 5 resident modality icons. Active status still drives from/to pair morph.",
                            color = Color(0xFF9CA7B5),
                            fontSize = 11.sp,
                        )
                        ChipRow {
                            listOf(1, 2, 3, 4, 5).forEach { count ->
                                FilterChip(
                                    selected = parkingSlots.size == count,
                                    onClick = {
                                        parkingSlots =
                                            ParkingModality.entries.take(count).mapIndexed { i, mod ->
                                                ResidentModalitySlot(
                                                    modality = mod,
                                                    modelName = modelNames.getOrElse(i) { mod.displayName },
                                                    status = ModelChromeStatus.IDLE,
                                                )
                                            }
                                    },
                                    label = { Text("$count") },
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val mods = ParkingModality.entries.take(3)
                                parkingSlots =
                                    mods.mapIndexed { i, mod ->
                                        ResidentModalitySlot(
                                            modality = mod,
                                            modelName = modelNames.getOrElse(i) { mod.displayName },
                                            status =
                                                if (i == 0 || i == 1) {
                                                    ModelChromeStatus.SWAPPING
                                                } else {
                                                    ModelChromeStatus.IDLE
                                                },
                                            swapPartner =
                                                when (i) {
                                                    0 -> mods[1]
                                                    1 -> mods[0]
                                                    else -> null
                                                },
                                        )
                                    }
                                status = ModelChromeStatus.SWAPPING
                                fromModality = PrototypeModality.TEXT
                                toModality = PrototypeModality.IMAGE
                            },
                        ) {
                            Text("Simulate 3-slot swap corridor")
                        }
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Playback") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // play
                            OutlinedButton(onClick = { isPlaying = !isPlaying }) {
                                Icon(
                                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (isPlaying) "Pause" else "Play")
                            }
                            // reverse
                            OutlinedButton(
                                onClick = {
                                    direction = -direction
                                    if (!isPlaying) isPlaying = true
                                },
                            ) {
                                Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Reverse")
                            }
                            // reset
                            OutlinedButton(
                                onClick = {
                                    progress = 0f
                                    direction = 1
                                },
                            ) {
                                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Reset")
                            }
                        }
                        OutlinedButton(onClick = { seed += 1 }) {
                            Text("Reseed particles")
                        }
                        // scrubber progress 0-1
                        TuningSlider(
                            label = "Scrubber",
                            valueLabel = "${(progress * 100).roundToInt()}%",
                            value = progress,
                            valueRange = 0f..1f,
                            steps = 0,
                            onValueChange = {
                                progress = it
                                isPlaying = false
                            },
                        )
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Global knobs") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // cycleDurationSec
                        TuningSlider(
                            label = "Cycle duration",
                            valueLabel = "${"%.1f".format(cycleDurationSec)} s",
                            value = cycleDurationSec,
                            valueRange = 0.8f..8f,
                            steps = 71,
                            onValueChange = { cycleDurationSec = it },
                        )
                        // chaos
                        TuningSlider(
                            label = "Chaos",
                            valueLabel = "${"%.1f".format(chaos)}x",
                            value = chaos,
                            valueRange = 0.1f..3f,
                            steps = 28,
                            onValueChange = { chaos = it },
                        )
                        // gridSize / voxelResolution
                        TuningSlider(
                            label = "Grid size (HTML default 48)",
                            valueLabel = "${knobs.gridSize}x${knobs.gridSize}",
                            value = gridSize,
                            valueRange = 16f..64f,
                            steps = 11,
                            onValueChange = { gridSize = (it / 4f).roundToInt() * 4f },
                        )
                        // trails
                        RowSwitch("Trails / photon bloom", trails) { trails = it }
                        // showBoundingBox
                        RowSwitch("Show bounding box (debug)", showBoundingBox) { showBoundingBox = it }

                        Text("Disintegration mode", color = Color(0xFFC4CAD2), fontSize = 12.sp)
                        ChipRow {
                            DisintegrationMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = disintegrationMode == mode,
                                    onClick = { disintegrationMode = mode },
                                    label = { Text(mode.name, fontSize = 11.sp) },
                                )
                            }
                        }

                        Text("Swap layout", color = Color(0xFFC4CAD2), fontSize = 12.sp)
                        ChipRow {
                            SwapLayout.entries.forEach { layout ->
                                FilterChip(
                                    selected = swapLayout == layout,
                                    onClick = { swapLayout = layout },
                                    label = { Text(layout.name, fontSize = 11.sp) },
                                )
                            }
                        }

                        Text("Flight color", color = Color(0xFFC4CAD2), fontSize = 12.sp)
                        ChipRow {
                            FlightColorMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = flightColorMode == mode,
                                    onClick = { flightColorMode = mode },
                                    label = { Text(mode.name, fontSize = 11.sp) },
                                )
                            }
                        }
                        if (flightColorMode == FlightColorMode.STATIC) {
                            ChipRow {
                                listOf(
                                    Color(0xFF22D3EE) to "Cyan",
                                    Color.White to "White",
                                    Color(0xFFFF6B6B) to "Red",
                                    Color(0xFF10B981) to "Green",
                                ).forEach { (c, label) ->
                                    FilterChip(
                                        selected = flightStaticColor == c,
                                        onClick = { flightStaticColor = c },
                                        label = { Text(label, fontSize = 11.sp) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (status == ModelChromeStatus.GENERATING) {
                item {
                    PrototypeControlCard(title = "GENERATING - orbital spinner") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TuningSlider(
                                label = "Spinner radius %",
                                valueLabel = "${spinnerRadiusPct.roundToInt()}%",
                                value = spinnerRadiusPct,
                                valueRange = 80f..180f,
                                steps = 19,
                                onValueChange = { spinnerRadiusPct = it },
                            )
                            TuningSlider(
                                label = "Spinner tail deg",
                                valueLabel = "${spinnerTailDeg.roundToInt()}\u00B0",
                                value = spinnerTailDeg,
                                valueRange = 45f..340f,
                                steps = 58,
                                onValueChange = { spinnerTailDeg = it },
                            )
                            TuningSlider(
                                label = "Spinner stroke width",
                                valueLabel = "${spinnerStrokeWidth.roundToInt()}px",
                                value = spinnerStrokeWidth,
                                valueRange = 4f..36f,
                                steps = 15,
                                onValueChange = { spinnerStrokeWidth = it },
                            )
                            OutlinedButton(onClick = { spinnerDir = -spinnerDir }) {
                                Text("Direction: ${if (spinnerDir > 0) "+1" else "-1"}")
                            }
                        }
                    }
                }
            }

            if (status == ModelChromeStatus.WARMING_UP) {
                item {
                    PrototypeControlCard(title = "WARMING_UP - laser color") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChipRow {
                                LaserColorMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = laserColorMode == mode,
                                        onClick = { laserColorMode = mode },
                                        label = {
                                            Text(
                                                when (mode) {
                                                    LaserColorMode.MATCH_MODALITY -> "Match modality"
                                                    LaserColorMode.WHITE -> "White"
                                                    LaserColorMode.RED -> "Red"
                                                    LaserColorMode.CUSTOM -> "Custom"
                                                },
                                                fontSize = 11.sp,
                                            )
                                        },
                                    )
                                }
                            }
                            if (laserColorMode == LaserColorMode.CUSTOM) {
                                ChipRow {
                                    listOf(
                                        Color(0xFF22D3EE) to "Cyan",
                                        Color(0xFFFFEB3B) to "Yellow",
                                        Color(0xFFFF9800) to "Orange",
                                        Color(0xFFE040FB) to "Magenta",
                                    ).forEach { (c, label) ->
                                        FilterChip(
                                            selected = laserCustomColor == c,
                                            onClick = { laserCustomColor = c },
                                            label = { Text(label, fontSize = 11.sp) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (status == ModelChromeStatus.COMPILING_SHADERS) {
                item {
                    PrototypeControlCard(title = "COMPILING_SHADERS - preview scale") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChipRow {
                                PreviewScalePreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = previewScale == preset,
                                        onClick = { previewScale = preset },
                                        label = { Text(preset.label, fontSize = 11.sp) },
                                    )
                                }
                            }
                            RowSwitch("Force 20x20 low-res", forceLowRes20) { forceLowRes20 = it }
                        }
                    }
                }
            }

            item {
                PrototypeControlCard(title = "Modalities") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ModalityPicker("From / active", fromModality) { fromModality = it }
                        ModalityPicker("To / swap target", toModality) { toModality = it }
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
                    "Prototype only - local Compose state. Voxel morph supersedes prior chevron/bacon experiments. Temporary Tune entry; do not expand into Model Manager product.",
                    color = Color(0xFF737A84),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/** IBM Carbon / Material pathData fallbacks if drawable raster fails. */
private fun fallbackPathFor(modality: PrototypeModality): String =
    when (modality) {
        PrototypeModality.IMAGE ->
            "M21,19V5c0,-1.1,-0.9,-2,-2,-2H5c-1.1,0,-2,0.9,-2,2v14c0,1.1,0.9,2,2,2h14c1.1,0,2,-0.9,2,-2z M8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z"
        PrototypeModality.VISION ->
            "M12,4.5C7,4.5,2.73,7.61,1,12c1.73,4.39,6,7.5,11,7.5s9.27,-3.11,11,-7.5C21.27,7.61,17,4.5,12,4.5z M12,17c-2.76,0,-5,-2.24,-5,-5s2.24,-5,5,-5s5,2.24,5,5S14.76,17,12,17z M12,9c-1.66,0,-3,1.34,-3,3s1.34,3,3,3s3,-1.34,3,-3S13.66,9,12,9z"
        else ->
            // Simple filled square as last-resort glyph.
            "M4,4h16v16h-16z"
    }

@Composable
private fun ModelSelectorChromeDemo(
    status: ModelChromeStatus,
    fromModality: PrototypeModality,
    toModality: PrototypeModality,
    fromModel: String,
    toModel: String,
    knobs: VoxelMorphKnobs,
    progress: Float,
    nowMs: Long,
    sourcePixels: List<VoxelPixel>,
    targetPixels: List<VoxelPixel>,
    particles: List<MorphParticle>,
    onModelSelected: (String) -> Unit,
    parkingSlots: List<ResidentModalitySlot>,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = if (status == ModelChromeStatus.SWAPPING) toModel else fromModel
    val supportingName =
        if (status == ModelChromeStatus.SWAPPING) {
            "${fromModality.displayName} - ${toModality.displayName}"
        } else {
            fromModality.displayName
        }

    // Product layout: parking strip OUTSIDE the model-name dropdown (ENG-02.8).
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModelStatusParkingStrip(
            slots = parkingSlots,
            knobs = knobs.copy(showBoundingBox = false),
            // Future: legend / animated explainer on tap — hook only, no UI yet.
            onSlotClick = null,
        )
        Box {
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { expanded = true },
                color = Color(0xFF20242A),
                tonalElevation = 4.dp,
                shadowElevation = 6.dp,
                shape = RoundedCornerShape(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(start = 14.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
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
        // Keep a tiny single-slot morph stage for scrubbing the active pair when
        // the parking strip is idle-only (lab convenience; product Hub uses strip).
        if (parkingSlots.none { it.status != ModelChromeStatus.IDLE && it.status != ModelChromeStatus.SWAPPING } &&
            status != ModelChromeStatus.IDLE
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF020408)),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawVoxelMorphStage(
                        status = status,
                        knobs = knobs.copy(showBoundingBox = false, previewScale = PreviewScalePreset.DEFAULT),
                        progress = progress,
                        nowMs = nowMs,
                        sourcePixels = sourcePixels,
                        targetPixels = targetPixels,
                        particles = particles,
                        sourceTint = fromModality.tint,
                        targetTint = toModality.tint,
                        activeIsSource = true,
                    )
                }
            }
        }
    }
}
@Composable
private fun RowSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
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
private fun StatusControls(
    selected: ModelChromeStatus,
    onSelected: (ModelChromeStatus) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ModelChromeStatus.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { status ->
                    FilterChip(
                        selected = selected == status,
                        onClick = { onSelected(status) },
                        label = {
                            Text(status.displayName, fontSize = 11.sp, maxLines = 1)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Color(0xFF969DA7), fontSize = 11.sp)
        ChipRow {
            PrototypeModality.entries.forEach { modality ->
                FilterChip(
                    selected = selected == modality,
                    onClick = { onSelected(modality) },
                    label = { Text(modality.displayName, fontSize = 11.sp) },
                )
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
                Text(selected, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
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

@Composable
private fun PrototypeControlCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1F26)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            content()
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF121212)

private fun PrototypeModality.toParking(): ParkingModality =
    when (this) {
        PrototypeModality.TEXT -> ParkingModality.TEXT
        PrototypeModality.IMAGE -> ParkingModality.IMAGE
        PrototypeModality.STT -> ParkingModality.STT
        PrototypeModality.TTS -> ParkingModality.TTS
        PrototypeModality.VISION -> ParkingModality.VISION
    }

/**
 * Merge lab multi-slot parking with the active status/from/to pair so the
 * product chrome preview tracks Runtime state controls.
 */
private fun mergeLabParking(
    parkingSlots: List<ResidentModalitySlot>,
    status: ModelChromeStatus,
    from: PrototypeModality,
    to: PrototypeModality,
    fromModel: String,
    toModel: String,
    progress: Float,
): List<ResidentModalitySlot> {
    val fromP = from.toParking()
    val toP = to.toParking()
    val base =
        if (parkingSlots.isNotEmpty()) {
            parkingSlots.sortedBy { it.modality.ordinal }.take(ParkingModality.MAX_RESIDENT)
        } else {
            buildList {
                add(
                    ResidentModalitySlot(
                        modality = fromP,
                        modelName = fromModel,
                        status = status,
                        swapPartner = if (status == ModelChromeStatus.SWAPPING) toP else null,
                        progress = progress,
                    ),
                )
                if (status == ModelChromeStatus.SWAPPING && toP != fromP) {
                    add(
                        ResidentModalitySlot(
                            modality = toP,
                            modelName = toModel,
                            status = ModelChromeStatus.SWAPPING,
                            swapPartner = fromP,
                            progress = progress,
                        ),
                    )
                }
            }
        }
    return base
        .map { slot ->
            val isFrom = slot.modality == fromP
            val isTo = slot.modality == toP
            val active =
                when (status) {
                    ModelChromeStatus.SWAPPING -> isFrom || isTo
                    else -> isFrom || (base.size == 1 && isFrom)
                }
            slot.copy(
                progress = if (active) progress else slot.progress,
                status =
                    when {
                        status == ModelChromeStatus.SWAPPING && (isFrom || isTo) ->
                            ModelChromeStatus.SWAPPING
                        active -> status
                        else -> ModelChromeStatus.IDLE
                    },
                swapPartner =
                    when {
                        status == ModelChromeStatus.SWAPPING && isFrom -> toP
                        status == ModelChromeStatus.SWAPPING && isTo -> fromP
                        else -> null
                    },
                modelName =
                    when {
                        isFrom -> fromModel
                        isTo -> toModel
                        else -> slot.modelName
                    },
            )
        }.sortedBy { it.modality.ordinal }
}
@Composable
private fun StatusChromePrototypePreview() {
    StatusChromePrototypeScreen(onBack = {})
}
