package org.bindx.manager.ui.components

/**
 * Interactive prototype for model-dropdown status chrome (IPC-01 / ENG-02 preview).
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.bindx.manager.R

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
                Text("Preview loading, warming, generation, unload, and swap", color = Color(0xFF9CA7B5), fontSize = 11.sp)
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

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Model status chrome", fontWeight = FontWeight.SemiBold)
                        Text("Interactive prototype", color = Color(0xFF9EA4AD), fontSize = 11.sp)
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
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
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
                        onModelSelected = { fromModel = it },
                    )
                    Text(
                        "The selector is always 80dp tall; model, icon, and transition slots never resize.",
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
                    "Prototype only - controls feed local Compose state and do not change Hub runtime residency.",
                    color = Color(0xFF737A84),
                    fontSize = 11.sp,
                )
            }
        }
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
    onModelSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = if (status == ModelChromeStatus.SWAPPING) toModel else fromModel
    val supportingName = when {
        status == ModelChromeStatus.SWAPPING -> "${fromModality.displayName} to ${toModality.displayName}"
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

    Box(
        modifier = Modifier.width(112.dp).height(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (status == ModelChromeStatus.SWAPPING) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                ModalityOrb(fromModality, modifier = Modifier.size(38.dp))
                Box(
                    modifier = Modifier.width(30.dp).height(38.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Swapping to",
                        tint = Color(0xFF8BBEFF),
                        modifier =
                            Modifier
                                .size(20.dp)
                                .graphicsLayer {
                                    alpha = pulse
                                    scaleX = 0.92f + (pulse * 0.08f)
                                    scaleY = scaleX
                                },
                    )
                }
                ModalityOrb(toModality, modifier = Modifier.size(38.dp))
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
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    if (dualResident) {
                        StatusModalitySlot(
                            modality = toModality,
                            status = ModelChromeStatus.IDLE,
                            rotation = rotation,
                            pulse = pulse,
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
) {
    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        when (status) {
            ModelChromeStatus.LOADING_WEIGHTS ->
                ActivityRing(
                    color = Color(0xFF70B7FF),
                    rotation = rotation,
                    sweep = 105f,
                )

            ModelChromeStatus.COMPILING_SHADERS -> CompilerSparkles(rotation = rotation, pulse = pulse)

            ModelChromeStatus.WARMING_UP -> WarmingWaves(pulse = pulse)

            ModelChromeStatus.GENERATING ->
                ActivityRing(
                    color = Color(0xFF35E58A),
                    rotation = rotation,
                    sweep = 245f,
                    glow = true,
                )

            ModelChromeStatus.UNLOADING -> UnloadingMark(pulse = pulse)

            ModelChromeStatus.IDLE, ModelChromeStatus.SWAPPING -> Unit
        }
        ModalityOrb(
            modality = modality,
            modifier =
                Modifier
                    .size(34.dp)
                    .graphicsLayer {
                        val animatedScale =
                            when (status) {
                                ModelChromeStatus.LOADING_WEIGHTS,
                                ModelChromeStatus.COMPILING_SHADERS,
                                ModelChromeStatus.WARMING_UP,
                                -> 0.96f + pulse * 0.04f

                                else -> 1f
                            }
                        scaleX = animatedScale
                        scaleY = animatedScale
                    },
        )
    }
}

@Composable
private fun ModalityOrb(
    modality: PrototypeModality,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .clip(CircleShape)
                .background(Color(0xFF15181C))
                .drawBehind {
                    drawCircle(modality.tint.copy(alpha = 0.14f))
                },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(modality.iconRes),
            contentDescription = modality.displayName,
            tint = modality.tint,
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
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun CompilerSparkles(
    rotation: Float,
    pulse: Float,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val points = listOf(0f to -17f, 16f to -5f, 13f to 12f, -15f to 10f)
        points.forEachIndexed { index, point ->
            val phase = (((rotation / 90f).roundToInt() + index) % points.size)
            drawCircle(
                color = Color(0xFFB69CFF).copy(alpha = if (phase == 0) 1f else 0.25f + pulse * 0.2f),
                radius = if (phase == 0) 2.2.dp.toPx() else 1.4.dp.toPx(),
                center = center + androidx.compose.ui.geometry.Offset(point.first.dp.toPx(), point.second.dp.toPx()),
            )
        }
    }
}

@Composable
private fun WarmingWaves(pulse: Float) {
    Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.45f + pulse * 0.45f }) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        repeat(3) { index ->
            val x = (13 + index * 7).dp.toPx()
            val path = Path().apply {
                moveTo(x, 37.dp.toPx())
                cubicTo(
                    x - 5.dp.toPx(),
                    31.dp.toPx(),
                    x + 5.dp.toPx(),
                    25.dp.toPx(),
                    x,
                    19.dp.toPx(),
                )
                cubicTo(
                    x - 5.dp.toPx(),
                    13.dp.toPx(),
                    x + 5.dp.toPx(),
                    8.dp.toPx(),
                    x,
                    3.dp.toPx(),
                )
            }
            drawPath(path, Color(0xFFFFA64D), style = stroke)
        }
    }
}

@Composable
private fun UnloadingMark(pulse: Float) {
    Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = pulse }) {
        val y = (31 + pulse * 4).dp.toPx()
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(
            color = Color(0xFFAAB2BE),
            start = androidx.compose.ui.geometry.Offset(20.dp.toPx(), 27.dp.toPx()),
            end = androidx.compose.ui.geometry.Offset(20.dp.toPx(), y),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0xFFAAB2BE),
            start = androidx.compose.ui.geometry.Offset(16.dp.toPx(), y - 4.dp.toPx()),
            end = androidx.compose.ui.geometry.Offset(20.dp.toPx(), y),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0xFFAAB2BE),
            start = androidx.compose.ui.geometry.Offset(24.dp.toPx(), y - 4.dp.toPx()),
            end = androidx.compose.ui.geometry.Offset(20.dp.toPx(), y),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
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
