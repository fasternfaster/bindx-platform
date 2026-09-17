package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.ui.components.AppIconImage

@Composable
fun ConversationInspectorTreeCard(
    auditLogs: List<InferenceAuditLog>,
    defaultExpanded: Boolean = true
) {
    var isExpanded by remember { mutableStateOf(defaultExpanded) }
    var navState by remember { mutableStateOf<InspectorNav>(InspectorNav.Apps) }
    var hideThinkingTraces by remember { mutableStateOf(false) }
    var hideSystemPrompts by remember { mutableStateOf(false) }
    var hideVoiceModalities by remember { mutableStateOf(true) } // default: text-first, voice details off

    val appRollups = remember(auditLogs) {
        groupAuditLogs(auditLogs)
    }

    // After audit clear / prune, stay on a deleted session shows an empty transcript.
    // Fall back to Apps (or Sessions) so the latest TEXT_LLM conversation is reachable.
    LaunchedEffect(appRollups, navState) {
        when (val nav = navState) {
            is InspectorNav.Transcript -> {
                val app = appRollups.firstOrNull { it.packageName == nav.packageName }
                val sess = app?.sessions?.firstOrNull { it.sessionId == nav.sessionId }
                when {
                    app == null -> navState = InspectorNav.Apps
                    sess == null -> navState = InspectorNav.Sessions(nav.packageName, nav.appName)
                }
            }
            is InspectorNav.Sessions -> {
                if (appRollups.none { it.packageName == nav.packageName }) {
                    navState = InspectorNav.Apps
                }
            }
            else -> Unit
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF18202A)),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF2C3847)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header: Always visible, shows rolled up count and expand toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { isExpanded = !isExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF1E2E44),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Forum,
                                contentDescription = null,
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Conversation Inspector",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "${auditLogs.size} messages across ${appRollups.size} app${if (appRollups.size == 1) "" else "s"}",
                            fontSize = 11.sp,
                            color = Color(0xFF90A4AE)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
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
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    when (val nav = navState) {
                        is InspectorNav.Apps -> {
                            // LEVEL 1: List of Applications (Tree / Table)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Connected Applications (${appRollups.size})",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = Color(0xFF80D8FF)
                                )
                                Text(
                                    text = "Sorted by most recent",
                                    fontSize = 10.sp,
                                    color = Color(0xFF78909C)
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
                                                navState = InspectorNav.Sessions(appItem.packageName, appItem.appName)
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            AppIconImage(packageName = appItem.packageName, modifier = Modifier.size(38.dp))
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = appItem.appName,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color.White,
                                                        fontSize = 13.sp
                                                    )
                                                    Text(
                                                        text = formatRelativeTime(appItem.lastUsedTimestamp),
                                                        fontSize = 10.sp,
                                                        color = Color(0xFF80D8FF),
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                Text(
                                                    text = appItem.packageName,
                                                    fontSize = 10.sp,
                                                    color = Color(0xFF78909C),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = Color(0xFF18283A)
                                                    ) {
                                                        Text(
                                                            text = "ðŸ’¬ ${appItem.sessionCount} session${if (appItem.sessionCount == 1) "" else "s"}",
                                                            fontSize = 10.sp,
                                                            color = Color(0xFF80D8FF),
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = Color(0xFF1A2E22)
                                                    ) {
                                                        Text(
                                                            text = "ðŸ“¨ ${appItem.messageCount} msg${if (appItem.messageCount == 1) "" else "s"}",
                                                            fontSize = 10.sp,
                                                            color = Color(0xFF00E676),
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = Color(0xFF262035)
                                                    ) {
                                                        Text(
                                                            text = "âš¡ ${appItem.totalTokens} tok",
                                                            fontSize = 10.sp,
                                                            color = Color(0xFFB388FF),
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                Icons.AutoMirrored.Filled.ArrowForwardIos,
                                                contentDescription = "View Sessions",
                                                tint = Color(0xFF78909C),
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        is InspectorNav.Sessions -> {
                            // LEVEL 2: List of Sessions for Selected App
                            val targetApp = appRollups.firstOrNull { it.packageName == nav.packageName }
                            val sessions = targetApp?.sessions ?: emptyList()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { navState = InspectorNav.Apps },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back to Apps",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                AppIconImage(packageName = nav.packageName, modifier = Modifier.size(28.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = nav.appName,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "${sessions.size} Sessions recorded â€¢ Tap to view chat",
                                        fontSize = 11.sp,
                                        color = Color(0xFF80D8FF)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))

                            if (sessions.isEmpty()) {
                                Text("No sessions found for this application.", fontSize = 12.sp, color = Color.Gray)
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (sess in sessions) {
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = Color(0xFF121922)),
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, Color(0xFF222E3C)),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    navState = InspectorNav.Transcript(sess.sessionId, nav.packageName, nav.appName)
                                                }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = sess.promptPreview,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = Color.White,
                                                            fontSize = 12.sp,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Surface(
                                                            shape = RoundedCornerShape(4.dp),
                                                            color = Color(0xFF1B3828)
                                                        ) {
                                                            Text(
                                                                text = "${sess.messageCount} msg${if (sess.messageCount == 1) "" else "s"}",
                                                                fontSize = 10.sp,
                                                                color = Color(0xFF00E676),
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = "ðŸ•’ ${formatDateTime(sess.lastTimestamp)}",
                                                            fontSize = 10.sp,
                                                            color = Color(0xFF90A4AE)
                                                        )
                                                        Text(
                                                            text = "âš¡ ${sess.totalTokens} tok",
                                                            fontSize = 10.sp,
                                                            color = Color(0xFF80D8FF)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Icon(
                                                    Icons.AutoMirrored.Filled.ArrowForwardIos,
                                                    contentDescription = "Open Transcript",
                                                    tint = Color(0xFF78909C),
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        is InspectorNav.Transcript -> {
                            // LEVEL 3: Normal Chat Conversation (Nothing Hidden)
                            val targetApp = appRollups.firstOrNull { it.packageName == nav.packageName }
                            val targetSession = targetApp?.sessions?.firstOrNull { it.sessionId == nav.sessionId }
                            val sessionLogs = targetSession?.logs ?: emptyList()

                            // Breadcrumb header with Back button
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { navState = InspectorNav.Sessions(nav.packageName, nav.appName) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back to Sessions",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                AppIconImage(packageName = nav.packageName, modifier = Modifier.size(28.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${nav.appName} â€¢ Chat Transcript",
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        text = "${sessionLogs.size} audit rows â€¢ chat view",
                                        fontSize = 10.sp,
                                        color = Color(0xFF00E676)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Readability toggles â€” selected = hide that layer (same for all three).
                            Text(
                                text = "Filters â€” tap to hide Think traces, System prompts, or Voice details",
                                fontSize = 10.sp,
                                color = Color(0xFF78909C),
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = hideThinkingTraces,
                                    onClick = { hideThinkingTraces = !hideThinkingTraces },
                                    label = { Text("Think", fontSize = 10.sp, maxLines = 1) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Psychology,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Color(0xFF121922),
                                        labelColor = Color(0xFF90A4AE),
                                        iconColor = Color(0xFF90A4AE),
                                        selectedContainerColor = Color(0xFF1E2830),
                                        selectedLabelColor = Color(0xFFFFD54F),
                                        selectedLeadingIconColor = Color(0xFFFFD54F)
                                    )
                                )
                                FilterChip(
                                    selected = hideSystemPrompts,
                                    onClick = { hideSystemPrompts = !hideSystemPrompts },
                                    label = { Text("System", fontSize = 10.sp, maxLines = 1) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Settings,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Color(0xFF121922),
                                        labelColor = Color(0xFF90A4AE),
                                        iconColor = Color(0xFF90A4AE),
                                        selectedContainerColor = Color(0xFF1C2530),
                                        selectedLabelColor = Color(0xFF80D8FF),
                                        selectedLeadingIconColor = Color(0xFF80D8FF)
                                    )
                                )
                                FilterChip(
                                    selected = hideVoiceModalities,
                                    onClick = { hideVoiceModalities = !hideVoiceModalities },
                                    label = { Text("Voice", fontSize = 10.sp, maxLines = 1) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.RecordVoiceOver,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Color(0xFF121922),
                                        labelColor = Color(0xFF90A4AE),
                                        iconColor = Color(0xFF90A4AE),
                                        selectedContainerColor = Color(0xFF152019),
                                        selectedLabelColor = Color(0xFF81C784),
                                        selectedLeadingIconColor = Color(0xFF81C784)
                                    )
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Always coalesce with voice attachment; Voice chip toggles details only.
                            val displayTurns = remember(sessionLogs) {
                                coalesceSessionLogsForChat(sessionLogs, hideVoiceChrome = false)
                            }
                            val showVoiceDetails = !hideVoiceModalities

                            // Text LLM is always the main transcript (chat-like).
                            // Speak bar is always shown when TTS/STT audio is attached.
                            // Voice chip toggles model/meta/transcript details â€” never hides text or speak controls.
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                for (turn in displayTurns) {
                                    when (turn) {
                                        is ChatDisplayTurn.TextTurn -> NormalChatTurnItem(
                                            log = turn.log,
                                            hideThinkingTraces = hideThinkingTraces,
                                            hideSystemPrompts = hideSystemPrompts,
                                            ttsChunks = turn.ttsChunks,
                                            precedingStt = turn.precedingStt,
                                            showVoiceDetails = showVoiceDetails
                                        )
                                        is ChatDisplayTurn.VoiceTurn -> {
                                            val isStt = turn.chunks.firstOrNull()
                                                ?.modality?.equals("STT", ignoreCase = true) == true
                                            // STT is a user turn (transcript + play). Always show it.
                                            // Orphan TTS stays behind the Voice chip.
                                            if (isStt || showVoiceDetails) {
                                                CompactVoiceTurnItem(
                                                    chunks = turn.chunks,
                                                    showVoiceDetails = showVoiceDetails || isStt
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
