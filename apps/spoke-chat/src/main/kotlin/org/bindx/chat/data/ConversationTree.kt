package org.bindx.chat.data

import java.util.UUID

data class DisplayMessage(
    val node: MessageNode,
    val branchIndex: Int,
    val branchTotal: Int,
    val parentId: String?,
)

data class TreeNodeRow(
    val node: MessageNode,
    val depth: Int,
    val branchDepth: Int = 0,
    val parentId: String?,
    val siblingIndex: Int,
    val siblingTotal: Int,
    val isOnActivePath: Boolean,
    val descendantCount: Int = 0,
)

class ConversationTree(
    var sessionId: String = UUID.randomUUID().toString(),
    var title: String = "New Chat",
    val createdAt: Long = System.currentTimeMillis(),
) {
    /** Inference session id. Equals [sessionId] on a trunk and a new UUID after [recordBranch]. */
    var auditSessionId: String = sessionId

    /** Chat-file id this path forked from. Null on a trunk. */
    var parentSessionId: String? = null

    /** User node id created by [recordBranch]. Null on a trunk. */
    var branchId: String? = null

    val nodes = mutableMapOf<String, MessageNode>()
    val rootIds = mutableListOf<String>()
    var activeRootIndex = 0

    fun ancestorNodeIds(nodeId: String): Set<String> {
        val ids = LinkedHashSet<String>()
        var current: String? = nodeId
        while (current != null && ids.add(current)) {
            current = nodes[current]?.parentId
        }
        return ids
    }

    fun addRootMessage(
        sender: String,
        text: String,
        thinkingText: String? = null,
        attachments: List<AttachmentItem> = emptyList(),
        quotes: List<InlineQuote> = emptyList(),
    ): MessageNode {
        val root =
            MessageNode(
                sender = sender,
                text = text,
                thinkingText = thinkingText,
                attachments = attachments,
                quotes = quotes,
            )
        nodes[root.id] = root
        rootIds.add(root.id)
        activeRootIndex = rootIds.lastIndex
        return root
    }

    fun appendChild(
        parentId: String,
        sender: String,
        text: String,
        attachments: List<AttachmentItem> = emptyList(),
        route: String? = null,
        quotes: List<InlineQuote> = emptyList(),
    ): MessageNode {
        val parent = nodes[parentId] ?: throw IllegalArgumentException("Parent node not found: $parentId")
        val child =
            MessageNode(
                parentId = parentId,
                sender = sender,
                text = text,
                attachments = attachments,
                route = route,
                quotes = quotes,
            )
        nodes[child.id] = child
        parent.childrenIds.add(child.id)
        parent.activeChildIndex = parent.childrenIds.lastIndex
        return child
    }

    /**
     * Branching: Editing an existing message creates a new sibling node under the same parent.
     */
    fun branchMessage(
        nodeId: String,
        newText: String,
        attachments: List<AttachmentItem>? = null,
        quotes: List<InlineQuote>? = null,
    ): MessageNode {
        val target = nodes[nodeId] ?: throw IllegalArgumentException("Node not found: $nodeId")
        val effectiveAttachments = attachments ?: target.attachments
        val effectiveQuotes = quotes ?: target.quotes
        val parentId = target.parentId

        if (parentId == null) {
            val newRoot =
                MessageNode(
                    sender = target.sender,
                    text = newText,
                    attachments = effectiveAttachments,
                    quotes = effectiveQuotes,
                )
            nodes[newRoot.id] = newRoot
            rootIds.add(newRoot.id)
            activeRootIndex = rootIds.lastIndex
            return newRoot
        }

        val parent = nodes[parentId] ?: throw IllegalArgumentException("Parent not found: $parentId")
        val newBranch =
            MessageNode(
                parentId = parentId,
                sender = target.sender,
                text = newText,
                attachments = effectiveAttachments,
                quotes = effectiveQuotes,
            )
        nodes[newBranch.id] = newBranch
        parent.childrenIds.add(newBranch.id)
        parent.activeChildIndex = parent.childrenIds.lastIndex
        return newBranch
    }

    /**
     * Point later inference turns at a new audit session forked from this chat file.
     * [sessionId] stays the chat-file id. Repeat calls mint a new audit session id.
     */
    fun recordBranch(branchNodeId: String) {
        parentSessionId = sessionId
        branchId = branchNodeId
        auditSessionId = UUID.randomUUID().toString()
    }

    fun selectBranch(
        parentId: String?,
        index: Int,
    ) {
        if (parentId == null) {
            if (index in 0 until rootIds.size) {
                activeRootIndex = index
            }
            return
        }
        val parent = nodes[parentId] ?: return
        if (index in 0 until parent.childrenIds.size) {
            parent.activeChildIndex = index
        }
    }

    /**
     * Traverses the active branch from root to leaf to produce display items.
     */
    fun getActiveDisplayThread(): List<DisplayMessage> {
        val result = mutableListOf<DisplayMessage>()
        var currentId = rootIds.getOrNull(activeRootIndex) ?: return emptyList()

        while (true) {
            val node = nodes[currentId] ?: break
            val parent = node.parentId?.let { nodes[it] }
            val (branchIdx, branchTotal) =
                if (parent != null && parent.childrenIds.size > 1) {
                    Pair(parent.childrenIds.indexOf(node.id) + 1, parent.childrenIds.size)
                } else if (parent == null && rootIds.size > 1) {
                    Pair(rootIds.indexOf(node.id) + 1, rootIds.size)
                } else {
                    Pair(1, 1)
                }

            val displayNode = node.copy()
            // The user row shows the active reply's prefill. A reply that has not
            // published counts yet leaves the line blank instead of the previous sibling.
            if (node.sender == "USER" && node.childrenIds.isNotEmpty()) {
                val childIndex = node.activeChildIndex.coerceIn(0, node.childrenIds.lastIndex)
                val child = nodes[node.childrenIds[childIndex]]
                if (child != null && child.sender == "AI") {
                    val keepFirstRead = (child.toolRounds.isNotEmpty() || child.workStartedAtMs > 0L) &&
                        (node.promptTokens > 0 || node.prefillMs > 0L)
                    if (!keepFirstRead) {
                        displayNode.promptTokens = child.promptTokens
                        displayNode.prefillMs = child.prefillMs
                    }
                    // The Read clock lives under the user's bubble but is driven by the reply's phase marks.
                    displayNode.bubbleWaitStartedAtMs = child.bubbleWaitStartedAtMs
                    displayNode.bubbleReadStartedAtMs = child.bubbleReadStartedAtMs
                    displayNode.bubbleGenerateStartedAtMs = child.bubbleGenerateStartedAtMs
                    displayNode.bubbleHadLoad = child.bubbleHadLoad
                    displayNode.bubbleReadEndedAtMs = child.bubbleReadEndedAtMs
                    displayNode.bubbleAnswered = child.bubbleAnswered
                    displayNode.bubbleTurnLive = child.isGenerating
                }
            }
            result.add(
                DisplayMessage(
                    node = displayNode,
                    branchIndex = branchIdx,
                    branchTotal = branchTotal,
                    parentId = node.parentId,
                ),
            )

            if (node.childrenIds.isEmpty()) break
            val activeIndex = node.activeChildIndex.coerceIn(0, node.childrenIds.lastIndex)
            currentId = node.childrenIds[activeIndex]
        }

        return result
    }

    fun findLastNode(): MessageNode? {
        val thread = getActiveDisplayThread()
        return thread.lastOrNull()?.node
    }

    fun calculateActiveTokens(): Int {
        val thread = getActiveDisplayThread()
        val anchorAt = thread.indexOfLast { it.node.route == "Context Memory Anchor" }
        val counted = if (anchorAt >= 0) thread.subList(anchorAt, thread.size) else thread
        var total = 0
        for (item in counted) {
            total += estimateNodeTokens(item.node)
        }
        return total
    }

    /**
     * Inserts a Context Memory Anchor after the summarized turns on this same thread.
     * Messages above it stay visible. Token counts start at the anchor.
     * Returns true when an older anchor root was attached under the previous thread.
     */
    fun foldAnchorRootsIntoThread(): Boolean {
        var changed = false
        var index = rootIds.lastIndex
        while (index >= 1) {
            val anchorId = rootIds[index]
            val anchor = nodes[anchorId]
            if (anchor?.route != "Context Memory Anchor") {
                index--
                continue
            }
            val leaf = leafOf(rootIds[index - 1]) ?: break
            val wasActive = activeRootIndex == index
            nodes[anchorId] = anchor.copy(parentId = leaf.id)
            leaf.childrenIds.add(anchorId)
            leaf.activeChildIndex = leaf.childrenIds.lastIndex
            rootIds.removeAt(index)
            if (wasActive) {
                activeRootIndex = index - 1
            } else if (activeRootIndex > index) {
                activeRootIndex -= 1
            }
            changed = true
            index--
        }
        if (rootIds.isNotEmpty() && activeRootIndex > rootIds.lastIndex) {
            activeRootIndex = rootIds.lastIndex
        }
        return changed
    }

    fun compressContext() {
        foldAnchorRootsIntoThread()
        val thread = getActiveDisplayThread()
        if (thread.size < 2) return

        val lastAnchorPos = thread.indexOfLast { it.node.route == "Context Memory Anchor" }
        val compressible = if (lastAnchorPos >= 0) thread.subList(lastAnchorPos, thread.size) else thread
        if (compressible.size < 2) return

        val entries = mutableListOf<CompressedTurnEntry>()

        // A trailing unanswered user turn stays after the anchor so the next reply still sees it.
        val (turnsToCompress, remainder) =
            if (compressible.last().node.sender == "USER") {
                Pair(compressible.dropLast(1), compressible.takeLast(1))
            } else {
                Pair(compressible.toList(), emptyList())
            }
        if (turnsToCompress.isEmpty()) return
        if (turnsToCompress.size == 1 && turnsToCompress.first().node.route == "Context Memory Anchor") return

        var startIdx = 0
        if (turnsToCompress.first().node.route == "Context Memory Anchor") {
            entries.addAll(ContextCompressor.parseExistingAnchor(turnsToCompress.first().node.text))
            startIdx = 1
        }

        var i = startIdx
        while (i < turnsToCompress.size) {
            val curr = turnsToCompress[i].node
            if (curr.sender == "USER") {
                val nextNode = turnsToCompress.getOrNull(i + 1)?.node
                val aiText = if (nextNode != null && nextNode.sender == "AI") nextNode.text else ""
                val decisions =
                    if (aiText.isNotBlank()) {
                        ContextCompressor.extractDecisionsAndKeyAnswers(aiText)
                    } else {
                        emptyList()
                    }
                entries.add(
                    CompressedTurnEntry(
                        userQuestion = curr.text,
                        attachments = curr.attachments.map { it.name },
                        decisionsAndAnswers = decisions,
                    ),
                )
                i += if (nextNode != null && nextNode.sender == "AI") 2 else 1
            } else {
                i++
            }
        }

        val anchor =
            MessageNode(
                sender = "AI",
                text = ContextCompressor.formatMemoryAnchor(entries),
                route = "Context Memory Anchor",
            )
        if (remainder.isEmpty()) {
            val parent = nodes[turnsToCompress.last().node.id] ?: return
            val linked = anchor.copy(parentId = parent.id)
            nodes[linked.id] = linked
            parent.childrenIds.add(linked.id)
            parent.activeChildIndex = parent.childrenIds.lastIndex
            return
        }

        val trailing = nodes[remainder.single().node.id] ?: return
        val parent = trailing.parentId?.let { nodes[it] } ?: return
        val childIndex = parent.childrenIds.indexOf(trailing.id)
        if (childIndex < 0) return
        val linked = anchor.copy(parentId = parent.id)
        nodes[linked.id] = linked
        parent.childrenIds[childIndex] = linked.id
        parent.activeChildIndex = childIndex
        nodes[trailing.id] = trailing.copy(parentId = linked.id)
        linked.childrenIds.add(trailing.id)
        linked.activeChildIndex = 0
    }

    /**
     * Inserts the model summary as a Context Memory Anchor.
     * [moveUnderId] is the first message that stays verbatim under it, or the trailing
     * unanswered user when nothing else is preserved. Null appends the anchor at the leaf.
     * Returns null when [summary] is blank or [moveUnderId] is not in the tree.
     */
    fun insertCompactionAnchor(summary: String, moveUnderId: String?): MessageNode? {
        val text = summary.trim()
        if (text.isEmpty()) return null
        val anchor = MessageNode(sender = "AI", text = text, route = CompactionSplit.ANCHOR_ROUTE)
        if (moveUnderId == null) {
            val parent = findLastNode()?.id?.let { nodes[it] } ?: return null
            val linked = anchor.copy(parentId = parent.id)
            nodes[linked.id] = linked
            parent.childrenIds.add(linked.id)
            parent.activeChildIndex = parent.childrenIds.lastIndex
            return linked
        }
        val moving = nodes[moveUnderId] ?: return null
        val parent = moving.parentId?.let { nodes[it] }
        if (parent == null) {
            val rootIndex = rootIds.indexOf(moving.id)
            if (rootIndex < 0) return null
            val linked = anchor.copy(parentId = null)
            nodes[linked.id] = linked
            rootIds[rootIndex] = linked.id
            nodes[moving.id] = moving.copy(parentId = linked.id)
            linked.childrenIds.add(moving.id)
            linked.activeChildIndex = 0
            return linked
        }
        val childIndex = parent.childrenIds.indexOf(moving.id)
        if (childIndex < 0) return null
        val linked = anchor.copy(parentId = parent.id)
        nodes[linked.id] = linked
        parent.childrenIds[childIndex] = linked.id
        parent.activeChildIndex = childIndex
        nodes[moving.id] = moving.copy(parentId = linked.id)
        linked.childrenIds.add(moving.id)
        linked.activeChildIndex = 0
        return linked
    }

    private fun leafOf(rootId: String): MessageNode? {
        var current = nodes[rootId] ?: return null
        val seen = HashSet<String>()
        while (current.childrenIds.isNotEmpty() && seen.add(current.id)) {
            val childIndex = current.activeChildIndex.coerceIn(0, current.childrenIds.lastIndex)
            current = nodes[current.childrenIds[childIndex]] ?: return current
        }
        return current
    }

    private fun estimateNodeTokens(node: MessageNode): Int {
        val text = node.text
        val isImage =
            node.generatedImageUri != null ||
                text.contains("data:image/") ||
                (text.startsWith("![") && text.contains("]("))
        val estTokens =
            if (isImage) {
                // Generated images should not calculate character-length / 4 on raw Base64 data
                if (node.completionTokens in 1..64) node.completionTokens else 10
            } else {
                (text.length / 4).coerceAtLeast(1)
            }
        return if (node.completionTokens > 0 && !isImage) node.completionTokens else estTokens
    }

    /** Activates the branch path from root through [nodeId] (`SPOKE-01.5`, `SPOKE-01.6`). */
    fun activateNode(nodeId: String): Boolean {
        var current = nodes[nodeId] ?: return false
        while (true) {
            val pid = current.parentId
            if (pid == null) {
                val rIdx = rootIds.indexOf(current.id)
                if (rIdx >= 0) activeRootIndex = rIdx
                return true
            }
            val parent = nodes[pid] ?: return false
            val cIdx = parent.childrenIds.indexOf(current.id)
            if (cIdx >= 0) parent.activeChildIndex = cIdx
            current = parent
        }
    }

    /** Renames a branch node (`SPOKE-01.5`). Blank clears the custom name. */
    fun renameBranch(nodeId: String, name: String?): Boolean {
        val node = nodes[nodeId] ?: return false
        node.branchName = name?.trim()?.ifBlank { null }
        return true
    }

    /** Toggles pinned state on a branch node (`SPOKE-01.5`). */
    fun togglePinBranch(nodeId: String): Boolean {
        val node = nodes[nodeId] ?: return false
        node.pinned = !node.pinned
        return node.pinned
    }

    /** Clears pinned state on a branch node (`SPOKE-01.5`). Returns true if it changed. */
    fun unpinBranch(nodeId: String): Boolean {
        val node = nodes[nodeId] ?: return false
        if (!node.pinned) return false
        node.pinned = false
        return true
    }

    /** Removes all descendants of [nodeId] while keeping [nodeId] itself (`SPOKE-01.5`). */
    fun pruneChildren(nodeId: String): Int {
        val node = nodes[nodeId] ?: return 0
        val removed = node.childrenIds.toList().sumOf { removeSubtree(it) }
        node.childrenIds.clear()
        node.activeChildIndex = 0
        return removed
    }

    /** Removes [nodeId] and its entire subtree (`SPOKE-01.5`). */
    fun deleteBranch(nodeId: String): Int {
        val node = nodes[nodeId] ?: return 0
        val pid = node.parentId
        val removed = removeSubtree(nodeId)
        if (pid == null) {
            rootIds.remove(nodeId)
            activeRootIndex = activeRootIndex.coerceIn(0, (rootIds.size - 1).coerceAtLeast(0))
        } else {
            val parent = nodes[pid]
            if (parent != null) {
                parent.childrenIds.remove(nodeId)
                parent.activeChildIndex = parent.activeChildIndex.coerceIn(0, (parent.childrenIds.size - 1).coerceAtLeast(0))
            }
        }
        return removed
    }

    private fun removeSubtree(nodeId: String): Int {
        val node = nodes.remove(nodeId) ?: return 0
        var count = 1
        for (childId in node.childrenIds) {
            count += removeSubtree(childId)
        }
        return count
    }

    /** DFS pre-order flattening of the full conversation tree for the tree viewer (`SPOKE-01.5`). */
    fun flattenTree(collapsedNodeIds: Set<String> = emptySet()): List<TreeNodeRow> {
        val activeIds = getActiveDisplayThread().map { it.node.id }.toSet()
        val descendantCounts = mutableMapOf<String, Int>()
        fun countDescendants(nodeId: String): Int {
            descendantCounts[nodeId]?.let { return it }
            val node = nodes[nodeId] ?: return 0
            var total = 0
            for (childId in node.childrenIds) {
                if (nodes.containsKey(childId)) {
                    total += 1 + countDescendants(childId)
                }
            }
            descendantCounts[nodeId] = total
            return total
        }

        val rows = mutableListOf<TreeNodeRow>()
        fun visit(nodeId: String, depth: Int, branchDepth: Int, parentId: String?, siblingIndex: Int, siblingTotal: Int) {
            val node = nodes[nodeId] ?: return
            rows += TreeNodeRow(
                node = node,
                depth = depth,
                branchDepth = branchDepth,
                parentId = parentId,
                siblingIndex = siblingIndex,
                siblingTotal = siblingTotal,
                isOnActivePath = node.id in activeIds,
                descendantCount = countDescendants(node.id),
            )
            if (node.id in collapsedNodeIds) return
            val total = node.childrenIds.size
            val childBranchDepth = if (total > 1) branchDepth + 1 else branchDepth
            for ((idx, childId) in node.childrenIds.withIndex()) {
                visit(childId, depth + 1, childBranchDepth, node.id, idx, total)
            }
        }
        for ((idx, rootId) in rootIds.withIndex()) {
            visit(rootId, 0, 0, null, idx, rootIds.size)
        }
        return rows
    }

    fun pinnedNodes(): List<MessageNode> = nodes.values.filter { it.pinned }

    fun toJson(): String {
        val obj =
            org.json.JSONObject().apply {
                put("sessionId", sessionId)
                put("auditSessionId", auditSessionId)
                put("parentSessionId", parentSessionId ?: "")
                put("branchId", branchId ?: "")
                put("title", title)
                put("createdAt", createdAt)
                put("activeRootIndex", activeRootIndex)

                val rootArr = org.json.JSONArray()
                for (r in rootIds) rootArr.put(r)
                put("rootIds", rootArr)

                val nodesArr = org.json.JSONArray()
                for ((_, node) in nodes) {
                    nodesArr.put(node.toJson())
                }
                put("nodes", nodesArr)
            }
        return obj.toString()
    }

    companion object {
        fun fromJson(jsonStr: String): ConversationTree? = try {
            val obj = org.json.JSONObject(jsonStr)
            val tree =
                ConversationTree(
                    sessionId = obj.optString("sessionId", UUID.randomUUID().toString()),
                    title = obj.optString("title", "Conversation"),
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                )
            tree.activeRootIndex = obj.optInt("activeRootIndex", 0)
            val storedAudit = obj.optString("auditSessionId", "")
            tree.auditSessionId = storedAudit.takeIf { it.isNotEmpty() } ?: tree.sessionId
            tree.parentSessionId = obj.optString("parentSessionId", "").takeIf { it.isNotEmpty() }
            tree.branchId = obj.optString("branchId", "").takeIf { it.isNotEmpty() }

            val rootArr = obj.optJSONArray("rootIds")
            if (rootArr != null) {
                for (i in 0 until rootArr.length()) {
                    tree.rootIds.add(rootArr.getString(i))
                }
            }

            val nodesArr = obj.optJSONArray("nodes")
            if (nodesArr != null) {
                for (i in 0 until nodesArr.length()) {
                    val nodeObj = nodesArr.getJSONObject(i)
                    val node = MessageNode.fromJson(nodeObj)
                    tree.nodes[node.id] = node
                }
            }
            tree
        } catch (e: Exception) {
            null
        }
    }
}
