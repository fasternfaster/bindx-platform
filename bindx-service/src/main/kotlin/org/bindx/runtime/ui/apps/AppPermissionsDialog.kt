package org.bindx.runtime.ui.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.ui.components.AppIconImage
import org.bindx.runtime.ui.components.ModalityChip

@Composable
fun AppPermissionsDialog(
    app: AuthorizedApp,
    onDismiss: () -> Unit,
    onSave: (AuthorizedApp) -> Unit,
    onRevoke: (AuthorizedApp) -> Unit,
) {
    var allowedModalities by remember { mutableStateOf(app.allowedModalities) }
    var allowCloudFallback by remember { mutableStateOf(app.allowCloudFallback) }
    var dailyQuota by remember { mutableStateOf(app.dailyTokenQuota.toFloat()) }
    var isBlocked by remember { mutableStateOf(app.isBlocked) }

    val modalitiesList = listOf(
        "TEXT_LLM",
        "TEXT_TO_IMAGE",
        "VISION",
        "TTS",
        "STT",
    )

    val configuration = LocalConfiguration.current
    val dialogMaxHeight = (configuration.screenHeightDp * 0.88f).dp
    val scrollState = rememberScrollState()
    val canScrollDown by remember {
        derivedStateOf { scrollState.canScrollForward }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2632)),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = dialogMaxHeight)
                .padding(horizontal = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIconImage(packageName = app.packageName, modifier = Modifier.size(32.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.appName, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White)
                        Text(app.packageName, fontSize = 11.sp, color = Color.Gray)
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = dialogMaxHeight - 180.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "Allowed Capabilities / Modalities:",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = Color.White,
                        )
                        for (modKey in modalitiesList) {
                            val isChecked = allowedModalities.split(",").map { it.trim() }.contains(modKey)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val current = allowedModalities.split(",").map { it.trim() }
                                            .filter { it.isNotEmpty() }.toMutableSet()
                                        if (isChecked) current.remove(modKey) else current.add(modKey)
                                        allowedModalities = current.joinToString(",")
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        val current = allowedModalities.split(",").map { it.trim() }
                                            .filter { it.isNotEmpty() }.toMutableSet()
                                        if (checked) current.add(modKey) else current.remove(modKey)
                                        allowedModalities = current.joinToString(",")
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF00E676)),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                ModalityChip(modality = modKey, compact = true)
                            }
                        }

                        HorizontalDivider(color = Color(0xFF333333))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Allow Cloud Fallback", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                                    if (allowCloudFallback) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = Color(0xFF3E2723),
                                        ) {
                                            Text(
                                                text = "☁️ Internet",
                                                color = Color(0xFFFFB74D),
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    "Routes via BindX Manager gateway over the Internet when local models cannot fulfill. (BindX has no direct internet access).",
                                    fontSize = 10.sp,
                                    color = Color.Gray,
                                    lineHeight = 13.sp,
                                )
                            }
                            Switch(
                                checked = allowCloudFallback,
                                onCheckedChange = { allowCloudFallback = it },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFFFFB74D)),
                            )
                        }

                        HorizontalDivider(color = Color(0xFF333333))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Block Application", fontSize = 13.sp, color = Color(0xFFFF8A80), fontWeight = FontWeight.Medium)
                                Text("Instantly reject all inference requests from this app", fontSize = 10.sp, color = Color.Gray)
                            }
                            Switch(
                                checked = isBlocked,
                                onCheckedChange = { isBlocked = it },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFFFF5252)),
                            )
                        }

                        HorizontalDivider(color = Color(0xFF333333))

                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Daily Token Quota", fontSize = 12.sp, color = Color.White)
                                Text("${dailyQuota.toInt()} tokens", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF80D8FF))
                            }
                            Slider(
                                value = dailyQuota,
                                onValueChange = { dailyQuota = it },
                                valueRange = 5000f..200000f,
                                steps = 38,
                                colors = SliderDefaults.colors(thumbColor = Color(0xFF80D8FF), activeTrackColor = Color(0xFF80D8FF)),
                            )
                        }
                    }

                    // Bottom fade + scroll hint so options below the fold are discoverable
                    if (canScrollDown) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(36.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color(0xFF1E2632).copy(alpha = 0f),
                                            Color(0xFF1E2632),
                                        ),
                                    ),
                                ),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Scroll for more",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    "Scroll for more",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        val updated = app.copy(
                            allowedModalities = allowedModalities,
                            allowCloudFallback = allowCloudFallback,
                            dailyTokenQuota = dailyQuota.toLong(),
                            isBlocked = isBlocked,
                        )
                        onSave(updated)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Save Permissions", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = {
                        onRevoke(app)
                        onDismiss()
                    }) {
                        Text("Revoke", color = Color(0xFFFF5252), fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color.Gray)
                    }
                }
            }
        }
    }
}
