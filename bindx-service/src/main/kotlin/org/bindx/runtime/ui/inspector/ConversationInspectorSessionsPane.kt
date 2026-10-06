package org.bindx.runtime.ui.inspector

import android.content.Context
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.ui.components.AppIconImage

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
    // LEVEL 2: List of Sessions for Selected App (Individually Collapsible)
    val expandedSessionIds = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(sessions) {
        if (sessions.isNotEmpty() && expandedSessionIds.isEmpty()) {
            expandedSessionIds[sessions.first().sessionId] = true
        }
    }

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
                contentDescription = "Back to Apps",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        AppIconImage(packageName = packageName, modifier = Modifier.size(28.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column {
            Text(
                text = appName,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontSize = 14.sp,
            )
            Text(
                text = "${sessions.size} Sessions recorded • Tap to expand",
                fontSize = 11.sp,
                color = Color(0xFF80D8FF),
            )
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

    if (sessions.isEmpty()) {
        Text("No sessions found for this application.", fontSize = 12.sp, color = Color.Gray)
    } else {
        InspectorConversationalSelection {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (sess in sessions) {
                    val isSessExpanded = expandedSessionIds[sess.sessionId] == true
                    val sessionTime = formatDateTime(sess.startTimestamp)
                    val sessionHeaderLabel = "Session: ${sess.sessionTitle} (ID: ${sess.sessionId.take(8)}, $sessionTime)"

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF121922)),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF222E3C)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            // Session Header Row (Clickable expand toggle)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedSessionIds[sess.sessionId] = !isSessExpanded
                                    },
                                verticalAlignment = if (isSessExpanded) Alignment.Top else Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (isSessExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (isSessExpanded) "Collapse" else "Expand",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .then(if (isSessExpanded) Modifier.padding(top = 2.dp) else Modifier),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = if (isSessExpanded) Alignment.Top else Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = if (isSessExpanded) sess.sessionTitle else sess.promptPreview,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            maxLines = if (isSessExpanded) Int.MAX_VALUE else 1,
                                            overflow = if (isSessExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = Color(0xFF1B3828),
                                            modifier = if (isSessExpanded) Modifier.padding(top = 2.dp) else Modifier,
                                        ) {
                                            Text(
                                                text = "${sess.messageCount} msg${if (sess.messageCount == 1) "" else "s"}",
                                                fontSize = 9.sp,
                                                color = Color(0xFF00E676),
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "ID: ${sess.sessionId.take(8)} • 🕒 $sessionTime • ⚡ ${sess.totalTokens} tok",
                                        fontSize = 10.sp,
                                        color = Color(0xFF90A4AE),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))

                                // Single copy button per session
                                IconButton(
                                    onClick = {
                                        copyInspectorTranscript(
                                            context = context,
                                            logs = sess.logs,
                                            sessionTitle = sess.sessionTitle,
                                            sessionId = sess.sessionId,
                                            startTimestamp = sess.startTimestamp,
                                        )
                                    },
                                    modifier = Modifier
                                        .size(32.dp)
                                        .then(if (isSessExpanded) Modifier.padding(top = 2.dp) else Modifier),
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Copy session transcript",
                                        tint = Color(0xFF80D8FF),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                val auditActions = LocalInspectorAuditActions.current
                                if (auditActions != null) {
                                    InspectorDeleteButton(
                                        contentDescription = "Delete session from Inspector",
                                        confirmTitle = "Delete session?",
                                        confirmText = "Removes all ${sess.messageCount} recorded message${if (sess.messageCount == 1) "" else "s"} of \"${sess.promptPreview}\" and their voice/image files from BindX Inspector.",
                                        onConfirm = { auditActions.deleteLogs(sess.logs) },
                                        modifier = if (isSessExpanded) Modifier.padding(top = 2.dp) else Modifier,
                                        buttonSize = 32.dp,
                                    )
                                }
                            }

                            // Expanded Session Turns
                            if (isSessExpanded) {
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
                }
            }
        }
    }
}
