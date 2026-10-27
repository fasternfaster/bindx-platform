package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dark gray fill used by model cards in Spoke and BindX Service. */
val ModelCardFill = Color(0xFF242424)

/** Idle outline. A selected card uses its modality color instead. */
val ModelCardIdleStroke = Color(0xFF333333)

/**
 * Outline for a modality. These match the parking-icon colors.
 * A slot list passes one color for every row. A mixed catalog uses this per model.
 */
fun modalityOutlineColor(primary: String, modalitiesCsv: String = ""): Color {
    val tags = (modalitiesCsv + "," + primary)
        .split(',', ';', '|')
        .map { it.trim().uppercase().replace('-', '_').replace(' ', '_') }
        .filter { it.isNotEmpty() }
        .toSet()
    val vision = tags.any { it == "VISION" || it == "IMAGE_TEXT_TO_TEXT" || it == "IMAGE_TO_TEXT" }
    val text = tags.any { it == "TEXT_LLM" || it == "TEXT" || it == "LLM" || it == "TEXT_GENERATION" }
    if ((vision && text) || "MULTIMODAL" in tags) return Color(0xFFB39DDB)
    return when (primary.trim().uppercase().replace('-', '_').replace(' ', '_')) {
        "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" -> Color(0xFFFFB74D)
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT" -> Color(0xFFB39DDB)
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> Color(0xFF64B5F6)
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> Color(0xFF4DD0A7)
        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE" -> Color(0xFFF06292)
        else -> Color(0xFF333333)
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
    leading: @Composable (() -> Unit)? = null,
    modality: @Composable (() -> Unit)? = null,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Note: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val stroke = strokeColor ?: if (selected) outlineColor else ModelCardIdleStroke
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, stroke),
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
                        color = nameColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (formatLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF2C323D),
                            border = BorderStroke(1.dp, Color(0xFF3F4756)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                if (formatIcon != null) {
                                    Icon(
                                        painter = formatIcon,
                                        contentDescription = null,
                                        tint = Color(0xFFB0BEC5),
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = formatLabel,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFB0BEC5),
                                )
                            }
                        }
                    }
                    if (modality != null) modality()
                    if (line1Extra != null) line1Extra()
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = detail,
                    fontSize = 11.sp,
                    fontWeight = detailFontWeight,
                    color = detailColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (line2Note != null) line2Note()
                    if (tier.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF252A34),
                            border = BorderStroke(1.dp, Color(0xFF3D4452)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                ModelTierBars(
                                    tier = tier,
                                    modifier = Modifier.padding(end = 5.dp),
                                )
                                Text(
                                    text = tier.uppercase(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF90A4AE),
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
                color = if (filled) activeColor else inactiveColor,
                topLeft = Offset(0f, y),
                size = Size(size.width, barHeight),
                cornerRadius = cornerRadius,
            )
        }
    }
}
