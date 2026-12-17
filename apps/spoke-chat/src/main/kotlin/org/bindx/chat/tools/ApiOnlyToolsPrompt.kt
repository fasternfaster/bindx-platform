package org.bindx.chat.tools

import org.bindx.chat.tools.mcp.McpAddressPolicy
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState

/**
 * Summarizes tools configured on/ready in Settings that are currently omitted on local
 * on-device turns solely because of `API` scoping (`SPOKE-19.2`), so the model can inform
 * the user and optionally offer to enable built-in tools via `spoke_settings`.
 */
internal data class ApiOnlyTools(
    val builtInNames: List<String>,
    val mcpNames: List<String>,
) {
    val isEmpty: Boolean
        get() = builtInNames.isEmpty() && mcpNames.isEmpty()
}

internal object ApiOnlyToolsPrompt {
    /**
     * Collects built-in and connected MCP tool names that are suppressed on [localModel]
     * due to `API` scoping on `tools_master`, `web_access`, `documents`, or individual switches.
     */
    fun collect(
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        localModel: Boolean,
    ): ApiOnlyTools {
        if (!localModel || !settings.master) {
            return ApiOnlyTools(emptyList(), emptyList())
        }
        val masterIsApi = SpokeTools.masterMode(settings) == ApiScopeToggle.API
        val webGateIsApi = SpokeTools.webAccessMode(settings) == ApiScopeToggle.API
        val workspaceGateIsApi = SpokeTools.workspaceAccessMode(settings) == ApiScopeToggle.API
        val codeGateIsApi = SpokeTools.codeAccessMode(settings) == ApiScopeToggle.API

        val builtInNames = LinkedHashSet<String>()
        for (tool in SpokeTools.CATALOG) {
            if (!tool.inSettings || tool.documentReader) continue
            if (!SpokeTools.enabled(settings, tool.id)) continue
            val isCodeTool = tool.id == SpokeToolId.RUN_JAVASCRIPT || tool.id == SpokeToolId.RUN_PYTHON
            val toolScopedApi = masterIsApi ||
                (tool.leavesPhone && webGateIsApi) ||
                (tool.needsWorkspace && workspaceGateIsApi) ||
                (isCodeTool && codeGateIsApi) ||
                SpokeTools.savedMode(settings, tool.id) == ApiScopeToggle.API
            if (toolScopedApi) {
                builtInNames.add(builtInNameForPrompt(tool.id, tool.functionName))
            }
        }
        if (settings.documents && (masterIsApi || SpokeTools.documentsMode(settings) == ApiScopeToggle.API)) {
            builtInNames.add("documents")
        }
        if (settings.canvas && (masterIsApi || SpokeTools.canvasMode(settings) == ApiScopeToggle.API)) {
            builtInNames.add("canvas")
        }

        val mcpNames = LinkedHashSet<String>()
        for (server in mcpServers) {
            if (!McpAddressPolicy.isAllowedNow(server.url, settings.webAccess)) continue
            val state = mcpStates[server.id] ?: continue
            if (state.status != McpConnectionStatus.CONNECTED) continue
            val serverNeedsWeb = McpAddressPolicy.validate(server.url).getOrNull()?.requiresWebAccess == true
            for (tool in state.tools) {
                val mode = server.toolMode(tool.remoteName)
                if (!mode.isEnabled()) continue
                val mcpScopedApi = masterIsApi ||
                    (serverNeedsWeb && webGateIsApi) ||
                    mode == ApiScopeToggle.API
                if (mcpScopedApi) {
                    mcpNames.add("${tool.remoteName} (${server.name})")
                }
            }
        }

        return ApiOnlyTools(
            builtInNames = builtInNames.toList(),
            mcpNames = mcpNames.toList(),
        )
    }

    /**
     * Formats a concise system-prompt instruction listing [apiOnly] tool names and explaining
     * how the user (or `spoke_settings` with user permission) can enable them for local turns.
     */
    fun buildNote(
        apiOnly: ApiOnlyTools,
        settingsSkillOffered: Boolean,
        webGateIsApi: Boolean = false,
    ): String {
        if (apiOnly.isEmpty) return ""
        val listedParts = buildList {
            if (apiOnly.builtInNames.isNotEmpty()) {
                add("built-in: ${apiOnly.builtInNames.joinToString(", ")}")
            }
            if (apiOnly.mcpNames.isNotEmpty()) {
                add("MCP: ${apiOnly.mcpNames.joinToString(", ")}")
            }
        }
        return buildString {
            append("Unavailable on this local model (API-only, not loaded — cannot be called): ")
            append(listedParts.joinToString("; "))
            append(". ")
            append(
                "These are NOT in your available tools for this turn. Do NOT attempt to call them or say you are calling them. ",
            )
            append(
                "If the user's request needs one of them, reply directly in plain text explaining that it is currently disabled for local models. ",
            )
            if (settingsSkillOffered && apiOnly.builtInNames.isNotEmpty()) {
                append(
                    "Ask for the user's permission first, and if they agree, enable the built-in tool for local models using `spoke_settings` (action=\"write\", setting=\"<tool_name>\", value=\"on\"",
                )
                if (webGateIsApi) {
                    append("; for web tools also set setting=\"web_access\" to \"on\"")
                }
                append(
                    "). Newly enabled tools become available on the next turn, so ask the user if they want to try again after enabling it. ",
                )
                if (apiOnly.mcpNames.isNotEmpty()) {
                    append(
                        "MCP tools can be enabled for local models in Settings > Tools > MCP Servers, or the user can switch to a Web API model.",
                    )
                } else {
                    append("The user can also switch to a Web API model or change this in Settings > Tools.")
                }
            } else {
                append("Let them know they can enable ")
                if (apiOnly.builtInNames.isNotEmpty() && apiOnly.mcpNames.isNotEmpty()) {
                    append("built-in tools in Settings > Tools and MCP tools in Settings > Tools > MCP Servers")
                } else if (apiOnly.mcpNames.isNotEmpty()) {
                    append("them in Settings > Tools > MCP Servers")
                } else {
                    append("them in Settings > Tools")
                }
                append(", or switch to a Web API model.")
            }
        }.trim()
    }

    /**
     * Appends the API-only tools note to [baseSystemPrompt] when [localModel] is true and
     * one or more configured tools are suppressed by `API` scoping.
     */
    fun appendPrompt(
        baseSystemPrompt: String,
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        localModel: Boolean,
        settingsSkillOffered: Boolean,
    ): String {
        val apiOnly = collect(settings, mcpServers, mcpStates, localModel)
        val note = buildNote(
            apiOnly = apiOnly,
            settingsSkillOffered = settingsSkillOffered,
            webGateIsApi = SpokeTools.webAccessMode(settings) == ApiScopeToggle.API,
        )
        if (note.isBlank()) return baseSystemPrompt
        val trimmedBase = baseSystemPrompt.trim()
        return if (trimmedBase.isEmpty()) note else "$trimmedBase\n$note"
    }

    private fun builtInNameForPrompt(id: SpokeToolId, functionName: String): String = when (id) {
        SpokeToolId.GET_LOCATION -> SettingsSkill.SETTING_LOCATION
        SpokeToolId.ASK_PICTURE -> "ask_picture"
        else -> functionName
    }
}
