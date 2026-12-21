package org.bindx.chat.tools

import org.bindx.chat.tools.mcp.McpAddressPolicy
import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState

/**
 * Harness-level gate ensuring a model cannot execute tools that were not offered on the turn
 * (`SPOKE-19.2`), returning an actionable error result on `ToolRound` so the model can adjust.
 */
internal object ToolCallGate {
    private data class BuiltInMatch(
        val settingKey: String?,
        val leavesPhone: Boolean,
        val needsWorkspace: Boolean,
        val isCodeTool: Boolean,
        val enabledInSettings: Boolean,
        val apiScoped: Boolean,
    )

    fun isOffered(callName: String, offeredTools: List<OfferedTool>): Boolean {
        if (offeredTools.any { it.functionName == callName }) return true
        return callName == "grep" && offeredTools.any { it.functionName == SpokeTools.SEARCH_FILES.functionName }
    }

    fun check(
        callName: String,
        offeredTools: List<OfferedTool>,
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        localModel: Boolean,
        deferredTools: List<OfferedTool> = emptyList(),
        unlockedDeferredNames: MutableSet<String>? = null,
        argumentsJson: String = "",
    ): ToolRun? {
        if (isOffered(callName, offeredTools)) return null

        val deferredMatch = deferredTools.firstOrNull { it.functionName == callName }
            ?: if (callName == "grep") {
                deferredTools.firstOrNull { it.functionName == SpokeTools.SEARCH_FILES.functionName }
            } else {
                null
            }
        if (deferredMatch != null) {
            if (unlockedDeferredNames != null && deferredMatch.functionName in unlockedDeferredNames) {
                return null
            }
            val missing = ToolDiscovery.missingRequiredArgs(deferredMatch, argumentsJson)
            unlockedDeferredNames?.add(deferredMatch.functionName)
            if (missing != null && missing.isEmpty()) {
                return null
            }
            val detail = if (missing == null) {
                "Invalid JSON arguments for '${deferredMatch.functionName}'."
            } else {
                "Missing required parameters for '${deferredMatch.functionName}': ${missing.joinToString(", ")}."
            }
            return ToolRun(
                "Error: $detail Full schema:\n${ChatToolTranscript.toolJson(deferredMatch)}",
                error = true,
            )
        }

        val masterIsApi = SpokeTools.masterMode(settings) == ApiScopeToggle.API
        val webGateIsApi = SpokeTools.webAccessMode(settings) == ApiScopeToggle.API
        val workspaceGateIsApi = SpokeTools.workspaceAccessMode(settings) == ApiScopeToggle.API
        val codeGateIsApi = SpokeTools.codeAccessMode(settings) == ApiScopeToggle.API

        val builtIn = matchBuiltIn(callName, settings, masterIsApi, webGateIsApi, workspaceGateIsApi, codeGateIsApi)
        if (localModel && settings.master) {
            if (builtIn != null && builtIn.enabledInSettings && builtIn.apiScoped) {
                return apiOnlyBuiltInRejection(
                    callName = callName,
                    settingKey = builtIn.settingKey,
                    leavesPhone = builtIn.leavesPhone,
                    needsWorkspace = builtIn.needsWorkspace,
                    isCodeTool = builtIn.isCodeTool,
                    masterIsApi = masterIsApi,
                    webGateIsApi = webGateIsApi,
                    workspaceGateIsApi = workspaceGateIsApi,
                    codeGateIsApi = codeGateIsApi,
                    settingsSkillOffered = offeredTools.any { it.functionName == SpokeSkills.SETTINGS_FUNCTION_NAME },
                )
            }

            val connectedMcp = findAllowedConnectedMcp(callName, mcpServers, mcpStates, settings)
            if (connectedMcp != null) {
                val (server, tool) = connectedMcp
                val mode = server.toolMode(tool.remoteName)
                if (mode.isEnabled()) {
                    val serverNeedsWeb = McpAddressPolicy.validate(server.url).getOrNull()?.requiresWebAccess == true
                    val mcpScopedApi = masterIsApi || (serverNeedsWeb && webGateIsApi) || mode == ApiScopeToggle.API
                    if (mcpScopedApi) {
                        return ToolRun(
                            "Tool '${tool.remoteName}' (${server.name}) is denied: it is currently set to API-only and disabled on this local model. Do not call it again on this turn. Tell the user they can enable it for local models in Settings > Tools > MCP Servers or switch to a Web API model.",
                            error = true,
                        )
                    }
                }
            }
        }

        if (builtIn != null || findAnyConnectedMcp(callName, mcpServers, mcpStates) != null) {
            return ToolRun(
                "Tool '$callName' is denied: it is currently disabled or unavailable on this turn. Do not call it again. Tell the user they can enable it in Settings > Tools.",
                error = true,
            )
        }

        val availableSummary = if (offeredTools.isEmpty()) {
            "No tools are available on this turn."
        } else {
            "Available tools on this turn: ${offeredTools.joinToString(", ") { it.functionName }}."
        }
        return ToolRun(
            "Error: Tool '$callName' is invalid or not available on this turn. Do not call '$callName' again. $availableSummary",
            error = true,
        )
    }

    private fun apiOnlyBuiltInRejection(
        callName: String,
        settingKey: String?,
        leavesPhone: Boolean,
        needsWorkspace: Boolean,
        isCodeTool: Boolean,
        masterIsApi: Boolean,
        webGateIsApi: Boolean,
        workspaceGateIsApi: Boolean,
        codeGateIsApi: Boolean,
        settingsSkillOffered: Boolean,
    ): ToolRun {
        if (settingsSkillOffered && settingKey != null) {
            val extraGates = buildString {
                if (leavesPhone && webGateIsApi) {
                    append("; also set setting=\"web_access\" to \"on\"")
                }
                if (needsWorkspace && workspaceGateIsApi) {
                    append("; also set setting=\"workspace_access\" to \"on\"")
                }
                if (isCodeTool && codeGateIsApi) {
                    append("; also set setting=\"code_access\" to \"on\"")
                }
                if (masterIsApi) {
                    append("; also set setting=\"tools_master\" to \"on\"")
                }
            }
            return ToolRun(
                "Tool '$callName' is denied: it is currently set to API-only and disabled on this local model. Do not call it again on this turn. Ask the user for permission to enable it for local models via spoke_settings (action=\"write\", setting=\"$settingKey\", value=\"on\"$extraGates). Newly enabled tools become available on the next turn, so ask if they want to try again. They can also enable it in Settings > Tools or switch to a Web API model.",
                error = true,
            )
        }
        return ToolRun(
            "Tool '$callName' is denied: it is currently set to API-only and disabled on this local model. Do not call it again on this turn. Tell the user they can enable it for local models in Settings > Tools or switch to a Web API model.",
            error = true,
        )
    }

    private fun matchBuiltIn(
        callName: String,
        settings: SpokeToolSettings,
        masterIsApi: Boolean,
        webGateIsApi: Boolean,
        workspaceGateIsApi: Boolean,
        codeGateIsApi: Boolean,
    ): BuiltInMatch? {
        if (callName == "documents") {
            return BuiltInMatch(
                settingKey = "documents",
                leavesPhone = false,
                needsWorkspace = false,
                isCodeTool = false,
                enabledInSettings = settings.documents,
                apiScoped = masterIsApi || SpokeTools.documentsMode(settings) == ApiScopeToggle.API,
            )
        }
        if (callName == "canvas") {
            return BuiltInMatch(
                settingKey = "canvas",
                leavesPhone = false,
                needsWorkspace = false,
                isCodeTool = false,
                enabledInSettings = settings.canvas,
                apiScoped = masterIsApi || SpokeTools.canvasMode(settings) == ApiScopeToggle.API,
            )
        }
        val tool = when (callName) {
            "grep" -> SpokeTools.SEARCH_FILES
            SettingsSkill.SETTING_LOCATION -> SpokeTools.GET_LOCATION
            "ask_picture" -> SpokeTools.ASK_PICTURE
            else -> SpokeTools.byFunction(callName)
        } ?: return null

        if (tool.documentReader) {
            return BuiltInMatch(
                settingKey = "documents",
                leavesPhone = false,
                needsWorkspace = false,
                isCodeTool = false,
                enabledInSettings = settings.documents,
                apiScoped = masterIsApi || SpokeTools.documentsMode(settings) == ApiScopeToggle.API,
            )
        }
        if (tool.functionName.startsWith("canvas_")) {
            return BuiltInMatch(
                settingKey = "canvas",
                leavesPhone = false,
                needsWorkspace = false,
                isCodeTool = false,
                enabledInSettings = settings.canvas,
                apiScoped = masterIsApi || SpokeTools.canvasMode(settings) == ApiScopeToggle.API,
            )
        }

        val settingKey = when (tool.id) {
            SpokeToolId.GET_LOCATION -> SettingsSkill.SETTING_LOCATION
            SpokeToolId.ASK_PICTURE -> "ask_picture"
            SpokeToolId.OPEN_PAGE,
            SpokeToolId.SEARCH_PAGE,
            SpokeToolId.READ_PAGE,
            -> SpokeTools.OPEN_PAGE.functionName
            SpokeToolId.VIEW_PAGE,
            SpokeToolId.SCROLL_PAGE,
            SpokeToolId.CLICK_PAGE,
            SpokeToolId.TYPE_PAGE,
            -> null
            else -> tool.functionName
        }

        val leavesWebGate = tool.leavesPhone ||
            tool.id == SpokeToolId.SEARCH_PAGE ||
            tool.id == SpokeToolId.READ_PAGE ||
            tool.id == SpokeToolId.SCROLL_PAGE ||
            tool.id == SpokeToolId.CLICK_PAGE ||
            tool.id == SpokeToolId.TYPE_PAGE
        val isCodeTool = tool.id == SpokeToolId.RUN_JAVASCRIPT || tool.id == SpokeToolId.RUN_PYTHON

        val apiScoped = masterIsApi ||
            (leavesWebGate && webGateIsApi) ||
            (tool.needsWorkspace && workspaceGateIsApi) ||
            (isCodeTool && codeGateIsApi) ||
            SpokeTools.savedMode(settings, tool.id) == ApiScopeToggle.API

        return BuiltInMatch(
            settingKey = settingKey,
            leavesPhone = leavesWebGate,
            needsWorkspace = tool.needsWorkspace,
            isCodeTool = isCodeTool,
            enabledInSettings = SpokeTools.enabled(settings, tool.id),
            apiScoped = apiScoped,
        )
    }

    private fun findAllowedConnectedMcp(
        callName: String,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        settings: SpokeToolSettings,
    ): Pair<McpServerConfig, McpBoundTool>? {
        for (server in mcpServers) {
            if (!McpAddressPolicy.isAllowedNow(server.url, settings.webAccess)) continue
            val state = mcpStates[server.id] ?: continue
            if (state.status != McpConnectionStatus.CONNECTED) continue
            val match = state.tools.firstOrNull { it.functionName == callName || it.remoteName == callName }
            if (match != null) return server to match
        }
        return null
    }

    private fun findAnyConnectedMcp(
        callName: String,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
    ): Pair<McpServerConfig, McpBoundTool>? {
        for (server in mcpServers) {
            val state = mcpStates[server.id] ?: continue
            if (state.status != McpConnectionStatus.CONNECTED) continue
            val match = state.tools.firstOrNull { it.functionName == callName || it.remoteName == callName }
            if (match != null) return server to match
        }
        return null
    }
}
