package org.bindx.chat.tools

import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiOnlyToolsPromptTest {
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

    @Test
    fun returnsBasePromptUnchangedOnWebApiOrWhenNoApiOnlyToolsExist() {
        val apiCalculator = SpokeTools.withMode(
            SpokeToolSettings(master = true),
            SpokeToolId.CALCULATOR,
            ApiScopeToggle.API,
        )
        val server = mcpServer(
            id = "s1",
            name = "Termux",
            url = "http://127.0.0.1:8080/mcp",
            enabled = setOf("ping"),
            apiOnly = setOf("ping"),
        )
        val states = mapOf(
            "s1" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(mcpTool("s1", "Termux", "ping")),
            ),
        )

        // Web API turn receives no note
        assertEquals(
            "Be helpful.",
            ApiOnlyToolsPrompt.appendPrompt(
                baseSystemPrompt = "Be helpful.",
                settings = apiCalculator,
                mcpServers = listOf(server),
                mcpStates = states,
                localModel = false,
                settingsSkillOffered = true,
            ),
        )

        // Local turn with only binary ON/OFF tools receives no note
        assertEquals(
            "Be helpful.",
            ApiOnlyToolsPrompt.appendPrompt(
                baseSystemPrompt = "Be helpful.",
                settings = SpokeToolSettings(master = true),
                mcpServers = emptyList(),
                mcpStates = emptyMap(),
                localModel = true,
                settingsSkillOffered = true,
            ),
        )
    }

    @Test
    fun collectsBuiltInsAndConnectedMcpToolsRespectingGatesAndKeys() {
        var settings = SpokeToolSettings(master = true, webAccess = true, webSearch = true)
        settings = SpokeTools.withMode(settings, SpokeToolId.CALCULATOR, ApiScopeToggle.API)
        settings = SpokeTools.withMode(settings, SpokeToolId.GET_LOCATION, ApiScopeToggle.API)
        settings = SpokeTools.withMode(settings, SpokeToolId.ASK_PICTURE, ApiScopeToggle.API)
        settings = SpokeTools.withDocumentsMode(settings, ApiScopeToggle.API)
        settings = SpokeTools.withWebAccessMode(settings, ApiScopeToggle.API)

        val connectedLocal = mcpServer(
            id = "s1",
            name = "Termux",
            url = "http://127.0.0.1:8080/mcp",
            enabled = setOf("ping", "status"),
            apiOnly = setOf("ping"),
        )
        val connectedRemote = mcpServer(
            id = "s2",
            name = "CloudMCP",
            url = "https://example.com/mcp",
            enabled = setOf("lookup"),
            apiOnly = emptySet(),
        )
        val disconnectedLocal = mcpServer(
            id = "s3",
            name = "Offline",
            url = "http://127.0.0.1:9090/mcp",
            enabled = setOf("dead_tool"),
            apiOnly = setOf("dead_tool"),
        )

        val states = mapOf(
            "s1" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(
                    mcpTool("s1", "Termux", "ping"),
                    mcpTool("s1", "Termux", "status"),
                ),
            ),
            "s2" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(mcpTool("s2", "CloudMCP", "lookup", leavesPhone = true)),
            ),
            "s3" to McpServerState(
                status = McpConnectionStatus.DISCONNECTED,
                tools = listOf(mcpTool("s3", "Offline", "dead_tool")),
            ),
        )

        val collected = ApiOnlyToolsPrompt.collect(
            settings = settings,
            mcpServers = listOf(connectedLocal, connectedRemote, disconnectedLocal),
            mcpStates = states,
            localModel = true,
        )

        assertEquals(
            listOf("calculator", "location", "ask_picture", "web_search", "documents"),
            collected.builtInNames,
        )
        assertEquals(
            listOf("ping (Termux)", "lookup (CloudMCP)"),
            collected.mcpNames,
        )
    }

    @Test
    fun masterApiIncludesAllEnabledBuiltInsAndConnectedMcpTools() {
        val settings = SpokeTools.withMasterMode(SpokeToolSettings(), ApiScopeToggle.API)
        val server = mcpServer(
            id = "s1",
            name = "Termux",
            url = "http://127.0.0.1:8080/mcp",
            enabled = setOf("echo"),
        )
        val states = mapOf(
            "s1" to McpServerState(
                status = McpConnectionStatus.CONNECTED,
                tools = listOf(mcpTool("s1", "Termux", "echo")),
            ),
        )

        val collected = ApiOnlyToolsPrompt.collect(
            settings = settings,
            mcpServers = listOf(server),
            mcpStates = states,
            localModel = true,
        )

        assertEquals(listOf("clock", "calculator", "search_chat"), collected.builtInNames)
        assertEquals(listOf("echo (Termux)"), collected.mcpNames)
    }

    @Test
    fun buildNoteTailorsSpokeSettingsGuidanceAndNextTurnRetryPrompt() {
        val both = ApiOnlyTools(
            builtInNames = listOf("web_search", "run_python"),
            mcpNames = listOf("ping (Termux)"),
        )
        val withSkill = ApiOnlyToolsPrompt.buildNote(
            apiOnly = both,
            settingsSkillOffered = true,
            webGateIsApi = true,
        )
        assertTrue(withSkill.contains("web_search, run_python"))
        assertTrue(withSkill.contains("ping (Termux)"))
        assertTrue(withSkill.contains("spoke_settings"))
        assertTrue(withSkill.contains("permission"))
        assertTrue(withSkill.contains("web_access"))
        assertTrue(withSkill.contains("next turn"))
        assertTrue(withSkill.contains("try again"))
        assertTrue(withSkill.contains("Settings > Tools > MCP Servers"))

        val withoutSkill = ApiOnlyToolsPrompt.buildNote(
            apiOnly = both,
            settingsSkillOffered = false,
            webGateIsApi = false,
        )
        assertTrue(withoutSkill.contains("web_search, run_python"))
        assertTrue(withoutSkill.contains("ping (Termux)"))
        assertFalse(withoutSkill.contains("spoke_settings"))
        assertTrue(withoutSkill.contains("Settings > Tools"))
        assertTrue(withoutSkill.contains("Settings > Tools > MCP Servers"))
        assertTrue(withoutSkill.contains("Web API model"))
        assertTrue(withoutSkill.contains("cannot be called"))
        assertTrue(withoutSkill.contains("Do NOT attempt to call them"))
        assertTrue(withoutSkill.contains("plain text"))
    }
}
