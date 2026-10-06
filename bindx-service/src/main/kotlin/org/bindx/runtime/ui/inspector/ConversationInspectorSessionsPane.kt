package org.bindx.runtime.ui.inspector

import android.content.Context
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.ui.components.AppIconImage

private const val PIN_PREFS = "inspector_session_pins"
private const val PIN_KEY = "pinned_session_ids"

@Composable
internal fun ConversationInspectorSessionsPane(
    context: Context,
    packageName: String,
    appName: String,
    sessions: List<SessionAuditRollup>,
    hideThinkingTraces: Boolean,
    onHideThinkingTracesChange: (Boolean) -> Unit,
    hideSystemPrompts: Boolean,
    onHideSystemPromptsChange: (Boolean) -> Unit,
    hideVoiceModalities: Boolean,
    onHideVoiceModalitiesChange: (Boolean) -> Unit,
    hideNonTurnStt: Boolean,
    onHideNonTurnSttChange: (Boolean) -> Unit,
    showRawTokens: Boolean = false,
    onShowRawTokensChange: (Boolean) -> Unit = {},
    showImages: Boolean = true,
    onShowImagesChange: (Boolean) -> Unit = {},
    onBackToApps: () -> Unit,
) {
    // LEVEL 2: Sessions list for selected app (Sprint 9 Task 2).
    // Transcript expand remains until Task 3 drill navigation.
    val expandedSessionIds = remember { mutableStateMapOf<String, Boolean>() }
    val auditActions = LocalInspectorAuditActions.current
    var headerMenuExpanded by remember { mutableStateOf(false) }
    var confirmingClearApp by remember { mutableStateOf(false) }
    val appContext = LocalContext.current.applicationContext
    var pinnedIds by remember {
        mutableStateOf(loadPinnedSessionIds(appContext))
    }

    LaunchedEffect(sessions) {
        if (sessions.isNotEmpty() && expandedSessionIds.isEmpty()) {
            expandedSessionIds[sessions.first().sessionId] = true
        }
    }

    val orderedSessions = remember(sessions, pinnedIds) {
        sessions.sortedWith(
            compareByDescending<SessionAuditRollup> { it.sessionId in pinnedIds }
                .thenByDescending { it.lastTimestamp },
        )
    }

    // Fixed header: back + app name · session count + overflow (clear app).
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBackToApps,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back to App Sessions",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        AppIconImage(packageName = packageName, modifier = Modifier.size(28.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = appName,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val countLabel = if (sessions.size == 1) "1 session" else "${sessions.size} sessions"
            Text(
                text = countLabel,
                fontSize = 11.sp,
                color = Color(0xFF80D8FF),
            )
        }
        Box {
            IconButton(
                onClick = { headerMenuExpanded = true },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "Sessions menu",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = headerMenuExpanded,
                onDismissRequest = { headerMenuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Clear app") },
                    enabled = auditActions != null && sessions.isNotEmpty(),
                    onClick = {
                        headerMenuExpanded = false
                        confirmingClearApp = true
                    },
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    InspectorReadabilityFilters(
        hideThinkingTraces = hideThinkingTraces,
        onHideThinkingTracesChange = onHideThinkingTracesChange,
        hideSystemPrompts = hideSystemPrompts,
        onHideSystemPromptsChange = onHideSystemPromptsChange,
        hideVoiceModalities = hideVoiceModalities,
        onHideVoiceModalitiesChange = onHideVoiceModalitiesChange,
        hideNonTurnStt = hideNonTurnStt,
        onHideNonTurnSttChange = onHideNonTurnSttChange,
        showRawTokens = showRawTokens,
        onShowRawTokensChange = onShowRawTokensChange,
        showImages = showImages,
        onShowImagesChange = onShowImagesChange,
    )

    Spacer(modifier = Modifier.height(10.dp))

    if (orderedSessions.isEmpty()) {
        Text("No sessions found for this application.", fontSize = 12.sp, color = Color.Gray)
    } else {
        InspectorConversationalSelection {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (sess in orderedSessions) {
                    val isSessExpanded = expandedSessionIds[sess.sessionId] == true
                    val sessionTime = formatDateTime(sess.startTimestamp)
                    val sessionHeaderLabel =
                        "Session: ${sess.sessionTitle} (ID: ${sess.sessionId.take(8)}, $sessionTime)"
                    val isPinned = sess.sessionId in pinnedIds

                    SessionCard(
                        sess = sess,
                        isExpanded = isSessExpanded,
                        isPinned = isPinned,
                        sessionTime = sessionTime,
                        sessionHeaderLabel = sessionHeaderLabel,
                        context = context,
                        hideThinkingTraces = hideThinkingTraces,
                        hideSystemPrompts = hideSystemPrompts,
                        hideVoiceModalities = hideVoiceModalities,
                        hideNonTurnStt = hideNonTurnStt,
                        showRawTokens = showRawTokens,
                        showImages = showImages,
                        onToggleExpand = {
                            expandedSessionIds[sess.sessionId] = !isSessExpanded
                        },
                        onTogglePin = {
                            pinnedIds = togglePinnedSessionId(appContext, pinnedIds, sess.sessionId)
                        },
                    )
                }
            }
        }
    }

    if (confirmingClearApp) {
        val allLogs = sessions.flatMap { it.logs }
        AlertDialog(
            onDismissRequest = { confirmingClearApp = false },
            title = { Text("Clear app history?") },
            text = {
                Text(
                    "Removes all ${sessions.size} session${if (sessions.size == 1) "" else "s"} for \"$appName\" and their voice/image files from BindX Inspector.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingClearApp = false
                        auditActions?.deleteLogs(allLogs)
                        onBackToApps()
                    },
                ) { Text("Delete", color = Color(0xFFEF5350)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClearApp = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SessionCard(
    sess: SessionAuditRollup,
    isExpanded: Boolean,
    isPinned: Boolean,
    sessionTime: String,
    sessionHeaderLabel: String,
    context: Context,
    hideThinkingTraces: Boolean,
    hideSystemPrompts: Boolean,
    hideVoiceModalities: Boolean,
    hideNonTurnStt: Boolean,
    showRawTokens: Boolean,
    showImages: Boolean,
    onToggleExpand: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val auditActions = LocalInspectorAuditActions.current
    var cardMenuExpanded by remember(sess.sessionId) { mutableStateOf(false) }
    var confirmingDelete by remember(sess.sessionId) { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF121922)),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFF222E3C)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = if (isExpanded) Alignment.Top else Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isPinned) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "Pinned",
                                tint = Color(0xFFB388FF),
                                modifier = Modifier
                                    .size(14.dp)
                                    .padding(end = 4.dp),
                            )
                        }
                        Text(
                            text = if (isExpanded) sess.sessionTitle else sess.promptPreview,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            fontSize = 13.sp,
                            maxLines = if (isExpanded) Int.MAX_VALUE else 1,
                            overflow = if (isExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "ID: ${sess.sessionId.take(8)} · $sessionTime · ${sess.totalTokens} tok · ${sess.messageCount} msg${if (sess.messageCount == 1) "" else "s"}",
                        fontSize = 10.sp,
                        color = Color(0xFF90A4AE),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Box {
                    IconButton(
                        onClick = { cardMenuExpanded = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Session actions",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = cardMenuExpanded,
                        onDismissRequest = { cardMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Copy") },
                            onClick = {
                                cardMenuExpanded = false
                                copyInspectorTranscript(
                                    context = context,
                                    logs = sess.logs,
                                    sessionTitle = sess.sessionTitle,
                                    sessionId = sess.sessionId,
                                    startTimestamp = sess.startTimestamp,
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (isPinned) "Unpin" else "Pin to top") },
                            onClick = {
                                cardMenuExpanded = false
                                onTogglePin()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            enabled = auditActions != null,
                            onClick = {
                                cardMenuExpanded = false
                                confirmingDelete = true
                            },
                        )
                    }
                }
            }

            if (isExpanded) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = Color(0xFF1E2836))
                Spacer(modifier = Modifier.height(8.dp))

                InspectorSessionTurnList(
                    logs = sess.logs,
                    sessionId = sess.sessionId,
                    sessionHeader = sessionHeaderLabel,
                    hideThinkingTraces = hideThinkingTraces,
                    hideSystemPrompts = hideSystemPrompts,
                    hideVoiceModalities = hideVoiceModalities,
                    hideNonTurnStt = hideNonTurnStt,
                    showRawTokens = showRawTokens,
                    showImages = showImages,
                    spacedBy = 10.dp,
                )
            }
        }
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("Delete session?") },
            text = {
                Text(
                    "Removes all ${sess.messageCount} recorded message${if (sess.messageCount == 1) "" else "s"} of \"${sess.promptPreview}\" and their voice/image files from BindX Inspector.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDelete = false
                        auditActions?.deleteLogs(sess.logs)
                    },
                ) { Text("Delete", color = Color(0xFFEF5350)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text("Cancel") }
            },
        )
    }
}

private fun loadPinnedSessionIds(context: Context): Set<String> {
    val prefs = context.getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE)
    return prefs.getStringSet(PIN_KEY, emptySet())?.toSet() ?: emptySet()
}

private fun togglePinnedSessionId(
    context: Context,
    current: Set<String>,
    sessionId: String,
): Set<String> {
    val next = if (sessionId in current) current - sessionId else current + sessionId
    context.getSharedPreferences(PIN_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putStringSet(PIN_KEY, next)
        .apply()
    return next
}
