package org.bindx.chat.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.TreeNodeRow
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

internal const val TREE_INDENT_STEP_DP = 16f
internal const val TREE_MIN_CARD_WIDTH_FRACTION = 0.72f
internal const val TREE_MIN_CARD_WIDTH_FLOOR_DP = 240f
internal const val TREE_PINCH_OUT_THRESHOLD = 0.80f

internal fun shouldOpenTreeOnPinch(cumulativeZoom: Float): Boolean =
    cumulativeZoom <= TREE_PINCH_OUT_THRESHOLD

internal data class TreeRowLayout(
    val indentDp: Float,
    val cardWidthDp: Float,
    val rightEdgeDp: Float,
)

internal fun computeTreeRowLayout(
    branchDepth: Int,
    viewportWidthDp: Float,
    indentStepDp: Float = TREE_INDENT_STEP_DP,
): TreeRowLayout {
    val minCardWidth = (viewportWidthDp * TREE_MIN_CARD_WIDTH_FRACTION)
        .coerceAtLeast(TREE_MIN_CARD_WIDTH_FLOOR_DP)
        .coerceAtMost(viewportWidthDp)
    val indent = branchDepth.coerceAtLeast(0) * indentStepDp
    val cardWidth = (viewportWidthDp - indent).coerceAtLeast(minCardWidth)
    return TreeRowLayout(
        indentDp = indent,
        cardWidthDp = cardWidth,
        rightEdgeDp = indent + cardWidth,
    )
}

internal fun computeTreeContentWidth(
    maxBranchDepth: Int,
    viewportWidthDp: Float,
    indentStepDp: Float = TREE_INDENT_STEP_DP,
): Float = maxOf(
    viewportWidthDp,
    computeTreeRowLayout(maxBranchDepth.coerceAtLeast(0), viewportWidthDp, indentStepDp).rightEdgeDp,
)

internal fun computeNodeTopScrollOffset(nodeTopPx: Int, maxScrollPx: Int): Int {
    if (maxScrollPx <= 0) return 0
    return nodeTopPx.coerceIn(0, maxScrollPx)
}

/**
 * Full-screen conversation tree viewer & branch manager (`SPOKE-01.5`).
 * Opened from the drawer session overflow menu ("View Tree").
 */
@Composable
fun ConversationTreeSheet(
    tree: ConversationTree,
    refreshTick: Int,
    onDismiss: () -> Unit,
    onSwitchToNode: (String) -> Unit,
    onRenameBranch: (String, String?) -> Unit,
    onTogglePinBranch: (String) -> Unit,
    onPruneChildren: (String) -> Unit,
    onDeleteBranch: (String) -> Unit,
) {
    var collapsedNodeIds by remember(tree.sessionId) { mutableStateOf(emptySet<String>()) }
    val totalMessageCount = remember(tree, refreshTick) { tree.flattenTree().size }
    val visibleRows = remember(tree, refreshTick, collapsedNodeIds) { tree.flattenTree(collapsedNodeIds) }
    var renameTarget by remember { mutableStateOf<TreeNodeRow?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<TreeNodeRow?>(null) }
    var openMenuNodeId by remember { mutableStateOf<String?>(null) }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Branch", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    placeholder = { Text("Branch label (blank to clear)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameBranch(target.node.id, renameInput)
                    renameTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel", color = Color.Gray) }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Branch?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Delete this message and all replies underneath it?",
                    color = Color(0xFFB0BEC5),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                    onClick = {
                        onDeleteBranch(target.node.id)
                        deleteTarget = null
                    },
                ) { Text("Delete", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel", color = Color.Gray) }
            },
        )
    }

    BackHandler(onBack = onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .systemBarsPadding()
            .padding(12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF141619),
            border = BorderStroke(1.dp, Color(0xFF2B3038)),
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Default.AccountTree,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = tree.title,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$totalMessageCount message${if (totalMessageCount == 1) "" else "s"} in tree",
                                color = Color(0xFF90A4AE),
                                fontSize = 11.sp,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color(0xFFB0BEC5))
                    }
                }

                HorizontalDivider(color = Color(0xFF262A30), modifier = Modifier.padding(vertical = 10.dp))

                if (visibleRows.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No messages in this conversation yet.", color = Color(0xFF78909C), fontSize = 13.sp)
                    }
                } else {
                    val listState = rememberLazyListState()
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .lazyScrollPositionIndicator(listState),
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(end = 8.dp),
                        ) {
                        val viewportWidthDp = maxWidth.value
                        val maxVisibleBranchDepth = remember(visibleRows) {
                            visibleRows.maxOfOrNull { it.branchDepth } ?: 0
                        }
                        val contentWidthDp = computeTreeContentWidth(maxVisibleBranchDepth, viewportWidthDp).dp
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .width(contentWidthDp)
                                    .fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(visibleRows, key = { it.node.id }) { row ->
                                    val layout = computeTreeRowLayout(row.branchDepth, viewportWidthDp)
                                    val active = row.isOnActivePath
                                    val hasChildren = row.descendantCount > 0
                                    val isCollapsed = hasChildren && row.node.id in collapsedNodeIds
                                    Box(modifier = Modifier.fillMaxWidth()) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (active) Color(0xFF1C2730) else Color(0xFF1A1C20),
                                            border = BorderStroke(
                                                1.dp,
                                                if (active) Color(0xFF80D8FF).copy(alpha = 0.6f) else Color(0xFF2A2E35),
                                            ),
                                            modifier = Modifier
                                                .padding(start = layout.indentDp.dp)
                                                .width(layout.cardWidthDp.dp)
                                                .clickable { onSwitchToNode(row.node.id) },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Text(
                                                            text = if (row.node.sender == "USER") "You" else (row.node.route ?: "Assistant"),
                                                            color = if (row.node.sender == "USER") Color(0xFF81C784) else Color(0xFF80D8FF),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        if (row.siblingTotal > 1) {
                                                            Text(
                                                                text = "< ${row.siblingIndex + 1}/${row.siblingTotal} >",
                                                                color = Color(0xFFB0BEC5),
                                                                fontSize = 10.sp,
                                                            )
                                                        }
                                                        if (!row.node.branchName.isNullOrBlank()) {
                                                            Surface(
                                                                shape = RoundedCornerShape(4.dp),
                                                                color = Color(0xFF263238),
                                                            ) {
                                                                Text(
                                                                    text = row.node.branchName!!,
                                                                    color = Color(0xFFFFD54F),
                                                                    fontSize = 10.sp,
                                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                                )
                                                            }
                                                        }
                                                        if (row.node.pinned) {
                                                            Icon(
                                                                Icons.Default.PushPin,
                                                                contentDescription = "Pinned",
                                                                tint = Color(0xFFFFB74D),
                                                                modifier = Modifier.size(12.dp),
                                                            )
                                                        }
                                                        if (isCollapsed) {
                                                            Surface(
                                                                shape = RoundedCornerShape(4.dp),
                                                                color = Color(0xFF263238),
                                                            ) {
                                                                Text(
                                                                    text = "+${row.descendantCount}",
                                                                    color = Color(0xFF80D8FF),
                                                                    fontSize = 10.sp,
                                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.height(3.dp))
                                                    Text(
                                                        text = row.node.text.replace(Regex("\\s+"), " ").trim().ifBlank { "(empty)" },
                                                        color = Color(0xFFE0E0E0),
                                                        fontSize = 12.sp,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }

                                                if (hasChildren) {
                                                    IconButton(
                                                        onClick = {
                                                            collapsedNodeIds = if (isCollapsed) {
                                                                collapsedNodeIds - row.node.id
                                                            } else {
                                                                collapsedNodeIds + row.node.id
                                                            }
                                                        },
                                                        modifier = Modifier.size(28.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = if (isCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                                            contentDescription = if (isCollapsed) "Expand replies" else "Collapse replies",
                                                            tint = Color(0xFFB0BEC5),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                }

                                                Box {
                                                    IconButton(
                                                        onClick = { openMenuNodeId = row.node.id },
                                                        modifier = Modifier.size(28.dp),
                                                    ) {
                                                        Icon(
                                                            Icons.Default.MoreVert,
                                                            contentDescription = "Branch actions",
                                                            tint = Color(0xFFB0BEC5),
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                    }
                                                    DropdownMenu(
                                                        expanded = openMenuNodeId == row.node.id,
                                                        onDismissRequest = { openMenuNodeId = null },
                                                    ) {
                                                        DropdownMenuItem(
                                                            text = { Text("Switch to branch", fontSize = 13.sp) },
                                                            onClick = {
                                                                openMenuNodeId = null
                                                                onSwitchToNode(row.node.id)
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = { Text("Rename branch", fontSize = 13.sp) },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                openMenuNodeId = null
                                                                renameTarget = row
                                                                renameInput = row.node.branchName.orEmpty()
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = { Text(if (row.node.pinned) "Unpin branch" else "Pin branch", fontSize = 13.sp) },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                openMenuNodeId = null
                                                                onTogglePinBranch(row.node.id)
                                                            },
                                                        )
                                                        if (row.node.childrenIds.isNotEmpty()) {
                                                            DropdownMenuItem(
                                                                text = { Text("Prune replies", fontSize = 13.sp) },
                                                                leadingIcon = {
                                                                    Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
                                                                },
                                                                onClick = {
                                                                    openMenuNodeId = null
                                                                    onPruneChildren(row.node.id)
                                                                },
                                                            )
                                                        }
                                                        DropdownMenuItem(
                                                            text = { Text("Delete branch", fontSize = 13.sp, color = Color(0xFFFF5252)) },
                                                            leadingIcon = {
                                                                Icon(
                                                                    Icons.Default.DeleteOutline,
                                                                    contentDescription = null,
                                                                    tint = Color(0xFFFF5252),
                                                                    modifier = Modifier.size(16.dp),
                                                                )
                                                            },
                                                            onClick = {
                                                                openMenuNodeId = null
                                                                deleteTarget = row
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
                    }
                    }
                }
            }
        }
    }
}
