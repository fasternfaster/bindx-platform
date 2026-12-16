package org.bindx.chat.ui.statuschrome

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Visual info tooltip modal explaining the tapped parking-strip modality, current residency state,
 * live animated lifecycle states, and Local vs. Web API border semantics (`SPOKE-07.1`).
 */
@Composable
fun ModalityExplainerDialog(
    selectedSlot: ResidentModalitySlot,
    allSlots: List<ResidentModalitySlot>,
    onDismiss: () -> Unit,
) {
    val activeSlots = if (allSlots.isNotEmpty()) allSlots else listOf(selectedSlot)
    val transition = rememberInfiniteTransition(label = "explainer_anim")
    val demoProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SPOKE_SWAP_DURATION_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "explainer_progress",
    )

    val spoke = LocalSpokeColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Modality Residency",
                        color = spoke.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = selectedSlot.modality.displayName,
                        color = selectedSlot.modality.tint,
                        fontSize = 12.sp,
                    )
                }
                ModelStatusParkingStrip(slots = activeSlots)
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Fixed top section: current parked slots with real icons
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = spoke.surfaceCard,
                    border = BorderStroke(1.dp, spoke.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text(
                            text = "CURRENTLY PARKED",
                            color = spoke.textMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        for (slot in activeSlots) {
                            val isSelected = slot.modality == selectedSlot.modality
                            val residencyTag = when {
                                slot.isWebApi -> "Web API"
                                slot.coupled -> "On-device · Coupled"
                                else -> "On-device"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    painter = painterResource(id = slot.modality.iconRes),
                                    contentDescription = slot.modality.displayName,
                                    tint = slot.modality.tint,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${slot.modality.displayName} · $residencyTag",
                                    color = if (isSelected) spoke.textPrimary else spoke.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = stateBadgeColor(slot.status),
                                ) {
                                    Text(
                                        text = stateLabel(slot.status),
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Scrollable visual reference section: icons, borders, and what models are doing
                val scrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScrollWithIndicator(scrollState)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "MODALITIES",
                        color = spoke.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        for (mod in ParkingModality.entries) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = painterResource(id = mod.iconRes),
                                    contentDescription = mod.displayName,
                                    tint = mod.tint,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = shortModalityLabel(mod),
                                    color = spoke.textSecondary,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = spoke.borderSubtle)

                    Text(
                        text = "LOCAL VS. WEB API BORDERS",
                        color = spoke.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE)),
                            )
                        },
                        title = "On-device (single)",
                        detail = "No border. One model is loaded privately on your phone for this task.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE, coupled = true),
                                    ResidentModalitySlot(ParkingModality.VISION, status = ModelChromeStatus.IDLE, coupled = true),
                                ),
                            )
                        },
                        title = "On-device (shared model)",
                        detail = "White border. One multi-purpose model on your phone handles these tasks together without switching.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE, isWebApi = true)),
                            )
                        },
                        title = "Web API (single)",
                        detail = "Blue outline. Handled by a cloud provider over the internet, using no memory on your phone.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE, coupled = true, isWebApi = true),
                                    ResidentModalitySlot(ParkingModality.VISION, status = ModelChromeStatus.IDLE, coupled = true, isWebApi = true),
                                ),
                            )
                        },
                        title = "Web API (shared cloud model)",
                        detail = "Single blue border groups modalities handled together by one cloud model.",
                    )

                    HorizontalDivider(color = spoke.borderSubtle)

                    Text(
                        text = "WHAT THE MODELS ARE DOING",
                        color = spoke.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE)),
                            )
                        },
                        title = "Ready (Warm)",
                        detail = "Loaded in memory and ready to respond right away.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(
                                        ParkingModality.TEXT,
                                        status = ModelChromeStatus.LOADING_WEIGHTS,
                                        progress = demoProgress,
                                    ),
                                ),
                            )
                        },
                        title = "Loading Model",
                        detail = "Opening the model from storage into memory so it can run.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(
                                        ParkingModality.IMAGE,
                                        status = ModelChromeStatus.COMPILING_SHADERS,
                                        progress = demoProgress,
                                    ),
                                ),
                            )
                        },
                        title = "Preparing Hardware",
                        detail = "Optimizing the model for your phone's GPU or NPU.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.WARMING_UP)),
                            )
                        },
                        title = "Reading Prompt",
                        detail = "Reading your message and attachments before replying.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.GENERATING)),
                            )
                        },
                        title = "Generating",
                        detail = "Actively creating the response for you.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(
                                        ParkingModality.TEXT,
                                        status = ModelChromeStatus.SWAPPING,
                                        swapPartner = ParkingModality.VISION,
                                        progress = demoProgress,
                                        isSwapSource = true,
                                    ),
                                    ResidentModalitySlot(
                                        ParkingModality.VISION,
                                        status = ModelChromeStatus.SWAPPING,
                                        swapPartner = ParkingModality.TEXT,
                                        progress = demoProgress,
                                        isSwapSource = false,
                                    ),
                                ),
                            )
                        },
                        title = "Switching Models",
                        detail = "Swapping out one model and loading another to handle a different task.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = listOf(
                                    ResidentModalitySlot(
                                        ParkingModality.VISION,
                                        status = ModelChromeStatus.UNLOADING,
                                        progress = demoProgress,
                                    ),
                                ),
                            )
                        },
                        title = "Unloading",
                        detail = "Clearing the model from memory to free up RAM.",
                    )
                    VisualLegendRow(
                        preview = {
                            ModelStatusParkingStrip(
                                slots = emptyList(),
                                showToolsIcon = true,
                            )
                        },
                        title = "Tools Active",
                        detail = "Running a helper tool to gather information or perform an action.",
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it", color = spoke.accentBlue)
            }
        },
    )
}

@Composable
private fun VisualLegendRow(
    preview: @Composable () -> Unit,
    title: String,
    detail: String,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(72.dp),
            contentAlignment = Alignment.Center,
        ) {
            preview()
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(text = title, color = spoke.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(text = detail, color = spoke.textSecondary, fontSize = 11.sp, lineHeight = 14.sp)
        }
    }
}

private fun shortModalityLabel(modality: ParkingModality): String = when (modality) {
    ParkingModality.TEXT -> "Text"
    ParkingModality.IMAGE -> "Image"
    ParkingModality.STT -> "Speech in"
    ParkingModality.TTS -> "Speech out"
    ParkingModality.VISION -> "Vision"
}

private fun stateLabel(status: ModelChromeStatus): String = when (status) {
    ModelChromeStatus.IDLE -> "Warm"
    ModelChromeStatus.LOADING_WEIGHTS -> "Loading"
    ModelChromeStatus.COMPILING_SHADERS -> "Shaders"
    ModelChromeStatus.WARMING_UP -> "Warming"
    ModelChromeStatus.GENERATING -> "Generating"
    ModelChromeStatus.SWAPPING -> "Swapping"
    ModelChromeStatus.UNLOADING -> "Unloading"
}

private fun stateBadgeColor(status: ModelChromeStatus): Color = when (status) {
    ModelChromeStatus.GENERATING -> Color(0xFF1565C0)
    ModelChromeStatus.LOADING_WEIGHTS,
    ModelChromeStatus.COMPILING_SHADERS,
    ModelChromeStatus.WARMING_UP,
    ModelChromeStatus.SWAPPING -> Color(0xFF6A4C1B)
    ModelChromeStatus.UNLOADING -> Color(0xFF5D2525)
    ModelChromeStatus.IDLE -> Color(0xFF2E4D38)
}
