package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dark gray fill used by model cards in Spoke and BindX Service. */
val ModelCardFill = Color(0xFF242424)

/** Idle outline. A selected card uses its modality color instead. */
val ModelCardIdleStroke = Color(0xFF333333)

/**
 * Outline for a modality. These match the parking-icon colors.
 * A slot list passes one color for every row. A mixed catalog uses this per model.
 * A model with more than one modality (LFM3-Omni, LFM3-Audio, Gemma 4) is white, like its badge.
 */
fun modalityOutlineColor(primary: String, modalitiesCsv: String = ""): Color {
    if (ModalityTags.isMultimodal(primary, modalitiesCsv)) return MultimodalWhite
    return when (primary.trim().uppercase().replace('-', '_').replace(' ', '_')) {
        "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" -> Color(0xFFFFB74D)
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT" -> Color(0xFFB39DDB)
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> Color(0xFF64B5F6)
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> Color(0xFF4DD0A7)
        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE" -> Color(0xFFF06292)
        "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> Color(0xFFFF8A65)
        else -> Color(0xFF333333)
    }
}

private fun adaptOutlineColorForLight(color: Color, isLight: Boolean): Color {
    if (!isLight) return color
    return when (color) {
        MultimodalWhite -> Color(0xFF1E293B)
        Color(0xFFFFB74D) -> Color(0xFFD97706)
        Color(0xFFB39DDB) -> Color(0xFF7C3AED)
        Color(0xFF64B5F6) -> Color(0xFF2563EB)
        Color(0xFF4DD0A7) -> Color(0xFF059669)
        Color(0xFFF06292) -> Color(0xFFDB2777)
        Color(0xFFFF8A65) -> Color(0xFFEA580C)
        Color(0xFFFF5252) -> Color(0xFFDC2626)
        else -> {
            val lum = color.luminance()
            when {
                lum > 0.75f -> Color(0xFF1E293B)
                lum > 0.45f -> Color(color.red * 0.65f, color.green * 0.65f, color.blue * 0.65f, 1f)
                else -> color
            }
        }
    }
}

/**
 * One model row for Spoke Chat and BindX Service.
 * Fill stays [ModelCardFill] unless the caller passes a state fill (disabled, needs setup).
 * Selection is the outline: full [outlineColor] when selected, [ModelCardIdleStroke] otherwise.
 * A caller that passes [strokeColor] keeps that stroke (disabled and unclassified rows).
 * [modality] is drawn after the format badge. [line2Note] sits on the second line before the tier.
 */
@Composable
fun BindXModelCard(
    name: String,
    detail: String,
    formatLabel: String,
    formatIcon: Painter?,
    outlineColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    containerColor: Color = ModelCardFill,
    nameColor: Color = Color.White,
    detailColor: Color = Color(0xFFAAAAAA),
    detailFontWeight: FontWeight = FontWeight.Normal,
    tier: String = "",
    strokeColor: Color? = null,
    /** Outline width; a picker can thicken it to mark membership. */
    strokeWidth: Dp = 1.dp,
    leading: @Composable (() -> Unit)? = null,
    modality: @Composable (() -> Unit)? = null,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Note: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedContainerColor = if (containerColor == ModelCardFill && isLight) Color(0xFFFFFFFF) else containerColor
    val resolvedNameColor = if (nameColor == Color.White && isLight) Color(0xFF141820) else nameColor
    val resolvedOutline = adaptOutlineColorForLight(outlineColor, isLight)
    val resolvedDetailColor = when {
        detailColor == Color(0xFFAAAAAA) && isLight -> Color(0xFF424E5C)
        detailColor == outlineColor && isLight -> resolvedOutline
        else -> detailColor
    }
    val idleStroke = if (isLight) Color(0xFFCBD5E1) else ModelCardIdleStroke
    val chipBg = if (isLight) Color(0xFFE8EEF5) else Color(0xFF2C323D)
    val chipBorder = if (isLight) Color(0xFF94A3B8) else Color(0xFF3F4756)
    val chipText = if (isLight) Color(0xFF1E293B) else Color(0xFFB0BEC5)
    val tierBg = if (isLight) Color(0xFFE8EEF5) else Color(0xFF252A34)
    val tierBorder = if (isLight) Color(0xFF94A3B8) else Color(0xFF3D4452)
    val tierText = if (isLight) Color(0xFF1E293B) else Color(0xFF90A4AE)
    val stroke = strokeColor ?: if (selected) resolvedOutline else idleStroke
    val effectiveStrokeWidth = if (isLight && selected && strokeWidth == 1.dp) 1.5.dp else strokeWidth
    var showFormatInfo by remember { mutableStateOf(false) }
    var showTierInfo by remember { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = resolvedContainerColor),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(effectiveStrokeWidth, stroke),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leading != null) {
                        leading()
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = resolvedNameColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (modality != null) modality()
                    if (line1Extra != null) line1Extra()
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (formatLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = chipBg,
                            border = BorderStroke(1.dp, chipBorder),
                            modifier = Modifier.clickable { showFormatInfo = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                if (formatIcon != null) {
                                    Icon(
                                        painter = formatIcon,
                                        contentDescription = null,
                                        tint = chipText,
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = formatLabel,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = chipText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (detail.isNotBlank()) {
                        Text(
                            text = detail,
                            fontSize = 11.sp,
                            fontWeight = detailFontWeight,
                            color = resolvedDetailColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (line2Note != null) line2Note()
                    if (tier.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = tierBg,
                            border = BorderStroke(1.dp, tierBorder),
                            modifier = Modifier
                                .height(30.dp)
                                .clickable { showTierInfo = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                ModelTierBars(
                                    tier = tier,
                                    modifier = Modifier.padding(end = 5.dp),
                                )
                                Text(
                                    text = tier.uppercase(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tierText,
                                )
                            }
                        }
                    }
                    if (line2Extra != null) line2Extra()
                }
            }
            if (below != null) below()
        }
    }
    if (showFormatInfo) {
        val (fTitle, fDesc) = formatExplainer(formatLabel)
        InfoTooltipDialog(
            title = fTitle,
            infoText = fDesc,
            onDismiss = { showFormatInfo = false },
        )
    }
    if (showTierInfo) {
        val (tTitle, tDesc) = tierExplainer(tier)
        InfoTooltipDialog(
            title = tTitle,
            infoText = tDesc,
            onDismiss = { showTierInfo = false },
        )
    }
}

fun formatExplainer(format: String): Pair<String, String> = when (format.trim().uppercase()) {
    "GGUF" -> "GGUF Model Format" to "GGUF is a binary model format optimized for fast CPU and GPU execution via llama.cpp. It supports advanced quantization to fit large language models into mobile memory."

    "LITERT", "TFLITE" -> "LiteRT Runtime" to "LiteRT (formerly TensorFlow Lite) is Google's runtime for on-device machine learning, leveraging mobile hardware accelerators (NPU, GPU, and CPU)."

    "ONNX" -> "ONNX Runtime" to "ONNX is an open format built to accelerate machine learning across diverse mobile chipsets, NPUs, and GPUs."

    "SAFETENSORS" -> "SafeTensors Format" to "SafeTensors is a secure, zero-copy storage format for neural network tensors, preventing arbitrary code execution during loading."

    "PLATFORM" -> "Platform System Engine" to "Platform engines utilize Android's built-in system speech services, running on-device without loading separate neural network weights."

    "API", "WEB API" -> "Web API Endpoint" to "This model is hosted remotely and accessed over a secure Web API protocol via the zero-internet daemon gateway."

    else -> if (format.contains("API", ignoreCase = true) || format.contains("OpenAI", ignoreCase = true) || format.contains("Anthropic", ignoreCase = true) || format.contains("Gemini", ignoreCase = true)) {
        "$format Protocol" to "This model is hosted remotely and accessed over $format via the zero-internet daemon gateway."
    } else {
        "$format Format" to "$format is an on-device model serialization format executed by the local inference engine."
    }
}

fun tierExplainer(tier: String): Pair<String, String> = when (tier.trim().lowercase()) {
    "nano", "tiny", "micro", "t1", "tier 1" -> "Tier 1: Nano" to "Ultra-lightweight models designed for low memory footprint and rapid response times. Runs smoothly on almost any mobile device with minimal RAM."
    "small", "t2", "tier 2" -> "Tier 2: Small" to "Compact models (~1B-3B parameters) balancing reasoning capability with moderate memory usage. Recommended for standard smartphones."
    "medium", "t3", "tier 3" -> "Tier 3: Medium" to "Mid-sized models (~4B-8B parameters) offering high-quality reasoning and multi-turn fluency. Requires a device with 8 GB+ RAM and available GPU/NPU acceleration."
    "large", "xlarge", "flagship", "t4", "tier 4" -> "Tier 4: Flagship" to "Large high-capacity models requiring substantial memory and compute. Designed for flagship devices with ample RAM headroom."
    else -> "Hardware Tier: ${tier.uppercase()}" to "The hardware tier indicates the device compute performance and memory headroom required to run this model comfortably without memory pressure."
}

fun modelTierLevel(tier: String): Int = when (tier.trim().lowercase()) {
    "nano", "tiny", "micro" -> 1
    "small" -> 2
    "medium" -> 3
    "large", "xlarge", "flagship" -> 4
    else -> 2
}

@Composable
fun ModelTierBars(
    tier: String,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color(0xFF546E7A),
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedActive = if (isLight && activeColor == Color.White) Color(0xFF1E293B) else activeColor
    val resolvedInactive = if (isLight && inactiveColor == Color(0xFF546E7A)) Color(0xFF94A3B8) else inactiveColor
    val level = modelTierLevel(tier)
    Canvas(modifier = modifier.size(width = 8.dp, height = 9.dp)) {
        val barCount = 4
        val barHeight = 1.4.dp.toPx()
        val spacing = 1.0.dp.toPx()
        val cornerRadius = CornerRadius(0.7.dp.toPx(), 0.7.dp.toPx())
        val totalH = barCount * barHeight + (barCount - 1) * spacing
        val startY = (size.height - totalH) / 2f
        for (i in 0 until barCount) {
            val barIndexFromBottom = (barCount - 1) - i
            val filled = barIndexFromBottom < level
            val y = startY + i * (barHeight + spacing)
            drawRoundRect(
                color = if (filled) resolvedActive else resolvedInactive,
                topLeft = Offset(0f, y),
                size = Size(size.width, barHeight),
                cornerRadius = cornerRadius,
            )
        }
    }
}
