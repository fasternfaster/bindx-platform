package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.R
import org.bindx.chat.audio.PipelineConcurrencyDecision
import org.bindx.chat.audio.PipelineExecutionMode
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.chat.ui.theme.LocalSpokeColors

private val TextModalityColor = Color(0xFFF59E0B)
private val TtsModalityColor = Color(0xFF10B981)

private fun adaptPipelineTintForLight(color: Color, isDark: Boolean): Color {
    if (isDark) return color
    return when (color) {
        Color(0xFFFFB74D) -> Color(0xFFD97706)
        Color(0xFFB39DDB) -> Color(0xFF7C3AED)
        Color(0xFF64B5F6) -> Color(0xFF2563EB)
        Color(0xFF4DD0A7) -> Color(0xFF059669)
        Color(0xFFF06292) -> Color(0xFFDB2777)
        else -> {
            val lum = color.luminance()
            when {
                lum > 0.45f -> Color(color.red * 0.58f, color.green * 0.58f, color.blue * 0.58f, 1f)
                lum > 0.22f -> Color(color.red * 0.72f, color.green * 0.72f, color.blue * 0.72f, 1f)
                else -> color
            }
        }
    }
}

private data class LightPillStyle(val bg: Color, val border: Color, val ink: Color)

private fun lightTintedPillStyle(color: Color): LightPillStyle = when (color) {
    Color(0xFFF59E0B), Color(0xFFFFB74D) -> LightPillStyle(Color(0xFFFEF3C7), Color(0xFFF59E0B), Color(0xFF92400E))
    Color(0xFF8B5CF6), Color(0xFFB39DDB) -> LightPillStyle(Color(0xFFEDE9FE), Color(0xFFA78BFA), Color(0xFF5B21B6))
    Color(0xFF3B82F6), Color(0xFF64B5F6) -> LightPillStyle(Color(0xFFDBEAFE), Color(0xFF60A5FA), Color(0xFF1E40AF))
    Color(0xFF10B981), Color(0xFF4DD0A7) -> LightPillStyle(Color(0xFFD1FAE5), Color(0xFF34D399), Color(0xFF065F46))
    Color(0xFFEC4899), Color(0xFFF06292) -> LightPillStyle(Color(0xFFFCE7F3), Color(0xFFF472B6), Color(0xFF9D174D))
    Color(0xFFF97316), Color(0xFFFF8A65) -> LightPillStyle(Color(0xFFFFEDD5), Color(0xFFFB923C), Color(0xFF9A3412))
    Color(0xFF80D8FF), Color(0xFF38BDF8) -> LightPillStyle(Color(0xFFE0F2FE), Color(0xFF38BDF8), Color(0xFF075985))
    else -> LightPillStyle(Color(0xFFE8EEF5), Color(0xFF94A3B8), Color(0xFF1E293B))
}

@Composable
fun ModalityBadgePill(
    label: String,
    iconRes: Int,
    color: Color,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val spoke = LocalSpokeColors.current
    val lightStyle = if (!spoke.isDark) lightTintedPillStyle(color) else null
    val pillFill = if (spoke.isDark) color.copy(alpha = 0.18f) else lightStyle!!.bg
    val pillBorder = if (spoke.isDark) color.copy(alpha = 0.45f) else lightStyle!!.border
    val pillContent = if (spoke.isDark) color else lightStyle!!.ink
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = pillFill,
        border = BorderStroke(1.dp, pillBorder),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                horizontal = if (large) 8.dp else 4.dp,
                vertical = if (large) 4.dp else 1.5.dp,
            ),
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = label,
                tint = pillContent,
                modifier = Modifier.size(if (large) 13.dp else 10.dp),
            )
            Spacer(modifier = Modifier.width(if (large) 5.dp else 3.dp))
            Text(
                text = label,
                fontSize = if (large) 11.sp else 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = pillContent,
            )
        }
    }
}

/**
 * Compact icon-only badge rendered on model cards (Row 2, left of Tier badge).
 * Shows [icon ➔ icon] for serial execution or [icon icon] for parallel.
 */
@Composable
fun PipelineExecutionBadge(
    decision: PipelineConcurrencyDecision,
    modifier: Modifier = Modifier,
) {
    if (decision.mode != PipelineExecutionMode.SERIAL && decision.mode != PipelineExecutionMode.PARALLEL) {
        return
    }

    val spoke = LocalSpokeColors.current
    var showDialog by remember { mutableStateOf(false) }
    val isSerial = decision.mode == PipelineExecutionMode.SERIAL
    val firstTint = adaptPipelineTintForLight(decision.firstModality.tint, spoke.isDark)
    val secondTint = adaptPipelineTintForLight(decision.secondModality.tint, spoke.isDark)
    val borderTint = if (spoke.isDark) {
        if (isSerial) decision.firstModality.tint.copy(alpha = 0.45f) else Color(0xFF38BDF8).copy(alpha = 0.45f)
    } else {
        if (isSerial) firstTint else Color(0xFF0284C7)
    }

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (spoke.isDark) spoke.surfaceChip else Color(0xFFE8EEF5),
        border = BorderStroke(1.dp, borderTint),
        modifier = modifier
            .height(30.dp)
            .clickable { showDialog = true },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painter = painterResource(id = decision.firstModality.iconRes),
                contentDescription = decision.firstModality.displayName,
                tint = firstTint,
                modifier = Modifier.size(13.dp),
            )
            if (isSerial) {
                Text(
                    text = "➔",
                    color = if (spoke.isDark) Color(0xFF94A3B8) else Color(0xFF475569),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Icon(
                painter = painterResource(id = decision.secondModality.iconRes),
                contentDescription = decision.secondModality.displayName,
                tint = secondTint,
                modifier = Modifier.size(13.dp),
            )
            if (isSerial) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "Non-ideal serial reload",
                    tint = if (spoke.isDark) Color(0xFFFFB74D) else Color(0xFFD97706),
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }

    if (showDialog) {
        PipelineExecutionExplainerDialog(
            decision = decision,
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
fun PipelineExecutionExplainerDialog(
    decision: PipelineConcurrencyDecision,
    onDismiss: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    val isSerial = decision.mode == PipelineExecutionMode.SERIAL
    val accentColor = if (isSerial) adaptPipelineTintForLight(decision.firstModality.tint, spoke.isDark) else spoke.accentBlue

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (isSerial) "Serial Pipeline Execution" else "Parallel Pipeline Execution",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = spoke.textPrimary,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    ModalityBadgePill(
                        label = decision.firstModality.displayName,
                        iconRes = decision.firstModality.iconRes,
                        color = decision.firstModality.tint,
                        large = true,
                    )
                    if (isSerial) {
                        Text(
                            text = "  ➔  ",
                            color = spoke.textMuted,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        Spacer(Modifier.width(8.dp))
                    }
                    ModalityBadgePill(
                        label = decision.secondModality.displayName,
                        iconRes = decision.secondModality.iconRes,
                        color = decision.secondModality.tint,
                        large = true,
                    )
                }
            }
        },
        text = {
            Column {
                Text(
                    text = decision.reasonTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = decision.reasonDetail,
                    fontSize = 13.sp,
                    color = spoke.textSecondary,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (isSerial) {
                        when (decision.firstModality) {
                            ParkingModality.STT ->
                                "In Serial mode, speech-in transcribes the audio first. Because both models require the primary LLM engine, the speech-in model is unloaded and the text engine is reloaded before generating a reply. This causes model swapping between turns."

                            ParkingModality.VISION ->
                                "In Serial mode, the vision model describes the attached picture first. Because both models require the primary LLM engine, the vision model is unloaded and the text engine is reloaded before answering. This causes model swapping when pictures are attached."

                            else ->
                                "In Serial mode, speech-out waits until text reasoning completes before generating audio. This prevents device memory thrashing and native engine collisions."
                        }
                    } else {
                        "In Parallel mode, speech-out synthesizes completed sentences in real-time while subsequent text tokens continue streaming."
                    },
                    fontSize = 12.sp,
                    color = spoke.textMuted,
                    lineHeight = 16.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it", color = spoke.accentBlue)
            }
        },
        containerColor = spoke.surfaceOverlay,
    )
}
