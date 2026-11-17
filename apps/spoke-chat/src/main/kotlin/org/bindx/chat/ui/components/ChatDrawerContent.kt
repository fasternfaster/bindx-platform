package org.bindx.chat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.SessionSummary
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

@Composable
fun ChatDrawerContent(
    sessions: List<SessionSummary>,
    currentSessionId: String,
    onNewChatClick: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onCopySessionText: (String) -> Unit,
    onOpenBindX: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sessionToRename by remember { mutableStateOf<SessionSummary?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var menuExpandedSessionId by remember { mutableStateOf<String?>(null) }

    val targetToRename = sessionToRename
    if (targetToRename != null) {
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
            title = { Text("Rename Chat", fontWeight = FontWeight.Bold, color = Color.White) },
            text = {
                OutlinedTextField(
                    value = renameInputText,
                    onValueChange = { renameInputText = it },
                    placeholder = { Text("Conversation title...") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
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
                    Text("Cancel", color = Color.Gray)
                }
            },
        )
    }

    ModalDrawerSheet(
        drawerContainerColor = Color(0xFF191919),
        modifier = modifier
            .fillMaxWidth(0.82f)
            .widthIn(min = 280.dp, max = 360.dp),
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
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF80D8FF), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Chat", color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFF81C784), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Settings", color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "RECENT CHATS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF757575),
                modifier = Modifier.padding(start = 4.dp, end = 20.dp),
            )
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
                items(sessions, key = { it.id }) { s ->
                    val isSelected = s.id == currentSessionId
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Color(0xFF262626) else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSession(s.id) },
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
                                Icon(
                                    Icons.Default.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = if (isSelected) Color(0xFF80D8FF) else Color.Gray,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = s.title,
                                    color = if (isSelected) Color.White else Color(0xFFB0BEC5),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )
                            }

                            Box {
                                IconButton(
                                    onClick = { menuExpandedSessionId = s.id },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Session Actions",
                                        tint = if (isSelected) Color(0xFFB0BEC5) else Color(0xFF757575),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }

                                DropdownMenu(
                                    expanded = menuExpandedSessionId == s.id,
                                    onDismissRequest = { menuExpandedSessionId = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Copy all text", fontSize = 13.sp) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = null,
                                                tint = Color(0xFF80D8FF),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        onClick = {
                                            menuExpandedSessionId = null
                                            onCopySessionText(s.id)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename", fontSize = 13.sp) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = null,
                                                tint = Color(0xFFB0BEC5),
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
                                        text = { Text("Delete", fontSize = 13.sp, color = Color(0xFFFF5252)) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = null,
                                                tint = Color(0xFFFF5252),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        onClick = {
                                            menuExpandedSessionId = null
                                            onDeleteSession(s.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF2A2A2A), modifier = Modifier.padding(vertical = 12.dp))

            // BindX Management link
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF1E262B),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenBindX() },
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = Color(0xFF80D8FF), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("BindX Dashboard", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Manage models & permissions", color = Color.Gray, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
