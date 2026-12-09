package org.bindx.chat.viewmodel.coordinators

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ChatSessionManager
import org.bindx.chat.tools.DocumentPrompt
import org.bindx.chat.tools.DocumentStore
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.data.SessionSummary
import org.bindx.runtime.common.ui.markdown.MarkdownParser

class SessionCoordinator(
    private val context: Context,
    private val sessionManager: ChatSessionManager,
    private val scopeProvider: (() -> CoroutineScope)? = null,
) {
    var conversationTree: ConversationTree by mutableStateOf(ConversationTree())
        private set
    var hasLiveToolCall: Boolean by mutableStateOf(false)
        private set
    val displayMessages: SnapshotStateList<DisplayMessage> = mutableStateListOf()
    val sessionsList: SnapshotStateList<SessionSummary> = mutableStateListOf()
    val pendingAttachments: SnapshotStateList<AttachmentItem> = mutableStateListOf()

    init {
        sessionsList.addAll(sessionManager.getSessions())
    }

    fun startNewChat() {
        releaseDocuments(pendingAttachments.mapNotNull { it.docId })
        conversationTree = ConversationTree()
        pendingAttachments.clear()
        refreshDisplayMessages()
    }

    /** Drops a composer chip and its cache. A sent attachment keeps the cache. */
    fun removePendingAttachment(id: String) {
        val docId = pendingAttachments.find { it.id == id }?.docId
        pendingAttachments.removeAll { it.id == id }
        if (docId != null && docId !in DocumentPrompt.idsIn(conversationTree, pendingAttachments)) {
            releaseDocuments(listOf(docId))
        }
    }

    /** Releases cached documents that are no longer referenced by the tree or pending chips. */
    fun releaseUnreferencedDocuments(docIds: Collection<String>) {
        if (docIds.isEmpty()) return
        val referenced = DocumentPrompt.idsIn(conversationTree, pendingAttachments)
        val unreferenced = docIds.filter { it !in referenced }
        if (unreferenced.isNotEmpty()) {
            releaseDocuments(unreferenced)
        }
    }

    fun loadSession(sessionId: String) {
        val loaded: ConversationTree? = sessionManager.loadSessionTree(sessionId)
        // Safety: clear any stale generating flags from aborted/crashed sessions
        // This fixes the spinner/thinking stuck bug when reloading current conversation after stop
        var sanitized = false
        loaded?.nodes?.values?.forEach { node ->
            if (node.isGenerating) {
                node.isGenerating = false
                if (node.text.isBlank() && node.thinkingText.isNullOrBlank()) {
                    node.text = "(Generation stopped)"
                }
            }
            // Durable: collapse orphaned/truncated Base64 from failed image-gen streams so
            // reopening history never feeds huge unbreakable strings into Compose Text (ANR).
            val cleaned = MarkdownParser.sanitizeHistoryMarkdown(node.text)
            if (cleaned != node.text) {
                node.text = cleaned
                sanitized = true
            }
        }
        conversationTree = loaded ?: ConversationTree(sessionId = sessionId, title = "Conversation")
        if (sanitized && loaded != null) {
            sessionManager.saveSession(conversationTree)
        }
        refreshDisplayMessages()
    }

    fun refreshSessionsFromStore() {
        sessionsList.clear()
        sessionsList.addAll(sessionManager.getSessions())
    }

    fun renameSession(
        sessionId: String,
        newTitle: String,
    ) {
        sessionManager.renameSession(sessionId, newTitle)
        if (conversationTree.sessionId == sessionId) {
            conversationTree.title = newTitle
        }
        refreshSessions()
    }

    fun deleteSession(
        sessionId: String,
        onDeletedCurrent: () -> Unit,
    ) {
        val current = conversationTree.sessionId == sessionId
        val tree = if (current) conversationTree else sessionManager.loadSessionTree(sessionId)
        val ids = DocumentPrompt.idsIn(tree ?: ConversationTree(), if (current) pendingAttachments else emptyList())
        sessionManager.deleteSession(sessionId)
        sessionsList.removeAll { it.id == sessionId }
        releaseDocuments(ids)
        if (current) {
            onDeletedCurrent()
        }
    }

    fun deleteSessions(
        sessionIds: Set<String>,
        onDeletedCurrent: () -> Unit,
    ) {
        if (sessionIds.isEmpty()) return
        val deletedCurrent = conversationTree.sessionId in sessionIds
        val allDocIds = LinkedHashSet<String>()
        for (id in sessionIds) {
            val current = conversationTree.sessionId == id
            val tree = if (current) conversationTree else sessionManager.loadSessionTree(id)
            allDocIds.addAll(
                DocumentPrompt.idsIn(
                    tree ?: ConversationTree(),
                    if (current) pendingAttachments else emptyList(),
                ),
            )
            sessionManager.deleteSession(id)
        }
        sessionsList.removeAll { it.id in sessionIds }
        releaseDocuments(allDocIds)
        if (deletedCurrent) {
            onDeletedCurrent()
        }
    }

    private fun releaseDocuments(docIds: Collection<String>) {
        if (docIds.isEmpty()) return
        DocumentStore(context.filesDir).deleteAll(docIds)
    }

    fun copySessionText(sessionId: String) {
        val tree: ConversationTree =
            if (conversationTree.sessionId ==
                sessionId
            ) {
                conversationTree
            } else {
                sessionManager.loadSessionTree(sessionId) ?: return
            }
        val displayThread = tree.getActiveDisplayThread()
        if (displayThread.isEmpty()) {
            Toast.makeText(context, "No messages in conversation", Toast.LENGTH_SHORT).show()
            return
        }
        val formatted: String =
            buildString {
                for ((index, item) in displayThread.withIndex()) {
                    val node = item.node
                    val speaker: String =
                        if (node.sender == "USER") {
                            "User"
                        } else {
                            node.route
                                ?.replace(
                                    "(Local CPU)",
                                    "",
                                )?.replace("(Local NPU)", "")
                                ?.replace("(Local)", "")
                                ?.replace("Local ", "")
                                ?.trim()
                                ?.ifBlank {
                                    "Assistant"
                                }
                                ?: "Assistant"
                        }
                    if (index > 0) append("\n\n")
                    append("$speaker:\n${node.text.trim()}")
                }
            }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(tree.title.ifBlank { "Conversation" }, formatted))
        Toast.makeText(context, "Full conversation copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    fun selectBranch(
        parentId: String?,
        branchIndex: Int,
    ) {
        conversationTree.selectBranch(parentId, branchIndex)
        refreshDisplayMessages()
    }

    fun refreshDisplayMessages() {
        if (conversationTree.foldAnchorRootsIntoThread()) {
            sessionManager.saveSession(conversationTree)
        }
        hasLiveToolCall = conversationTree.nodes.values.any { !it.liveToolName.isNullOrBlank() }
        val updated = conversationTree.getActiveDisplayThread()
        if (displayMessages.size == updated.size) {
            for (i in displayMessages.indices) {
                if (displayMessages[i] != updated[i]) {
                    displayMessages[i] = updated[i]
                }
            }
        } else {
            displayMessages.clear()
            displayMessages.addAll(updated)
        }
    }

    fun refreshSessions() {
        sessionsList.clear()
        sessionsList.addAll(sessionManager.getSessions())
    }

    fun saveCurrentSession() {
        val scope = scopeProvider?.invoke()
        if (scope != null) {
            val tree = conversationTree
            val treeJson = tree.toJson()
            val sessionId = tree.sessionId
            val title = tree.title
            scope.launch(Dispatchers.IO) {
                val updated = sessionManager.saveSessionSnapshot(sessionId, title, treeJson)
                withContext(Dispatchers.Main) {
                    sessionsList.clear()
                    sessionsList.addAll(updated)
                }
            }
        } else {
            sessionManager.saveSession(conversationTree)
            refreshSessions()
        }
    }
}
