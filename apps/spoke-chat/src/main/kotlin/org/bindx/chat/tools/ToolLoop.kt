package org.bindx.chat.tools

import java.time.ZonedDateTime
import org.bindx.chat.ui.components.ModelOption
import org.json.JSONArray
import org.json.JSONObject

internal data class ParsedToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

internal sealed class ToolLoopDecision {
    data object Answer : ToolLoopDecision()
    data class Run(val call: ParsedToolCall) : ToolLoopDecision()
    data object Cap : ToolLoopDecision()
}

internal data class ToolRun(val text: String, val error: Boolean)

/**
 * [roundsAlreadyRun] is how many calls this turn already executed.
 * A call on the generation that reaches the cap still runs. Another generation does not.
 */
internal object ToolLoop {
    fun decide(toolCallsJson: String, roundsAlreadyRun: Int, maxRounds: Int): ToolLoopDecision {
        val call = firstCall(toolCallsJson) ?: return ToolLoopDecision.Answer
        if (roundsAlreadyRun >= maxRounds) return ToolLoopDecision.Cap
        return ToolLoopDecision.Run(call)
    }

    fun firstCall(toolCallsJson: String): ParsedToolCall? {
        if (toolCallsJson.isBlank()) return null
        val arr = runCatching { JSONArray(toolCallsJson) }.getOrNull() ?: return null
        if (arr.length() == 0) return null
        val obj = arr.optJSONObject(0) ?: return null
        val name = obj.optString("name").trim()
        if (name.isEmpty()) return null
        val id = obj.optString("id").trim().ifEmpty { "call-0" }
        return ParsedToolCall(id = id, name = name, arguments = obj.optString("arguments"))
    }
}

internal object SpokeToolRunner {
    fun run(name: String, arguments: String, now: ZonedDateTime = ZonedDateTime.now()): ToolRun {
        return when (name) {
            SpokeTools.CLOCK.functionName -> ToolRun(ClockTool.run(now), error = false)
            SpokeTools.CALCULATOR.functionName -> {
                val expr = expressionOf(arguments)
                CalculatorTool.run(expr).fold(
                    onSuccess = { ToolRun(it, error = false) },
                    onFailure = { ToolRun(it.message ?: "Not a math expression.", error = true) },
                )
            }
            else -> ToolRun("Unknown tool: $name", error = true)
        }
    }

    /** Calculator arguments are a JSON object. Anything else is the expression itself. */
    fun expressionOf(arguments: String): String {
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            if (obj != null && obj.has("expression")) return obj.optString("expression")
        }
        return trimmed
    }
}

internal object ToolSupport {
    fun isGguf(model: ModelOption): Boolean = model.format.equals("GGUF", ignoreCase = true)

    /** Cloud stays enabled. A non-GGUF model, or a resident template that cannot call tools, does not. */
    fun sheetEnabled(model: ModelOption?, resident: Int): Boolean {
        if (model == null || model.isCloud) return true
        if (model.format.isNotBlank() && !isGguf(model)) return false
        if (resident == 0) return false
        return true
    }

    /** Schemas for this turn. Cloud and a template that cannot call tools send none. */
    fun toolsForTurn(model: ModelOption?, settings: SpokeToolSettings, resident: Int): List<SpokeTool> {
        if (model?.isCloud == true) return emptyList()
        if (model != null && model.format.isNotBlank() && !isGguf(model)) return emptyList()
        if (resident == 0) return emptyList()
        return SpokeTools.offered(settings, templateSupportsTools = true)
    }
}

internal object ToolRoundText {
    fun title(name: String): String =
        SpokeTools.PHASE_1.firstOrNull { it.functionName == name }?.title ?: name

    fun summary(name: String, arguments: String): String = when (name) {
        SpokeTools.CLOCK.functionName -> "date, time, and time zone"
        SpokeTools.CALCULATOR.functionName -> oneLine(SpokeToolRunner.expressionOf(arguments))
        else -> oneLine(arguments)
    }

    fun oneLine(text: String): String {
        val line = text.replace(Regex("\\s+"), " ").trim()
        if (line.length <= 80) return line
        return line.take(79) + "…"
    }
}
