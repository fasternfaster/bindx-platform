package org.bindx.runtime.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Reply-length slider, thought tokens budget, plus the advanced temperature / top-k / top-p group. */
@Composable
internal fun ModelSamplingKnobs(
    maxTokens: Float,
    onMaxTokensChange: (Float) -> Unit,
    maxTokensImportant: Boolean,
    onMaxTokensImportantChange: (Boolean) -> Unit,
    maxThoughtTokens: Float,
    onMaxThoughtTokensChange: (Float) -> Unit,
    maxThoughtTokensImportant: Boolean,
    onMaxThoughtTokensImportantChange: (Boolean) -> Unit,
    temperature: Float,
    onTemperatureChange: (Float) -> Unit,
    temperatureImportant: Boolean,
    onTemperatureImportantChange: (Boolean) -> Unit,
    topK: Float,
    onTopKChange: (Float) -> Unit,
    topP: Float,
    onTopPChange: (Float) -> Unit,
    advancedExpanded: Boolean,
    onAdvancedExpandedChange: (Boolean) -> Unit,
    defaultTemperature: Float = ModelTuningPrefs.DEFAULT_TEMPERATURE,
    defaultTopK: Int = ModelTuningPrefs.DEFAULT_TOP_K,
    /** True when the defaults come from the model file (GGUF general.sampling.*), not the hub. */
    defaultsFromModel: Boolean = false,
) {
    val defaultSuffix = if (defaultsFromModel) " (from model)" else ""
    Column {
        TuningKnobLabel(
            title = "Longest answer allowed",
            valueText = "${maxTokens.toInt()}",
            help = "Caps how long a single reply can be",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    val next = (maxTokens - 64f).coerceIn(ModelTuningPrefs.MAX_TOKENS_MIN.toFloat(), ModelTuningPrefs.MAX_TOKENS_MAX.toFloat())
                    onMaxTokensChange(kotlin.math.round(next))
                },
                enabled = maxTokens > ModelTuningPrefs.MAX_TOKENS_MIN.toFloat(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease max tokens", tint = Color.LightGray)
            }
            Slider(
                value = maxTokens,
                onValueChange = { onMaxTokensChange(kotlin.math.round(it)) },
                valueRange = ModelTuningPrefs.MAX_TOKENS_MIN.toFloat()..ModelTuningPrefs.MAX_TOKENS_MAX.toFloat(),
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFFAB47BC),
                    activeTrackColor = Color(0xFFAB47BC),
                ),
            )
            IconButton(
                onClick = {
                    val next = (maxTokens + 64f).coerceIn(ModelTuningPrefs.MAX_TOKENS_MIN.toFloat(), ModelTuningPrefs.MAX_TOKENS_MAX.toFloat())
                    onMaxTokensChange(kotlin.math.round(next))
                },
                enabled = maxTokens < ModelTuningPrefs.MAX_TOKENS_MAX.toFloat(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Increase max tokens", tint = Color.LightGray)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("256", fontSize = 10.sp, color = Color.Gray)
            Text("Default: ${ModelTuningPrefs.DEFAULT_MAX_TOKENS}", fontSize = 10.sp, color = Color(0xFF81C784))
            Text("32K", fontSize = 10.sp, color = Color.Gray)
        }
        ImportantLockRow(checked = maxTokensImportant, onCheckedChange = onMaxTokensImportantChange)
    }

    var editingThought by remember { mutableStateOf(false) }

    Column {
        val thoughtDisplay = when {
            maxThoughtTokens <= -1f -> "Unlimited (-1)"
            maxThoughtTokens == 0f -> "Off (0)"
            else -> "${maxThoughtTokens.toInt()}"
        }
        TuningKnobLabel(
            title = "Max Thought Tokens",
            valueText = thoughtDisplay,
            help = "Caps reasoning tokens; answer overflow guaranteed (512 tokens)",
            technicalAlias = "max_thought_tokens",
            onValueClick = { editingThought = true },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    val next = when {
                        maxThoughtTokens <= -1f -> -1f
                        maxThoughtTokens <= 0f -> -1f
                        else -> (maxThoughtTokens - 64f).coerceAtLeast(0f)
                    }
                    onMaxThoughtTokensChange(next)
                },
                enabled = maxThoughtTokens > -1f,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease thought tokens", tint = Color.LightGray)
            }
            val sliderPos = if (maxThoughtTokens <= -1f) -64f else maxThoughtTokens.coerceIn(0f, maxTokens)
            Slider(
                value = sliderPos,
                onValueChange = { raw ->
                    val next = if (raw < -32f) {
                        -1f
                    } else {
                        ((raw.coerceIn(0f, maxTokens) / 64f).roundToInt() * 64f).coerceIn(0f, maxTokens)
                    }
                    onMaxThoughtTokensChange(next)
                },
                valueRange = -64f..maxTokens,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF7E57C2),
                    activeTrackColor = Color(0xFF7E57C2),
                ),
            )
            IconButton(
                onClick = {
                    val next = when {
                        maxThoughtTokens <= -1f -> 0f
                        else -> (maxThoughtTokens + 64f).coerceAtMost(maxTokens)
                    }
                    onMaxThoughtTokensChange(next)
                },
                enabled = maxThoughtTokens < maxTokens,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Increase thought tokens", tint = Color.LightGray)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Off (0)",
                fontSize = 10.sp,
                color = if (maxThoughtTokens == 0f) Color(0xFF7E57C2) else Color.Gray,
                modifier = Modifier.clickable { onMaxThoughtTokensChange(0f) },
            )
            Text(
                "Unlimited (-1)",
                fontSize = 10.sp,
                color = if (maxThoughtTokens <= -1f) Color(0xFF7E57C2) else Color(0xFF81C784),
                modifier = Modifier.clickable { onMaxThoughtTokensChange(-1f) },
            )
            Text(
                "Max (${maxTokens.toInt()})",
                fontSize = 10.sp,
                color = if (maxThoughtTokens == maxTokens) Color(0xFF7E57C2) else Color.Gray,
                modifier = Modifier.clickable { onMaxThoughtTokensChange(maxTokens) },
            )
        }
        ImportantLockRow(checked = maxThoughtTokensImportant, onCheckedChange = onMaxThoughtTokensImportantChange)
    }

    if (editingThought) {
        ThoughtTokenEntryDialog(
            initial = maxThoughtTokens.toInt(),
            maxResponseTokens = maxTokens.toInt(),
            onDismiss = { editingThought = false },
            onConfirm = {
                onMaxThoughtTokensChange(it.toFloat())
                editingThought = false
            },
        )
    }

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onAdvancedExpandedChange(!advancedExpanded) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Advanced (optional)",
                color = Color(0xFF80D8FF),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
            Icon(
                if (advancedExpanded) {
                    Icons.Default.KeyboardArrowUp
                } else {
                    Icons.Default.KeyboardArrowDown
                },
                contentDescription = if (advancedExpanded) "Collapse advanced" else "Expand advanced",
                tint = Color(0xFF80D8FF),
                modifier = Modifier.size(20.dp),
            )
        }
        AnimatedVisibility(visible = advancedExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column {
                    TuningKnobLabel(
                        title = "Creativity",
                        valueText = String.format("%.2f", temperature),
                        help = "Lower = more focused/predictable; higher = more varied",
                        technicalAlias = "temperature",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                val next = (((temperature - 0.05f) * 100f).roundToInt() / 100f)
                                    .coerceIn(ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX)
                                onTemperatureChange(next)
                            },
                            enabled = temperature > ModelTuningPrefs.TEMP_MIN,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease temperature", tint = Color.LightGray)
                        }
                        Slider(
                            value = temperature,
                            onValueChange = { onTemperatureChange((it * 100f).roundToInt() / 100f) },
                            valueRange = ModelTuningPrefs.TEMP_MIN..ModelTuningPrefs.TEMP_MAX,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFFEF5350),
                                activeTrackColor = Color(0xFFEF5350),
                            ),
                        )
                        IconButton(
                            onClick = {
                                val next = (((temperature + 0.05f) * 100f).roundToInt() / 100f)
                                    .coerceIn(ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX)
                                onTemperatureChange(next)
                            },
                            enabled = temperature < ModelTuningPrefs.TEMP_MAX,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase temperature", tint = Color.LightGray)
                        }
                    }
                    Text("Default: $defaultTemperature$defaultSuffix", fontSize = 11.sp, color = Color.Gray)
                    ImportantLockRow(checked = temperatureImportant, onCheckedChange = onTemperatureImportantChange)
                }

                Column {
                    TuningKnobLabel(
                        title = "Word choice variety",
                        valueText = "${topK.toInt()}",
                        help = "How many word options the model considers",
                        technicalAlias = "top_k",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                onTopKChange((topK - 1f).coerceIn(ModelTuningPrefs.TOP_K_MIN.toFloat(), ModelTuningPrefs.TOP_K_MAX.toFloat()))
                            },
                            enabled = topK > ModelTuningPrefs.TOP_K_MIN.toFloat(),
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease top-k", tint = Color.LightGray)
                        }
                        Slider(
                            value = topK,
                            onValueChange = { onTopKChange(kotlin.math.round(it)) },
                            valueRange = ModelTuningPrefs.TOP_K_MIN.toFloat()..ModelTuningPrefs.TOP_K_MAX.toFloat(),
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFFFFA726),
                                activeTrackColor = Color(0xFFFFA726),
                            ),
                        )
                        IconButton(
                            onClick = {
                                onTopKChange((topK + 1f).coerceIn(ModelTuningPrefs.TOP_K_MIN.toFloat(), ModelTuningPrefs.TOP_K_MAX.toFloat()))
                            },
                            enabled = topK < ModelTuningPrefs.TOP_K_MAX.toFloat(),
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase top-k", tint = Color.LightGray)
                        }
                    }
                    Text("Default: $defaultTopK$defaultSuffix", fontSize = 11.sp, color = Color.Gray)
                }

                Column {
                    TuningKnobLabel(
                        title = "Answer focus",
                        valueText = String.format("%.2f", topP),
                        help = "How narrowly to pick words",
                        technicalAlias = "top_p",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                val next = (((topP - 0.05f) * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
                                onTopPChange(next)
                            },
                            enabled = topP > 0.001f,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease top-p", tint = Color.LightGray)
                        }
                        Slider(
                            value = topP,
                            onValueChange = { onTopPChange((it * 100f).roundToInt() / 100f) },
                            valueRange = 0f..1f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF26C6DA),
                                activeTrackColor = Color(0xFF26C6DA),
                            ),
                        )
                        IconButton(
                            onClick = {
                                val next = (((topP + 0.05f) * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
                                onTopPChange(next)
                            },
                            enabled = topP < 0.999f,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase top-p", tint = Color.LightGray)
                        }
                    }
                    Text("Default: ${ModelTuningPrefs.DEFAULT_TOP_P}", fontSize = 11.sp, color = Color.Gray)
                }
            }
        }
    }
}

@Composable
private fun ThoughtTokenEntryDialog(
    initial: Int,
    maxResponseTokens: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(if (initial == -1) "-1" else initial.toString()) }
    val parsed = text.toIntOrNull()?.let { v ->
        if (v == -1) {
            -1
        } else if (v in 0..maxResponseTokens) {
            v
        } else {
            null
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = {
            Text("Max Thought Tokens", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter -1 for Unlimited, 0 for Off, or a token limit up to $maxResponseTokens.",
                    fontSize = 12.sp,
                    color = Color(0xFFB0BEC5),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { raw ->
                        val filtered = raw.filterIndexed { index, c -> c.isDigit() || (index == 0 && c == '-') }
                        text = filtered
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("Thought Tokens") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF7E57C2),
                        focusedLabelColor = Color(0xFF7E57C2),
                        cursorColor = Color(0xFF7E57C2),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let(onConfirm) },
                enabled = parsed != null,
            ) {
                Text("Set", color = Color(0xFF7E57C2))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.Gray)
            }
        },
    )
}
