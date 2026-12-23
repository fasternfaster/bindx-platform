package org.bindx.chat.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Tiered tool discovery for Spoke Chat:
 * - Tier 0: context-gated follower tools (omitted until their prerequisite state exists).
 * - Tier 1: core eager tools sent in `toolsJson` on every turn.
 * - Tier 2: deferred tools listed as a 1-line catalog in the system prompt and loaded on demand
 *   via [LOAD_TOOLS_FUNCTION_NAME] (`load_tools`), keeping `toolsJson` immutable on local models
 *   for KV prefix reuse.
 */
internal object ToolDiscovery {
    const val LOAD_TOOLS_FUNCTION_NAME = "load_tools"
    const val MAX_DISCOVERY_ROUNDS = 3
    const val MIN_TOOLS_TO_DEFER = 6
    const val MIN_TOKENS_TO_DEFER = 1000
    const val MAX_CATALOG_LINES = 25
    private const val MAX_HINT_CHARS = 84

    /**
     * Tier 1 core tools + Tier 0 context-gated tools (already 0 tokens until active).
     * Remaining enabled tools (Workspace, Code, Phone data, Memory write/recall, Canvas write,
     * Web request, Picture gen, Skills, MCP servers, Platform tools) are Tier 2 deferred when
     * discovery is active.
     */
    val EAGER_BUILTINS: Set<String> = setOf(
        SpokeTools.CLOCK.functionName,
        SpokeTools.CALCULATOR.functionName,
        SpokeTools.SEARCH_CHAT.functionName,
        SpokeTools.WEB_SEARCH.functionName,
        SpokeTools.OPEN_PAGE.functionName,
        SpokeTools.ASK_USER.functionName,
        // Context-gated Tier 0 tools: only present when their state is active in this chat/turn.
        SpokeTools.READ_DOCUMENT.functionName,
        SpokeTools.SEARCH_DOCUMENT.functionName,
        SpokeTools.SEARCH_PAGE.functionName,
        SpokeTools.READ_PAGE.functionName,
        SpokeTools.VIEW_PAGE.functionName,
        SpokeTools.SCROLL_PAGE.functionName,
        SpokeTools.CLICK_PAGE.functionName,
        SpokeTools.TYPE_PAGE.functionName,
        SpokeTools.ZOOM_IMAGE.functionName,
        SpokeTools.ZOOM_POINT.functionName,
        SpokeTools.ZOOM_TILE.functionName,
        SpokeTools.PAN_IMAGE.functionName,
        SpokeTools.ASK_PICTURE.functionName,
        SpokeTools.CANVAS_EDIT.functionName,
        SpokeTools.CANVAS_READ.functionName,
    )

    val LOAD_TOOLS_TOOL: DynamicTool = DynamicTool(
        functionName = LOAD_TOOLS_FUNCTION_NAME,
        title = "Load tools",
        modelDescription = "Load full parameter schemas for deferred tools. Always call this before invoking any deferred tool so you have its exact required parameter names.",
        parametersJson = """{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"},"description":"Exact tool names from the deferred tools list."},"query":{"type":"string","description":"Optional keyword to search deferred tools by name or purpose."}}}""",
        leavesPhone = false,
    )

    data class ToolPartition(
        val eagerTools: List<OfferedTool>,
        val deferredTools: List<OfferedTool>,
        val catalogPrompt: String,
        val deferredActive: Boolean,
    )

    fun isDeferredCandidate(tool: OfferedTool): Boolean =
        tool.functionName != LOAD_TOOLS_FUNCTION_NAME && tool.functionName !in EAGER_BUILTINS

    /**
     * Partitions [allEnabled] into Tier 1 eager tools and Tier 2 deferred tools.
     * Discovery activates only when [discoveryEnabled] is true, at least one tool is deferrable,
     * and the enabled toolset exceeds [MIN_TOOLS_TO_DEFER] or [MIN_TOKENS_TO_DEFER].
     */
    fun partition(
        allEnabled: List<OfferedTool>,
        discoveryEnabled: Boolean,
        unlockedNames: Set<String> = emptySet(),
        promoteUnlockedToEager: Boolean = false,
    ): ToolPartition {
        if (!discoveryEnabled || allEnabled.isEmpty()) {
            return ToolPartition(
                eagerTools = allEnabled,
                deferredTools = emptyList(),
                catalogPrompt = "",
                deferredActive = false,
            )
        }
        val deferredCandidates = allEnabled.filter { isDeferredCandidate(it) }
        if (deferredCandidates.isEmpty()) {
            return ToolPartition(
                eagerTools = allEnabled,
                deferredTools = emptyList(),
                catalogPrompt = "",
                deferredActive = false,
            )
        }
        val totalTokens = allEnabled.sumOf { ToolTokenEstimator.offeredToolCost(it).tokens }
        if (allEnabled.size <= MIN_TOOLS_TO_DEFER && totalTokens <= MIN_TOKENS_TO_DEFER) {
            return ToolPartition(
                eagerTools = allEnabled,
                deferredTools = emptyList(),
                catalogPrompt = "",
                deferredActive = false,
            )
        }
        val eager = ArrayList<OfferedTool>(allEnabled.size)
        val deferred = ArrayList<OfferedTool>(deferredCandidates.size)
        for (tool in allEnabled) {
            val isDeferred = isDeferredCandidate(tool)
            val promoted = promoteUnlockedToEager && tool.functionName in unlockedNames
            if (!isDeferred || promoted) {
                eager.add(tool)
            } else {
                deferred.add(tool)
            }
        }
        if (deferred.isEmpty()) {
            return ToolPartition(
                eagerTools = eager,
                deferredTools = emptyList(),
                catalogPrompt = "",
                deferredActive = false,
            )
        }
        eager.add(LOAD_TOOLS_TOOL)
        return ToolPartition(
            eagerTools = eager,
            deferredTools = deferred,
            catalogPrompt = buildCatalogPrompt(deferred),
            deferredActive = true,
        )
    }

    fun catalogLine(tool: OfferedTool): String {
        if (tool.functionName == SpokeTools.CANVAS_WRITE.functionName) {
            return "- Interactive HTML canvas: create/replace chat canvas index.html (call load_tools(query=\"canvas\"))"
        }
        val raw = tool.modelDescription.trim().replace('\n', ' ')
        val firstSentence = raw.substringBefore(". ").trim().trimEnd('.')
        val hint = if (firstSentence.length <= MAX_HINT_CHARS) {
            firstSentence
        } else {
            firstSentence.take(MAX_HINT_CHARS - 1).trimEnd() + "…"
        }
        return if (hint.isBlank()) "- ${tool.functionName}" else "- ${tool.functionName}: $hint"
    }

    fun catalogLineCost(tool: OfferedTool): CostEstimate =
        CostEstimate.fromChars(catalogLine(tool).length + 1)

    fun buildCatalogPrompt(deferred: List<OfferedTool>): String {
        if (deferred.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("Deferred tools (schemas not loaded yet). Do NOT call these directly; first call load_tools(names=[\"...\"]) or load_tools(query=\"...\") to load their parameters:")
        val shown = deferred.take(MAX_CATALOG_LINES)
        for (tool in shown) {
            sb.append('\n').append(catalogLine(tool))
        }
        val remaining = deferred.size - shown.size
        if (remaining > 0) {
            sb.append("\n- ...and $remaining more; call load_tools(query=\"...\") to search them.")
        }
        return sb.toString()
    }

    fun executeLoadTools(
        argumentsJson: String,
        deferredTools: List<OfferedTool>,
        unlockedOut: MutableSet<String>,
    ): ToolRun {
        val args = runCatching {
            if (argumentsJson.isBlank()) JSONObject() else JSONObject(argumentsJson)
        }.getOrNull() ?: return ToolRun(
            "Error: Invalid JSON arguments for load_tools. Pass {\"names\": [...]} or {\"query\": \"...\"}.",
            error = true,
        )
        val requestedNames = ArrayList<String>()
        val namesArr = args.optJSONArray("names")
        if (namesArr != null) {
            for (i in 0 until namesArr.length()) {
                val n = namesArr.optString(i).trim()
                if (n.isNotEmpty()) requestedNames.add(n)
            }
        }
        val singleName = args.optString("name").trim()
        if (singleName.isNotEmpty()) requestedNames.add(singleName)
        val query = args.optString("query").trim()

        if (requestedNames.isEmpty() && query.isEmpty()) {
            return ToolRun(
                "Error: Provide 'names' (array of exact tool names) or 'query' (keyword).",
                error = true,
            )
        }

        val byName = deferredTools.associateBy { it.functionName }
        val matched = LinkedHashMap<String, OfferedTool>()
        val missing = ArrayList<String>()
        for (name in requestedNames) {
            val found = byName[name]
            if (found != null) {
                matched[found.functionName] = found
            } else {
                val lower = name.lowercase()
                val aliasMatches = deferredTools.filter {
                    it.title.equals(name, ignoreCase = true) ||
                        it.functionName.lowercase().startsWith("${lower}_")
                }
                if (aliasMatches.isNotEmpty()) {
                    for (tool in aliasMatches) matched[tool.functionName] = tool
                } else {
                    missing.add(name)
                }
            }
        }
        if (query.isNotEmpty()) {
            val q = query.lowercase()
            for (tool in deferredTools) {
                if (tool.functionName.lowercase().contains(q) ||
                    tool.title.lowercase().contains(q) ||
                    tool.modelDescription.lowercase().contains(q)
                ) {
                    matched[tool.functionName] = tool
                }
            }
        }

        if (matched.isEmpty()) {
            val hint = if (missing.isNotEmpty()) {
                "Unknown or disabled tool(s): ${missing.joinToString(", ")}."
            } else {
                "No additional enabled tools matched query '$query'."
            }
            return ToolRun(hint, error = true)
        }

        val schemas = JSONArray()
        for (tool in matched.values) {
            unlockedOut.add(tool.functionName)
            schemas.put(ChatToolTranscript.toolJson(tool))
        }
        val out = JSONObject().put("loaded_tools", schemas)
        if (missing.isNotEmpty()) {
            out.put("unavailable", JSONArray(missing))
        }
        return ToolRun(out.toString(), error = false)
    }

    /**
     * Returns required parameter names missing from [argumentsJson], or null if [argumentsJson]
     * is not a valid JSON object when parameters are present.
     */
    fun missingRequiredArgs(tool: OfferedTool, argumentsJson: String): List<String>? {
        val schema = runCatching { JSONObject(tool.parametersJson) }.getOrNull() ?: return emptyList()
        val reqArr = schema.optJSONArray("required") ?: return emptyList()
        if (reqArr.length() == 0) return emptyList()
        val argsObj = runCatching {
            if (argumentsJson.isBlank()) JSONObject() else JSONObject(argumentsJson)
        }.getOrNull() ?: return null
        val missing = ArrayList<String>()
        for (i in 0 until reqArr.length()) {
            val key = reqArr.optString(i).trim()
            if (key.isNotEmpty() && !argsObj.has(key)) {
                missing.add(key)
            }
        }
        return missing
    }
}
