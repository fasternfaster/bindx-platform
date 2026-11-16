package org.bindx.chat.tools

import org.json.JSONObject

/** The Inspector row for one finished tool call. The daemon drops it when capture is off. */
internal object ToolAudit {
    const val REDACTED = "[redacted]"

    data class Row(
        val prompt: String,
        val responseText: String,
        val routeUsed: String,
        val durationMs: Long,
    )

    fun row(name: String, arguments: String, outcome: ToolRun, durationMs: Long): Row = Row(
        prompt = prompt(name, arguments),
        responseText = outcome.text,
        routeUsed = "Tool / $name", // Hub prunes rows whose route starts with "Tool / "
        durationMs = durationMs,
    )

    fun prompt(name: String, arguments: String): String {
        val args = redactArguments(arguments).trim()
        return if (args.isEmpty()) name else "$name\n$args"
    }

    /** Replaces secret header values. A call with no such header keeps its original argument text. */
    fun redactArguments(arguments: String): String {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return arguments
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return arguments
        val headers = obj.optJSONObject("headers") ?: return arguments
        val names = headers.keys().asSequence().toList()
        var changed = false
        for (header in names) {
            if (!isSecretHeader(header)) continue
            headers.put(header, REDACTED)
            changed = true
        }
        return if (changed) obj.toString() else arguments
    }

    fun isSecretHeader(name: String): Boolean {
        val key = name.trim()
        if (key.equals("Authorization", ignoreCase = true)) return true
        if (key.equals("Proxy-Authorization", ignoreCase = true)) return true
        if (key.equals("Cookie", ignoreCase = true)) return true
        if (key.equals("Set-Cookie", ignoreCase = true)) return true
        return key.contains("api-key", ignoreCase = true) ||
            key.contains("apikey", ignoreCase = true) ||
            key.contains("token", ignoreCase = true) ||
            key.contains("secret", ignoreCase = true)
    }
}
