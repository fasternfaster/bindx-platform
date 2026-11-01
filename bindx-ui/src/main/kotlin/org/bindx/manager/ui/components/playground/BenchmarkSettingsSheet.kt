package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
 * Standardized Benchmark Execution Settings.
 * Applies uniform parameters across all models in a comparative run to eliminate variable drift.
 */
data class BenchmarkSettings(
    val contextWindow: Int = 2048,
    val maxTokens: Int = 2048,
    val temperature: Float = 0.0f,
    val topP: Float = 1.0f,
    val topK: Int = 40,
    val thoughtTier: String = "MEDIUM",
    val runMode: BenchmarkRunMode = BenchmarkRunMode.COLD_LOAD,
    val enableThermalCooldown: Boolean = true,
    val cooldownTargetCelsius: Float = 36.0f,
    val enableAutomatedEval: Boolean = true,
)

enum class BenchmarkRunMode(val label: String, val description: String) {
    COLD_LOAD("Cold Load Only", "Fresh process/load with cold cache, measuring load time and first turn"),
    WARM_PRIMED("Warm Primed", "Quick handshake prompt primes weights/kernels before timed run"),
    MULTI_TURN("Multi-Turn Follow-up", "Runs Prompt 1 then Prompt 2 into warm context to evaluate follow-up degradation"),
}

/**
 * Standardized Benchmark Settings Sheet / Drawer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BenchmarkSettingsSheet(
    settings: BenchmarkSettings,
    onSettingsChange: (BenchmarkSettings) -> Unit,
    onDismiss: () -> Unit,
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF18181E),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Color.Gray) },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Benchmark Settings (Uniform Calibration)",
                        color = Color.White,
                        fontSize = 15.sp,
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
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = null,
                        tint = Color.Gray,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset", color = Color.Gray, fontSize = 12.sp)
                }
            }

            Text(
                text = "These parameters are enforced equally across all selected models during the benchmark run to prevent configuration bias.",
                color = Color(0xFFAAAAAA),
                fontSize = 11.5.sp,
            )

            // Run Mode Selection
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Evaluation Profile",
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                BenchmarkRunMode.values().forEach { mode ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (runMode == mode) Color(0xFF1E3A2B) else Color(0xFF222226),
                        border = BorderStroke(1.dp, if (runMode == mode) Color(0xFF00E676) else Color(0xFF333333)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runMode = mode },
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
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
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = mode.description,
                                    color = Color.Gray,
                                    fontSize = 10.5.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Sliders: Context Window & Max Tokens
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
            }

            // Reasoning Thinking Tier
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Thinking / Reasoning Tier",
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("NONE", "LOW", "MEDIUM", "HIGH").forEach { tier ->
                        val isSelected = thoughtTier == tier
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) Color(0xFF1E3A2B) else Color(0xFF222226),
                            border = BorderStroke(1.dp, if (isSelected) Color(0xFF00E676) else Color(0xFF333333)),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { thoughtTier = tier },
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 8.dp),
                            ) {
                                Text(
                                    text = tier,
                                    color = if (isSelected) Color(0xFF00E676) else Color.LightGray,
                                    fontSize = 11.sp,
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
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Pauses between models if SoC/battery temperature rises to ensure unthrottled runs",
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
                        fontSize = 12.5.sp,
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

            // Save and Apply Button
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
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            ) {
                Text("Apply Benchmark Calibration", color = Color.Black, fontWeight = FontWeight.Bold)
            }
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
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, color = Color.LightGray, fontSize = 12.sp)
            Text(text = valueText, color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
