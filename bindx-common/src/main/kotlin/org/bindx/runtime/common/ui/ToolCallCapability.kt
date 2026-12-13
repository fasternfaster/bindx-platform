package org.bindx.runtime.common.ui

/**
 * Whether a model can call tools (AST-05.4.3, SPOKE-15).
 * Unknown stays unknown: the icon stays hidden and the toolbox does not claim the model lacks tools.
 * Tools is not a pipeline modality.
 */
enum class ToolCallFact {
    UNKNOWN,
    ABLE,
    UNABLE,
}

data class SchemaGate(
    val sendSchemas: Boolean,
    val warning: String?,
)

object ToolCallCapability {
    const val CANNOT_USE_TOOLS = "This model cannot use tools."

    private val ABLE_PROTOCOLS = setOf(
        "OPENAI_CHAT",
        "OPENAI_CHAT_COMPLETIONS",
        "OPENAI_RESPONSES",
        "ANTHROPIC_MESSAGES",
        "GEMINI",
        "GOOGLE_GEMINI",
    )

    /**
     * [ggufSupportsTools] is the chat-template cap. Null means the GGUF has not been read yet.
     * A blank [protocol] on a Web API row stays unknown.
     */
    fun fact(
        format: String,
        path: String,
        webApi: Boolean,
        protocol: String,
        ggufSupportsTools: Boolean?,
    ): ToolCallFact {
        val leaf = leafOf(path)
        if (webApi || path.startsWith("webapi://") || format.equals("API", ignoreCase = true)) {
            return webFact(protocol)
        }
        if (leaf.endsWith(".tflite")) return ToolCallFact.UNABLE
        if (leaf.endsWith(".litertlm")) return ToolCallFact.ABLE
        if (format.equals("GGUF", ignoreCase = true) || leaf.endsWith(".gguf")) {
            return when (ggufSupportsTools) {
                true -> ToolCallFact.ABLE
                false -> ToolCallFact.UNABLE
                null -> ToolCallFact.UNKNOWN
            }
        }
        if (format.equals("TensorFold", ignoreCase = true)) return ToolCallFact.ABLE
        if (isLiteRtFormat(format)) return ToolCallFact.ABLE
        if (format.isBlank() && !knownOnDeviceLeaf(leaf)) return ToolCallFact.UNKNOWN
        return ToolCallFact.UNABLE
    }

    fun asNullable(fact: ToolCallFact): Boolean? = when (fact) {
        ToolCallFact.ABLE -> true
        ToolCallFact.UNABLE -> false
        ToolCallFact.UNKNOWN -> null
    }

    /** A catalog boolean wins. A missing boolean is derived, and a GGUF without caps stays unknown. */
    fun publish(
        explicit: Boolean?,
        format: String,
        path: String,
        webApi: Boolean,
        protocol: String = "",
    ): Boolean? = explicit ?: asNullable(fact(format, path, webApi, protocol, ggufSupportsTools = null))

    fun showsIcon(fact: ToolCallFact): Boolean = fact == ToolCallFact.ABLE

    fun matchesToolsFilter(canCallTools: Boolean?): Boolean = canCallTools == true

    fun warning(fact: ToolCallFact, toolsOn: Boolean): String? =
        if (fact == ToolCallFact.UNABLE && toolsOn) CANNOT_USE_TOOLS else null

    /**
     * [todayWouldSend] is what the current offer list would send.
     * When [todaySendsWheneverToolsOn] is true, an unknown model does not send those schemas.
     * When it is false, an unknown model leaves [todayWouldSend] alone.
     */
    fun schemaGate(
        fact: ToolCallFact,
        toolsOn: Boolean,
        todayWouldSend: Boolean,
        todaySendsWheneverToolsOn: Boolean,
    ): SchemaGate {
        if (!toolsOn) return SchemaGate(sendSchemas = false, warning = null)
        return when (fact) {
            ToolCallFact.UNABLE -> SchemaGate(sendSchemas = false, warning = CANNOT_USE_TOOLS)
            ToolCallFact.ABLE -> SchemaGate(sendSchemas = todayWouldSend, warning = null)
            ToolCallFact.UNKNOWN -> if (todaySendsWheneverToolsOn) {
                SchemaGate(sendSchemas = false, warning = null)
            } else {
                SchemaGate(sendSchemas = todayWouldSend, warning = null)
            }
        }
    }

    fun showParkingToolsIcon(canCallTools: Boolean?, toolCallInFlight: Boolean): Boolean =
        canCallTools == true && toolCallInFlight

    private fun webFact(protocol: String): ToolCallFact {
        val trimmed = protocol.trim()
        if (trimmed.isEmpty()) return ToolCallFact.UNKNOWN
        val key = trimmed.uppercase().replace('-', '_').replace(' ', '_')
        return if (key in ABLE_PROTOCOLS) ToolCallFact.ABLE else ToolCallFact.UNABLE
    }

    private fun isLiteRtFormat(format: String): Boolean {
        val key = format.trim().uppercase().replace('-', '_').replace(' ', '_')
        return key == "LITERT" || key == "LITERTLM" || key == "LITE_RT"
    }

    private fun knownOnDeviceLeaf(leaf: String): Boolean =
        leaf.endsWith(".onnx") ||
            leaf.endsWith(".bin") ||
            leaf.endsWith(".ggml") ||
            leaf.endsWith(".safetensors") ||
            leaf.endsWith(".task")

    private fun leafOf(path: String): String =
        path.substringBefore('?')
            .substringBefore('#')
            .trimEnd('/')
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .lowercase()
}
