package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.R
import org.bindx.core.Modality

@Composable
fun SpokeModelCard(
    model: ModelOption,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) Color(0xFF1B2A3A) else Color(0xFF242424),
        ),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            1.dp,
            if (isSelected) Color(0xFF2196F3) else Color(0xFF333333),
        ),
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Line 1: Model Name + Modality Badge ("Multimodal", "Text Gen", etc.) + Format Chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = model.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val (badgeTitle, badgeColor) = resolveSpokeModalityBadge(model)
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = badgeColor.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                painter = painterResource(id = resolveSpokeModalityIcon(badgeTitle)),
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(11.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = badgeTitle,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = badgeColor,
                            )
                        }
                    }

                    val formatLabel = model.format.ifBlank { "GGUF" }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF2C323D),
                        border = BorderStroke(1.dp, Color(0xFF3F4756)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                painter = painterResource(id = mapFormatToIcon(formatLabel)),
                                contentDescription = null,
                                tint = Color(0xFFB0BEC5),
                                modifier = Modifier.size(11.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = formatLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFFB0BEC5),
                            )
                        }
                    }
                }
            }

            // Line 2: Size + Context Window + Tier Level Bars + Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val sizeText = model.sizeText
                val ctxText = if (model.contextWindow > 0 && model.modality != Modality.STT && model.modality != Modality.TTS) {
                    val formattedCtx = if (model.contextWindow >= 1024 && model.contextWindow % 1024 == 0) {
                        "${model.contextWindow / 1024}K"
                    } else {
                        "${model.contextWindow}"
                    }
                    " • $formattedCtx ctx"
                } else {
                    ""
                }

                Text(
                    text = "$sizeText$ctxText",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (model.tier.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF252A34),
                            border = BorderStroke(1.dp, Color(0xFF3D4452)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                SpokeTierLevelBars(
                                    tier = model.tier,
                                    modifier = Modifier.padding(end = 5.dp),
                                )
                                Text(
                                    text = model.tier.uppercase(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF90A4AE),
                                )
                            }
                        }
                    }

                    if (isSelected) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF2196F3).copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, Color(0xFF2196F3).copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = "ACTIVE",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF64B5F6),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun resolveSpokeModalityBadge(model: ModelOption): Pair<String, Color> {
    val mods = model.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }
    val isMultimodal = (mods.contains(Modality.TEXT_LLM) && mods.contains(Modality.VISION)) ||
        mods.contains("MULTIMODAL") ||
        (model.modality == Modality.TEXT_LLM && mods.contains(Modality.VISION)) ||
        (model.modality == Modality.VISION && mods.contains(Modality.TEXT_LLM))

    if (isMultimodal) {
        return "Multimodal" to Color(0xFF8B5CF6)
    }

    return when (model.modality.trim().uppercase()) {
        "TEXT_LLM", "TEXT", "LLM" -> "Text Gen" to Color(0xFFF59E0B)
        "VISION" -> "Vision" to Color(0xFF8B5CF6)
        "TEXT_TO_IMAGE" -> "Img Gen" to Color(0xFFEC4899)
        "TTS" -> "TTS" to Color(0xFF10B981)
        "STT" -> "STT" to Color(0xFF3B82F6)
        else -> model.modality.take(8) to Color(0xFF9E9E9E)
    }
}

internal fun resolveSpokeModalityIcon(title: String): Int = when (title) {
    "Multimodal", "Vision" -> R.drawable.ic_task_vision
    "Text Gen" -> R.drawable.ic_task_text
    "Img Gen" -> R.drawable.ic_task_image
    "TTS" -> R.drawable.ic_task_tts
    "STT" -> R.drawable.ic_task_stt
    else -> R.drawable.ic_task_text
}

internal fun mapFormatToIcon(format: String): Int = when (format.uppercase()) {
    "GGUF" -> R.drawable.ic_fmt_gguf
    "LITERT", "TFLITE" -> R.drawable.ic_fmt_litert
    "ONNX" -> R.drawable.ic_fmt_onnx
    "SAFETENSORS" -> R.drawable.ic_fmt_safetensors
    else -> R.drawable.ic_fmt_bin
}

internal fun resolveTierLevel(tier: String): Int = when (tier.trim().lowercase()) {
    "nano", "tiny", "micro" -> 1
    "small" -> 2
    "medium" -> 3
    "large", "xlarge", "flagship" -> 4
    else -> 2
}

@Composable
fun SpokeTierLevelBars(
    tier: String,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color(0xFF546E7A),
) {
    val level = resolveTierLevel(tier)
    Canvas(modifier = modifier.size(width = 8.dp, height = 9.dp)) {
        val barCount = 4
        val barHeight = 1.4.dp.toPx()
        val spacing = 1.0.dp.toPx()
        val cornerRadius = CornerRadius(0.7.dp.toPx(), 0.7.dp.toPx())
        val totalH = barCount * barHeight + (barCount - 1) * spacing
        val startY = (size.height - totalH) / 2f

        for (i in 0 until barCount) {
            val barIndexFromBottom = (barCount - 1) - i
            val isFilled = barIndexFromBottom < level
            val y = startY + i * (barHeight + spacing)
            drawRoundRect(
                color = if (isFilled) activeColor else inactiveColor,
                topLeft = androidx.compose.ui.geometry.Offset(0f, y),
                size = androidx.compose.ui.geometry.Size(size.width, barHeight),
                cornerRadius = cornerRadius,
            )
        }
    }
}
