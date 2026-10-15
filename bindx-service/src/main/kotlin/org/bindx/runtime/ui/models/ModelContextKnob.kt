package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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

/** "How much conversation to remember" preset slider. */
@Composable
internal fun ModelContextKnob(
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
    contextSteps: List<Int>,
    linear: Boolean,
    recommendedContext: Int,
    recommendedFromSidecar: Boolean,
    budgetWarning: String?,
    lmkdNote: String?,
) {
    var editing by remember { mutableStateOf(false) }
    Column {
        TuningKnobLabel(
            title = "How much conversation to remember",
            valueText = "$contextSize tokens",
            help = "Larger = more history, more RAM",
            onValueClick = if (linear) {
                { editing = true }
            } else {
                null
            },
        )
        Text(
            "Recommended: $recommendedContext" +
                if (recommendedFromSidecar) {
                    " (from sidecar metadata)"
                } else {
                    " (default for modality)"
                },
            fontSize = 11.sp,
            color = Color(0xFF81C784),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (linear) {
            LinearContextSlider(
                contextSize = contextSize,
                onContextSizeChange = onContextSizeChange,
            )
        } else {
            PresetContextSlider(
                contextSteps = contextSteps,
                contextSize = contextSize,
                onContextSizeChange = onContextSizeChange,
            )
        }
        if (budgetWarning != null) {
            Text(
                budgetWarning,
                fontSize = 11.sp,
                color = Color(0xFFFFB74D),
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (lmkdNote != null) {
            Text(
                lmkdNote,
                fontSize = 11.sp,
                color = Color(0xFFFF8A80),
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
    if (editing) {
        ContextEntryDialog(
            initial = contextSize,
            onDismiss = { editing = false },
            onConfirm = {
                onContextSizeChange(it)
                editing = false
            },
        )
    }
}

@Composable
private fun LinearContextSlider(
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
) {
    val onStep = contextSize in TEXT_CONTEXT_SLIDER_MIN..TEXT_CONTEXT_SLIDER_MAX &&
        (contextSize - TEXT_CONTEXT_SLIDER_MIN) % TEXT_CONTEXT_SLIDER_STEP == 0
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onContextSizeChange(contextSliderDown(contextSize)) },
            enabled = contextSize > TEXT_CONTEXT_SLIDER_MIN,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = Color.LightGray)
        }
        Slider(
            value = contextSize.coerceIn(TEXT_CONTEXT_SLIDER_MIN, TEXT_CONTEXT_SLIDER_MAX).toFloat(),
            onValueChange = { raw ->
                val snapped = snapContextSlider(raw.roundToInt())
                if (snapped != contextSize) onContextSizeChange(snapped)
            },
            valueRange = TEXT_CONTEXT_SLIDER_MIN.toFloat()..TEXT_CONTEXT_SLIDER_MAX.toFloat(),
            steps = if (onStep) TEXT_CONTEXT_SLIDER_STOPS else 0,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00E676),
                activeTrackColor = Color(0xFF00E676),
            ),
        )
        IconButton(
            onClick = { onContextSizeChange(contextSliderUp(contextSize)) },
            enabled = contextSize < TEXT_CONTEXT_SLIDER_MAX,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase context", tint = Color.LightGray)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        listOf(512, 8192, 16384, 24576, 32768).forEach { tokens ->
            Text(
                formatContextLabel(tokens),
                fontSize = 10.sp,
                color = if (tokens == contextSize) Color(0xFF00E676) else Color.Gray,
            )
        }
    }
}

@Composable
private fun PresetContextSlider(
    contextSteps: List<Int>,
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
) {
    if (contextSteps.isEmpty()) return
    val safeContextIndex = contextSteps.indices.minByOrNull { kotlin.math.abs(contextSteps[it] - contextSize) } ?: 0
    if (contextSteps.size <= 1) {
        Text(
            "Fixed at ${contextSteps.first()} tokens for this model",
            fontSize = 11.sp,
            color = Color.Gray,
        )
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                onContextSizeChange(contextSteps[(safeContextIndex - 1).coerceIn(0, contextSteps.lastIndex)])
            },
            enabled = safeContextIndex > 0,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = Color.LightGray)
        }
        Slider(
            value = safeContextIndex.toFloat(),
            onValueChange = {
                val index = it.roundToInt().coerceIn(0, contextSteps.lastIndex)
                onContextSizeChange(contextSteps[index])
            },
            valueRange = 0f..contextSteps.lastIndex.toFloat(),
            steps = (contextSteps.size - 2).coerceAtLeast(0),
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00E676),
                activeTrackColor = Color(0xFF00E676),
            ),
        )
        IconButton(
            onClick = {
                onContextSizeChange(contextSteps[(safeContextIndex + 1).coerceIn(0, contextSteps.lastIndex)])
            },
            enabled = safeContextIndex < contextSteps.lastIndex,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase context", tint = Color.LightGray)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val labelCount = minOf(5, contextSteps.size)
        val indices = if (labelCount == 1) {
            listOf(0)
        } else {
            (0 until labelCount).map { i ->
                (i * contextSteps.lastIndex.toFloat() / (labelCount - 1)).roundToInt()
            }.distinct()
        }
        indices.forEach { idx ->
            Text(
                formatContextLabel(contextSteps[idx]),
                fontSize = 10.sp,
                color = if (idx == safeContextIndex) Color(0xFF00E676) else Color.Gray,
            )
        }
    }
}

@Composable
private fun ContextEntryDialog(
    initial: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(initial.toString()) }
    val parsed = parseTypedContext(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = {
            Text("Context length", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Any integer from 512 to 131072. The value is kept as entered and is not rounded to 512.",
                    fontSize = 12.sp,
                    color = Color(0xFFB0BEC5),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { raw -> text = raw.filter { it.isDigit() } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("Tokens") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF00E676),
                        focusedLabelColor = Color(0xFF00E676),
                        cursorColor = Color(0xFF00E676),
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
                Text("Set", color = Color(0xFF00E676))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.Gray)
            }
        },
    )
}
