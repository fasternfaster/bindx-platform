package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.ui.components.AppIconImage
import org.bindx.runtime.ui.components.ModalityChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppsTabContent(
    apps: List<AuthorizedApp>,
    onManageApp: (AuthorizedApp) -> Unit,
    onRevokeApp: (AuthorizedApp) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        // Informational Header Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3847)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Connected Applications (${apps.size})",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Control which client apps access on-device LLM, Vision, and Voice services. You retain full authority to block apps, set token quotas, or allow cloud fallback.",
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }

        if (apps.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Apps,
                            contentDescription = null,
                            tint = Color(0xFF555555),
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "No Connected Apps Yet",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "When client applications (like Spoke Chat or Notes) connect via AIDL, a system consent prompt will request your authorization. Connected apps will appear here.",
                            fontSize = 12.sp,
                            color = Color(0xFF888888),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        } else {
            items(
                apps,
                key = { "${it.packageName}:${it.certHash}" },
            ) { appItem ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (appItem.isBlocked) Color(0xFFFF5252) else Color(0xFF2C3847),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onManageApp(appItem) },
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIconImage(
                                packageName = appItem.packageName,
                                modifier = Modifier.size(44.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = appItem.appName,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        fontSize = 15.sp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (appItem.isBlocked) Color(0xFF421D1D) else Color(0xFF1B3828),
                                    ) {
                                        Text(
                                            text = if (appItem.isBlocked) "Blocked" else "Authorized",
                                            color = if (appItem.isBlocked) Color(0xFFFF8A80) else Color(0xFF00E676),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = appItem.packageName,
                                    fontSize = 11.sp,
                                    color = Color(0xFF90A4AE),
                                )
                            }
                            OutlinedButton(
                                onClick = { onRevokeApp(appItem) },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.6f)),
                            ) {
                                Text("Revoke", fontSize = 12.sp, color = Color(0xFFFF5252), fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0xFF253140))
                        Spacer(modifier = Modifier.height(8.dp))

                        // Allowed Modalities Chips
                        Text(
                            "Allowed Modalities:",
                            fontSize = 11.sp,
                            color = Color(0xFFB0BEC5),
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val mods = appItem.allowedModalities.split(",").filter { it.isNotBlank() }
                            if (mods.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF222222),
                                ) {
                                    Text(
                                        text = "None",
                                        fontSize = 10.sp,
                                        color = Color.Gray,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            } else {
                                for (mod in mods) {
                                    ModalityChip(modality = mod.trim(), compact = true)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        // Token Quota & Cloud Fallback
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Daily Quota: ${appItem.dailyTokenQuota} tokens",
                                fontSize = 11.sp,
                                color = Color(0xFF90A4AE),
                            )
                            Text(
                                text = if (appItem.allowCloudFallback) "Cloud Fallback: Allowed" else "Cloud Fallback: Disabled",
                                fontSize = 11.sp,
                                color = if (appItem.allowCloudFallback) Color(0xFF80D8FF) else Color(0xFF78909C),
                            )
                        }
                    }
                }
            }
        }
    }
}
