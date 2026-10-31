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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Reply-length slider, thinking tier, plus the advanced temperature / top-k / top-p group. */
@Composable
internal fun ModelSamplingKnobs(
    maxTokens: Float,
    onMaxTokensChange: (Float) -> Unit,
    maxTokensImportant: Boolean,
    onMaxTokensImportantChange: (Boolean) -> Unit,
    thinkingTier: ThinkingTier,
    onThinkingTierChange: (ThinkingTier) -> Unit,
    thinkingCustom: Int,
    onThinkingCustomChange: (Int) -> Unit,
    contextTokens: Int,
    thinkingImportant: Boolean,
    onThinkingImportantChange: (Boolean) -> Unit,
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
    /** Applied to the max-tokens control, so a deep link can scroll to it and highlight it. */
    maxTokensModifier: Modifier = Modifier,
) {
    val defaultSuffix = if (defaultsFromModel) " (from model)" else ""
    val maxEntry = rememberExactEntry()
    val temperatureEntry = rememberExactEntry()
    val topKEntry = rememberExactEntry()
    val topPEntry = rememberExactEntry()
    val rawThoughtBudget = ThinkingBudget.effective(thinkingTier, contextTokens, 0, thinkingCustom)
    val thoughtBudget = if (rawThoughtBudget > 0) rawThoughtBudget else 0
    val minMaxTokens = maxOf(ModelTuningPrefs.MAX_TOKENS_MIN, thoughtBudget)
    val effectiveMaxTokens = maxTokens.coerceIn(minMaxTokens.toFloat(), ModelTuningPrefs.MAX_TOKENS_MAX.toFloat())
    Column(modifier = maxTokensModifier) {
        TuningKnobLabel(
            title = "Longest answer allowed",
            valueText = "${effectiveMaxTokens.toInt()}",
            help = "Caps how long a single reply can be (clamped to at least the thinking budget)",
            onValueClick = {
                val raw = maxEntry.takeBadgeTap(effectiveMaxTokens.toInt().toString())
                if (raw != null) {
                    parseExactInt(raw, minMaxTokens, ModelTuningPrefs.MAX_TOKENS_MAX)
                        ?.let { onMaxTokensChange(it.toFloat()) }
                }
            },
        )
        KnobExactField(
            entry = maxEntry,
            current = effectiveMaxTokens.toInt().toString(),
            label = "Tokens",
            accent = Color(0xFFAB47BC),
            decimal = false,
            onCommit = { raw ->
                parseExactInt(raw, minMaxTokens, ModelTuningPrefs.MAX_TOKENS_MAX)
                    ?.let { onMaxTokensChange(it.toFloat()) }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    val next = (effectiveMaxTokens - 64f).coerceIn(minMaxTokens.toFloat(), ModelTuningPrefs.MAX_TOKENS_MAX.toFloat())
                    onMaxTokensChange(kotlin.math.round(next))
                },
                enabled = effectiveMaxTokens > minMaxTokens.toFloat(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease max tokens", tint = Color.LightGray)
            }
            Slider(
                value = effectiveMaxTokens,
                onValueChange = { onMaxTokensChange(kotlin.math.round(it.coerceAtLeast(minMaxTokens.toFloat()))) },
                valueRange = minMaxTokens.toFloat()..ModelTuningPrefs.MAX_TOKENS_MAX.toFloat(),
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFFAB47BC),
                    activeTrackColor = Color(0xFFAB47BC),
                ),
            )
            IconButton(
                onClick = {
                    val next = (effectiveMaxTokens + 64f).coerceIn(minMaxTokens.toFloat(), ModelTuningPrefs.MAX_TOKENS_MAX.toFloat())
                    onMaxTokensChange(kotlin.math.round(next))
                },
                enabled = effectiveMaxTokens < ModelTuningPrefs.MAX_TOKENS_MAX.toFloat(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Increase max tokens", tint = Color.LightGray)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${minMaxTokens}", fontSize = 10.sp, color = Color.Gray)
            Text("Default: ${ModelTuningPrefs.DEFAULT_MAX_TOKENS}", fontSize = 10.sp, color = Color(0xFF81C784))
            Text("32K", fontSize = 10.sp, color = Color.Gray)
        }
        ImportantLockRow(checked = maxTokensImportant, onCheckedChange = onMaxTokensImportantChange)
    }

    ThinkingTierRow(
        tier = thinkingTier,
        onTierChange = onThinkingTierChange,
        customTokens = thinkingCustom,
        onCustomTokensChange = onThinkingCustomChange,
        contextTokens = contextTokens,
        important = thinkingImportant,
        onImportantChange = onThinkingImportantChange,
    )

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
                        valueText = formatKnobDecimal(temperature, 2),
                        help = "Lower = more focused/predictable; higher = more varied",
                        technicalAlias = "temperature",
                        onValueClick = {
                            val raw = temperatureEntry.takeBadgeTap(formatKnobDecimal(temperature, 2))
                            if (raw != null) {
                                parseExactFloat(raw, ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX)
                                    ?.let(onTemperatureChange)
                            }
                        },
                    )
                    KnobExactField(
                        entry = temperatureEntry,
                        current = formatKnobDecimal(temperature, 2),
                        label = "Creativity",
                        accent = Color(0xFFEF5350),
                        decimal = true,
                        onCommit = { raw ->
                            parseExactFloat(raw, ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX)
                                ?.let(onTemperatureChange)
                        },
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
                        onValueClick = {
                            val raw = topKEntry.takeBadgeTap(topK.toInt().toString())
                            if (raw != null) {
                                parseExactInt(raw, ModelTuningPrefs.TOP_K_MIN, ModelTuningPrefs.TOP_K_MAX)
                                    ?.let { onTopKChange(it.toFloat()) }
                            }
                        },
                    )
                    KnobExactField(
                        entry = topKEntry,
                        current = topK.toInt().toString(),
                        label = "Options",
                        accent = Color(0xFFFFA726),
                        decimal = false,
                        onCommit = { raw ->
                            parseExactInt(raw, ModelTuningPrefs.TOP_K_MIN, ModelTuningPrefs.TOP_K_MAX)
                                ?.let { onTopKChange(it.toFloat()) }
                        },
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
                        valueText = formatKnobDecimal(topP, 2),
                        help = "How narrowly to pick words",
                        technicalAlias = "top_p",
                        onValueClick = {
                            val raw = topPEntry.takeBadgeTap(formatKnobDecimal(topP, 2))
                            if (raw != null) {
                                parseExactFloat(raw, 0f, 1f)?.let(onTopPChange)
                            }
                        },
                    )
                    KnobExactField(
                        entry = topPEntry,
                        current = formatKnobDecimal(topP, 2),
                        label = "Focus",
                        accent = Color(0xFF26C6DA),
                        decimal = true,
                        onCommit = { raw ->
                            parseExactFloat(raw, 0f, 1f)?.let(onTopPChange)
                        },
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
private fun ThinkingTierRow(
    tier: ThinkingTier,
    onTierChange: (ThinkingTier) -> Unit,
    customTokens: Int,
    onCustomTokensChange: (Int) -> Unit,
    contextTokens: Int,
    important: Boolean,
    onImportantChange: (Boolean) -> Unit,
) {
    val entry = rememberExactEntry()
    val customDraft = if (customTokens < 0) "-1" else customTokens.coerceAtLeast(0).toString()
    val valueText = when {
        tier == ThinkingTier.OFF -> "Off"
        tier == ThinkingTier.CUSTOM && customTokens < 0 -> "Unlimited"
        tier == ThinkingTier.CUSTOM -> "%,d".format(customTokens)
        else -> "%,d".format(ThinkingBudget.effective(tier, contextTokens, 0, customTokens))
    }
    fun applyCustom(raw: String?) {
        val parsed = raw?.let { ThinkingBudget.parseThinkingCustom(it, contextTokens) } ?: return
        onCustomTokensChange(parsed)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TuningKnobLabel(
            title = "Thinking",
            valueText = valueText,
            help = "A share of the context window, with a hard cap. Type -1 for unlimited. Unlimited uses the whole context and is not capped like High.",
            technicalAlias = "max_thought_tokens",
            onValueClick = {
                if (entry.closedFromField) {
                    entry.closedFromField = false
                } else if (tier != ThinkingTier.CUSTOM) {
                    val seed = if (customTokens != 0) {
                        customTokens
                    } else {
                        ThinkingBudget.effective(tier, contextTokens, 0)
                    }
                    if (customTokens != seed) onCustomTokensChange(seed)
                    onTierChange(ThinkingTier.CUSTOM)
                    entry.openWith(if (seed < 0) "-1" else seed.toString())
                } else if (!entry.open) {
                    entry.openWith(customDraft)
                } else {
                    applyCustom(entry.finish())
                }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                ThinkingTier.OFF to "Off",
                ThinkingTier.LOW to "Low",
                ThinkingTier.MEDIUM to "Med",
                ThinkingTier.HIGH to "High",
            ).forEach { (choice, label) ->
                FilterChip(
                    selected = tier == choice,
                    onClick = {
                        entry.closedFromField = false
                        applyCustom(entry.finish())
                        onTierChange(choice)
                    },
                    label = { Text(label, fontSize = 12.sp, maxLines = 1) },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF252525),
                        labelColor = Color.White,
                        selectedContainerColor = Color(0xFF2A2140),
                        selectedLabelColor = Color(0xFFB39DDB),
                    ),
                )
            }
        }
        KnobExactField(
            entry = entry,
            current = customDraft,
            label = "Thinking tokens",
            accent = Color(0xFF80D8FF),
            decimal = false,
            signed = true,
            onCommit = { applyCustom(it) },
        )
        if (tier == ThinkingTier.CUSTOM) {
            ThinkingCustomSlider(
                customTokens = customTokens,
                contextTokens = contextTokens,
                onCustomTokensChange = onCustomTokensChange,
            )
        }
        ImportantLockRow(checked = important, onCheckedChange = onImportantChange)
    }
}

@Composable
private fun ThinkingCustomSlider(
    customTokens: Int,
    contextTokens: Int,
    onCustomTokensChange: (Int) -> Unit,
) {
    val room = ThinkingBudget.thinkingCustomRoom(contextTokens)
    val sliderMax = ThinkingBudget.thinkingSliderMax(contextTokens)
    val lastIndex = ThinkingBudget.thinkingSliderLastIndex(contextTokens)
    val thumb = ThinkingBudget.thinkingSliderIndex(customTokens, contextTokens)
    val onStop = kotlin.math.abs(thumb - thumb.roundToInt()) < 0.001f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onCustomTokensChange(ThinkingBudget.thinkingSliderDown(customTokens, contextTokens)) },
            enabled = customTokens >= 0,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease thinking", tint = Color.LightGray)
        }
        Slider(
            value = thumb,
            onValueChange = { raw ->
                val snapped = ThinkingBudget.thinkingSliderFromDrag(raw, contextTokens)
                if (snapped != customTokens) onCustomTokensChange(snapped)
            },
            valueRange = 0f..lastIndex.toFloat(),
            steps = if (onStop) (lastIndex - 1).coerceAtLeast(0) else 0,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF80D8FF),
                activeTrackColor = Color(0xFF80D8FF),
            ),
        )
        IconButton(
            onClick = { onCustomTokensChange(ThinkingBudget.thinkingSliderUp(customTokens, contextTokens)) },
            enabled = customTokens < sliderMax,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase thinking", tint = Color.LightGray)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Unlimited", fontSize = 10.sp, color = Color.Gray)
        Text(
            if (sliderMax > 0) "%,d".format(sliderMax) else "0",
            fontSize = 10.sp,
            color = Color.Gray,
        )
    }
    Text(
        when {
            sliderMax <= 0 -> "Unlimited is the left end and uses the whole context."
            room > sliderMax ->
                "Unlimited is the left end and uses the whole context. Each step after 0 is 512, through ${"%,d".format(sliderMax)}. A typed number can go up to ${"%,d".format(room)}."
            else -> "Unlimited is the left end and uses the whole context. Each step after 0 is 512."
        },
        fontSize = 11.sp,
        color = Color.Gray,
        lineHeight = 14.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
}
