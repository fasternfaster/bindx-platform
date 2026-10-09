package org.bindx.chat.data

import java.util.UUID

data class DisplayMessage(
    val node: MessageNode,
    val branchIndex: Int,
    val branchTotal: Int,
    val parentId: String?,
)

class ConversationTree(
    val sessionId: String = UUID.randomUUID().toString(),
    var title: String = "New Chat",
    val createdAt: Long = System.currentTimeMillis(),
) {
    val nodes = mutableMapOf<String, MessageNode>()
    val rootIds = mutableListOf<String>()
    var activeRootIndex = 0

    fun addRootMessage(
        sender: String,
        text: String,
        thinkingText: String? = null,
        attachments: List<AttachmentItem> = emptyList(),
    ): MessageNode {
        val root =
            MessageNode(
                sender = sender,
                text = text,
                thinkingText = thinkingText,
                attachments = attachments,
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
    ): MessageNode {
        val parent = nodes[parentId] ?: throw IllegalArgumentException("Parent node not found: $parentId")
        val child =
            MessageNode(
                parentId = parentId,
                sender = sender,
                text = text,
                attachments = attachments,
                route = route,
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
    ): MessageNode {
        val target = nodes[nodeId] ?: throw IllegalArgumentException("Node not found: $nodeId")
        val effectiveAttachments = attachments ?: target.attachments
        val parentId = target.parentId

        if (parentId == null) {
            val newRoot =
                MessageNode(
                    sender = target.sender,
                    text = newText,
                    attachments = effectiveAttachments,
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
            )
        nodes[newBranch.id] = newBranch
        parent.childrenIds.add(newBranch.id)
        parent.activeChildIndex = parent.childrenIds.lastIndex
        return newBranch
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

            result.add(
                DisplayMessage(
                    node = node.copy(),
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
        var total = 0
        for (item in thread) {
            val text = item.node.text
            val isImage =
                item.node.generatedImageUri != null ||
                    text.contains("data:image/") ||
                    (text.startsWith("![") && text.contains("]("))
            val estTokens =
                if (isImage) {
                    // Generated images should not calculate character-length / 4 on raw Base64 data
                    if (item.node.completionTokens in 1..64) item.node.completionTokens else 10
                } else {
                    (text.length / 4).coerceAtLeast(1)
                }
            total += if (item.node.completionTokens > 0 && !isImage) item.node.completionTokens else estTokens
        }
        return total
    }

    /**
     * Adds a Context Memory Anchor as the next root and makes that branch the active path.
     * Earlier messages stay on the previous root. A trailing user turn is copied under the anchor.
     */
    fun compressContext() {
        val thread = getActiveDisplayThread()
        if (thread.size < 2) return

        val entries = mutableListOf<CompressedTurnEntry>()

        // Split into turns to compress and uncompressed active remainder
        val (turnsToCompress, remainder) =
            if (thread.last().node.sender == "USER") {
                Pair(thread.dropLast(1), thread.takeLast(1))
            } else {
                Pair(thread, emptyList())
            }

        // If the first turn is already an existing anchor, preserve its prior entries
        var startIdx = 0
        if (turnsToCompress.isNotEmpty() && turnsToCompress.first().node.route == "Context Memory Anchor") {
            val priorEntries = ContextCompressor.parseExistingAnchor(turnsToCompress.first().node.text)
            entries.addAll(priorEntries)
            startIdx = 1
        }

        // Pair USER and AI turns to extract questions and key decisions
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

        val anchorText = ContextCompressor.formatMemoryAnchor(entries)
        val previousRootIndex = activeRootIndex

        // New root sits immediately after the chat that was compressed, so `<` returns to it.
        val memoryRoot =
            MessageNode(
                id = UUID.randomUUID().toString(),
                sender = "AI",
                text = anchorText,
                route = "Context Memory Anchor",
            )
        nodes[memoryRoot.id] = memoryRoot
        val insertAt = (previousRootIndex + 1).coerceAtMost(rootIds.size)
        rootIds.add(insertAt, memoryRoot.id)
        activeRootIndex = insertAt

        // Copy a trailing user turn onto this branch only. The original stays on the previous root.
        var parentId = memoryRoot.id
        for (item in remainder) {
            val reattachedNode =
                item.node.copy(
                    id = UUID.randomUUID().toString(),
                    parentId = parentId,
                    childrenIds = mutableListOf(),
                    activeChildIndex = 0,
                )
            nodes[reattachedNode.id] = reattachedNode
            nodes[parentId]?.childrenIds?.add(reattachedNode.id)
            nodes[parentId]?.activeChildIndex = 0
            parentId = reattachedNode.id
        }
    }

    fun toJson(): String {
        val obj =
            org.json.JSONObject().apply {
                put("sessionId", sessionId)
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
