package org.bindx.runtime.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI chat messages and tool schemas, as Spoke already sends them, split into the
 * pieces a LiteRT conversation accepts. The engine does not run the tools.
 */
internal object LiteRtTranscript {
    data class Spec(val descriptionJson: String)

    data class Call(val name: String, val arguments: Map<String, Any?>)

    sealed class Turn {
        data class User(val text: String) : Turn()
        data class Model(val text: String, val calls: List<Call>) : Turn()
        data class Tool(val name: String, val result: String) : Turn()
    }

    data class Plan(
        val system: String?,
        val toolSpecs: List<Spec>,
        val history: List<Turn>,
        val outgoing: Turn,
    )

    fun plan(messagesJson: String, toolsJson: String?, extraSystem: String?): Plan {
        val messages = JSONArray(messagesJson)
        val systemParts = ArrayList<String>()
        val turns = ArrayList<Turn>()
        for (i in 0 until messages.length()) {
            val obj = messages.optJSONObject(i) ?: continue
            when (obj.optString("role")) {
                "system" -> {
                    val text = contentText(obj).trim()
                    if (text.isNotEmpty()) systemParts.add(text)
                }
                "user" -> turns.add(Turn.User(contentText(obj)))
                "assistant" -> turns.add(Turn.Model(contentText(obj), callsOf(obj.optJSONArray("tool_calls"))))
                "tool" -> turns.add(
                    Turn.Tool(obj.optString("name").trim().ifEmpty { "tool" }, contentText(obj)),
                )
            }
        }
        val extra = extraSystem?.trim().orEmpty()
        if (extra.isNotEmpty() && systemParts.none { it == extra }) systemParts.add(0, extra)
        return Plan(
            system = systemParts.joinToString("\n\n").ifBlank { null },
            toolSpecs = toolSpecs(toolsJson),
            history = if (turns.size <= 1) emptyList() else turns.dropLast(1),
            outgoing = turns.lastOrNull() ?: Turn.User(""),
        )
    }

    private val flatTurnMarker = Regex("""(?m)^(User|Assistant): """)

    /**
     * Split a flat Spoke/Playground transcript (`System: ...\n\nUser: ...\nAssistant: ...\n\nUser: ...`)
     * into structured [history] + [outgoing] turns so LiteRT-LM cold prefills and mid-chat model
     * switches see alternating `user` / `model` roles rather than a pasted transcript inside one user turn.
     */
    fun planFlatPrompt(prompt: String, extraSystem: String?): Plan {
        val systemParts = ArrayList<String>()
        var rest = prompt
        if (rest.startsWith("System: ")) {
            val lfSep = rest.indexOf("\n\n")
            val crlfSep = rest.indexOf("\r\n\r\n")
            val (sep, sepLen) = when {
                crlfSep >= 0 && (lfSep < 0 || crlfSep < lfSep) -> crlfSep to 4
                lfSep >= 0 -> lfSep to 2
                else -> -1 to 0
            }
            if (sep >= 0) {
                val sys = rest.substring("System: ".length, sep).trim()
                if (sys.isNotEmpty()) systemParts.add(sys)
                rest = rest.substring(sep + sepLen)
            }
        }
        val extra = extraSystem?.trim().orEmpty()
        if (extra.isNotEmpty() && systemParts.none { it == extra }) systemParts.add(0, extra)

        val trimmedRest = rest.trim()
        val turns = ArrayList<Turn>()
        if (trimmedRest.isNotEmpty()) {
            val matches = flatTurnMarker.findAll(rest).toList()
            val firstUserIdx = matches.indexOfFirst { it.groupValues[1] == "User" }
            if (firstUserIdx < 0) {
                turns.add(Turn.User(trimmedRest))
            } else {
                fun appendUser(raw: String) {
                    val text = raw.trim()
                    if (text.isEmpty()) return
                    val last = turns.lastOrNull()
                    if (last is Turn.User) {
                        turns[turns.lastIndex] = Turn.User("${last.text}\n\n$text")
                    } else {
                        turns.add(Turn.User(text))
                    }
                }
                fun appendModel(raw: String) {
                    val text = raw.trim()
                    if (text.isEmpty()) return
                    val last = turns.lastOrNull()
                    if (last is Turn.Model && last.calls.isEmpty()) {
                        turns[turns.lastIndex] = Turn.Model("${last.text}\n\n$text", emptyList())
                    } else {
                        turns.add(Turn.Model(text, emptyList()))
                    }
                }
                val firstUserPos = matches[firstUserIdx].range.first
                if (firstUserPos > 0) {
                    appendUser(rest.substring(0, firstUserPos))
                }
                for (i in firstUserIdx until matches.size) {
                    val isUser = matches[i].groupValues[1] == "User"
                    val start = matches[i].range.last + 1
                    val end = if (i + 1 < matches.size) matches[i + 1].range.first else rest.length
                    val slice = rest.substring(start, end)
                    if (isUser) appendUser(slice) else appendModel(slice)
                }
                if (turns.isEmpty()) {
                    turns.add(Turn.User(trimmedRest))
                }
            }
        }
        return Plan(
            system = systemParts.joinToString("\n\n").ifBlank { null },
            toolSpecs = emptyList(),
            history = if (turns.size <= 1) emptyList() else turns.dropLast(1),
            outgoing = turns.lastOrNull() ?: Turn.User(""),
        )
    }

    /** `{id, name, arguments}` array, the shape Spoke's tool loop already reads. */
    fun callsJson(calls: List<Call>): String {
        if (calls.isEmpty()) return ""
        val arr = JSONArray()
        calls.forEachIndexed { index, call ->
            arr.put(
                JSONObject()
                    .put("id", "call-$index")
                    .put("name", call.name)
                    .put("arguments", mapToJson(call.arguments).toString()),
            )
        }
        return arr.toString()
    }

    private fun toolSpecs(toolsJson: String?): List<Spec> {
        if (toolsJson.isNullOrBlank()) return emptyList()
        val arr = JSONArray(toolsJson)
        val specs = ArrayList<Spec>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val function = item.optJSONObject("function") ?: item
            val name = function.optString("name").trim()
            if (name.isEmpty()) continue
            val spec = JSONObject().put("name", name)
            val description = function.optString("description")
            if (description.isNotEmpty()) spec.put("description", description)
            if (function.has("parameters") && !function.isNull("parameters")) {
                spec.put("parameters", function.get("parameters"))
            }
            specs.add(Spec(spec.toString()))
        }
        return specs
    }

    private fun callsOf(arr: JSONArray?): List<Call> {
        if (arr == null) return emptyList()
        val calls = ArrayList<Call>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val function = item.optJSONObject("function") ?: item
            val name = function.optString("name").trim()
            if (name.isEmpty()) continue
            val raw = if (function.has("arguments") && !function.isNull("arguments")) function.get("arguments") else null
            calls.add(Call(name, argumentsMap(raw)))
        }
        return calls
    }

    private fun contentText(obj: JSONObject): String {
        if (!obj.has("content") || obj.isNull("content")) return ""
        return when (val content = obj.get("content")) {
            is String -> content
            is JSONArray -> {
                val parts = ArrayList<String>()
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i)
                    when {
                        part != null && part.optString("type") == "text" -> parts.add(part.optString("text"))
                        content.opt(i) is String -> parts.add(content.optString(i))
                    }
                }
                parts.joinToString("")
            }
            else -> content.toString()
        }
    }

    private fun argumentsMap(raw: Any?): Map<String, Any?> = when (raw) {
        null, JSONObject.NULL -> emptyMap()
        is JSONObject -> jsonToMap(raw)
        is String -> {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) {
                runCatching { jsonToMap(JSONObject(trimmed)) }.getOrElse { mapOf("arguments" to raw) }
            } else if (trimmed.isEmpty()) {
                emptyMap()
            } else {
                mapOf("arguments" to raw)
            }
        }
        else -> mapOf("arguments" to raw.toString())
    }

    private fun jsonToMap(obj: JSONObject): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = fromJson(obj.get(key))
        }
        return map
    }

    private fun fromJson(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> jsonToMap(value)
        is JSONArray -> (0 until value.length()).map { fromJson(value.get(it)) }
        else -> value
    }

    private fun mapToJson(map: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((key, value) in map) obj.put(key, toJson(value))
        return obj
    }

    private fun toJson(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> {
            val nested = JSONObject()
            value.forEach { (key, nestedValue) -> nested.put(key.toString(), toJson(nestedValue)) }
            nested
        }
        is List<*> -> {
            val arr = JSONArray()
            value.forEach { arr.put(toJson(it)) }
            arr
        }
        else -> value
    }
}
