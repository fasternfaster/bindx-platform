package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.bindx.manager.ui.components.BenchmarkAboutAssets
import org.bindx.manager.ui.components.MarkdownInfoButton
import org.bindx.runtime.common.ui.TtsOptionsContent
import org.bindx.runtime.common.ui.TtsRuleOptions

/**
 * Full-Screen Benchmark Settings View with back navigation.
 */
@Composable
fun BenchmarkSettingsFullScreen(
    settings: BenchmarkSettings,
    task: BenchmarkTask,
    onSettingsChange: (BenchmarkSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var maxTokens by remember(settings) { mutableIntStateOf(BenchmarkTokenRange.snap(settings.maxTokens)) }
    var temperature by remember(settings) { mutableFloatStateOf(settings.temperature.coerceIn(0f, BenchmarkTokenRange.TEMP_MAX)) }
    var thoughtTier by remember(settings) { mutableStateOf(settings.thoughtTier) }
    var topK by remember(settings) { mutableIntStateOf(settings.topK.coerceIn(BenchmarkSampling.TOP_K_MIN, BenchmarkSampling.TOP_K_MAX)) }
    var topP by remember(settings) { mutableFloatStateOf(settings.topP.coerceIn(0f, 1f)) }
    var sttMaxTokens by remember(settings) { mutableIntStateOf(BenchmarkTokenRange.snap(settings.sttMaxTokens)) }
    var ttsMaxTokens by remember(settings) { mutableIntStateOf(BenchmarkTokenRange.snap(settings.ttsMaxTokens)) }
    var runMode by remember(settings) { mutableStateOf(settings.runMode) }
    var enableThermalCooldown by remember(settings) { mutableStateOf(settings.enableThermalCooldown) }
    var enableAutomatedEval by remember(settings) { mutableStateOf(settings.enableAutomatedEval) }
    var ttsNorm by remember(settings) { mutableStateOf(settings.ttsNorm) }
    var imageStepsAuto by remember(settings) { mutableStateOf(settings.imageStepsAuto) }
    var imageSteps by remember(settings) { mutableIntStateOf(ImagePlaygroundDefaults.coerceSteps(settings.imageSteps)) }
    var imageCfg by remember(settings) { mutableFloatStateOf(ImagePlaygroundDefaults.coerceCfg(settings.imageCfg)) }
    var imageSeedText by remember(settings) { mutableStateOf(settings.imageSeed.toString()) }
    var imageNegative by remember(settings) { mutableStateOf(settings.imageNegative) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Top Bar with Back Button and Reset
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                    )
                }
                Text(
                    text = "Benchmark Calibration",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                MarkdownInfoButton(title = "Benchmark Calibration", asset = BenchmarkAboutAssets.CALIBRATION)
            }

            TextButton(
                onClick = {
                    val defaultSettings = BenchmarkSettings()
                    maxTokens = defaultSettings.maxTokens
                    temperature = defaultSettings.temperature
                    thoughtTier = defaultSettings.thoughtTier
                    topK = defaultSettings.topK
                    topP = defaultSettings.topP
                    sttMaxTokens = defaultSettings.sttMaxTokens
                    ttsMaxTokens = defaultSettings.ttsMaxTokens
                    runMode = defaultSettings.runMode
                    enableThermalCooldown = defaultSettings.enableThermalCooldown
                    enableAutomatedEval = defaultSettings.enableAutomatedEval
                    ttsNorm = defaultSettings.ttsNorm
                    imageStepsAuto = defaultSettings.imageStepsAuto
                    imageSteps = defaultSettings.imageSteps
                    imageCfg = defaultSettings.imageCfg
                    imageSeedText = defaultSettings.imageSeed.toString()
                    imageNegative = defaultSettings.imageNegative
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset Defaults", color = Color.Gray, fontSize = 12.sp)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScrollWithIndicator(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Run Mode Selection (Cold Load vs Warm Primed)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionHeading("Evaluation Profile", BenchmarkAboutAssets.PROFILE)
                listOf(BenchmarkRunMode.COLD_LOAD, BenchmarkRunMode.WARM_PRIMED).forEach { mode ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (runMode == mode) Color(0xFF1E3A2B) else Color(0xFF202024),
                        border = BorderStroke(1.dp, if (runMode == mode) Color(0xFF00E676) else Color(0xFF333333)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runMode = mode },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(
                                selected = runMode == mode,
                                onClick = { runMode = mode },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = Color(0xFF00E676),
                                    unselectedColor = Color.Gray,
                                ),
                            )
                            Text(
                                text = mode.label,
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // Text generation knobs. Speech has its own longest-answer slider below.
            if (task == BenchmarkTask.TEXT) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeading("Sampling", BenchmarkAboutAssets.SAMPLING)
                    SettingSliderRow(
                        label = "Longest answer allowed",
                        valueText = "$maxTokens tokens",
                        value = maxTokens.toFloat(),
                        valueRange = BenchmarkTokenRange.MIN.toFloat()..BenchmarkTokenRange.MAX.toFloat(),
                        step = BenchmarkTokenRange.STEP,
                        onValueChange = { maxTokens = BenchmarkTokenRange.snap(it.roundToInt()) },
                    )
                    SettingSliderRow(
                        label = "Temperature",
                        valueText = String.format("%.2f", temperature),
                        value = temperature,
                        valueRange = 0.0f..BenchmarkTokenRange.TEMP_MAX,
                        step = 0,
                        onValueChange = { temperature = (it * 100).roundToInt() / 100f },
                    )
                    VarietyAndFocus(topK, topP, onTopK = { topK = it }, onTopP = { topP = it })
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionHeading("Thinking / Reasoning Tier", BenchmarkAboutAssets.THINKING)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BenchmarkThought.TIERS.forEach { tier ->
                            val isSelected = thoughtTier == tier
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) Color(0xFF1E3A2B) else Color(0xFF202024),
                                border = BorderStroke(1.dp, if (isSelected) Color(0xFF00E676) else Color(0xFF333333)),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { thoughtTier = tier },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 10.dp),
                                ) {
                                    Text(
                                        text = tier,
                                        color = if (isSelected) Color(0xFF00E676) else Color.LightGray,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (task == BenchmarkTask.STT) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("Speech-in", BenchmarkAboutAssets.STT)
                    SettingSliderRow(
                        label = "Longest answer allowed",
                        valueText = "$sttMaxTokens tokens",
                        value = sttMaxTokens.toFloat(),
                        valueRange = BenchmarkTokenRange.MIN.toFloat()..BenchmarkTokenRange.MAX.toFloat(),
                        step = BenchmarkTokenRange.STEP,
                        onValueChange = { sttMaxTokens = BenchmarkTokenRange.snap(it.roundToInt()) },
                    )
                    VarietyAndFocus(topK, topP, onTopK = { topK = it }, onTopP = { topP = it })
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Thinking", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Off", color = Color(0xFF00E676), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (task == BenchmarkTask.TTS) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("Text normalization", BenchmarkAboutAssets.TTS)
                    SettingSliderRow(
                        label = "Longest answer allowed",
                        valueText = "$ttsMaxTokens tokens",
                        value = ttsMaxTokens.toFloat(),
                        valueRange = BenchmarkTokenRange.MIN.toFloat()..BenchmarkTokenRange.MAX.toFloat(),
                        step = BenchmarkTokenRange.STEP,
                        onValueChange = { ttsMaxTokens = BenchmarkTokenRange.snap(it.roundToInt()) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val auto = ttsNorm.mode == BenchmarkTtsNorm.AUTO
                        listOf(true to "Auto per model", false to "Shared rules").forEach { (isAuto, label) ->
                            val selected = auto == isAuto
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) Color(0xFF1E3A2B) else Color(0xFF202024),
                                border = BorderStroke(1.dp, if (selected) Color(0xFF00E676) else Color(0xFF333333)),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        ttsNorm = if (isAuto) {
                                            ttsNorm.copy(mode = BenchmarkTtsNorm.AUTO)
                                        } else if (ttsNorm.mode == BenchmarkTtsNorm.AUTO) {
                                            BenchmarkTtsNorm.fromShared(TtsRuleOptions.fromPreset("Casual"))
                                        } else {
                                            ttsNorm
                                        }
                                    },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color(0xFF00E676) else Color.LightGray,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    if (ttsNorm.mode != BenchmarkTtsNorm.AUTO) {
                        TtsOptionsContent(
                            options = ttsNorm.sharedOptions(),
                            onOptionsChanged = { ttsNorm = BenchmarkTtsNorm.fromShared(it) },
                            showVoice = false,
                            isPhononModel = false,
                        )
                    }
                }
            }

            if (task == BenchmarkTask.IMAGE) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeading("Image", BenchmarkAboutAssets.CALIBRATION)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(true to "Auto per model", false to "Shared steps").forEach { (isAuto, label) ->
                            val selected = imageStepsAuto == isAuto
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) Color(0xFF1E3A2B) else Color(0xFF202024),
                                border = BorderStroke(1.dp, if (selected) Color(0xFF00E676) else Color(0xFF333333)),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { imageStepsAuto = isAuto },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color(0xFF00E676) else Color.LightGray,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    if (!imageStepsAuto) {
                        SettingSliderRow(
                            label = "Steps",
                            valueText = "$imageSteps",
                            value = imageSteps.toFloat(),
                            valueRange = ImagePlaygroundDefaults.STEPS_MIN.toFloat()..ImagePlaygroundDefaults.STEPS_MAX.toFloat(),
                            step = 1,
                            onValueChange = { imageSteps = ImagePlaygroundDefaults.coerceSteps(it.roundToInt()) },
                        )
                        SettingSliderRow(
                            label = "CFG scale",
                            valueText = String.format("%.1f", imageCfg),
                            value = imageCfg,
                            valueRange = ImagePlaygroundDefaults.CFG_MIN..ImagePlaygroundDefaults.CFG_MAX,
                            step = 0,
                            onValueChange = { imageCfg = ImagePlaygroundDefaults.coerceCfg(it) },
                        )
                    }
                    OutlinedTextField(
                        value = imageSeedText,
                        onValueChange = { imageSeedText = it.filter { ch -> ch == '-' || ch.isDigit() }.take(18) },
                        label = { Text("Seed") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = imageNegative,
                        onValueChange = { imageNegative = it },
                        label = { Text("Negative prompt") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Thermal Protection Checkbox
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { enableThermalCooldown = !enableThermalCooldown }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SectionHeading("Adaptive SoC Cooldown Pauses", BenchmarkAboutAssets.COOLDOWN, Modifier.weight(1f))
                Switch(
                    checked = enableThermalCooldown,
                    onCheckedChange = { enableThermalCooldown = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF00E676),
                        checkedTrackColor = Color(0xFF1E3A2B),
                    ),
                )
            }

            // Automated Verification (Eval): Text only (expected answers).
            if (task == BenchmarkTask.TEXT) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { enableAutomatedEval = !enableAutomatedEval }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SectionHeading("Automated Answer Verification (Eval)", BenchmarkAboutAssets.EVAL, Modifier.weight(1f))
                    Switch(
                        checked = enableAutomatedEval,
                        onCheckedChange = { enableAutomatedEval = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF00E676),
                            checkedTrackColor = Color(0xFF1E3A2B),
                        ),
                    )
                }
            }
        }

        // Apply and Save Button
        Button(
            onClick = {
                onSettingsChange(
                    settings.copy(
                        maxTokens = maxTokens,
                        temperature = temperature,
                        thoughtTier = thoughtTier,
                        topK = topK,
                        topP = topP,
                        sttMaxTokens = sttMaxTokens,
                        sttThoughtTier = "NONE",
                        ttsMaxTokens = ttsMaxTokens,
                        runMode = runMode,
                        enableThermalCooldown = enableThermalCooldown,
                        enableAutomatedEval = enableAutomatedEval,
                        ttsNorm = ttsNorm,
                        imageStepsAuto = imageStepsAuto,
                        imageSteps = imageSteps,
                        imageCfg = imageCfg,
                        imageSeed = imageSeedText.trim().toLongOrNull() ?: 0L,
                        imageNegative = imageNegative.trim(),
                    ),
                )
                onBack()
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Benchmark Calibration", color = Color.Black, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SectionHeading(title: String, asset: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text = title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        MarkdownInfoButton(title = title, asset = asset)
    }
}

@Composable
private fun VarietyAndFocus(topK: Int, topP: Float, onTopK: (Int) -> Unit, onTopP: (Float) -> Unit) {
    SettingSliderRow(
        label = "Word choice variety",
        valueText = "$topK",
        value = topK.toFloat(),
        valueRange = BenchmarkSampling.TOP_K_MIN.toFloat()..BenchmarkSampling.TOP_K_MAX.toFloat(),
        step = 1,
        onValueChange = { onTopK(it.roundToInt().coerceIn(BenchmarkSampling.TOP_K_MIN, BenchmarkSampling.TOP_K_MAX)) },
    )
    SettingSliderRow(
        label = "Answer focus",
        valueText = String.format("%.2f", topP),
        value = topP,
        valueRange = 0f..1f,
        step = 0,
        onValueChange = { onTopP(((it * 100).roundToInt() / 100f).coerceIn(0f, 1f)) },
    )
}

@Composable
private fun SettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Int,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, color = Color.LightGray, fontSize = 12.5.sp)
            Text(text = valueText, color = Color(0xFF00E676), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = if (step > 0) ((valueRange.endInclusive - valueRange.start) / step).toInt() - 1 else 0,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00E676),
                activeTrackColor = Color(0xFF00E676),
                inactiveTrackColor = Color(0xFF333333),
            ),
        )
    }
}
