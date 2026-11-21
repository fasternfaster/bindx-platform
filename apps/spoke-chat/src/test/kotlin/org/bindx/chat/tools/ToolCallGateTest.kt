package org.bindx.chat.tools

import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallGateTest {
    private fun mcpServer(
        id: String,
        name: String,
        url: String,
        enabled: Set<String> = emptySet(),
        apiOnly: Set<String> = emptySet(),
    ) = McpServerConfig(
        id = id,
        name = name,
        url = url,
        enabledTools = enabled,
        apiOnlyTools = apiOnly,
    )

    private fun mcpTool(
        serverId: String,
        serverName: String,
        remoteName: String,
        leavesPhone: Boolean = false,
    ) = McpBoundTool(
        serverId = serverId,
        serverName = serverName,
        remoteName = remoteName,
        functionName = "mcp_${serverName.lowercase()}_$remoteName",
        description = "Test MCP tool",
        inputSchemaJson = """{"type":"object","properties":{}}""",
        leavesPhone = leavesPhone,
    )

    private fun dynamicTool(name: String) = DynamicTool(
        functionName = name,
        title = name,
        modelDescription = "Offered dynamic tool",
        parametersJson = """{"type":"object","properties":{}}""",
    )

    @Test
    fun allowsOfferedToolsAndGrepAliasWhenSearchFilesIsOffered() {
        val offered: List<OfferedTool> = listOf(
            SpokeTools.CLOCK,
            SpokeTools.SEARCH_FILES,
            dynamicTool(SpokeSkills.SETTINGS_FUNCTION_NAME),
            dynamicTool("mcp_calendar_list_events"),
        )
        val settings = SpokeToolSettings(master = true)

        assertNull(
            ToolCallGate.check("clock", offered, settings, emptyList(), emptyMap(), localModel = true),
        )
        assertNull(
            ToolCallGate.check(
                SpokeSkills.SETTINGS_FUNCTION_NAME,
                offered,
                settings,
                emptyList(),
                emptyMap(),
                localModel = true,
            ),
        )
        assertNull(
            ToolCallGate.check(
                "mcp_calendar_list_events",
                offered,
                settings,
                emptyList(),
                emptyMap(),
                localModel = true,
            ),
        )
        assertNull(
            ToolCallGate.check("grep", offered, settings, emptyList(), emptyMap(), localModel = true),
        )

        val withoutSearchFiles = ToolCallGate.check(
            "grep",
            listOf(SpokeTools.CLOCK),
            settings,
            emptyList(),
            emptyMap(),
            localModel = true,
        )!!
        assertTrue(withoutSearchFiles.error)
        assertTrue(withoutSearchFiles.text.contains("disabled or unavailable"))
    }

    @Test
    fun rejectsApiOnlyBuiltInWithTailoredSettingsGuidance() {
        var settings = SpokeToolSettings(master = true, webAccess = true, webSearch = true)
        settings = SpokeTools.withMode(settings, SpokeToolId.CALCULATOR, ApiScopeToggle.API)
        settings = SpokeTools.withWebAccessMode(settings, ApiScopeToggle.API)

        val settingsOffered = listOf(
            SpokeTools.CLOCK,
            dynamicTool(SpokeSkills.SETTINGS_FUNCTION_NAME),
        )
        val webSearchWithSkill = ToolCallGate.check(
            callName = "web_search",
            offeredTools = settingsOffered,
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
        )!!
        assertTrue(webSearchWithSkill.error)
        assertTrue(webSearchWithSkill.text.contains("API-only"))
        assertTrue(webSearchWithSkill.text.contains("spoke_settings"))
        assertTrue(webSearchWithSkill.text.contains("setting=\"web_search\""))
        assertTrue(webSearchWithSkill.text.contains("setting=\"web_access\""))
        assertTrue(webSearchWithSkill.text.contains("next turn"))

        val calcWithoutSkill = ToolCallGate.check(
            callName = "calculator",
            offeredTools = listOf(SpokeTools.CLOCK),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
        )!!
        assertTrue(calcWithoutSkill.error)
        assertTrue(calcWithoutSkill.text.contains("API-only"))
        assertFalse(calcWithoutSkill.text.contains("spoke_settings"))
        assertTrue(calcWithoutSkill.text.contains("Settings > Tools"))
        assertTrue(calcWithoutSkill.text.contains("Web API model"))
    }

    @Test
    fun rejectsApiOnlyConnectedMcpByRemoteAndBoundNames() {
        val settings = SpokeToolSettings(master = true)
        val server = mcpServer(
            id = "s1",
            name = "Calendar",
            url = "http://127.0.0.1:8080/mcp",
            enabled = setOf("get_calendar"),
            apiOnly = setOf("get_calendar"),
        )
        val states = mapOf(
            "s1" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(mcpTool("s1", "Calendar", "get_calendar")),
            ),
        )

        val byRemoteName = ToolCallGate.check(
            callName = "get_calendar",
            offeredTools = listOf(SpokeTools.CLOCK),
            settings = settings,
            mcpServers = listOf(server),
            mcpStates = states,
            localModel = true,
        )!!
        assertTrue(byRemoteName.error)
        assertTrue(byRemoteName.text.contains("get_calendar"))
        assertTrue(byRemoteName.text.contains("Calendar"))
        assertTrue(byRemoteName.text.contains("API-only"))
        assertTrue(byRemoteName.text.contains("Settings > Tools > MCP Servers"))

        val byBoundName = ToolCallGate.check(
            callName = "mcp_calendar_get_calendar",
            offeredTools = listOf(SpokeTools.CLOCK),
            settings = settings,
            mcpServers = listOf(server),
            mcpStates = states,
            localModel = true,
        )!!
        assertTrue(byBoundName.error)
        assertTrue(byBoundName.text.contains("get_calendar"))
        assertTrue(byBoundName.text.contains("Settings > Tools > MCP Servers"))
    }

    @Test
    fun rejectsDisabledBuiltInAndDisabledMcpToolsAsUnavailable() {
        val settings = SpokeToolSettings(master = true, webSearch = false)
        val disabledBuiltIn = ToolCallGate.check(
            callName = "web_search",
            offeredTools = listOf(SpokeTools.CLOCK),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
        )!!
        assertTrue(disabledBuiltIn.error)
        assertTrue(disabledBuiltIn.text.contains("currently disabled or unavailable"))
        assertTrue(disabledBuiltIn.text.contains("Settings > Tools"))

        val server = mcpServer(
            id = "s1",
            name = "Calendar",
            url = "http://127.0.0.1:8080/mcp",
            enabled = emptySet(),
        )
        val states = mapOf(
            "s1" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(mcpTool("s1", "Calendar", "get_calendar")),
            ),
        )
        val disabledMcp = ToolCallGate.check(
            callName = "get_calendar",
            offeredTools = listOf(SpokeTools.CLOCK),
            settings = settings,
            mcpServers = listOf(server),
            mcpStates = states,
            localModel = true,
        )!!
        assertTrue(disabledMcp.error)
        assertTrue(disabledMcp.text.contains("currently disabled or unavailable"))
    }

    @Test
    fun rejectsUnknownToolAndListsAvailableToolsOrNone() {
        val settings = SpokeToolSettings(master = true)
        val withOffered = ToolCallGate.check(
            callName = "hallucinated_tool",
            offeredTools = listOf(SpokeTools.CLOCK, SpokeTools.CALCULATOR),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
        )!!
        assertTrue(withOffered.error)
        assertTrue(withOffered.text.contains("invalid or not available"))
        assertTrue(withOffered.text.contains("Available tools on this turn: clock, calculator."))

        val withNone = ToolCallGate.check(
            callName = "hallucinated_tool",
            offeredTools = emptyList(),
            settings = SpokeToolSettings(master = false),
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
        )!!
        assertTrue(withNone.error)
        assertTrue(withNone.text.contains("invalid or not available"))
        assertTrue(withNone.text.contains("No tools are available on this turn."))
    }
}
