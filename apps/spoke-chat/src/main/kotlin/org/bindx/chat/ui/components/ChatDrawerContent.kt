package org.bindx.chat.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.bindx.chat.R
import org.bindx.chat.data.ConversationSearchHit
import org.bindx.chat.data.ConversationSearchOptions
import org.bindx.chat.data.SearchMatchKind
import org.bindx.chat.data.SessionSummary
import org.bindx.chat.ui.theme.AtmosphericBackground
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

data class PinnedBranchEntry(
    val sessionId: String,
    val sessionTitle: String,
    val nodeId: String,
    val label: String,
)

internal fun formatSessionUpdatedAge(
    updatedAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    if (updatedAtMs <= 0L) return ""
    val updatedDate = Instant.ofEpochMilli(updatedAtMs).atZone(zoneId).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
    val days = ChronoUnit.DAYS.between(updatedDate, today)
    return when {
        days <= 0L -> "Today"
        days == 1L -> "Yesterday"
        days < 365L -> "${days}d"
        else -> "${days / 365L}y"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatDrawerContent(
    sessions: List<SessionSummary>,
    currentSessionId: String,
    activeTheme: ChatTheme = ChatThemes.Abyss,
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
    onClose: () -> Unit = {},
    isDrawerOpen: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var sessionToRename by remember { mutableStateOf<SessionSummary?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var menuExpandedSessionId by remember { mutableStateOf<String?>(null) }
    var searchOptionsMenuExpanded by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedSessionIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val searching = searchQuery.isNotBlank()

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            runCatching { searchFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    LaunchedEffect(isDrawerOpen) {
        if (!isDrawerOpen && searchOpen) {
            searchOpen = false
        }
    }

    BackHandler(enabled = isDrawerOpen && (searchOpen || searching)) {
        onSearchQueryChange("")
        searchOpen = false
        keyboardController?.hide()
        focusManager.clearFocus()
    }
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

    Box(modifier = modifier.fillMaxSize()) {
        AtmosphericBackground(
            theme = activeTheme,
            modifier = Modifier.matchParentSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
                .padding(top = 6.dp),
        ) {
            // Top bar: App icon + "Spoke Chat" on left; Search icon + X on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_launcher),
                    contentDescription = null,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Spoke Chat",
                    color = spoke.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        if (searchOpen) {
                            onSearchQueryChange("")
                            searchOpen = false
                            keyboardController?.hide()
                            focusManager.clearFocus()
                        } else {
                            searchOpen = true
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = if (searchOpen) "Close search" else "Search chats",
                        tint = if (searchOpen || searching) spoke.accentCyan else spoke.iconSecondary,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close history",
                        tint = spoke.iconSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            if (multiSelectMode && !searching) {
                val allSelected = sessions.isNotEmpty() && selectedSessionIds.size == sessions.size
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${selectedSessionIds.size} selected",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = spoke.accentCyan,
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
                                fontSize = 13.sp,
                                color = spoke.accentBlue,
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
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("Cancel", color = spoke.textSecondary, fontSize = 13.sp)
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
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("Delete", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                Text(
                    text = when {
                        searching && isSearching -> "Searching…"
                        searching -> "Search results (${searchHits.size})"
                        else -> "Recent"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = spoke.textMuted,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))

            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .lazyScrollPositionIndicator(listState)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                            shape = RoundedCornerShape(24.dp),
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
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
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
                                        Spacer(modifier = Modifier.width(12.dp))
                                    }
                                    Text(
                                        text = s.title,
                                        color = if (isSelected || isChecked) spoke.textPrimary else spoke.textSecondary,
                                        fontSize = 14.sp,
                                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                val ageLabel = formatSessionUpdatedAge(s.updatedAt)
                                if (ageLabel.isNotEmpty()) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = ageLabel,
                                        color = spoke.textMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }

                                if (!multiSelectMode) {
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Box {
                                        IconButton(
                                            onClick = { menuExpandedSessionId = s.id },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.MoreVert,
                                                contentDescription = "Session Actions",
                                                tint = if (isSelected) spoke.iconSecondary else spoke.iconMuted,
                                                modifier = Modifier.size(18.dp),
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

            HorizontalDivider(
                color = spoke.borderSubtle,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            if (searchOpen || searching) {
                // Bottom search entry box (lifts above keyboard via IME insets)
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = {
                        Text(
                            "Search chats & messages...",
                            fontSize = 14.sp,
                            color = spoke.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = spoke.iconMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    trailingIcon = {
                        val hasActiveSearchOptions = searchOptions.includeThinking || searchOptions.includeToolResults
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 4.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    if (searchQuery.isNotEmpty()) {
                                        onSearchQueryChange("")
                                    } else {
                                        searchOpen = false
                                        keyboardController?.hide()
                                        focusManager.clearFocus()
                                    }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = if (searchQuery.isNotEmpty()) "Clear search" else "Close search",
                                    tint = spoke.iconMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { searchOptionsMenuExpanded = true },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Search options",
                                        tint = if (hasActiveSearchOptions) spoke.accentCyan else spoke.iconMuted,
                                        modifier = Modifier.size(18.dp),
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
                    textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, color = spoke.textPrimary),
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = spoke.surfaceCardElevated,
                        unfocusedContainerColor = spoke.surfaceCard,
                        focusedBorderColor = spoke.accentCyan,
                        unfocusedBorderColor = spoke.borderSubtle,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .focusRequester(searchFocusRequester),
                )
            } else {
                // Bottom bar: Settings gear (left) | BindX Dashboard (center) | New Chat (right)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = spoke.iconSecondary,
                        )
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        OutlinedButton(
                            onClick = onOpenBindX,
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "BindX Dashboard",
                                color = spoke.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Button(
                        onClick = onNewChatClick,
                        colors = ButtonDefaults.buttonColors(containerColor = spoke.surfaceChip),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = spoke.accentCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "New Chat",
                            color = spoke.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
