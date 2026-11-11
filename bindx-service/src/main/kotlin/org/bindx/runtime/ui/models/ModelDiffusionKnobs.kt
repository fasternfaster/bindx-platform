package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random
import org.bindx.runtime.common.ui.rememberMultiLineEntry

/**
 * Diffusion tuning controls for TEXT_TO_IMAGE models in BindX Manager (IMG-01.2.2).
 * Exposes Steps (1-100), CFG Scale (1.0-15.0), Seed, and Negative Prompt.
 */
@Composable
internal fun ModelDiffusionKnobs(
    steps: Float,
    onStepsChange: (Float) -> Unit,
    stepsImportant: Boolean,
    onStepsImportantChange: (Boolean) -> Unit,
    cfgScale: Float,
    onCfgScaleChange: (Float) -> Unit,
    cfgImportant: Boolean,
    onCfgImportantChange: (Boolean) -> Unit,
    seed: Long,
    onSeedChange: (Long) -> Unit,
    seedImportant: Boolean,
    onSeedImportantChange: (Boolean) -> Unit,
    negativePrompt: String,
    onNegativePromptChange: (String) -> Unit,
    negativeImportant: Boolean,
    onNegativeImportantChange: (Boolean) -> Unit,
    inspectAllSteps: Boolean = false,
    onInspectAllStepsChange: (Boolean) -> Unit = {},
    defaultSteps: Int = ModelTuningPrefs.DEFAULT_DIFFUSION_STEPS,
    defaultCfg: Float = ModelTuningPrefs.DEFAULT_DIFFUSION_CFG,
) {
    val stepsEntry = rememberExactEntry()
    val cfgEntry = rememberExactEntry()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 1. Steps Slider (1..100, default 15)
        Column {
            TuningKnobLabel(
                title = "Inference Steps",
                valueText = "${steps.toInt()}",
                help = "Number of denoising iterations (higher = finer detail, longer generation time)",
                technicalAlias = "steps",
                onValueClick = {
                    val raw = stepsEntry.takeBadgeTap(steps.toInt().toString())
                    if (raw != null) {
                        parseExactInt(raw, ModelTuningPrefs.DIFFUSION_STEPS_MIN, ModelTuningPrefs.DIFFUSION_STEPS_MAX)
                            ?.let { onStepsChange(it.toFloat()) }
                    }
                },
            )
            KnobExactField(
                entry = stepsEntry,
                current = steps.toInt().toString(),
                label = "Steps",
                accent = Color(0xFF00E676),
                decimal = false,
                onCommit = { raw ->
                    parseExactInt(raw, ModelTuningPrefs.DIFFUSION_STEPS_MIN, ModelTuningPrefs.DIFFUSION_STEPS_MAX)
                        ?.let { onStepsChange(it.toFloat()) }
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        onStepsChange((steps - 1f).coerceIn(ModelTuningPrefs.DIFFUSION_STEPS_MIN.toFloat(), ModelTuningPrefs.DIFFUSION_STEPS_MAX.toFloat()))
                    },
                    enabled = steps > ModelTuningPrefs.DIFFUSION_STEPS_MIN.toFloat(),
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease steps", tint = Color.LightGray)
                }
                Slider(
                    value = steps,
                    onValueChange = { onStepsChange(kotlin.math.round(it)) },
                    valueRange = ModelTuningPrefs.DIFFUSION_STEPS_MIN.toFloat()..ModelTuningPrefs.DIFFUSION_STEPS_MAX.toFloat(),
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF00E676),
                        activeTrackColor = Color(0xFF00E676),
                        inactiveTrackColor = Color(0xFF333333),
                    ),
                )
                IconButton(
                    onClick = {
                        onStepsChange((steps + 1f).coerceIn(ModelTuningPrefs.DIFFUSION_STEPS_MIN.toFloat(), ModelTuningPrefs.DIFFUSION_STEPS_MAX.toFloat()))
                    },
                    enabled = steps < ModelTuningPrefs.DIFFUSION_STEPS_MAX.toFloat(),
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Increase steps", tint = Color.LightGray)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${ModelTuningPrefs.DIFFUSION_STEPS_MIN}", fontSize = 10.sp, color = Color.Gray)
                Text("Default: $defaultSteps", fontSize = 10.sp, color = Color(0xFF81C784))
                Text("${ModelTuningPrefs.DIFFUSION_STEPS_MAX}", fontSize = 10.sp, color = Color.Gray)
            }
            ImportantLockRow(checked = stepsImportant, onCheckedChange = onStepsImportantChange)
        }

        // 2. CFG / Guidance Scale Slider (1.0..15.0, default 7.5)
        Column {
            TuningKnobLabel(
                title = "Guidance / CFG Scale",
                valueText = formatKnobDecimal(cfgScale, 1),
                help = "Classifier-Free Guidance: how strictly the image adheres to your prompt",
                technicalAlias = "cfg_scale",
                onValueClick = {
                    val raw = cfgEntry.takeBadgeTap(formatKnobDecimal(cfgScale, 1))
                    if (raw != null) {
                        parseExactFloat(raw, ModelTuningPrefs.DIFFUSION_CFG_MIN, ModelTuningPrefs.DIFFUSION_CFG_MAX)
                            ?.let(onCfgScaleChange)
                    }
                },
            )
            KnobExactField(
                entry = cfgEntry,
                current = formatKnobDecimal(cfgScale, 1),
                label = "CFG",
                accent = Color(0xFF80D8FF),
                decimal = true,
                onCommit = { raw ->
                    parseExactFloat(raw, ModelTuningPrefs.DIFFUSION_CFG_MIN, ModelTuningPrefs.DIFFUSION_CFG_MAX)
                        ?.let(onCfgScaleChange)
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val next = (kotlin.math.round((cfgScale - 0.1f) * 10f) / 10f)
                            .coerceIn(ModelTuningPrefs.DIFFUSION_CFG_MIN, ModelTuningPrefs.DIFFUSION_CFG_MAX)
                        onCfgScaleChange(next)
                    },
                    enabled = cfgScale > ModelTuningPrefs.DIFFUSION_CFG_MIN,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease CFG", tint = Color.LightGray)
                }
                Slider(
                    value = cfgScale,
                    onValueChange = { onCfgScaleChange(kotlin.math.round(it * 10f) / 10f) },
                    valueRange = ModelTuningPrefs.DIFFUSION_CFG_MIN..ModelTuningPrefs.DIFFUSION_CFG_MAX,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF80D8FF),
                        activeTrackColor = Color(0xFF80D8FF),
                        inactiveTrackColor = Color(0xFF333333),
                    ),
                )
                IconButton(
                    onClick = {
                        val next = (kotlin.math.round((cfgScale + 0.1f) * 10f) / 10f)
                            .coerceIn(ModelTuningPrefs.DIFFUSION_CFG_MIN, ModelTuningPrefs.DIFFUSION_CFG_MAX)
                        onCfgScaleChange(next)
                    },
                    enabled = cfgScale < ModelTuningPrefs.DIFFUSION_CFG_MAX,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Increase CFG", tint = Color.LightGray)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("1.0 (Creative)", fontSize = 10.sp, color = Color.Gray)
                Text("Default: $defaultCfg", fontSize = 10.sp, color = Color(0xFF81C784))
                Text("15.0 (Strict)", fontSize = 10.sp, color = Color.Gray)
            }
            ImportantLockRow(checked = cfgImportant, onCheckedChange = onCfgImportantChange)
        }

        // 3. Seed Input & Randomizer
        Column {
            TuningKnobLabel(
                title = "Generation Seed",
                valueText = if (seed <= 0L) "Random (-1)" else "$seed",
                help = "Fixed seed reproduces identical image noise; set to -1 or randomize for variations",
                technicalAlias = "seed",
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = if (seed <= 0L) "-1" else seed.toString(),
                    onValueChange = { newVal ->
                        val trimmed = newVal.trim()
                        if (trimmed == "-1" || trimmed == "-") {
                            onSeedChange(-1L)
                        } else {
                            val parsed = trimmed.filter { it.isDigit() }.take(18).toLongOrNull()
                            if (parsed != null) {
                                onSeedChange(parsed)
                            } else if (trimmed.isEmpty()) {
                                onSeedChange(-1L)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF00E676),
                        unfocusedBorderColor = Color(0xFF444444),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedContainerColor = Color(0xFF1E1E1E),
                        unfocusedContainerColor = Color(0xFF1A1A1A),
                    ),
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        onSeedChange(-1L)
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Randomize Seed (-1)",
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        // 4. Negative Prompt
        Column {
            TuningKnobLabel(
                title = "Negative Prompt",
                valueText = if (negativePrompt.isBlank()) "None" else "${negativePrompt.length} chars",
                help = "Visual elements and artifacts explicitly excluded from the synthesized image",
                technicalAlias = "negative_prompt",
            )
            Spacer(modifier = Modifier.height(6.dp))
            val entry = rememberMultiLineEntry(
                maxLines = 4,
                shape = RoundedCornerShape(10.dp),
                focusedBorderColor = Color(0xFF00E676),
                unfocusedBorderColor = Color(0xFF444444),
            )
            OutlinedTextField(
                value = negativePrompt,
                onValueChange = onNegativePromptChange,
                modifier = Modifier.fillMaxWidth().then(entry.modifier),
                interactionSource = entry.interactionSource,
                minLines = 2,
                maxLines = entry.fieldMaxLines,
                shape = RoundedCornerShape(10.dp),
                placeholder = {
                    Text(
                        ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT,
                        color = Color.DarkGray,
                        fontSize = 12.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1A1A1A),
                ),
            )
            ImportantLockRow(checked = negativeImportant, onCheckedChange = onNegativeImportantChange)
        }

        // 5. IMG-01.2.1 Inspect all steps (debug / Inspector)
        Column {
            TuningKnobLabel(
                title = "Inspect all steps",
                valueText = if (inspectAllSteps) "ON" else "OFF",
                help = "When on, decode and stream a preview for every denoising step (Inspector/debug). Default off — sparse ~20% milestones only for performance.",
                technicalAlias = "inspect_all_steps",
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Checkbox(
                    checked = inspectAllSteps,
                    onCheckedChange = onInspectAllStepsChange,
                    colors = androidx.compose.material3.CheckboxDefaults.colors(
                        checkedColor = Color(0xFFFFAB40),
                        uncheckedColor = Color(0xFF666666),
                        checkmarkColor = Color.Black,
                    ),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "Emit preview every step (Inspector). Default off for perf.",
                    fontSize = 12.sp,
                    color = Color.LightGray,
                )
            }
        }
    }
}
