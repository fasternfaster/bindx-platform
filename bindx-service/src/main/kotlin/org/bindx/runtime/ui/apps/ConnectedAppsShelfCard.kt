package org.bindx.runtime.ui.apps

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.ui.components.AppIconImage

@Composable
fun ConnectedAppsShelfCard(
    apps: List<AuthorizedApp>,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpenManageScreen: () -> Unit,
    onManageApp: (AuthorizedApp) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF2C3847)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header Row: Title + "Manage Apps →" Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Apps,
                        contentDescription = null,
                        tint = Color(0xFF80D8FF),
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connected Applications (${apps.size})",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 15.sp,
                    )
                }
                TextButton(
                    onClick = onOpenManageScreen,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Manage Apps →",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF80D8FF),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (apps.isEmpty()) {
                Text(
                    "No connected apps yet. Spoke apps will appear here.",
                    fontSize = 12.sp,
                    color = Color(0xFF888888),
                )
            } else {
                // Actual App Icons Grid: 4 columns per row
                // Default: up to 3 rows (up to 12 apps)
                // When expanded: all rows (app drawer mode)
                val chunked = apps.chunked(4)
                val displayRows = if (isExpanded) chunked else chunked.take(3)

                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    for (row in displayRows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.Top,
                        ) {
                            for (appItem in row) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .width(68.dp)
                                        .clickable { onManageApp(appItem) },
                                ) {
                                    Box(contentAlignment = Alignment.TopEnd) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = Color(0xFF24303F),
                                            border = BorderStroke(
                                                1.dp,
                                                if (appItem.isBlocked) Color(0xFFFF5252) else Color(0xFF37474F),
                                            ),
                                            modifier = Modifier.size(52.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                AppIconImage(
                                                    packageName = appItem.packageName,
                                                    modifier = Modifier.size(36.dp),
                                                )
                                            }
                                        }

                                        // Status dot (green = authorized, red = blocked)
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .offset(x = 2.dp, y = (-2).dp)
                                                .background(
                                                    color = if (appItem.isBlocked) Color(0xFFFF5252) else Color(0xFF00E676),
                                                    shape = RoundedCornerShape(5.dp),
                                                ),
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = appItem.appName,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            // Fill remaining empty spots in row if less than 4
                            for (emptyIndex in 0 until (4 - row.size)) {
                                Spacer(modifier = Modifier.width(68.dp))
                            }
                        }
                    }
                }

                if (apps.size > 12) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleExpand() }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isExpanded) "Collapse App Drawer" else "Expand App Drawer (${apps.size - 12} more)",
                            fontSize = 11.sp,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Icon(
                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = Color(0xFF253140))
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenManageScreen() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Tap any icon to edit permissions, or open Manage Connected Apps →",
                        fontSize = 11.sp,
                        color = Color(0xFF90A4AE),
                    )
                }
            }
        }
    }
}
