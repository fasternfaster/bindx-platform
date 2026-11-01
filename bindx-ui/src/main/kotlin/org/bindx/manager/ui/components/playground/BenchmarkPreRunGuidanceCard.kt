package org.bindx.manager.ui.components.playground

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pre-Run Guidance banner for the Comparative Benchmark Workspace.
 *
 * Explains:
 * 1. Serial model runs will take significant time depending on candidate count.
 * 2. Keep app in foreground (prevents Android background throttling / idle unload).
 * 3. Thermal rise & adaptive cooldown pauses may occur between models to prevent throttling.
 *
 * Includes a dismiss button and a "Don't show again" checkbox.
 */
@Composable
fun BenchmarkPreRunGuidanceCard(
    candidateCount: Int,
    visible: Boolean,
    onDismiss: (dontShowAgain: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dontShowAgain by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E24)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFFE5A93C).copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = Color(0xFFE5A93C),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Benchmark Guidance & Thermal Notice",
                            color = Color(0xFFE5A93C),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    IconButton(
                        onClick = { onDismiss(dontShowAgain) },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss Guidance",
                            tint = Color.Gray,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Text(
                    text = "You are comparing $candidateCount candidate models serially. Please keep BindX in the foreground until the suite finishes:",
                    color = Color(0xFFCCCCCC),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(14.dp).padding(top = 2.dp),
                        )
                        Text(
                            text = "Estimated duration: ~${(candidateCount * 30).coerceAtLeast(45)}s. Backgrounding the app may trigger OS process suspension or idle model eviction.",
                            color = Color(0xFFAAAAAA),
                            fontSize = 11.sp,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = Color(0xFFFF5252),
                            modifier = Modifier.size(14.dp).padding(top = 2.dp),
                        )
                        Text(
                            text = "SoC temperature is monitored. Adaptive cooldown pauses will automatically engage between runs if junction temperature rises.",
                            color = Color(0xFFAAAAAA),
                            fontSize = 11.sp,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.clickable { dontShowAgain = !dontShowAgain },
                    ) {
                        Checkbox(
                            checked = dontShowAgain,
                            onCheckedChange = { dontShowAgain = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = Color(0xFF00E676),
                                uncheckedColor = Color.Gray,
                            ),
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "Don't show again",
                            color = Color.LightGray,
                            fontSize = 11.sp,
                        )
                    }

                    TextButton(
                        onClick = { onDismiss(dontShowAgain) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("Understood", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
