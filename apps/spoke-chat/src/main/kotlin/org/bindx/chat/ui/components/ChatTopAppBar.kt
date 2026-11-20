package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.HomeRepairService
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.ui.statuschrome.ModelStatusParkingStrip
import org.bindx.chat.ui.statuschrome.ResidentModalitySlot
import org.bindx.runtime.common.ui.ToolCapabilityGlyph

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatTopAppBar(
    currentModelName: String,
    isHubInstalled: Boolean,
    availableModelsCount: Int,
    isHubConnected: Boolean,
    usedTokens: Int,
    maxContextTokens: Int = 2048,
    isLoadingModels: Boolean = false,
    parkingSlots: List<ResidentModalitySlot> = emptyList(),
    onMenuClick: () -> Unit,
    onToolboxClick: () -> Unit,
    toolboxOpen: Boolean = false,
    toolSettings: SpokeToolSettings? = null,
    onToolSettingsChange: ((SpokeToolSettings) -> Unit)? = null,
    onToolboxDismiss: () -> Unit = {},
    onModelPillClick: () -> Unit,
    onCompressContext: () -> Unit,
    onNewChatClick: () -> Unit,
    isCloudAudioDegraded: Boolean = false,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    isCloudModel: Boolean = false,
    isCloudChecking: Boolean = false,
    isCloudConnected: Boolean = true,
    onOpenSettings: (() -> Unit)? = null,
    toolsWarning: String? = null,
    showParkingToolsIcon: Boolean = false,
    onOpenContextCapacity: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        modifier = modifier,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Box {
                    val armed = toolSettings?.let { SpokeTools.anyCategoryOn(it) } == true
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = onToolboxClick,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                Icons.Default.HomeRepairService,
                                contentDescription = toolsWarning ?: "Toolbox",
                                tint = when {
                                    toolsWarning != null -> Color(0xFFFFB74D)
                                    toolboxOpen || armed -> Color(0xFF80D8FF)
                                    else -> Color.White
                                },
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (toolsWarning != null) {
                            Text(
                                text = toolsWarning,
                                color = Color(0xFFFFB74D),
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.width(104.dp),
                            )
                        }
                    }
                    val settings = toolSettings
                    val change = onToolSettingsChange
                    if (toolboxOpen && settings != null && change != null) {
                        ToolboxBadgePopup(
                            settings = settings,
                            onSettingsChange = change,
                            onDismiss = onToolboxDismiss,
                            warning = toolsWarning,
                        )
                    }
                }
                // Model pill = name + dropdown only (shield slot reserved for future cloud escalate).
                // SPOKE-07.1 parking strip sits in actions, between this picker and the speedometer.
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF212121),
                    border = BorderStroke(
                        1.dp,
                        when {
                            !isHubInstalled -> Color(0xFFE53935)
                            !isHubConnected -> Color(0xFF757575)
                            !isLoadingModels && availableModelsCount == 0 -> Color(0xFFFFA000)
                            else -> Color(0xFF333333)
                        },
                    ),
                    modifier = Modifier
                        .widthIn(max = 260.dp)
                        .clickable { onModelPillClick() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isLoadingModels && currentModelName == "No AI Engine") {
                                "Connecting..."
                            } else {
                                currentModelName
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isCloudModel) {
                            Spacer(modifier = Modifier.width(4.dp))
                            val cloudBg = when {
                                isCloudChecking -> Color(0xFFFFB74D).copy(alpha = 0.15f)
                                isCloudConnected -> Color(0xFF10283A)
                                else -> Color(0xFF3E1A1A)
                            }
                            val cloudBorder = when {
                                isCloudChecking -> Color(0xFFFFB74D).copy(alpha = 0.5f)
                                isCloudConnected -> Color(0xFF1E88E5)
                                else -> Color(0xFFE53935)
                            }
                            val cloudTint = Color.White
                            val cloudDesc = when {
                                isCloudChecking -> "Cloud Checking"
                                isCloudConnected -> "Cloud Connected"
                                else -> "Cloud Degraded"
                            }
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = cloudBg,
                                border = BorderStroke(1.dp, cloudBorder),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Cloud,
                                    contentDescription = cloudDesc,
                                    tint = cloudTint,
                                    modifier = Modifier
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                        .size(12.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        if (!isHubInstalled) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF3E1A1A),
                            ) {
                                Text(
                                    text = "Install Hub",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFF8A80),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        } else if (!isLoadingModels && availableModelsCount == 0) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF3E2D1A),
                            ) {
                                Text(
                                    text = "No Models",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFD54F),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        } else if (isCloudAudioDegraded) {
                            // Soft cue only; shield / escalate slot intentionally empty.
                            Spacer(modifier = Modifier.width(2.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF3E2714),
                                border = BorderStroke(0.5.dp, Color(0xFFFF9800)),
                                modifier = Modifier.clickable { onOpenSettings?.invoke() },
                            ) {
                                Text(
                                    text = if (hasLocalTts && !hasLocalStt) "Sys" else "Fallback",
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFB74D),
                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = Color.Gray,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onMenuClick) {
                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = Color.White)
            }
        },
        actions = {
            // SPOKE-07.1: parking strip RIGHT of model picker, LEFT of context speedometer.
            if (showParkingToolsIcon) {
                ToolCapabilityGlyph(
                    size = 16.dp,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            if (parkingSlots.isNotEmpty()) {
                ModelStatusParkingStrip(
                    slots = parkingSlots,
                    modifier = Modifier.padding(end = 4.dp),
                    onSlotClick = null, // Future: legend / animated explainer
                )
            }
            ContextSpeedometerGauge(
                usedTokens = usedTokens,
                maxContextTokens = maxContextTokens,
                modelName = currentModelName.substringBefore(" ("),
                onCompressContext = onCompressContext,
                onOpenDetails = onOpenContextCapacity,
                modifier = Modifier.padding(end = 8.dp),
            )
            // Lev 2026-10-28: no + here; New Chat lives in the left drawer. Frees room for the parking strip.
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
    )
}
