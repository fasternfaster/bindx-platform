package org.bindx.runtime.ui.inspector

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
) {
    val context = LocalContext.current
    var navState by remember { mutableStateOf<InspectorNav>(InspectorNav.Apps) }
    var hideThinkingTraces by remember { mutableStateOf(false) }
    var hideSystemPrompts by remember { mutableStateOf(false) }
    var hideVoiceModalities by remember { mutableStateOf(true) } // default: text-first, voice details off
    var hideNonTurnStt by remember { mutableStateOf(false) } // default show barge-confirm / silence rows
    var showRawTokens by remember { mutableStateOf(false) } // default formatting ON (INSP-01.2.6)
    var showImages by remember { mutableStateOf(true) } // INSP-01.2.2: off = compact thumbnail bars
    var appSort by remember { mutableStateOf(AppSessionsSort.Latest) }
    var menuExpanded by remember { mutableStateOf(false) }
    var confirmingClearAll by remember { mutableStateOf(false) }

    val appRollups = remember(auditLogs) {
        groupAuditLogs(auditLogs)
    }
    val sortedAppRollups = remember(appRollups, appSort) {
        sortAppRollups(appRollups, appSort)
    }
    val auditActions = rememberInspectorAuditActions()

    // INSP-01.3.1 Task 4: system back walks Transcript -> Sessions -> App Sessions
    // instead of leaving the Manager dashboard. Disabled on Apps so outer back still works.
    BackHandler(enabled = navState !is InspectorNav.Apps) {
        inspectorNavBackStep(navState)?.let { navState = it }
    }

    // After audit clear / prune, stay on a deleted session shows an empty transcript.
    // Fall back to Apps so the latest TEXT_LLM conversation is reachable.
    LaunchedEffect(appRollups, navState) {
        when (val nav = navState) {
            is InspectorNav.Sessions -> {
                if (appRollups.none { it.packageName == nav.packageName }) {
                    navState = InspectorNav.Apps
                }
            }

            is InspectorNav.Transcript -> {
                val app = appRollups.firstOrNull { it.packageName == nav.packageName }
                if (app == null) {
                    navState = InspectorNav.Apps
                } else if (app.sessions.none { it.sessionId == nav.sessionId }) {
                    navState = InspectorNav.Sessions(nav.packageName, nav.appName)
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
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                val onAppsLevel = navState is InspectorNav.Apps

                if (onAppsLevel) {
                    // Level 1 header: App Sessions + overflow (Clear all / Sort by). Not collapsible.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                                    text = "App Sessions",
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                )
                                val totalSessions = sortedAppRollups.sumOf { it.sessions.size }
                                val sessionsLabel = if (totalSessions == 1) "session" else "sessions"
                                val appsLabel = if (sortedAppRollups.size == 1) "app" else "apps"
                                Text(
                                    text = "$totalSessions $sessionsLabel across ${sortedAppRollups.size} $appsLabel",
                                    fontSize = 11.sp,
                                    color = Color(0xFF90A4AE),
                                )
                            }
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "App Sessions menu",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Clear all") },
                                    enabled = auditActions != null && auditLogs.isNotEmpty(),
                                    onClick = {
                                        menuExpanded = false
                                        confirmingClearAll = true
                                    },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "Sort by",
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF90A4AE),
                                        )
                                    },
                                    onClick = {},
                                    enabled = false,
                                )
                                AppSessionsSort.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                RadioButton(
                                                    selected = appSort == option,
                                                    onClick = null,
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(option.label)
                                            }
                                        },
                                        onClick = {
                                            appSort = option
                                            menuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = Color(0xFF253140))
                    Spacer(modifier = Modifier.height(10.dp))
                }

                if (sortedAppRollups.isEmpty()) {
                    Text(
                        text = "No conversation activity recorded yet. Inferences from spoke apps will be logged here.",
                        fontSize = 12.sp,
                        color = Color.Gray,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    when (val nav = navState) {
                        is InspectorNav.Apps -> {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                ConversationInspectorAppsPane(
                                    appRollups = sortedAppRollups,
                                    onOpenSessions = { packageName, appName ->
                                        navState = InspectorNav.Sessions(packageName, appName)
                                    },
                                )
                            }
                        }

                        is InspectorNav.Sessions -> {
                            val targetApp = sortedAppRollups.firstOrNull { it.packageName == nav.packageName }
                            val sessions = targetApp?.sessions ?: emptyList()
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                ConversationInspectorSessionsPane(
                                    context = context,
                                    packageName = nav.packageName,
                                    appName = nav.appName,
                                    sessions = sessions,
                                    onOpenTranscript = { sessionId ->
                                        navState = InspectorNav.Transcript(nav.packageName, nav.appName, sessionId)
                                    },
                                    onBackToApps = { navState = InspectorNav.Apps },
                                )
                            }
                        }

                        is InspectorNav.Transcript -> {
                            val targetApp = sortedAppRollups.firstOrNull { it.packageName == nav.packageName }
                            val session = targetApp?.sessions?.firstOrNull { it.sessionId == nav.sessionId }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                if (session == null) {
                                    Text(
                                        text = "Session no longer available.",
                                        fontSize = 12.sp,
                                        color = Color.Gray,
                                    )
                                } else {
                                    ConversationInspectorTranscriptPane(
                                        context = context,
                                        session = session,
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
                                        onBackToSessions = {
                                            navState = InspectorNav.Sessions(nav.packageName, nav.appName)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (confirmingClearAll) {
            AlertDialog(
                onDismissRequest = { confirmingClearAll = false },
                title = { Text("Delete all Inspector history?") },
                text = {
                    Text(
                        "Removes every recorded session, message and attached voice/image file from BindX Inspector. Models, settings and Spoke app chats are not affected.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmingClearAll = false
                            auditActions?.clearAll()
                            navState = InspectorNav.Apps
                        },
                    ) { Text("Delete", color = Color(0xFFEF5350)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmingClearAll = false }) { Text("Cancel") }
                },
            )
        }
    }
}

private val AppSessionsSort.label: String
    get() =
        when (this) {
            AppSessionsSort.Latest -> "Latest"
            AppSessionsSort.Alphabetic -> "Alphabetic"
            AppSessionsSort.MessageCount -> "# messages"
            AppSessionsSort.TokenCount -> "# tokens"
        }

/** One step up the Inspector drill: Transcript -> Sessions -> Apps. Null on Apps (caller disables BackHandler). */
internal fun inspectorNavBackStep(nav: InspectorNav): InspectorNav? = when (nav) {
    is InspectorNav.Transcript -> InspectorNav.Sessions(nav.packageName, nav.appName)
    is InspectorNav.Sessions -> InspectorNav.Apps
    is InspectorNav.Apps -> null
}

internal fun sortAppRollups(
    rollups: List<AppAuditRollup>,
    sort: AppSessionsSort,
): List<AppAuditRollup> = when (sort) {
    AppSessionsSort.Latest -> rollups.sortedByDescending { it.lastUsedTimestamp }
    AppSessionsSort.Alphabetic -> rollups.sortedBy { it.appName.lowercase() }
    AppSessionsSort.MessageCount -> rollups.sortedByDescending { it.messageCount }
    AppSessionsSort.TokenCount -> rollups.sortedByDescending { it.totalTokens }
}
