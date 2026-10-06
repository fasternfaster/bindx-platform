package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.InferenceAuditLog

@Composable
fun ConversationInspectorTreeCard(
    auditLogs: List<InferenceAuditLog>,
    defaultExpanded: Boolean = true,
) {
    val context = LocalContext.current
    var isExpanded by remember { mutableStateOf(defaultExpanded) }
    var navState by remember { mutableStateOf<InspectorNav>(InspectorNav.Apps) }
    var hideThinkingTraces by remember { mutableStateOf(false) }
    var hideSystemPrompts by remember { mutableStateOf(false) }
    var hideVoiceModalities by remember { mutableStateOf(true) } // default: text-first, voice details off
    var hideNonTurnStt by remember { mutableStateOf(false) } // default show barge-confirm / silence rows
    var showRawTokens by remember { mutableStateOf(false) } // default formatting ON (SPOKE-03.2.6)
    var showImages by remember { mutableStateOf(true) } // SPOKE-03.2.2: off = compact thumbnail bars

    val appRollups = remember(auditLogs) {
        groupAuditLogs(auditLogs)
    }
    val auditActions = rememberInspectorAuditActions()

    // After audit clear / prune, stay on a deleted session shows an empty transcript.
    // Fall back to Apps so the latest TEXT_LLM conversation is reachable.
    LaunchedEffect(appRollups, navState) {
        when (val nav = navState) {
            is InspectorNav.Sessions -> {
                if (appRollups.none { it.packageName == nav.packageName }) {
                    navState = InspectorNav.Apps
                }
            }

            else -> Unit
        }
    }

    CompositionLocalProvider(LocalInspectorAuditActions provides auditActions) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF18202A)),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF2C3847)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header: Always visible, shows rolled up count and expand toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { isExpanded = !isExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF1E2E44),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Forum,
                                contentDescription = null,
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Conversation Inspector",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                        val totalSessions = appRollups.sumOf { it.sessions.size }
                        Text(
                            text = "$totalSessions session${if (totalSessions == 1) "" else "s"} across ${appRollups.size} app${if (appRollups.size == 1) "" else "s"}",
                            fontSize = 11.sp,
                            color = Color(0xFF90A4AE),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (auditActions != null && auditLogs.isNotEmpty()) {
                        InspectorDeleteButton(
                            contentDescription = "Delete all Inspector history",
                            confirmTitle = "Delete all Inspector history?",
                            confirmText = "Removes every recorded session, message and attached voice/image file from BindX Inspector. Models, settings and Spoke app chats are not affected.",
                            onConfirm = {
                                auditActions.clearAll()
                                navState = InspectorNav.Apps
                            },
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Icon(
                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (isExpanded) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = Color(0xFF253140))
                Spacer(modifier = Modifier.height(10.dp))

                if (appRollups.isEmpty()) {
                    Text(
                        text = "No conversation activity recorded yet. Inferences from spoke apps will be logged here.",
                        fontSize = 12.sp,
                        color = Color.Gray,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    when (val nav = navState) {
                        is InspectorNav.Apps -> {
                            ConversationInspectorAppsPane(
                                appRollups = appRollups,
                                onOpenSessions = { packageName, appName ->
                                    navState = InspectorNav.Sessions(packageName, appName)
                                },
                            )
                        }

                        is InspectorNav.Sessions -> {
                            val targetApp = appRollups.firstOrNull { it.packageName == nav.packageName }
                            val sessions = targetApp?.sessions ?: emptyList()
                            ConversationInspectorSessionsPane(
                                context = context,
                                packageName = nav.packageName,
                                appName = nav.appName,
                                sessions = sessions,
                                hideThinkingTraces = hideThinkingTraces,
                                onHideThinkingTracesChange = { hideThinkingTraces = it },
                                hideSystemPrompts = hideSystemPrompts,
                                onHideSystemPromptsChange = { hideSystemPrompts = it },
                                hideVoiceModalities = hideVoiceModalities,
                                onHideVoiceModalitiesChange = { hideVoiceModalities = it },
                                hideNonTurnStt = hideNonTurnStt,
                                onHideNonTurnSttChange = { hideNonTurnStt = it },
                                showRawTokens = showRawTokens,
                                onShowRawTokensChange = { showRawTokens = it },
                                showImages = showImages,
                                onShowImagesChange = { showImages = it },
                                onBackToApps = { navState = InspectorNav.Apps },
                            )
                        }
                    }
                }
            }
        }
    }
    }
}
