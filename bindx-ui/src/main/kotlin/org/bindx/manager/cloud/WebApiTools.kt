package org.bindx.manager.cloud

import org.bindx.core.InferenceRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Role messages and tool schemas for a Web API model.
 * The provider applies these in its own chat template. Spoke's loop reads the calls back as
 * `{id, name, arguments}`.
 */
internal object WebApiTools {
    data class AnthropicTurn(val system: String?, val messages: JSONArray)

    data class GeminiTurn(val system: String?, val contents: JSONArray)

    /** The OpenAI messages array, or null when this turn is still a flat prompt. */
    fun messagesBody(chatMessagesJson: String?, prompt: String): String? {
        val marker = chatMessagesJson?.takeIf { it.isNotBlank() } ?: return null
        val body = if (marker == InferenceRequest.CHAT_MESSAGES_IN_PROMPT) prompt else marker
        val trimmed = body.trim()
        if (!trimmed.startsWith("[")) return null
        return runCatching { JSONArray(trimmed) }.map { trimmed }.getOrNull()
    }

    /** OpenAI tool definitions, or null when this turn offers none. */
    fun toolsArray(toolsJson: String?): JSONArray? {
        val trimmed = toolsJson?.trim().orEmpty()
        if (!trimmed.startsWith("[")) return null
        val tools = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
        if (tools.length() == 0) return null
        return tools
    }

    fun systemText(messagesJson: String, systemPrompt: String?): String? {
        val messages = JSONArray(messagesJson)
        val fromMessages = StringBuilder()
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            if (message.optString("role") != "system") continue
            val text = message.optString("content").trim()
            if (text.isEmpty()) continue
            if (fromMessages.isNotEmpty()) fromMessages.append("\n\n")
            fromMessages.append(text)
        }
        if (fromMessages.isNotEmpty()) return fromMessages.toString()
        return systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun anthropic(messagesJson: String, systemPrompt: String?): AnthropicTurn {
        val messages = JSONArray(messagesJson)
        val out = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            when (message.optString("role")) {
                "system" -> Unit
                "assistant" -> appendAnthropic(out, "assistant", anthropicAssistant(message))
                "tool" -> appendAnthropic(out, "user", anthropicToolResult(message))
                else -> appendAnthropic(out, "user", message.optString("content"))
            }
        }
        return AnthropicTurn(systemText(messagesJson, systemPrompt), out)
    }

    fun gemini(messagesJson: String, systemPrompt: String?): GeminiTurn {
        val messages = JSONArray(messagesJson)
        val contents = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            when (message.optString("role")) {
                "system" -> Unit
                "assistant" -> appendGemini(contents, "model", geminiModelParts(message))
                "tool" -> appendGemini(contents, "user", geminiToolResponse(message))
                else -> {
                    val text = message.optString("content")
                    if (text.isNotEmpty()) {
                        appendGemini(contents, "user", JSONArray().put(JSONObject().put("text", text)))
                    }
                }
            }
        }
        return GeminiTurn(systemText(messagesJson, systemPrompt), contents)
    }

    /** Responses input. System text stays on `instructions`, not in this array. */
    fun responsesInput(messagesJson: String): JSONArray {
        val messages = JSONArray(messagesJson)
        val input = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            when (message.optString("role")) {
                "system" -> Unit
                "assistant" -> {
                    val text = assistantTextWithReasoning(message)
                    if (text.isNotBlank()) {
                        input.put(JSONObject().put("role", "assistant").put("content", text))
                    }
                    val calls = message.optJSONArray("tool_calls") ?: continue
                    for (c in 0 until calls.length()) {
                        val call = calls.optJSONObject(c) ?: continue
                        val function = call.optJSONObject("function")
                        input.put(
                            JSONObject()
                                .put("type", "function_call")
                                .put("call_id", call.optString("id").ifBlank { "call-$c" })
                                .put("name", function?.optString("name").orEmpty().ifBlank { call.optString("name") })
                                .put("arguments", function?.optString("arguments") ?: call.optString("arguments")),
                        )
                    }
                }
                "tool" -> input.put(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", message.optString("tool_call_id").ifBlank { message.optString("id") })
                        .put("output", message.optString("content")),
                )
                else -> input.put(JSONObject().put("role", "user").put("content", message.optString("content")))
            }
        }
        return input
    }

    fun anthropicTools(tools: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until tools.length()) {
            val function = functionOf(tools.optJSONObject(i)) ?: continue
            out.put(
                JSONObject()
                    .put("name", function.optString("name"))
                    .put("description", function.optString("description"))
                    .put("input_schema", function.optJSONObject("parameters") ?: JSONObject()),
            )
        }
        return out
    }

    fun geminiTool(tools: JSONArray): JSONObject {
        val declarations = JSONArray()
        for (i in 0 until tools.length()) {
            val function = functionOf(tools.optJSONObject(i)) ?: continue
            declarations.put(
                JSONObject()
                    .put("name", function.optString("name"))
                    .put("description", function.optString("description"))
                    .put("parameters", sanitizeGeminiSchema(function.optJSONObject("parameters") ?: JSONObject())),
            )
        }
        return JSONObject().put("functionDeclarations", declarations)
    }

    internal fun sanitizeGeminiSchema(schema: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = schema.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in GEMINI_SCHEMA_KEYS) continue
            val value = schema.opt(key)
            when (key) {
                "properties" -> if (value is JSONObject) {
                    val sanitizedProps = JSONObject()
                    val propKeys = value.keys()
                    while (propKeys.hasNext()) {
                        val propKey = propKeys.next()
                        val propVal = value.opt(propKey)
                        sanitizedProps.put(propKey, if (propVal is JSONObject) sanitizeGeminiSchema(propVal) else propVal)
                    }
                    out.put(key, sanitizedProps)
                }
                "items" -> out.put(key, if (value is JSONObject) sanitizeGeminiSchema(value) else value)
                "anyOf" -> if (value is JSONArray) {
                    val sanitizedArray = JSONArray()
                    for (i in 0 until value.length()) {
                        val elem = value.opt(i)
                        sanitizedArray.put(if (elem is JSONObject) sanitizeGeminiSchema(elem) else elem)
                    }
                    out.put(key, sanitizedArray)
                }
                else -> out.put(key, value)
            }
        }
        return out
    }

    private val GEMINI_SCHEMA_KEYS = setOf(
        "type",
        "format",
        "title",
        "description",
        "nullable",
        "enum",
        "maxItems",
        "minItems",
        "properties",
        "required",
        "minProperties",
        "maxProperties",
        "minLength",
        "maxLength",
        "pattern",
        "example",
        "anyOf",
        "propertyOrdering",
        "default",
        "items",
        "minimum",
        "maximum",
    )

    fun responsesTools(tools: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until tools.length()) {
            val function = functionOf(tools.optJSONObject(i)) ?: continue
            out.put(
                JSONObject()
                    .put("type", "function")
                    .put("name", function.optString("name"))
                    .put("description", function.optString("description"))
                    .put("parameters", function.optJSONObject("parameters") ?: JSONObject()),
            )
        }
        return out
    }

    fun fragments(protocol: ApiProtocol, json: JSONObject): List<ToolFragment> = when (protocol) {
        ApiProtocol.OPENAI_CHAT -> openAiFragments(json)
        ApiProtocol.OPENAI_RESPONSES -> responsesFragments(json)
        ApiProtocol.ANTHROPIC_MESSAGES -> anthropicFragments(json)
        ApiProtocol.GEMINI -> geminiFragments(json)
    }

    private fun functionOf(tool: JSONObject?): JSONObject? {
        if (tool == null) return null
        return tool.optJSONObject("function") ?: tool
    }

    private fun assistantTextWithReasoning(message: JSONObject): String {
        val text = message.optString("content")
        val reasoning = message.optString("reasoning_content").trim()
        if (reasoning.isEmpty()) return text
        val wrapped = "<think>\n$reasoning\n</think>"
        return if (text.isBlank()) wrapped else "$wrapped\n$text"
    }

    private fun anthropicAssistant(message: JSONObject): Any {
        val calls = message.optJSONArray("tool_calls")
        val text = assistantTextWithReasoning(message)
        if (calls == null || calls.length() == 0) return text
        val blocks = JSONArray()
        if (text.isNotBlank()) {
            blocks.put(JSONObject().put("type", "text").put("text", text))
        }
        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: continue
            val function = call.optJSONObject("function")
            val name = function?.optString("name").orEmpty().ifBlank { call.optString("name") }
            val arguments = function?.optString("arguments") ?: call.optString("arguments")
            blocks.put(
                JSONObject()
                    .put("type", "tool_use")
                    .put("id", call.optString("id").ifBlank { "call-$i" })
                    .put("name", name)
                    .put("input", jsonObject(arguments)),
            )
        }
        return blocks
    }

    private fun anthropicToolResult(message: JSONObject): JSONArray {
        val block = JSONObject()
            .put("type", "tool_result")
            .put("tool_use_id", message.optString("tool_call_id").ifBlank { message.optString("id").ifBlank { "call-0" } })
            .put("content", message.optString("content"))
        return JSONArray().put(block)
    }

    private fun appendAnthropic(out: JSONArray, role: String, content: Any) {
        val last = if (out.length() == 0) null else out.optJSONObject(out.length() - 1)
        if (last != null && last.optString("role") == role) {
            last.put("content", mergeBlocks(last.opt("content"), content))
        } else {
            out.put(JSONObject().put("role", role).put("content", content))
        }
    }

    private fun mergeBlocks(left: Any?, right: Any): JSONArray {
        val merged = JSONArray()
        appendBlocks(merged, left)
        appendBlocks(merged, right)
        return merged
    }

    private fun appendBlocks(out: JSONArray, value: Any?) {
        when (value) {
            is JSONArray -> {
                for (i in 0 until value.length()) out.put(value.get(i))
            }
            is String -> {
                if (value.isNotEmpty()) out.put(JSONObject().put("type", "text").put("text", value))
            }
        }
    }

    private fun geminiModelParts(message: JSONObject): JSONArray {
        val parts = JSONArray()
        val reasoning = message.optString("reasoning_content").trim()
        if (reasoning.isNotEmpty()) {
            parts.put(JSONObject().put("thought", true).put("text", reasoning))
        }
        val text = message.optString("content")
        if (text.isNotBlank()) parts.put(JSONObject().put("text", text))
        val calls = message.optJSONArray("tool_calls") ?: return parts
        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: continue
            val function = call.optJSONObject("function")
            val name = function?.optString("name").orEmpty().ifBlank { call.optString("name") }
            if (name.isBlank()) continue
            val arguments = function?.optString("arguments") ?: call.optString("arguments")
            val sig = call.optString("thought_signature")
                .ifBlank { call.optString("thoughtSignature") }
                .ifBlank { "skip_thought_signature_validator" }
            val part = JSONObject().put(
                "functionCall",
                JSONObject().put("name", name).put("args", jsonObject(arguments)),
            )
            part.put("thoughtSignature", sig)
            parts.put(part)
        }
        return parts
    }

    fun stripOpenAiThoughtSignatures(messages: JSONArray) {
        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            val calls = msg.optJSONArray("tool_calls") ?: continue
            for (c in 0 until calls.length()) {
                val call = calls.optJSONObject(c) ?: continue
                call.remove("thought_signature")
                call.remove("thoughtSignature")
            }
        }
    }

    private fun geminiToolResponse(message: JSONObject): JSONArray {
        val name = message.optString("name").ifBlank { "tool" }
        return JSONArray().put(
            JSONObject().put(
                "functionResponse",
                JSONObject().put("name", name).put("response", responseObject(message.optString("content"))),
            ),
        )
    }

    private fun appendGemini(contents: JSONArray, role: String, parts: JSONArray) {
        if (parts.length() == 0) return
        val last = if (contents.length() == 0) null else contents.optJSONObject(contents.length() - 1)
        if (last != null && last.optString("role") == role) {
            val existing = last.getJSONArray("parts")
            for (i in 0 until parts.length()) existing.put(parts.get(i))
        } else {
            contents.put(JSONObject().put("role", role).put("parts", parts))
        }
    }

    private fun jsonObject(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrElse { JSONObject().put("raw", raw) }
        }
        if (trimmed.isEmpty()) return JSONObject()
        return JSONObject().put("raw", raw)
    }

    private fun responseObject(content: String): JSONObject {
        val trimmed = content.trim()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrElse { JSONObject().put("result", content) }
        }
        return JSONObject().put("result", content)
    }

    private fun openAiFragments(json: JSONObject): List<ToolFragment> {
        val choices = json.optJSONArray("choices") ?: return emptyList()
        val delta = choices.optJSONObject(0)?.optJSONObject("delta") ?: return emptyList()
        val calls = delta.optJSONArray("tool_calls") ?: return emptyList()
        val fragments = ArrayList<ToolFragment>(calls.length())
        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: continue
            val function = call.optJSONObject("function")
            fragments.add(
                ToolFragment(
                    index = if (call.has("index")) call.optInt("index") else i,
                    id = call.optString("id"),
                    name = function?.optString("name").orEmpty(),
                    arguments = function?.optString("arguments").orEmpty(),
                ),
            )
        }
        return fragments
    }

    private fun anthropicFragments(json: JSONObject): List<ToolFragment> {
        when (json.optString("type")) {
            "content_block_start" -> {
                val block = json.optJSONObject("content_block") ?: return emptyList()
                if (block.optString("type") != "tool_use") return emptyList()
                return listOf(
                    ToolFragment(
                        index = json.optInt("index"),
                        id = block.optString("id"),
                        name = block.optString("name"),
                    ),
                )
            }
            "content_block_delta" -> {
                val delta = json.optJSONObject("delta") ?: return emptyList()
                if (delta.optString("type") != "input_json_delta") return emptyList()
                return listOf(
                    ToolFragment(
                        index = json.optInt("index"),
                        arguments = delta.optString("partial_json"),
                    ),
                )
            }
        }
        return emptyList()
    }

    private fun geminiFragments(json: JSONObject): List<ToolFragment> {
        val candidates = json.optJSONArray("candidates") ?: return emptyList()
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return emptyList()
        val fragments = ArrayList<ToolFragment>()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val call = part.optJSONObject("functionCall") ?: continue
            val name = call.optString("name")
            if (name.isBlank()) continue
            val args = call.optJSONObject("args")
            val thoughtSignature = part.optString("thoughtSignature").ifBlank { part.optString("thought_signature") }
            fragments.add(
                ToolFragment(
                    index = fragments.size,
                    name = name,
                    arguments = args?.toString() ?: "{}",
                    argumentsReplace = true,
                    thoughtSignature = thoughtSignature,
                ),
            )
        }
        return fragments
    }

    private fun responsesFragments(json: JSONObject): List<ToolFragment> {
        when (json.optString("type")) {
            "response.output_item.added" -> {
                val item = json.optJSONObject("item") ?: return emptyList()
                if (item.optString("type") != "function_call") return emptyList()
                return listOf(
                    ToolFragment(
                        index = json.optInt("output_index"),
                        id = item.optString("call_id").ifBlank { item.optString("id") },
                        name = item.optString("name"),
                        arguments = item.optString("arguments"),
                    ),
                )
            }
            "response.function_call_arguments.delta" -> return listOf(
                ToolFragment(
                    index = json.optInt("output_index"),
                    arguments = json.optString("delta"),
                ),
            )
            "response.function_call_arguments.done" -> return listOf(
                ToolFragment(
                    index = json.optInt("output_index"),
                    arguments = json.optString("arguments"),
                    argumentsReplace = true,
                ),
            )
        }
        return emptyList()
    }
}

data class ToolFragment(
    val index: Int,
    val id: String = "",
    val name: String = "",
    val arguments: String = "",
    val argumentsReplace: Boolean = false,
    val thoughtSignature: String = "",
)

/** Tool-call pieces from one streamed reply, in provider order. */
internal class WebApiToolCalls {
    private class Slot(
        var id: String = "",
        var name: String = "",
        val args: StringBuilder = StringBuilder(),
        var thoughtSignature: String = "",
    )

    private val slots = LinkedHashMap<Int, Slot>()

    fun add(fragments: List<ToolFragment>) {
        for (fragment in fragments) {
            val slot = slots.getOrPut(fragment.index) { Slot() }
            if (fragment.id.isNotBlank()) slot.id = fragment.id
            if (fragment.name.isNotBlank()) slot.name = fragment.name
            if (fragment.argumentsReplace) slot.args.clear()
            if (fragment.arguments.isNotEmpty()) slot.args.append(fragment.arguments)
            if (fragment.thoughtSignature.isNotBlank()) slot.thoughtSignature = fragment.thoughtSignature
        }
    }

    /** Latest active tool call `(name, argumentsTail)` for live UI drafting previews. */
    fun latestPreview(maxChars: Int = 3_500): Pair<String, String>? {
        val active = slots.values.lastOrNull { it.name.isNotBlank() } ?: return null
        val raw = active.args.toString()
        val clipped = if (raw.length > maxChars) raw.takeLast(maxChars) else raw
        return active.name to clipped
    }

    /** `{id, name, arguments}` array, or empty when the reply called nothing. */
    fun toJson(): String {
        val calls = JSONArray()
        for ((index, slot) in slots) {
            if (slot.name.isBlank()) continue
            calls.put(
                JSONObject()
                    .put("id", slot.id.ifBlank { "call-$index" })
                    .put("name", slot.name)
                    .put("arguments", slot.args.toString())
                    .apply {
                        if (slot.thoughtSignature.isNotBlank()) {
                            put("thought_signature", slot.thoughtSignature)
                        }
                    },
            )
        }
        if (calls.length() == 0) return ""
        return calls.toString()
    }
}
