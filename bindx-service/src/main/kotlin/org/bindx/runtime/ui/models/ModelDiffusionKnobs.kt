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
import androidx.compose.material.icons.filled.Refresh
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

/**
 * Diffusion tuning controls for TEXT_TO_IMAGE models in BindX Manager (ENG-05.2.2).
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
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 1. Steps Slider (1..100, default 15)
        Column {
            TuningKnobLabel(
                title = "Inference Steps",
                valueText = "${steps.toInt()}",
                help = "Number of denoising iterations (higher = finer detail, longer generation time)",
                technicalAlias = "steps",
            )
            Slider(
                value = steps,
                onValueChange = onStepsChange,
                valueRange = ModelTuningPrefs.DIFFUSION_STEPS_MIN.toFloat()..ModelTuningPrefs.DIFFUSION_STEPS_MAX.toFloat(),
                steps = ModelTuningPrefs.DIFFUSION_STEPS_MAX - ModelTuningPrefs.DIFFUSION_STEPS_MIN - 1,
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF00E676),
                    activeTrackColor = Color(0xFF00E676),
                    inactiveTrackColor = Color(0xFF333333),
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${ModelTuningPrefs.DIFFUSION_STEPS_MIN}", fontSize = 10.sp, color = Color.Gray)
                Text("Default: ${ModelTuningPrefs.DEFAULT_DIFFUSION_STEPS}", fontSize = 10.sp, color = Color(0xFF81C784))
                Text("${ModelTuningPrefs.DIFFUSION_STEPS_MAX}", fontSize = 10.sp, color = Color.Gray)
            }
            ImportantLockRow(checked = stepsImportant, onCheckedChange = onStepsImportantChange)
        }

        // 2. CFG / Guidance Scale Slider (1.0..15.0, default 7.5)
        Column {
            TuningKnobLabel(
                title = "Guidance / CFG Scale",
                valueText = String.format("%.1f", cfgScale),
                help = "Classifier-Free Guidance: how strictly the image adheres to your prompt",
                technicalAlias = "cfg_scale",
            )
            Slider(
                value = cfgScale,
                onValueChange = onCfgScaleChange,
                valueRange = ModelTuningPrefs.DIFFUSION_CFG_MIN..ModelTuningPrefs.DIFFUSION_CFG_MAX,
                steps = 27, // 0.5 step increments across [1.0, 15.0]
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF80D8FF),
                    activeTrackColor = Color(0xFF80D8FF),
                    inactiveTrackColor = Color(0xFF333333),
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("1.0 (Creative)", fontSize = 10.sp, color = Color.Gray)
                Text("Default: ${ModelTuningPrefs.DEFAULT_DIFFUSION_CFG}", fontSize = 10.sp, color = Color(0xFF81C784))
                Text("15.0 (Strict)", fontSize = 10.sp, color = Color.Gray)
            }
            ImportantLockRow(checked = cfgImportant, onCheckedChange = onCfgImportantChange)
        }

        // 3. Seed Input & Randomizer
        Column {
            TuningKnobLabel(
                title = "Generation Seed",
                valueText = "$seed",
                help = "Fixed seed reproduces identical image noise; randomize for variations",
                technicalAlias = "seed",
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = seed.toString(),
                    onValueChange = { newVal ->
                        val parsed = newVal.filter { it.isDigit() }.take(18).toLongOrNull()
                        if (parsed != null) {
                            onSeedChange(parsed)
                        } else if (newVal.isBlank()) {
                            onSeedChange(0L)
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
                        val newSeed = Random.nextLong(1, 999_999_999L)
                        onSeedChange(newSeed)
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Randomize Seed",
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
            OutlinedTextField(
                value = negativePrompt,
                onValueChange = onNegativePromptChange,
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(10.dp),
                placeholder = {
                    Text(
                        ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT,
                        color = Color.DarkGray,
                        fontSize = 12.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF00E676),
                    unfocusedBorderColor = Color(0xFF444444),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1A1A1A),
                ),
            )
            ImportantLockRow(checked = negativeImportant, onCheckedChange = onNegativeImportantChange)
        }

        // 5. ENG-05.2.1 Inspect all steps (debug / Inspector)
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
