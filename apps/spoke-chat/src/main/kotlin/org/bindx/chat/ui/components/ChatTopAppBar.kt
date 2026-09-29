package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    onMenuClick: () -> Unit,
    onModelPillClick: () -> Unit,
    onCompressContext: () -> Unit,
    onNewChatClick: () -> Unit,
    isCloudAudioDegraded: Boolean = false,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    onOpenSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        modifier = modifier,
        title = {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                // Model Pill (Gemini / Claude minimalist style)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF212121),
                    border = BorderStroke(
                        1.dp,
                        if (!isHubInstalled) {
                            Color(0xFFE53935)
                        } else if (!isLoadingModels && availableModelsCount == 0) {
                            Color(0xFFFFA000)
                        } else {
                            Color(0xFF333333)
                        },
                    ),
                    modifier = Modifier
                        .widthIn(max = 240.dp)
                        .clickable { onModelPillClick() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Connection status dot
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        !isHubInstalled -> Color(0xFFE53935)
                                        !isLoadingModels && availableModelsCount == 0 -> Color(0xFFFFA000)
                                        isHubConnected -> Color(0xFF00E676)
                                        else -> Color(0xFF757575)
                                    },
                                ),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isLoadingModels && currentModelName == "No AI Engine") "Connecting..." else currentModelName,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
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
                        } else if (isLoadingModels) {
                            // Suppress "No Models" warning badge while initial connection/scanning is underway
                        } else if (availableModelsCount == 0) {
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
                        } else {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF1B3828),
                                modifier = Modifier.size(18.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Shield,
                                        contentDescription = "On-Device",
                                        tint = Color(0xFF81C784),
                                        modifier = Modifier.size(11.dp),
                                    )
                                }
                            }
                            if (isCloudAudioDegraded) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF3E2714),
                                    border = BorderStroke(0.5.dp, Color(0xFFFF9800)),
                                    modifier = Modifier.clickable { onOpenSettings?.invoke() },
                                ) {
                                    Text(
                                        text = if (hasLocalTts && !hasLocalStt) "🎙️ Sys" else "☁️ Fallback",
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFFB74D),
                                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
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
            // Context Window Speedometer Gauge
            ContextSpeedometerGauge(
                usedTokens = usedTokens,
                maxContextTokens = maxContextTokens,
                modelName = currentModelName.substringBefore(" ("),
                onCompressContext = onCompressContext,
                modifier = Modifier.padding(end = 2.dp),
            )
            IconButton(onClick = onNewChatClick) {
                Icon(Icons.Default.Add, contentDescription = "New Chat", tint = Color.White)
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF121212)),
    )
}
