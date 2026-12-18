package org.bindx.chat.viewmodel

import android.content.Context
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.InlineQuote
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.data.MessageNode
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.routing.ImageGenTurn
import org.bindx.chat.tools.ClockTool
import org.bindx.chat.tools.DocumentLibrary
import org.bindx.chat.tools.DocumentPrompt
import org.bindx.chat.tools.ToolRound
import org.bindx.core.FrameMemoryHelper

/** Prompt, context-count, attachment and think-block helpers for Spoke turns (moved from InferenceCoordinator's companion, Sprint 26). */
internal object InferenceTurnText {
    private val BLANK_LINE = Regex("""\r?\n[ \t]*\r?\n+""")

    internal fun flattenSystemForWire(system: String): String = system.trim().replace(BLANK_LINE, "\n")

    internal fun chatStartTimestamp(tree: ConversationTree, aiNodeId: String): Long {
        var curr: MessageNode? = tree.nodes[aiNodeId]?.parentId?.let { tree.nodes[it] }
        var earliest: MessageNode? = null
        while (curr != null) {
            earliest = curr
            curr = curr.parentId?.let { tree.nodes[it] }
        }
        return earliest?.timestamp ?: tree.createdAt
    }

    fun buildFullContextPrompt(
        conversationTree: ConversationTree,
        aiNodeId: String,
        currentPrompt: String,
        customSystemPrompt: String,
        clockEnabled: Boolean = false,
        documents: DocumentLibrary = DocumentLibrary.EMPTY,
        contextTokens: Int = 0,
        pasteConverted: Boolean = false,
        preservePriorThinking: Boolean = false,
        targetModelId: String? = null,
    ): String {
        val aiNode = conversationTree.nodes[aiNodeId]
        val ancestors = mutableListOf<MessageNode>()
        var curr: MessageNode? = aiNode?.parentId?.let { conversationTree.nodes[it] }
        while (curr != null) {
            ancestors.add(0, curr)
            curr = curr.parentId?.let { conversationTree.nodes[it] }
        }
        val currentUser = aiNode?.parentId?.let { conversationTree.nodes[it] }?.takeIf { it.sender == "USER" }
        val currentAt = currentUser?.timestamp ?: System.currentTimeMillis()
        val chatStartedAt = ancestors.firstOrNull()?.timestamp ?: conversationTree.createdAt
        val currentAttachments = currentUser?.attachments.orEmpty()
        val currentQuotes = currentUser?.quotes.orEmpty()

        val effectiveSystem = if (clockEnabled) {
            ClockTool.appendDateToSystem(customSystemPrompt, currentAt, chatStartedAt)
        } else {
            customSystemPrompt.trim()
        }

        val sb = StringBuilder()
        if (effectiveSystem.isNotBlank()) {
            sb.append("System: ").append(flattenSystemForWire(effectiveSystem)).append("\n\n")
        }

        val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
        val contextNodes = if (anchorAt >= 0) ancestors.subList(anchorAt, ancestors.size) else ancestors
        if (contextNodes.size > 1) {
            for (node in contextNodes.dropLast(1)) {
                if (node.route == "Context Memory Anchor") {
                    sb.append(node.text.trim()).append("\n\n")
                } else if (node.sender == "USER") {
                    sb.append("User: ").append(
                        modelUserText(node.text, node.timestamp, clockEnabled, node.attachments, false, documents, contextTokens, pasteConverted, node.quotes),
                    ).append("\n")
                } else if (node.sender == "AI") {
                    sb.append(assistantWithToolNotes(node, preservePriorThinking, targetModelId))
                }
            }
            sb.append("User: ").append(
                modelUserText(currentPrompt, currentAt, clockEnabled, currentAttachments, true, documents, contextTokens, pasteConverted, currentQuotes),
            )
        } else if (contextNodes.isNotEmpty() && contextNodes[0].route == "Context Memory Anchor") {
            sb.append(contextNodes[0].text.trim()).append("\n\n")
            sb.append("User: ").append(
                modelUserText(currentPrompt, currentAt, clockEnabled, currentAttachments, true, documents, contextTokens, pasteConverted, currentQuotes),
            )
        } else {
            sb.append(modelUserText(currentPrompt, currentAt, clockEnabled, currentAttachments, true, documents, contextTokens, pasteConverted, currentQuotes))
        }
        val rounds = aiNode?.toolRounds.orEmpty()
        if (rounds.isNotEmpty()) {
            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
            rounds.forEach { sb.append(toolRoundTranscript(it)) }
        }
        return sb.toString()
    }

    /** User text for the model. Stored chat bubbles and user turns stay free of injected timestamps. */
    internal fun userText(text: String, @Suppress("UNUSED_PARAMETER") epochMs: Long, @Suppress("UNUSED_PARAMETER") clockEnabled: Boolean): String {
        return sanitizeContextText(text).trim()
    }

    /**
     * User text plus any cached documents on that message.
     * The attach turn includes the first section when the document tools are offered.
     * A later turn then sends the index line only. When those tools are off, the
     * converted text is added instead.
     */
    internal fun modelUserText(
        text: String,
        epochMs: Long,
        clockEnabled: Boolean,
        attachments: List<AttachmentItem>,
        includeSections: Boolean,
        documents: DocumentLibrary,
        contextTokens: Int,
        pasteConverted: Boolean = false,
        quotes: List<InlineQuote> = emptyList(),
    ): String {
        val docs = DocumentPrompt.block(attachments, includeSections, documents, contextTokens, pasteConverted)
        val expandedText = if (quotes.isNotEmpty()) InlineQuoteCodec.expandForModel(text, quotes) else text
        val body = when {
            docs.isEmpty() -> expandedText
            expandedText.isBlank() -> docs
            else -> docs + "\n\n" + expandedText
        }
        return userText(body, epochMs, clockEnabled)
    }

    /** Assistant text plus any tool rounds, so a later tools-off turn still sees the results. */
    internal fun assistantWithToolNotes(
        node: MessageNode,
        preservePriorThinking: Boolean = false,
        targetModelId: String? = null,
    ): String {
        if (node.toolRounds.isEmpty()) {
            return ConversationEngine.assistantTranscript(
                answer = sanitizeContextText(node.text),
                thinkingText = node.thinkingText,
                preservePriorThinking = preservePriorThinking,
                targetModelId = targetModelId,
            )
        }
        val sb = StringBuilder()
        node.toolRounds.forEach { sb.append(toolRoundTranscript(it, preservePriorThinking, targetModelId)) }
        val answer = sanitizeContextText(node.text).trim()
        if (answer.isNotBlank()) {
            sb.append(
                ConversationEngine.assistantTranscript(
                    answer = answer,
                    thinkingText = node.thinkingText,
                    preservePriorThinking = preservePriorThinking,
                    targetModelId = targetModelId,
                ),
            )
        }
        return sb.toString()
    }

    private fun toolRoundTranscript(
        round: ToolRound,
        preservePriorThinking: Boolean = false,
        targetModelId: String? = null,
    ): String {
        val sb = StringBuilder()
        if (round.preface.isNotBlank() || (preservePriorThinking && round.thinking.isNotBlank())) {
            sb.append(
                ConversationEngine.assistantTranscript(
                    answer = sanitizeContextText(round.preface),
                    thinkingText = round.thinking.takeIf { it.isNotBlank() },
                    preservePriorThinking = preservePriorThinking,
                    targetModelId = targetModelId,
                ),
            )
        }
        sb.append("Assistant: ")
            .append(round.name)
            .append(": ")
            .append(sanitizeContextText(round.result).trim())
            .append("\n\n")
        return sb.toString()
    }

    /**
     * Context total the engine published for the last finished reply on the active thread.
     * 0 when that reply has none, or a Context Memory Anchor came after it.
     */

    /**
     * One line per finished turn for the Context Capacity gauge and the assistant heading.
     * `source` says where the gauge number came from: engine_complete (stats total),
     * engine_beat (live beat only), or none (nothing arrived, so the gauge stays 0).
     * `hubRoute` is the label the daemon sent; `route` is what the bubble shows.
     */
    internal fun spokeContextTurnLine(
        nodeId: String,
        parentId: String?,
        modality: String,
        statsPresent: Boolean,
        statsContextTokens: Int,
        sawBeat: Boolean,
        lastBeat: Int,
        liveShown: Int = -1,
        finishReason: String? = null,
        enginePublished: Boolean,
        nodeContextTokens: Int,
        contextWindow: Int,
        model: String?,
        route: String?,
        hubRoute: String?,
    ): String {
        val source = when {
            enginePublished && statsContextTokens > 0 -> "engine_complete"
            lastBeat > 0 -> "engine_beat"
            else -> "none"
        }
        return "TEST_SPOKE_CTX_TURN source=$source node=$nodeId parent=$parentId modality=$modality " +
            "statsPresent=$statsPresent statsContextTokens=$statsContextTokens sawBeat=$sawBeat lastBeat=$lastBeat liveShown=$liveShown finish=$finishReason " +
            "enginePublished=$enginePublished nodeContextTokens=$nodeContextTokens nCtx=$contextWindow model=$model " +
            "route='$route' hubRoute='$hubRoute'"
    }

    /** What [storedContextTokens] looks at, for the gauge log: node id, its count, and the reason for 0. */
    internal fun describeStoredContext(conversationTree: ConversationTree): String {
        val thread = conversationTree.getActiveDisplayThread()
        for (index in thread.indices.reversed()) {
            val node = thread[index].node
            if (node.route == "Context Memory Anchor") return "anchor node=${node.id} threadSize=${thread.size}"
            if (node.sender == "AI" && !node.isGenerating) {
                return "aiNode=${node.id} contextTokens=${node.contextTokens} threadSize=${thread.size}"
            }
        }
        return "noFinishedAiNode threadSize=${thread.size}"
    }

    /**
     * Context total the last finished reply on the chain this turn continues published, so the gauge starts
     * the turn there. It walks the reply's own parents, not the display thread, so a regenerate or an edit
     * on an earlier turn starts from that turn's history and never from a discarded branch. 0 at a Context
     * Memory Anchor, or when no finished reply precedes the turn.
     */
    internal fun contextBeforeTurn(conversationTree: ConversationTree, aiNodeId: String): Int {
        var curr: MessageNode? = conversationTree.nodes[aiNodeId]?.parentId?.let { conversationTree.nodes[it] }
        while (curr != null) {
            if (curr.route == "Context Memory Anchor") return 0
            if (curr.sender == "AI" && !curr.isGenerating) return curr.contextTokens
            curr = curr.parentId?.let { conversationTree.nodes[it] }
        }
        return 0
    }

    /** Picture URIs attached to one user message, in attach order. */
    private fun userImageUris(node: MessageNode): List<String> {
        if (node.sender != "USER") return emptyList()
        return node.attachments
            .filter { it.mimeType.startsWith("image/") && !it.uriString.isNullOrBlank() }
            .mapNotNull { it.uriString }
            .take(ConversationEngine.MAX_ATTACHMENTS)
    }

    /** Everything attached to the message this reply answers, in order. */
    internal fun thisTurnAttachments(tree: ConversationTree, aiNodeId: String): List<AttachmentItem> {
        val parentId = tree.nodes[aiNodeId]?.parentId ?: return emptyList()
        return tree.nodes[parentId]?.attachments.orEmpty()
    }

    /** Pictures attached to the message this reply answers. */
    internal fun thisTurnImageUris(tree: ConversationTree, aiNodeId: String): List<String> {
        val parentId = tree.nodes[aiNodeId]?.parentId ?: return emptyList()
        val parent = tree.nodes[parentId] ?: return emptyList()
        return userImageUris(parent)
    }

    /**
     * Every picture on the chain from the last Context Memory Anchor to the message this reply answers,
     * oldest first and this turn's last. Only the reply's own parents count, so a discarded or regenerated
     * branch never leaks its pictures in. The prompt text is cut at the same anchor.
     */
    internal fun branchImageUris(tree: ConversationTree, aiNodeId: String): List<String> {
        val ancestors = mutableListOf<MessageNode>()
        var curr: MessageNode? = tree.nodes[aiNodeId]?.parentId?.let { tree.nodes[it] }
        while (curr != null) {
            ancestors.add(0, curr)
            curr = curr.parentId?.let { tree.nodes[it] }
        }
        val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
        val inContext = if (anchorAt >= 0) ancestors.subList(anchorAt + 1, ancestors.size) else ancestors
        return inContext.flatMap { userImageUris(it) }
    }

    /**
     * Pictures this reply may ask about: attachments and generated images since the last anchor,
     * then any image this turn's tool rounds already saved. The latest is last.
     */
    internal fun sessionPictureUris(tree: ConversationTree, aiNodeId: String): List<String> {
        val ancestors = mutableListOf<MessageNode>()
        var curr: MessageNode? = tree.nodes[aiNodeId]?.parentId?.let { tree.nodes[it] }
        while (curr != null) {
            ancestors.add(0, curr)
            curr = curr.parentId?.let { tree.nodes[it] }
        }
        val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
        val inContext = if (anchorAt >= 0) ancestors.subList(anchorAt + 1, ancestors.size) else ancestors
        val fromHistory = inContext.flatMap { node ->
            userImageUris(node) +
                listOfNotNull(node.generatedImageUri?.takeIf { it.isNotBlank() }) +
                node.toolRounds.mapNotNull { round -> round.imageUri.takeIf { it.isNotBlank() } }
        }
        val live = tree.nodes[aiNodeId]?.toolRounds?.mapNotNull { round ->
            round.imageUri.takeIf { it.isNotBlank() }
        }.orEmpty()
        return fromHistory + live
    }

    /** Explains a branch that holds more pictures than the model takes at once; null when it fits. */
    internal fun branchPictureLimitProblem(count: Int): String? {
        if (count <= FrameMemoryHelper.MAX_FRAMES) return null
        return "This branch holds $count pictures and the model can look at  at once. " +
            "Branch from an earlier message or start a new chat."
    }

    /** Message for a stored picture that can no longer be read. [index] is 0-based among [total] on the branch. */
    internal fun unreadablePictureMessage(index: Int, total: Int): String = if (total > 1) {
        "Could not read picture ${index + 1} of $total in this conversation. The file may have been deleted or moved."
    } else {
        "Could not read the attached image."
    }

    fun storedContextTokens(conversationTree: ConversationTree): Int {
        val thread = conversationTree.getActiveDisplayThread()
        for (index in thread.indices.reversed()) {
            val node = thread[index].node
            if (node.route == "Context Memory Anchor") return 0
            if (node.sender == "AI" && !node.isGenerating) return node.contextTokens
        }
        return 0
    }

    /** Text from the last Context Memory Anchor, in the form the next prefill would read. */
    fun contextSuffixForCount(conversationTree: ConversationTree, customSystemPrompt: String): String {
        val thread = conversationTree.getActiveDisplayThread()
        if (thread.isEmpty()) return ""
        val anchorAt = thread.indexOfLast { it.node.route == "Context Memory Anchor" }
        val nodes = if (anchorAt >= 0) thread.subList(anchorAt, thread.size) else thread
        val sb = StringBuilder()
        if (customSystemPrompt.isNotBlank()) {
            sb.append("System: ").append(customSystemPrompt.trim()).append("\n\n")
        }
        for (item in nodes) {
            val node = item.node
            when {
                node.route == "Context Memory Anchor" ->
                    sb.append(node.text.trim()).append("\n\n")

                node.sender == "USER" ->
                    sb.append("User: ").append(sanitizeContextText(node.text).trim()).append("\n")

                node.sender == "AI" && !node.isGenerating &&
                    (node.text.isNotBlank() || node.toolRounds.isNotEmpty()) ->
                    sb.append(assistantWithToolNotes(node))
            }
        }
        return sb.toString().trim()
    }

    /** The user bubble shows the prefill of the active reply on this thread. */
    fun syncUserPrefill(conversationTree: ConversationTree) {
        val thread = conversationTree.getActiveDisplayThread()
        for (index in thread.indices) {
            val user = conversationTree.nodes[thread[index].node.id] ?: continue
            if (user.sender != "USER") continue
            val childId = thread.getOrNull(index + 1)?.node?.id ?: continue
            val child = conversationTree.nodes[childId] ?: continue
            if (child.sender != "AI") continue
            if (child.toolRounds.isNotEmpty() && (user.promptTokens > 0 || user.prefillMs > 0L)) continue
            user.promptTokens = child.promptTokens
            user.prefillMs = child.prefillMs
        }
    }

    private val openPat = Regex("""<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""", RegexOption.IGNORE_CASE)
    private val closePat = Regex("""<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""", RegexOption.IGNORE_CASE)

    fun indexOfThinkOpen(token: String): Int = openPat.find(token)?.range?.first ?: -1
    fun indexOfThinkClose(token: String): Int = closePat.find(token)?.range?.first ?: -1
    fun thinkOpenLen(token: String, at: Int): Int = openPat.find(token, at)?.value?.length ?: 0
    fun thinkCloseLen(token: String, at: Int): Int = closePat.find(token, at)?.value?.length ?: 0

    fun sanitizeContextText(text: String): String {
        var working = ImageGenTurn.stripSlashPrefix(text)
        if (!working.contains("data:image/") && !working.contains("![")) return working
        val imageMarkdownRegex = Regex("!\\[(.*?)\\]\\((?:data:image/|file:)[^)]+\\)")
        var sanitized = imageMarkdownRegex.replace(working) { match ->
            val alt = match.groupValues[1].ifBlank { "Image" }
            "[Generated Image: \"$alt\"]"
        }
        if (sanitized.contains("data:image/")) {
            sanitized = Regex("data:image/[a-zA-Z0-9+]+;base64,[A-Za-z0-9+/=]+").replace(sanitized, "[image data]")
        }
        return sanitized
    }

    private val salvageMarkerPat = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-–—]\s*""")

    /**
     * During an open think tag, promote only an explicit Answer:/Final: marker.
     * A blank line stays inside the block. Gemma's thought channel starts with one
     * line, a blank line, then the rest of the trace; splitting there spills the
     * rest into the answer before the close tag arrives.
     */
    fun tryEarlySalvageFromThinking(thinking: String): Pair<String, String>? {
        if (thinking.length < 32) return null
        val marker = salvageMarkerPat.findAll(thinking).lastOrNull()
        if (marker != null) {
            val after = thinking.substring(marker.range.last + 1).trim()
            if (after.length >= 8) {
                return thinking.substring(0, marker.range.first).trim() to after
            }
        }
        return null
    }

    /**
     * Tail-only variant of [tryEarlySalvageFromThinking] that scans at most [tailWindowChars]
     * from the end of a [CharSequence] (e.g. a live `StringBuilder`) without copying the full buffer.
     */
    internal fun tryEarlySalvageFromThinkingTail(
        thinking: CharSequence,
        tailWindowChars: Int = 512,
    ): Pair<String, String>? {
        if (thinking.length < 32) return null
        val startIndex = if (thinking.length <= tailWindowChars) {
            0
        } else {
            val windowStart = thinking.length - tailWindowChars
            val nl = thinking.indexOf('\n', windowStart)
            if (nl >= 0) nl else return null
        }
        val marker = salvageMarkerPat.findAll(thinking, startIndex).lastOrNull() ?: return null
        val after = thinking.subSequence(marker.range.last + 1, thinking.length).toString().trim()
        if (after.length < 8) return null
        return thinking.subSequence(0, marker.range.first).toString().trim() to after
    }

    /**
     * Promote a trailing answer buried inside CoT when the think block never closed.
     * [allowWholeBlock] is off for a tool call: that call is the reply, so the reasoning stays thinking.
     */
    fun salvageAnswerFromBuffers(
        thinking: String,
        answer: String,
        allowWholeBlock: Boolean = true,
    ): Pair<String, String> {
        if (answer.isNotBlank()) return thinking to answer
        if (thinking.isBlank()) return "" to ""
        val marker = salvageMarkerPat.findAll(thinking).lastOrNull()
        if (marker != null) {
            val after = thinking.substring(marker.range.last + 1).trim()
            if (after.length >= 8) {
                return thinking.substring(0, marker.range.first).trim() to after
            }
        }
        val parts = thinking.split(Regex("\n\\s*\n"))
        if (parts.size >= 2) {
            val tail = parts.last().trim()
            val head = parts.dropLast(1).joinToString("\n\n").trim()
            if (tail.length >= 24) return head to tail
        }
        if (!allowWholeBlock) return thinking to answer
        // Last resort: speak the whole block rather than hang silently (some models)
        return "" to thinking.trim()
    }
}
