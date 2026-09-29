package org.bindx.runtime.ui.inspector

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
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.ui.components.AppIconImage

@Composable
internal fun ConversationInspectorAppsPane(
    appRollups: List<AppAuditRollup>,
    onOpenSessions: (packageName: String, appName: String) -> Unit,
) {
    // LEVEL 1: List of Applications (Tree / Table)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Connected Applications (${appRollups.size})",
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = Color(0xFF80D8FF),
        )
        Text(
            text = "Sorted by most recent",
            fontSize = 10.sp,
            color = Color(0xFF78909C),
        )
    }
    Spacer(modifier = Modifier.height(8.dp))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (appItem in appRollups) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF121922)),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF222E3C)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onOpenSessions(appItem.packageName, appItem.appName)
                    },
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIconImage(packageName = appItem.packageName, modifier = Modifier.size(38.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = appItem.appName,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = formatRelativeTime(appItem.lastUsedTimestamp),
                                fontSize = 10.sp,
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Text(
                            text = appItem.packageName,
                            fontSize = 10.sp,
                            color = Color(0xFF78909C),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF18283A),
                            ) {
                                Text(
                                    text = "💬 ${appItem.sessionCount} session${if (appItem.sessionCount == 1) "" else "s"}",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80D8FF),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF1A2E22),
                            ) {
                                Text(
                                    text = "📨 ${appItem.messageCount} msg${if (appItem.messageCount == 1) "" else "s"}",
                                    fontSize = 10.sp,
                                    color = Color(0xFF00E676),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF262035),
                            ) {
                                Text(
                                    text = "⚡ ${appItem.totalTokens} tok",
                                    fontSize = 10.sp,
                                    color = Color(0xFFB388FF),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForwardIos,
                        contentDescription = "View Sessions",
                        tint = Color(0xFF78909C),
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}
