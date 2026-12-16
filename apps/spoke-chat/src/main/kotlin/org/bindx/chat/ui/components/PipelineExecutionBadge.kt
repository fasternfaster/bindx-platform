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

@Composable
fun ModalityBadgePill(
    label: String,
    iconRes: Int,
    color: Color,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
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
                tint = color,
                modifier = Modifier.size(if (large) 13.dp else 10.dp),
            )
            Spacer(modifier = Modifier.width(if (large) 5.dp else 3.dp))
            Text(
                text = label,
                fontSize = if (large) 11.sp else 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = color,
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
    val borderTint = if (isSerial) decision.firstModality.tint.copy(alpha = 0.45f) else spoke.accentBlue.copy(alpha = 0.45f)

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = spoke.surfaceChip,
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
                tint = decision.firstModality.tint,
                modifier = Modifier.size(13.dp),
            )
            if (isSerial) {
                Text(
                    text = "➔",
                    color = spoke.textMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Icon(
                painter = painterResource(id = decision.secondModality.iconRes),
                contentDescription = decision.secondModality.displayName,
                tint = decision.secondModality.tint,
                modifier = Modifier.size(13.dp),
            )
            if (isSerial) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "Non-ideal serial reload",
                    tint = Color(0xFFFFB74D),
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
    val accentColor = if (isSerial) decision.firstModality.tint else spoke.accentBlue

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
