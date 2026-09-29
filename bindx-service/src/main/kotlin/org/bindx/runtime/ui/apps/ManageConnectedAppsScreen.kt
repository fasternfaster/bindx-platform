package org.bindx.runtime.ui.apps

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ManageConnectedAppsScreen(
    apps: List<AuthorizedApp>,
    onBack: () -> Unit,
    onManageApp: (AuthorizedApp) -> Unit,
    onRevokeApp: (AuthorizedApp) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Manage Connected Apps", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 18.sp)
                        Text("${apps.size} application${if (apps.size == 1) "" else "s"} integrated with on-device AI", fontSize = 11.sp, color = Color(0xFF80D8FF))
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF141A22)),
            )
        },
        containerColor = Color(0xFF0F141C),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF2C3847)),
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(24.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            "Control which applications have access to on-device LLM, Vision, TTS, and STT inference engines. You retain full authority to block apps, set token quotas, or allow cloud fallback.",
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }

            if (apps.isEmpty()) {
                item {
                    Text(
                        "No applications connected yet.",
                        color = Color.Gray,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                items(apps) { appItem ->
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
                                AppIconImage(packageName = appItem.packageName, modifier = Modifier.size(44.dp))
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
                            Text("Allowed Modalities:", fontSize = 11.sp, color = Color(0xFFB0BEC5), fontWeight = FontWeight.Medium)
                            Spacer(modifier = Modifier.height(4.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (mod in appItem.allowedModalities.split(",").filter { it.isNotBlank() }) {
                                    ModalityChip(modality = mod.trim(), compact = true)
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
}
