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
    private const val MAX_EXTERNAL_HINT_CHARS = 160

    private data class ToolGroup(
        val name: String,
        val hint: String,
        val members: Set<String>,
        val aliases: Set<String> = emptySet(),
        val alwaysGroupSingle: Boolean = false,
    )

    private val DEFERRED_GROUPS: List<ToolGroup> = listOf(
        ToolGroup(
            name = "memory",
            hint = "user facts",
            members = setOf(
                SpokeTools.REMEMBER.functionName,
                SpokeTools.RECALL_ALL.functionName,
                SpokeTools.RECALL_ITEM.functionName,
                SpokeTools.FORGET.functionName,
            ),
            aliases = setOf("user_facts", "facts", "fact"),
        ),
        ToolGroup(
            name = "clipboard",
            hint = "",
            members = setOf(
                SpokeTools.READ_CLIPBOARD.functionName,
                SpokeTools.WRITE_CLIPBOARD.functionName,
            ),
        ),
        ToolGroup(
            name = "files",
            hint = "",
            members = setOf(
                SpokeTools.LIST_FOLDER.functionName,
                SpokeTools.READ_FILE.functionName,
                SpokeTools.SEARCH_FILES.functionName,
                SpokeTools.WRITE_FILE.functionName,
                SpokeTools.EDIT_FILE.functionName,
            ),
            aliases = setOf("file", "workspace"),
        ),
        ToolGroup(
            name = "canvas",
            hint = "live HTML/CSS/JS preview, prefer over pasting HTML",
            members = setOf(SpokeTools.CANVAS_WRITE.functionName),
            alwaysGroupSingle = true,
        ),
    )

    private val BUILTIN_HINTS: Map<String, String> = mapOf(
        SpokeTools.SEARCH_ALL_CHATS.functionName to "",
        SpokeTools.REMEMBER.functionName to "user fact",
        SpokeTools.RECALL_ALL.functionName to "user facts",
        SpokeTools.RECALL_ITEM.functionName to "user fact by label",
        SpokeTools.FORGET.functionName to "user fact",
        SpokeTools.READ_CLIPBOARD.functionName to "",
        SpokeTools.WRITE_CLIPBOARD.functionName to "",
        SpokeTools.GET_LOCATION.functionName to "GPS",
        SpokeTools.SEARCH_CONTACTS.functionName to "name, phone, email",
        SpokeTools.SEARCH_CALENDAR.functionName to "title, venue, dates",
        SpokeTools.GENERATE_IMAGE.functionName to "",
        SpokeTools.RUN_JAVASCRIPT.functionName to "sandbox, no network",
        SpokeTools.RUN_PYTHON.functionName to "sandbox, no network",
        SpokeTools.LIST_FOLDER.functionName to "glob",
        SpokeTools.READ_FILE.functionName to "",
        SpokeTools.SEARCH_FILES.functionName to "regex",
        SpokeTools.WRITE_FILE.functionName to "",
        SpokeTools.EDIT_FILE.functionName to "exact patch",
        SpokeTools.WEB_REQUEST.functionName to "HTTP",
        SpokeSkills.GUIDE_FUNCTION_NAME to "app help, capabilities, settings",
        SpokeSkills.SETTINGS_FUNCTION_NAME to "read/write",
        SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME to "",
    )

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
        modelDescription = "Load deferred tool schemas.",
        parametersJson = """{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"},"description":"Tool or group names."},"query":{"type":"string","description":"Search keyword."}}}""",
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

    private fun formatGroupLine(group: ToolGroup): String =
        if (group.hint.isBlank()) "- ${group.name}" else "- ${group.name}: ${group.hint}"

    private fun externalHint(description: String): String {
        val collapsed = description.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isEmpty()) return ""
        val firstSentence = extractFirstSentence(collapsed).trimEnd('.')
        if (firstSentence.length <= MAX_EXTERNAL_HINT_CHARS) {
            return firstSentence
        }
        val cap = MAX_EXTERNAL_HINT_CHARS - 1
        val lastSpace = firstSentence.lastIndexOf(' ', startIndex = cap)
        val cut = if (lastSpace > 0) firstSentence.substring(0, lastSpace) else firstSentence.take(cap)
        return cut.trimEnd(' ', ',', ';', ':', '(', '-') + "…"
    }

    private fun extractFirstSentence(text: String): String {
        var idx = 0
        while (idx < text.length) {
            val dot = text.indexOf(". ", startIndex = idx)
            if (dot < 0) return text.trim()
            val prefix = text.substring(0, dot + 1).lowercase()
            val isAbbrev = prefix.endsWith("e.g.") ||
                prefix.endsWith("i.e.") ||
                prefix.endsWith("etc.") ||
                prefix.endsWith("vs.")
            if (!isAbbrev) {
                return text.substring(0, dot).trim()
            }
            idx = dot + 2
        }
        return text.trim()
    }

    fun catalogLine(tool: OfferedTool): String {
        if (tool.functionName == SpokeTools.CANVAS_WRITE.functionName) {
            return formatGroupLine(DEFERRED_GROUPS.first { it.name == "canvas" })
        }
        val hint = if (tool.functionName in BUILTIN_HINTS) {
            BUILTIN_HINTS.getValue(tool.functionName)
        } else {
            externalHint(tool.modelDescription)
        }
        return if (hint.isBlank()) "- ${tool.functionName}" else "- ${tool.functionName}: $hint"
    }

    fun catalogLineCost(tool: OfferedTool): CostEstimate =
        CostEstimate.fromChars(catalogLine(tool).length + 1)

    fun buildCatalogPrompt(deferred: List<OfferedTool>): String {
        if (deferred.isEmpty()) return ""
        val groupByMember = HashMap<String, ToolGroup>()
        val groupCounts = HashMap<String, Int>()
        for (group in DEFERRED_GROUPS) {
            for (member in group.members) {
                groupByMember[member] = group
            }
        }
        for (tool in deferred) {
            val group = groupByMember[tool.functionName] ?: continue
            groupCounts[group.name] = (groupCounts[group.name] ?: 0) + 1
        }
        val emittedGroups = HashSet<String>()
        val lines = ArrayList<String>()
        for (tool in deferred) {
            val group = groupByMember[tool.functionName]
            if (group != null) {
                val count = groupCounts[group.name] ?: 0
                if (count >= 2 || (count >= 1 && group.alwaysGroupSingle)) {
                    if (emittedGroups.add(group.name)) {
                        lines.add(formatGroupLine(group))
                    }
                    continue
                }
            }
            lines.add(catalogLine(tool))
        }
        val sb = StringBuilder()
        sb.append("Deferred tools (load via load_tools first):")
        val shown = lines.take(MAX_CATALOG_LINES)
        for (line in shown) {
            sb.append('\n').append(line)
        }
        val remaining = lines.size - shown.size
        if (remaining > 0) {
            sb.append("\n- +$remaining more (use load_tools query)")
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
                val group = DEFERRED_GROUPS.firstOrNull {
                    it.name.equals(name, ignoreCase = true) ||
                        it.aliases.any { alias -> alias.equals(name, ignoreCase = true) }
                }
                if (group != null) {
                    val groupMembers = deferredTools.filter { it.functionName in group.members }
                    if (groupMembers.isNotEmpty()) {
                        for (tool in groupMembers) matched[tool.functionName] = tool
                    } else {
                        missing.add(name)
                    }
                } else {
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
        }
        if (query.isNotEmpty()) {
            val q = query.lowercase()
            for (group in DEFERRED_GROUPS) {
                if (group.name.lowercase().contains(q) ||
                    group.hint.lowercase().contains(q) ||
                    group.aliases.any { it.lowercase().contains(q) }
                ) {
                    for (tool in deferredTools) {
                        if (tool.functionName in group.members) {
                            matched[tool.functionName] = tool
                        }
                    }
                }
            }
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
