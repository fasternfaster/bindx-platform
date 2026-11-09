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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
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
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.CompactSwitch

@Composable
internal fun ConversationInspectorAppsPane(
    apps: List<InspectorAppEntry>,
    auditControlsReady: Boolean,
    onOpenSessions: (packageName: String, appName: String) -> Unit,
    onAuditEnabledChange: (packageName: String, enabled: Boolean) -> Unit,
) {
    // LEVEL 1: App cards (icon, name, session/message/token badges, audit switch).
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(end = 30.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (appItem in apps) {
            val sessions = appItem.rollup?.sessionCount ?: 0
            val messages = appItem.rollup?.messageCount ?: 0
            val tokens = appItem.rollup?.totalTokens ?: 0L
            val lastUsed = appItem.rollup?.lastUsedTimestamp ?: 0L
            val auditing = auditControlsReady && appItem.auditEnabled
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF121922)),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF222E3C)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIconImage(packageName = appItem.packageName, modifier = Modifier.size(38.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenSessions(appItem.packageName, appItem.appName) },
                        ) {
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
                                if (lastUsed > 0L) {
                                    Text(
                                        text = formatRelativeTime(lastUsed),
                                        fontSize = 10.sp,
                                        color = Color(0xFF80D8FF),
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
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
                                    val sessLabel = if (sessions == 1) "session" else "sessions"
                                    Text(
                                        text = "💬 $sessions $sessLabel",
                                        fontSize = 10.sp,
                                        color = Color(0xFF80D8FF),
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF1A2E22),
                                ) {
                                    val msgLabel = if (messages == 1) "msg" else "msgs"
                                    Text(
                                        text = "📨 $messages $msgLabel",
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
                                        text = "⚡ $tokens tok",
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
                            modifier = Modifier
                                .size(12.dp)
                                .clickable { onOpenSessions(appItem.packageName, appItem.appName) },
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = Color(0xFF253140))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (auditing) "Auditing" else "Audit off",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (auditing) Color(0xFF80D8FF) else Color(0xFF90A4AE),
                        )
                        CompactSwitch(
                            checked = auditing,
                            enabled = auditControlsReady,
                            onCheckedChange = { onAuditEnabledChange(appItem.packageName, it) },
                        )
                    }
                }
            }
        }
    }
}
