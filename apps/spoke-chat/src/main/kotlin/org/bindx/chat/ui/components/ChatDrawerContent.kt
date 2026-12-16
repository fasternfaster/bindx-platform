package org.bindx.chat.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.ConversationSearchHit
import org.bindx.chat.data.ConversationSearchOptions
import org.bindx.chat.data.SearchMatchKind
import org.bindx.chat.data.SessionSummary
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

data class PinnedBranchEntry(
    val sessionId: String,
    val sessionTitle: String,
    val nodeId: String,
    val label: String,
)

internal fun computeDrawerWidthDp(screenWidthDp: Int, isLandscape: Boolean): Int {
    val target = if (isLandscape) {
        (screenWidthDp * 0.42f).toInt().coerceIn(280, 320)
    } else {
        (screenWidthDp * 0.82f).toInt().coerceIn(280, 340)
    }
    return target.coerceAtMost(screenWidthDp.coerceAtLeast(1))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatDrawerContent(
    sessions: List<SessionSummary>,
    currentSessionId: String,
    pinnedBranches: List<PinnedBranchEntry> = emptyList(),
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchOptions: ConversationSearchOptions = ConversationSearchOptions(),
    onSearchOptionsChange: (ConversationSearchOptions) -> Unit = {},
    isSearching: Boolean = false,
    searchHits: List<ConversationSearchHit> = emptyList(),
    onSelectSearchHit: (ConversationSearchHit) -> Unit = {},
    onSelectPinnedBranch: (String, String) -> Unit = { _, _ -> },
    onUnpinBranch: (String, String) -> Unit = { _, _ -> },
    onViewSessionTree: (String) -> Unit = {},
    onNewChatClick: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onDeleteSessions: (Set<String>) -> Unit = { ids -> ids.forEach(onDeleteSession) },
    onCopySessionText: (String) -> Unit,
    onOpenBindX: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    var sessionToRename by remember { mutableStateOf<SessionSummary?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var menuExpandedSessionId by remember { mutableStateOf<String?>(null) }
    var searchOptionsMenuExpanded by remember { mutableStateOf(false) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedSessionIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val searching = searchQuery.isNotBlank()
    LaunchedEffect(sessions, searching) {
        if (searching || sessions.isEmpty()) {
            multiSelectMode = false
            selectedSessionIds = emptySet()
        } else {
            val validIds = sessions.mapTo(HashSet()) { it.id }
            selectedSessionIds = selectedSessionIds.intersect(validIds)
        }
    }

    fun toggleSessionSelected(id: String) {
        selectedSessionIds = if (id in selectedSessionIds) {
            selectedSessionIds - id
        } else {
            selectedSessionIds + id
        }
    }

    val targetToRename = sessionToRename
    if (targetToRename != null) {
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
            containerColor = spoke.surfaceOverlay,
            title = { Text("Rename Chat", fontWeight = FontWeight.Bold, color = spoke.textPrimary) },
            text = {
                OutlinedTextField(
                    value = renameInputText,
                    onValueChange = { renameInputText = it },
                    placeholder = { Text("Conversation title...") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = spoke.textPrimary,
                        unfocusedTextColor = spoke.textPrimary,
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = renameInputText.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameSession(targetToRename.id, trimmed)
                        }
                        sessionToRename = null
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToRename = null }) {
                    Text("Cancel", color = spoke.textMuted)
                }
            },
        )
    }

    val config = LocalConfiguration.current
    val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val drawerWidth = computeDrawerWidthDp(config.screenWidthDp, isLandscape).dp

    ModalDrawerSheet(
        drawerContainerColor = spoke.surfaceSheet,
        modifier = modifier.width(drawerWidth),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onNewChatClick,
                    colors = ButtonDefaults.buttonColors(containerColor = spoke.surfaceChip),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = spoke.accentCyan, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Chat", color = spoke.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = spoke.surfaceChip),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = spoke.accentGreen, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Settings", color = spoke.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search chats & messages...", fontSize = 12.sp, color = spoke.textMuted) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = spoke.iconMuted, modifier = Modifier.size(16.dp))
                },
                trailingIcon = {
                    val hasActiveSearchOptions = searchOptions.includeThinking || searchOptions.includeToolResults
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search", tint = spoke.iconMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                        Box {
                            IconButton(
                                onClick = { searchOptionsMenuExpanded = true },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "Search options",
                                    tint = if (hasActiveSearchOptions) spoke.accentCyan else spoke.iconMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = searchOptionsMenuExpanded,
                                onDismissRequest = { searchOptionsMenuExpanded = false },
                                containerColor = spoke.surfaceOverlay,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Include thinking", color = spoke.textPrimary, fontSize = 13.sp) },
                                    trailingIcon = {
                                        Checkbox(
                                            checked = searchOptions.includeThinking,
                                            onCheckedChange = null,
                                        )
                                    },
                                    onClick = {
                                        onSearchOptionsChange(
                                            searchOptions.copy(includeThinking = !searchOptions.includeThinking),
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Include tool results", color = spoke.textPrimary, fontSize = 13.sp) },
                                    trailingIcon = {
                                        Checkbox(
                                            checked = searchOptions.includeToolResults,
                                            onCheckedChange = null,
                                        )
                                    },
                                    onClick = {
                                        onSearchOptionsChange(
                                            searchOptions.copy(includeToolResults = !searchOptions.includeToolResults),
                                        )
                                    },
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, color = spoke.textPrimary),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = spoke.surfaceCardElevated,
                    unfocusedContainerColor = spoke.surfaceCard,
                    focusedBorderColor = spoke.accentCyan,
                    unfocusedBorderColor = spoke.borderSubtle,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 16.dp),
            )

            Spacer(modifier = Modifier.height(14.dp))
            if (multiSelectMode && !searching) {
                val allSelected = sessions.isNotEmpty() && selectedSessionIds.size == sessions.size
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${selectedSessionIds.size} selected",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF80D8FF),
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        TextButton(
                            onClick = {
                                selectedSessionIds = if (allSelected) {
                                    emptySet()
                                } else {
                                    sessions.map { it.id }.toSet()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = if (allSelected) "Clear all" else "Select all",
                                fontSize = 12.sp,
                                color = Color(0xFF64B5F6),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                multiSelectMode = false
                                selectedSessionIds = emptySet()
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("Cancel", color = Color(0xFFB0BEC5), fontSize = 12.sp)
                        }
                        Button(
                            onClick = {
                                val toDelete = selectedSessionIds
                                multiSelectMode = false
                                selectedSessionIds = emptySet()
                                onDeleteSessions(toDelete)
                            },
                            enabled = selectedSessionIds.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFB71C1C),
                                disabledContainerColor = Color(0xFF3A2020),
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("Delete", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                Text(
                    text = when {
                        searching && isSearching -> "SEARCHING…"
                        searching -> "SEARCH RESULTS (${searchHits.size})"
                        else -> "RECENT CHATS"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF757575),
                    modifier = Modifier.padding(start = 4.dp, end = 20.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .lazyScrollPositionIndicator(listState)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (searching) {
                    if (isSearching && searchHits.isEmpty()) {
                        item {
                            Text(
                                text = "Searching conversations…",
                                color = Color(0xFF90A4AE),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                            )
                        }
                    } else if (searchHits.isEmpty()) {
                        item {
                            Text(
                                text = "No matching conversations or messages.",
                                color = Color(0xFF757575),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        items(
                            searchHits,
                            key = { "${it.sessionId}_${it.nodeId ?: "title"}_${it.matchKind}_${it.toolRoundId ?: ""}" },
                        ) { hit ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = spoke.surfaceCard,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectSearchHit(hit) },
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = hit.sessionTitle,
                                            color = spoke.accentCyan,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (!hit.branchName.isNullOrBlank()) {
                                            Text(
                                                text = hit.branchName,
                                                color = spoke.accentAmber,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                            )
                                        }
                                        val matchBadge = when (hit.matchKind) {
                                            SearchMatchKind.FINAL_THINKING,
                                            SearchMatchKind.TOOL_ROUND_THINKING,
                                            -> "Thinking" to spoke.accentPurple

                                            SearchMatchKind.TOOL_ROUND_PREFACE,
                                            SearchMatchKind.TOOL_ROUND_DETAIL,
                                            -> "Tool" to spoke.accentGreen

                                            else -> null
                                        }
                                        if (matchBadge != null) {
                                            Text(
                                                text = matchBadge.first,
                                                color = matchBadge.second,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = hit.snippet,
                                        color = spoke.textSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (pinnedBranches.isNotEmpty()) {
                        item(key = "pinned_header") {
                            Text(
                                text = "PINNED BRANCHES",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = spoke.accentAmber,
                                modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                            )
                        }
                        items(pinnedBranches, key = { "pin_${it.sessionId}_${it.nodeId}" }) { pin ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = spoke.accentAmberContainer.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectPinnedBranch(pin.sessionId, pin.nodeId) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.PushPin,
                                        contentDescription = null,
                                        tint = spoke.accentAmber,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = pin.label,
                                            color = spoke.textPrimary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = pin.sessionTitle,
                                            color = spoke.textMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onUnpinBranch(pin.sessionId, pin.nodeId) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Unpin branch",
                                            tint = spoke.iconMuted,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                        item(key = "pinned_spacer") {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                    items(sessions, key = { it.id }) { s ->
                    val isSelected = s.id == currentSessionId
                    val isChecked = s.id in selectedSessionIds
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            multiSelectMode && isChecked -> spoke.accentRedContainer
                            isSelected -> spoke.surfaceCardElevated
                            else -> Color.Transparent
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (multiSelectMode) {
                                        toggleSessionSelected(s.id)
                                    } else {
                                        onSelectSession(s.id)
                                    }
                                },
                                onLongClick = {
                                    if (multiSelectMode) {
                                        toggleSessionSelected(s.id)
                                    } else {
                                        menuExpandedSessionId = s.id
                                    }
                                },
                            ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (multiSelectMode) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { toggleSessionSelected(s.id) },
                                        modifier = Modifier.size(22.dp),
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.ChatBubbleOutline,
                                        contentDescription = null,
                                        tint = if (isSelected) spoke.accentCyan else spoke.iconMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = s.title,
                                    color = if (isSelected || isChecked) spoke.textPrimary else spoke.textSecondary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (!multiSelectMode) {
                                Box {
                                    IconButton(
                                        onClick = { menuExpandedSessionId = s.id },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = "Session Actions",
                                            tint = if (isSelected) spoke.iconSecondary else spoke.iconMuted,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = menuExpandedSessionId == s.id,
                                        onDismissRequest = { menuExpandedSessionId = null },
                                        containerColor = spoke.surfaceOverlay,
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("View Tree", fontSize = 13.sp, color = spoke.textPrimary) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.AccountTree,
                                                    contentDescription = null,
                                                    tint = spoke.accentCyan,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            onClick = {
                                                menuExpandedSessionId = null
                                                onViewSessionTree(s.id)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Copy all text", fontSize = 13.sp, color = spoke.textPrimary) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.ContentCopy,
                                                    contentDescription = null,
                                                    tint = spoke.accentCyan,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            onClick = {
                                                menuExpandedSessionId = null
                                                onCopySessionText(s.id)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Rename", fontSize = 13.sp, color = spoke.textPrimary) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Edit,
                                                    contentDescription = null,
                                                    tint = spoke.iconSecondary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            onClick = {
                                                menuExpandedSessionId = null
                                                sessionToRename = s
                                                renameInputText = s.title
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete", fontSize = 13.sp, color = spoke.accentRed) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = spoke.accentRed,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            onClick = {
                                                menuExpandedSessionId = null
                                                onDeleteSession(s.id)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Select to delete...", fontSize = 13.sp, color = spoke.accentRed) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Checklist,
                                                    contentDescription = null,
                                                    tint = spoke.accentRed,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            onClick = {
                                                menuExpandedSessionId = null
                                                multiSelectMode = true
                                                selectedSessionIds = setOf(s.id)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }

            HorizontalDivider(color = spoke.borderSubtle, modifier = Modifier.padding(vertical = 12.dp))

            // BindX Management link
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = spoke.surfaceChip,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenBindX() },
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = spoke.accentCyan, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("BindX Dashboard", color = spoke.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Manage models & permissions", color = spoke.textMuted, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
