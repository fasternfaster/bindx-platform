package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Full-Screen Benchmark Settings View with back navigation.
 */
@Composable
fun BenchmarkSettingsFullScreen(
    settings: BenchmarkSettings,
    onSettingsChange: (BenchmarkSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var contextWindow by remember(settings) { mutableIntStateOf(settings.contextWindow) }
    var maxTokens by remember(settings) { mutableIntStateOf(settings.maxTokens) }
    var temperature by remember(settings) { mutableFloatStateOf(settings.temperature) }
    var topP by remember(settings) { mutableFloatStateOf(settings.topP) }
    var topK by remember(settings) { mutableIntStateOf(settings.topK) }
    var thoughtTier by remember(settings) { mutableStateOf(settings.thoughtTier) }
    var runMode by remember(settings) { mutableStateOf(settings.runMode) }
    var enableThermalCooldown by remember(settings) { mutableStateOf(settings.enableThermalCooldown) }
    var enableAutomatedEval by remember(settings) { mutableStateOf(settings.enableAutomatedEval) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Top Bar with Back Button and Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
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
            }

            TextButton(
                onClick = {
                    val defaultSettings = BenchmarkSettings()
                    contextWindow = defaultSettings.contextWindow
                    maxTokens = defaultSettings.maxTokens
                    temperature = defaultSettings.temperature
                    topP = defaultSettings.topP
                    topK = defaultSettings.topK
                    thoughtTier = defaultSettings.thoughtTier
                    runMode = defaultSettings.runMode
                    enableThermalCooldown = defaultSettings.enableThermalCooldown
                    enableAutomatedEval = defaultSettings.enableAutomatedEval
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset Defaults", color = Color.Gray, fontSize = 12.sp)
            }
        }

        Text(
            text = "These calibration parameters are enforced equally across all selected models during the benchmark run to ensure zero variable drift.",
            color = Color(0xFFAAAAAA),
            fontSize = 12.sp,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Run Mode Selection (Cold Load vs Warm Primed)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Evaluation Profile",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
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
                            Column {
                                Text(
                                    text = mode.label,
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = mode.description,
                                    color = Color.Gray,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Sliders: Context Window & Max Tokens
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingSliderRow(
                    label = "Context Window (n_ctx)",
                    valueText = "$contextWindow tokens",
                    value = contextWindow.toFloat(),
                    valueRange = 512f..8192f,
                    step = 512,
                    onValueChange = { contextWindow = it.roundToInt() },
                )

                SettingSliderRow(
                    label = "Max Tokens (n_predict)",
                    valueText = "$maxTokens tokens",
                    value = maxTokens.toFloat(),
                    valueRange = 128f..2048f,
                    step = 64,
                    onValueChange = { maxTokens = it.roundToInt() },
                )

                SettingSliderRow(
                    label = "Temperature",
                    valueText = String.format("%.2f", temperature),
                    value = temperature,
                    valueRange = 0.0f..1.5f,
                    step = 0,
                    onValueChange = { temperature = (it * 100).roundToInt() / 100f },
                )

                SettingSliderRow(
                    label = "Top-P (Nucleus Sampling)",
                    valueText = String.format("%.2f", topP),
                    value = topP,
                    valueRange = 0.0f..1.0f,
                    step = 0,
                    onValueChange = { topP = (it * 100).roundToInt() / 100f },
                )

                SettingSliderRow(
                    label = "Top-K",
                    valueText = "$topK",
                    value = topK.toFloat(),
                    valueRange = 1f..100f,
                    step = 1,
                    onValueChange = { topK = it.roundToInt() },
                )
            }

            // Reasoning Thinking Tier
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Thinking / Reasoning Tier",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("NONE", "LOW", "MEDIUM", "HIGH").forEach { tier ->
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

            // Thermal Protection Checkbox
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { enableThermalCooldown = !enableThermalCooldown }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Adaptive SoC Cooldown Pauses",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Pauses between models if SoC/battery temperature rises to prevent throttling",
                        color = Color.Gray,
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = enableThermalCooldown,
                    onCheckedChange = { enableThermalCooldown = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF00E676),
                        checkedTrackColor = Color(0xFF1E3A2B),
                    ),
                )
            }

            // Automated Verification (Eval) Checkbox
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { enableAutomatedEval = !enableAutomatedEval }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automated Answer Verification (Eval)",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Checks generated outputs against expected answers and includes Eval column in the matrix",
                        color = Color.Gray,
                        fontSize = 11.sp,
                    )
                }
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

        // Apply and Save Button
        Button(
            onClick = {
                onSettingsChange(
                    BenchmarkSettings(
                        contextWindow = contextWindow,
                        maxTokens = maxTokens,
                        temperature = temperature,
                        topP = topP,
                        topK = topK,
                        thoughtTier = thoughtTier,
                        runMode = runMode,
                        enableThermalCooldown = enableThermalCooldown,
                        enableAutomatedEval = enableAutomatedEval,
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
