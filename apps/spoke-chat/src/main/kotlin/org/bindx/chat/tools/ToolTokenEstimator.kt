package org.bindx.chat.tools

import java.util.Locale
import org.bindx.chat.tools.mcp.McpAddressPolicy
import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState

/** Estimated character and token prompt cost of one or more tool/skill definitions (`SPOKE-20.1`). */
internal data class CostEstimate(
    val chars: Int,
    val tokens: Int,
) {
    operator fun plus(other: CostEstimate): CostEstimate = fromChars(chars + other.chars)

    companion object {
        val ZERO = CostEstimate(0, 0)

        fun fromChars(chars: Int): CostEstimate {
            val safe = chars.coerceAtLeast(0)
            return CostEstimate(chars = safe, tokens = ToolTokenEstimator.estimateTokens(safe))
        }
    }
}

/**
 * Derives live token and character cost estimates from tool and skill JSON schemas (`SPOKE-20.1`).
 */
internal object ToolTokenEstimator {
    const val TOOLS_MASTER_INFO =
        "Adding tools injects their schemas into every turn's prompt. On local on-device models, " +
            "a large toolset slows prefill and can make the initial prompt read feel frozen. " +
            "Avoid enabling duplicate tools across built-in tools and MCP servers."

    const val GENERAL_SECTION_INFO =
        "Built-in device utilities (clock, calculator, ask the user, clipboard, location, documents, " +
            "and picture helpers). Only enabled rows add their schema tokens to the prompt."

    const val MEMORY_SECTION_INFO =
        "Long-term saved facts and conversation search tools. Short saved facts can already be " +
            "included directly in the system prompt."

    const val WORKSPACE_SECTION_INFO =
        "Read and edit files inside a folder you pick. Requires Workspace to be on and a folder selected."

    const val CODE_SECTION_INFO =
        "JavaScript and Python sandboxes with no network. Requires Code to be on."

    const val WEB_SECTION_INFO =
        "Web search, page reading, visual page browsing, and HTTP requests. Requires Web access to be on."

    const val SKILLS_MASTER_INFO =
        "Enabled skills are offered on the tool loop when Tools are on. Each enabled skill adds its " +
            "function schema and description to every turn's prompt."

    const val DEFERRED_DISCOVERY_INFO =
        "Replaces full schemas for rarely used built-in tools and MCP servers with a compact one-line summary. " +
            "The model calls load_tools to inspect full parameters only when relevant, cutting local prefill time."

    fun estimateTokens(chars: Int): Int = if (chars <= 0) 0 else (chars + 3) / 4

    fun offeredToolCost(tool: OfferedTool): CostEstimate =
        CostEstimate.fromChars(ChatToolTranscript.toolJson(tool).toString().length)

    /** Cost of enabling a settings row, including hidden follower tools bundled under it. */
    fun settingsToolCost(id: SpokeToolId): CostEstimate {
        val bundledIds = when (id) {
            SpokeToolId.READ_DOCUMENT,
            SpokeToolId.SEARCH_DOCUMENT,
            -> listOf(SpokeToolId.READ_DOCUMENT, SpokeToolId.SEARCH_DOCUMENT)
            SpokeToolId.OPEN_PAGE -> listOf(
                SpokeToolId.OPEN_PAGE,
                SpokeToolId.SEARCH_PAGE,
                SpokeToolId.READ_PAGE,
            )
            SpokeToolId.VIEW_PAGE -> listOf(
                SpokeToolId.VIEW_PAGE,
                SpokeToolId.SCROLL_PAGE,
                SpokeToolId.CLICK_PAGE,
                SpokeToolId.TYPE_PAGE,
            )
            SpokeToolId.ZOOM_IMAGE -> listOf(
                SpokeToolId.ZOOM_IMAGE,
                SpokeToolId.PAN_IMAGE,
            )
            SpokeToolId.ZOOM_POINT -> listOf(
                SpokeToolId.ZOOM_POINT,
                SpokeToolId.PAN_IMAGE,
            )
            SpokeToolId.ZOOM_TILE -> listOf(
                SpokeToolId.ZOOM_TILE,
                SpokeToolId.PAN_IMAGE,
            )
            else -> listOf(id)
        }
        var totalChars = 0
        for (itemId in bundledIds) {
            val tool = SpokeTools.CATALOG.firstOrNull { it.id == itemId } ?: continue
            totalChars += offeredToolCost(tool).chars
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun documentsToolCost(): CostEstimate = settingsToolCost(SpokeToolId.READ_DOCUMENT)

    fun canvasToolCost(): CostEstimate {
        val ids = listOf(
            SpokeToolId.CANVAS_WRITE,
            SpokeToolId.CANVAS_EDIT,
            SpokeToolId.CANVAS_READ,
        )
        var totalChars = 0
        for (id in ids) {
            val tool = SpokeTools.CATALOG.firstOrNull { it.id == id } ?: continue
            totalChars += offeredToolCost(tool).chars
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun mcpToolCost(serverName: String, tool: McpBoundTool): CostEstimate {
        val desc = if (tool.description.isBlank()) {
            "[$serverName] ${tool.remoteName}"
        } else {
            "[$serverName] ${tool.description}"
        }
        val dynamic = DynamicTool(
            functionName = tool.functionName,
            title = "${tool.remoteName} · $serverName",
            modelDescription = desc,
            parametersJson = tool.inputSchemaJson,
            leavesPhone = tool.leavesPhone,
        )
        return offeredToolCost(dynamic)
    }

    fun mcpServerEnabledCost(
        server: McpServerConfig,
        state: McpServerState,
        localModel: Boolean? = null,
    ): CostEstimate {
        if (state.status != McpConnectionStatus.CONNECTED) return CostEstimate.ZERO
        var totalChars = 0
        for (tool in state.tools) {
            val active = if (localModel != null) {
                server.toolMode(tool.remoteName).isActive(localModel)
            } else {
                tool.remoteName in server.enabledTools
            }
            if (active) {
                totalChars += mcpToolCost(server.name, tool).chars
            }
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun sectionEnabledCost(
        settings: SpokeToolSettings,
        sectionTools: List<SpokeTool>,
        includeDocuments: Boolean = false,
        requireWorkspace: Boolean = false,
        requireWebAccess: Boolean = false,
        requireCodeAccess: Boolean = false,
        localModel: Boolean? = null,
    ): CostEstimate {
        if (localModel != null && !SpokeTools.isMasterActive(settings, localModel)) return CostEstimate.ZERO
        val workspaceActive = if (localModel != null) {
            SpokeTools.isWorkspaceAccessActive(settings, localModel)
        } else {
            settings.workspaceAccess
        }
        if (requireWorkspace && (!workspaceActive || settings.workspaceUri.isBlank())) return CostEstimate.ZERO
        val webActive = if (localModel != null) {
            SpokeTools.isWebAccessActive(settings, localModel)
        } else {
            settings.webAccess
        }
        if (requireWebAccess && !webActive) return CostEstimate.ZERO
        val codeActive = if (localModel != null) {
            SpokeTools.isCodeAccessActive(settings, localModel)
        } else {
            settings.codeAccess
        }
        if (requireCodeAccess && !codeActive) return CostEstimate.ZERO
        var totalChars = 0
        for (tool in sectionTools) {
            val active = if (localModel != null) {
                SpokeTools.savedMode(settings, tool.id).isActive(localModel)
            } else {
                SpokeTools.saved(settings, tool.id)
            }
            if (active) {
                totalChars += settingsToolCost(tool.id).chars
            }
        }
        val docsActive = if (localModel != null) {
            SpokeTools.isDocumentsActive(settings, localModel)
        } else {
            settings.documents
        }
        if (includeDocuments && docsActive) {
            totalChars += documentsToolCost().chars
        }
        val canvasActive = if (localModel != null) {
            SpokeTools.isCanvasActive(settings, localModel)
        } else {
            settings.canvas
        }
        if (includeDocuments && canvasActive) {
            totalChars += canvasToolCost().chars
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun totalEnabledToolsCost(
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        localModel: Boolean? = null,
    ): CostEstimate {
        val masterActive = if (localModel != null) SpokeTools.isMasterActive(settings, localModel) else settings.master
        if (!masterActive) return CostEstimate.ZERO
        val discoveryActive = localModel != null && settings.deferredDiscovery.isActive(localModel)
        if (discoveryActive) {
            val activeTools = ArrayList<OfferedTool>()
            for (tool in SpokeTools.CATALOG) {
                if (!tool.inSettings || tool.documentReader) continue
                if (SpokeTools.enabledForModel(settings, tool.id, localModel)) {
                    activeTools.add(tool)
                }
            }
            if (SpokeTools.isDocumentsActive(settings, localModel)) {
                activeTools.add(SpokeTools.READ_DOCUMENT)
                activeTools.add(SpokeTools.SEARCH_DOCUMENT)
            }
            if (SpokeTools.isCanvasActive(settings, localModel)) {
                activeTools.add(SpokeTools.CANVAS_WRITE)
                activeTools.add(SpokeTools.CANVAS_EDIT)
                activeTools.add(SpokeTools.CANVAS_READ)
            }
            val webActive = SpokeTools.isWebAccessActive(settings, localModel)
            for (server in mcpServers) {
                if (!McpAddressPolicy.isAllowedNow(server.url, webActive)) continue
                val state = mcpStates[server.id] ?: continue
                if (state.status != McpConnectionStatus.CONNECTED) continue
                for (tool in state.tools) {
                    if (server.toolMode(tool.remoteName).isActive(localModel)) {
                        val desc = if (tool.description.isBlank()) {
                            "[${server.name}] ${tool.remoteName}"
                        } else {
                            "[${server.name}] ${tool.description}"
                        }
                        activeTools.add(
                            DynamicTool(
                                functionName = tool.functionName,
                                title = "${tool.remoteName} · ${server.name}",
                                modelDescription = desc,
                                parametersJson = tool.inputSchemaJson,
                                leavesPhone = tool.leavesPhone,
                            ),
                        )
                    }
                }
            }
            val partition = ToolDiscovery.partition(activeTools, discoveryEnabled = true)
            if (partition.deferredActive) {
                var chars = 0
                for (tool in partition.eagerTools) {
                    chars += offeredToolCost(tool).chars
                }
                chars += partition.catalogPrompt.length
                return CostEstimate.fromChars(chars)
            }
        }
        var totalChars = 0
        for (tool in SpokeTools.CATALOG) {
            if (!tool.inSettings || tool.documentReader) continue
            val active = if (localModel != null) {
                SpokeTools.enabledForModel(settings, tool.id, localModel)
            } else {
                SpokeTools.enabled(settings, tool.id)
            }
            if (active) {
                totalChars += settingsToolCost(tool.id).chars
            }
        }
        val docsActive = if (localModel != null) SpokeTools.isDocumentsActive(settings, localModel) else settings.documents
        if (docsActive) {
            totalChars += documentsToolCost().chars
        }
        val canvasActive = if (localModel != null) SpokeTools.isCanvasActive(settings, localModel) else settings.canvas
        if (canvasActive) {
            totalChars += canvasToolCost().chars
        }
        val webActive = if (localModel != null) SpokeTools.isWebAccessActive(settings, localModel) else settings.webAccess
        for (server in mcpServers) {
            if (!McpAddressPolicy.isAllowedNow(server.url, webActive)) continue
            val state = mcpStates[server.id] ?: continue
            totalChars += mcpServerEnabledCost(server, state, localModel).chars
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun skillCost(skill: SpokeSkill): CostEstimate {
        val offered = SpokeSkills.toOfferedTool(skill) ?: return CostEstimate.ZERO
        return offeredToolCost(offered)
    }

    fun totalEnabledSkillsCost(
        skills: List<SpokeSkill>,
        skillsMaster: Boolean = true,
    ): CostEstimate {
        if (!skillsMaster) return CostEstimate.ZERO
        var totalChars = 0
        for (skill in skills) {
            if (skill.enabled) {
                totalChars += skillCost(skill).chars
            }
        }
        return CostEstimate.fromChars(totalChars)
    }

    fun formatTokens(tokens: Int): String = if (tokens >= 1000) {
        String.format(Locale.US, "~%.1fk tok", tokens / 1000f)
    } else {
        "~$tokens tok"
    }

    fun formatChars(chars: Int): String = if (chars >= 1000) {
        String.format(Locale.US, "%.1fk ch", chars / 1000f)
    } else {
        "$chars ch"
    }

    fun formatSectionCost(cost: CostEstimate): String =
        "${formatTokens(cost.tokens)} · ${formatChars(cost.chars)}"

    /** Counts all currently enabled built-in and connected MCP tools (`SPOKE-20.2`). */
    fun countEnabledTools(
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
        localModel: Boolean? = null,
    ): Int {
        val masterActive = if (localModel != null) SpokeTools.isMasterActive(settings, localModel) else settings.master
        if (!masterActive) return 0
        var count = SpokeTools.CATALOG.count {
            it.inSettings && !it.documentReader && if (localModel != null) {
                SpokeTools.enabledForModel(settings, it.id, localModel)
            } else {
                SpokeTools.enabled(settings, it.id)
            }
        }
        val docsActive = if (localModel != null) SpokeTools.isDocumentsActive(settings, localModel) else settings.documents
        if (docsActive) count++
        val webActive = if (localModel != null) SpokeTools.isWebAccessActive(settings, localModel) else settings.webAccess
        for (server in mcpServers) {
            if (!McpAddressPolicy.isAllowedNow(server.url, webActive)) continue
            val state = mcpStates[server.id] ?: continue
            if (state.status != McpConnectionStatus.CONNECTED) continue
            count += state.tools.count {
                if (localModel != null) {
                    server.toolMode(it.remoteName).isActive(localModel)
                } else {
                    it.remoteName in server.enabledTools
                }
            }
        }
        return count
    }

    /** Counts enabled skills when [skillsMaster] is on (`SPOKE-20.2`). */
    fun countEnabledSkills(
        skills: List<SpokeSkill>,
        skillsMaster: Boolean,
    ): Int = if (skillsMaster) skills.count { it.enabled } else 0
}
