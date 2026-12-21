package org.bindx.chat.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.ui.statuschrome.ModelStatusParkingStrip
import org.bindx.chat.ui.statuschrome.ResidentModalitySlot
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.chat.ui.theme.ThemeSwitcherPill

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
    onRequestWebAccessExplainer: (() -> Unit)? = null,
    onWorkspaceFolderWarningClick: (() -> Unit)? = null,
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
    onParkingSlotClick: ((ResidentModalitySlot) -> Unit)? = null,
    onOpenContextCapacity: (() -> Unit)? = null,
    activeTheme: ChatTheme = ChatThemes.Abyss,
    showThemeSwitcher: Boolean = false,
    onSelectTheme: (ChatTheme) -> Unit = {},
    onShuffleTheme: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    TopAppBar(
        modifier = modifier,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                AnimatedVisibility(visible = showThemeSwitcher) {
                    ThemeSwitcherPill(
                        activeTheme = activeTheme,
                        onSelectTheme = onSelectTheme,
                        onShuffle = onShuffleTheme,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                Box {
                    val localModel = !isCloudModel
                    val armed = toolSettings != null && SpokeTools.isQuickToolsActive(toolSettings, localModel)
                    IconButton(
                        onClick = onToolboxClick,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Default.HomeRepairService,
                            contentDescription = toolsWarning ?: "Toolbox",
                            tint = when {
                                toolsWarning != null -> spoke.accentAmber
                                toolboxOpen || armed -> spoke.accentCyan
                                else -> spoke.iconPrimary
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    val settings = toolSettings
                    val change = onToolSettingsChange
                    if (toolboxOpen && settings != null && change != null) {
                        ToolboxBadgePopup(
                            settings = settings,
                            localModel = localModel,
                            onSettingsChange = change,
                            onDismiss = onToolboxDismiss,
                            warning = toolsWarning,
                            onRequestWebAccessExplainer = onRequestWebAccessExplainer,
                            onWorkspaceFolderWarningClick = onWorkspaceFolderWarningClick,
                        )
                    }
                }
                // Model pill = name + dropdown only (shield slot reserved for future cloud escalate).
                // SPOKE-07.1 parking strip sits in actions, between this picker and the speedometer.
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = spoke.surfacePill,
                    border = BorderStroke(
                        1.dp,
                        when {
                            !isHubInstalled -> spoke.accentRed
                            !isHubConnected -> spoke.borderStrong
                            !isLoadingModels && availableModelsCount == 0 -> spoke.accentAmber
                            else -> spoke.borderPill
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
                            text = when {
                                isLoadingModels && currentModelName == "No AI Engine" -> "Connecting..."
                                !isLoadingModels && availableModelsCount == 0 && isHubInstalled -> "Setup needed"
                                else -> currentModelName
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = spoke.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isCloudModel) {
                            Spacer(modifier = Modifier.width(4.dp))
                            val cloudBg = when {
                                isCloudChecking -> spoke.accentAmberContainer
                                isCloudConnected -> spoke.accentBlueContainer
                                else -> spoke.accentRedContainer
                            }
                            val cloudBorder = when {
                                isCloudChecking -> spoke.accentAmber.copy(alpha = 0.5f)
                                isCloudConnected -> spoke.accentBlue
                                else -> spoke.accentRed
                            }
                            val cloudTint = spoke.iconPrimary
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
                                color = spoke.accentRedContainer,
                            ) {
                                Text(
                                    text = "Install BindX",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = spoke.accentRed,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        } else if (!isLoadingModels && availableModelsCount == 0) {
                            Spacer(modifier = Modifier.width(2.dp))
                        } else if (!isLoadingModels && isCloudAudioDegraded) {
                            // Soft cue only; shield / escalate slot intentionally empty.
                            Spacer(modifier = Modifier.width(2.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = spoke.accentAmberContainer,
                                border = BorderStroke(0.5.dp, spoke.accentAmber),
                                modifier = Modifier.clickable { onOpenSettings?.invoke() },
                            ) {
                                Text(
                                    text = if (hasLocalTts && !hasLocalStt) "Sys" else "Fallback",
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = spoke.accentAmber,
                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = spoke.iconMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onMenuClick) {
                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = spoke.iconPrimary)
            }
        },
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // SPOKE-07.1: parking strip RIGHT of model picker, LEFT of context speedometer.
                if (parkingSlots.isNotEmpty() || showParkingToolsIcon) {
                    ModelStatusParkingStrip(
                        slots = parkingSlots,
                        modifier = Modifier.padding(end = 4.dp),
                        showToolsIcon = showParkingToolsIcon,
                        onSlotClick = onParkingSlotClick,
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
            }
            // Lev 2026-10-28: no + here; New Chat lives in the left drawer. Frees room for the parking strip.
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
    )
}
