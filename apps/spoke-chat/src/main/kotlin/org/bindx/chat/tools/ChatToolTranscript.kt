package org.bindx.chat.tools

import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.viewmodel.InferenceTurnText
import org.json.JSONArray
import org.json.JSONObject

/** OpenAI chat-completion JSON the llama.cpp template parsers already accept. */
internal object ChatToolTranscript {
    internal fun toolJson(tool: OfferedTool): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", tool.functionName)
                    .put("description", tool.modelDescription)
                    .put("parameters", modelParameters(tool.parametersJson)),
            )

    fun toolsJson(tools: List<OfferedTool>): String {
        val arr = JSONArray()
        for (tool in tools) {
            arr.put(toolJson(tool))
        }
        return arr.toString()
    }

    /**
     * Schema text for the model. additionalProperties false is left out of the prompt.
     * A typed map, such as string headers, stays.
     */
    private fun modelParameters(parametersJson: String): JSONObject {
        val schema = JSONObject(parametersJson)
        stripClosedObjectFlag(schema)
        return schema
    }

    private fun stripClosedObjectFlag(node: Any?) {
        when (node) {
            is JSONObject -> {
                val flag = node.opt("additionalProperties")
                if (flag is Boolean && !flag) node.remove("additionalProperties")
                val keys = node.keys().asSequence().toList()
                keys.forEach { stripClosedObjectFlag(node.opt(it)) }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) stripClosedObjectFlag(node.opt(i))
            }
        }
    }

    /**
     * Messages for the reply at [aiNodeId], from that reply's own parents.
     * Each stored tool round is an assistant call plus a tool result.
     * Rounds already on this reply follow the current user sentence.
     */
    fun messagesJson(
        tree: ConversationTree,
        aiNodeId: String,
        currentPrompt: String,
        customSystemPrompt: String,
        closingUserLine: String = "",
        clockEnabled: Boolean = false,
        documents: DocumentLibrary = DocumentLibrary.EMPTY,
        contextTokens: Int = 0,
        pasteConverted: Boolean = false,
        preservePriorThinking: Boolean = false,
    ): String {
        val arr = JSONArray()
        val aiNode = tree.nodes[aiNodeId]
        val ancestors = ArrayList<MessageNode>()
        var curr = aiNode?.parentId?.let { tree.nodes[it] }
        while (curr != null) {
            ancestors.add(0, curr)
            curr = curr.parentId?.let { tree.nodes[it] }
        }
        val currentUser = aiNode?.parentId?.let { tree.nodes[it] }?.takeIf { it.sender == "USER" }
        val currentAt = currentUser?.timestamp ?: System.currentTimeMillis()
        val chatStartedAt = ancestors.firstOrNull()?.timestamp ?: tree.createdAt
        val currentAttachments = currentUser?.attachments.orEmpty()
        val effectiveSystem = if (clockEnabled) {
            ClockTool.appendDateToSystem(customSystemPrompt, currentAt, chatStartedAt)
        } else {
            customSystemPrompt.trim()
        }
        if (effectiveSystem.isNotBlank()) {
            arr.put(role("system", effectiveSystem))
        }
        val anchorAt = ancestors.indexOfLast { it.route == "Context Memory Anchor" }
        val contextNodes = if (anchorAt >= 0) ancestors.subList(anchorAt, ancestors.size) else ancestors
        val history = when {
            contextNodes.size > 1 -> contextNodes.dropLast(1)
            contextNodes.isNotEmpty() && contextNodes[0].route == "Context Memory Anchor" -> listOf(contextNodes[0])
            else -> emptyList()
        }
        for (node in history) {
            appendHistory(arr, node, clockEnabled, documents, contextTokens, pasteConverted, preservePriorThinking)
        }
        arr.put(
            role(
                "user",
                InferenceTurnText.modelUserText(
                    currentPrompt,
                    currentAt,
                    clockEnabled,
                    currentAttachments,
                    includeSections = true,
                    documents,
                    contextTokens,
                    pasteConverted,
                ),
            ),
        )
        aiNode?.toolRounds?.let { appendRounds(arr, it, preservePriorThinking) }
        // The answer pass only. This line is not stored on the tree.
        if (closingUserLine.isNotBlank()) {
            arr.put(role("user", closingUserLine.trim()))
        }
        return arr.toString()
    }

    private fun appendHistory(
        arr: JSONArray,
        node: MessageNode,
        clockEnabled: Boolean,
        documents: DocumentLibrary,
        contextTokens: Int,
        pasteConverted: Boolean,
        preservePriorThinking: Boolean,
    ) {
        when {
            node.route == "Context Memory Anchor" -> arr.put(role("user", node.text.trim()))
            node.sender == "USER" -> arr.put(
                role(
                    "user",
                    InferenceTurnText.modelUserText(
                        node.text,
                        node.timestamp,
                        clockEnabled,
                        node.attachments,
                        includeSections = false,
                        documents,
                        contextTokens,
                        pasteConverted,
                    ),
                ),
            )
            node.sender == "AI" -> {
                appendRounds(arr, node.toolRounds, preservePriorThinking)
                val answer = plain(node.text)
                if (answer.isNotBlank()) {
                    val msg = role("assistant", answer)
                    if (preservePriorThinking) {
                        val reasoning = node.thinkingText
                            ?.let { org.bindx.chat.engine.ConversationEngine.stripThinkingMarkers(it) }
                            .orEmpty()
                        if (reasoning.isNotEmpty()) msg.put("reasoning_content", reasoning)
                    }
                    arr.put(msg)
                }
            }
        }
    }

    private fun appendRounds(arr: JSONArray, rounds: List<ToolRound>, preservePriorThinking: Boolean) {
        var i = 0
        while (i < rounds.size) {
            val first = rounds[i]
            val batch = mutableListOf(first)
            if (first.batchId.isNotBlank()) {
                var j = i + 1
                while (j < rounds.size && rounds[j].batchId == first.batchId) {
                    batch.add(rounds[j])
                    j++
                }
            }
            appendBatch(arr, batch, preservePriorThinking)
            i += batch.size
        }
    }

    private fun appendBatch(arr: JSONArray, batch: List<ToolRound>, preservePriorThinking: Boolean) {
        val calls = JSONArray()
        for (round in batch) {
            calls.put(
                JSONObject()
                    .put("id", round.id)
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", round.name)
                            .put("arguments", round.arguments),
                    )
                    .apply {
                        if (round.thoughtSignature.isNotBlank()) {
                            put("thought_signature", round.thoughtSignature)
                        }
                    },
            )
        }
        val assistantMsg = JSONObject()
            .put("role", "assistant")
            .put("content", batch.first().preface)
            .put("tool_calls", calls)
        if (preservePriorThinking) {
            val reasoning = org.bindx.chat.engine.ConversationEngine.stripThinkingMarkers(batch.first().thinking)
            if (reasoning.isNotEmpty()) assistantMsg.put("reasoning_content", reasoning)
        }
        arr.put(assistantMsg)
        for (round in batch) {
            arr.put(
                JSONObject()
                    .put("role", "tool")
                    .put("name", round.name)
                    .put("tool_call_id", round.id)
                    .put("content", round.result),
            )
        }
    }

    private fun role(role: String, content: String): JSONObject =
        JSONObject().put("role", role).put("content", content)

    private fun plain(text: String): String = InferenceTurnText.sanitizeContextText(text)
        .replace(Regex("(?is)<think>.*?</think>"), " ")
        .replace(Regex("(?is)</?think>"), " ")
        .trim()
}
