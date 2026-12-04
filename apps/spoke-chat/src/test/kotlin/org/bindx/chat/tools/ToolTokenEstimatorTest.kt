package org.bindx.chat.tools

import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolTokenEstimatorTest {
    @Test
    fun estimateTokensRoundsUpFourCharsPerToken() {
        assertEquals(0, ToolTokenEstimator.estimateTokens(0))
        assertEquals(0, ToolTokenEstimator.estimateTokens(-5))
        assertEquals(1, ToolTokenEstimator.estimateTokens(1))
        assertEquals(1, ToolTokenEstimator.estimateTokens(4))
        assertEquals(2, ToolTokenEstimator.estimateTokens(5))
        assertEquals(25, ToolTokenEstimator.estimateTokens(100))
    }

    @Test
    fun bundledFollowerToolsAreIncludedInSettingsRowCosts() {
        val docsSingle = ToolTokenEstimator.offeredToolCost(SpokeTools.READ_DOCUMENT).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.SEARCH_DOCUMENT).chars
        assertEquals(docsSingle, ToolTokenEstimator.documentsToolCost().chars)
        assertEquals(docsSingle, ToolTokenEstimator.settingsToolCost(SpokeToolId.READ_DOCUMENT).chars)

        val openPageBundled = ToolTokenEstimator.offeredToolCost(SpokeTools.OPEN_PAGE).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.SEARCH_PAGE).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.READ_PAGE).chars
        assertEquals(openPageBundled, ToolTokenEstimator.settingsToolCost(SpokeToolId.OPEN_PAGE).chars)

        val viewPageBundled = ToolTokenEstimator.offeredToolCost(SpokeTools.VIEW_PAGE).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.SCROLL_PAGE).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.CLICK_PAGE).chars +
            ToolTokenEstimator.offeredToolCost(SpokeTools.TYPE_PAGE).chars
        assertEquals(viewPageBundled, ToolTokenEstimator.settingsToolCost(SpokeToolId.VIEW_PAGE).chars)
    }

    @Test
    fun sectionAndTotalToolCostsReflectEnabledToolsMcpAndGates() {
        val generalTools = listOf(SpokeTools.CLOCK, SpokeTools.CALCULATOR)
        val settingsOff = SpokeToolSettings(master = false)
        assertEquals(CostEstimate.ZERO, ToolTokenEstimator.totalEnabledToolsCost(settingsOff, emptyList(), emptyMap()))

        val settingsOn = SpokeToolSettings(master = true, clock = true, calculator = false, searchChat = false, documents = true)
        val generalCost = ToolTokenEstimator.sectionEnabledCost(settingsOn, generalTools, includeDocuments = true)
        assertEquals(
            ToolTokenEstimator.settingsToolCost(SpokeToolId.CLOCK).chars + ToolTokenEstimator.documentsToolCost().chars,
            generalCost.chars,
        )

        val workspaceTools = listOf(SpokeTools.LIST_FOLDER)
        val noFolder = settingsOn.copy(workspaceAccess = true, listFolder = true, workspaceUri = "")
        assertEquals(
            CostEstimate.ZERO,
            ToolTokenEstimator.sectionEnabledCost(noFolder, workspaceTools, requireWorkspace = true),
        )
        val withFolder = noFolder.copy(workspaceUri = "content://tree/docs")
        assertEquals(
            ToolTokenEstimator.settingsToolCost(SpokeToolId.LIST_FOLDER).chars,
            ToolTokenEstimator.sectionEnabledCost(withFolder, workspaceTools, requireWorkspace = true).chars,
        )

        val mcpTool = McpBoundTool(
            serverId = "s1",
            serverName = "Termux",
            remoteName = "ping",
            functionName = "mcp_termux_ping",
            description = "Ping server",
            inputSchemaJson = """{"type":"object","properties":{}}""",
            leavesPhone = false,
        )
        val server = McpServerConfig(
            id = "s1",
            name = "Termux",
            url = "http://127.0.0.1:8080/mcp",
            enabledTools = setOf("ping"),
        )
        val connected = mapOf(
            "s1" to McpServerState(status = McpConnectionStatus.CONNECTED, tools = listOf(mcpTool)),
        )
        val mcpCost = ToolTokenEstimator.mcpServerEnabledCost(server, connected.getValue("s1"))
        assertEquals(ToolTokenEstimator.mcpToolCost("Termux", mcpTool), mcpCost)

        val total = ToolTokenEstimator.totalEnabledToolsCost(settingsOn, listOf(server), connected)
        assertEquals(generalCost.chars + mcpCost.chars, total.chars)
        assertTrue(total.tokens > 0)
    }

    @Test
    fun skillCostsAndMasterSwitchSumEnabledSkills() {
        val guide = SpokeSkills.defaultGuideSkill()
        val settingsSkill = SpokeSkills.defaultSettingsSkill()
        assertTrue(ToolTokenEstimator.skillCost(guide).tokens > 0)
        assertTrue(ToolTokenEstimator.skillCost(settingsSkill).tokens > ToolTokenEstimator.skillCost(guide).tokens)

        val skills = listOf(guide, settingsSkill)
        assertEquals(
            ToolTokenEstimator.skillCost(guide),
            ToolTokenEstimator.totalEnabledSkillsCost(skills, skillsMaster = true),
        )
        assertEquals(
            CostEstimate.ZERO,
            ToolTokenEstimator.totalEnabledSkillsCost(skills, skillsMaster = false),
        )
    }

    @Test
    fun formattingHelpersProduceCompactLabels() {
        assertEquals("~42 tok", ToolTokenEstimator.formatTokens(42))
        assertEquals("~1.2k tok", ToolTokenEstimator.formatTokens(1200))
        assertEquals("400 ch", ToolTokenEstimator.formatChars(400))
        assertEquals("1.5k ch", ToolTokenEstimator.formatChars(1500))
        assertEquals("~100 tok · 400 ch", ToolTokenEstimator.formatSectionCost(CostEstimate(400, 100)))
    }

    @Test
    fun enabledToolAndSkillCountsRespectGatesAndConnectionState() {
        val mcpTool = McpBoundTool(
            serverId = "s1",
            serverName = "Termux",
            remoteName = "ping",
            functionName = "mcp_termux_ping",
            description = "Ping",
            inputSchemaJson = """{"type":"object"}""",
            leavesPhone = false,
        )
        val localServer = McpServerConfig(
            id = "s1",
            name = "Termux",
            url = "http://127.0.0.1:8080/mcp",
            enabledTools = setOf("ping"),
        )
        val remoteServer = McpServerConfig(
            id = "s2",
            name = "Remote",
            url = "https://example.com/mcp",
            enabledTools = setOf("search"),
        )
        val states = mapOf(
            "s1" to McpServerState(status = McpConnectionStatus.CONNECTED, tools = listOf(mcpTool)),
            "s2" to McpServerState(
                status = McpConnectionStatus.DISCONNECTED,
                tools = listOf(mcpTool.copy(serverId = "s2", remoteName = "search")),
            ),
        )

        // Master off -> 0 tools
        assertEquals(0, ToolTokenEstimator.countEnabledTools(SpokeToolSettings(master = false), listOf(localServer, remoteServer), states))

        // Default master on (clock, calculator, searchChat) + documents + 1 connected MCP tool = 5
        val activeSettings = SpokeToolSettings(
            master = true,
            documents = true,
            workspaceAccess = true,
            listFolder = true,
            workspaceUri = "",
            webAccess = false,
            webSearch = true,
        )
        assertEquals(5, ToolTokenEstimator.countEnabledTools(activeSettings, listOf(localServer, remoteServer), states))

        // Enabling workspace folder includes listFolder -> 6
        assertEquals(
            6,
            ToolTokenEstimator.countEnabledTools(activeSettings.copy(workspaceUri = "content://tree/work"), listOf(localServer), states),
        )

        val skills = listOf(
            SpokeSkills.defaultGuideSkill(),
            SpokeSkills.defaultSettingsSkill().copy(enabled = true),
        )
        assertEquals(2, ToolTokenEstimator.countEnabledSkills(skills, skillsMaster = true))
        assertEquals(0, ToolTokenEstimator.countEnabledSkills(skills, skillsMaster = false))
    }

    @Test
    fun effectiveModelCostAndCountRespectApiOnlyScopes() {
        val settings = SpokeToolSettings(
            master = true,
            clock = true,
            calculator = true,
            webAccess = true,
            webSearch = true,
            apiOnlyKeys = setOf(SpokeTools.KEY_WEB_ACCESS, SpokeTools.prefKey(SpokeToolId.CALCULATOR)),
        )
        val localCount = ToolTokenEstimator.countEnabledTools(settings, emptyList(), emptyMap(), localModel = true)
        val apiCount = ToolTokenEstimator.countEnabledTools(settings, emptyList(), emptyMap(), localModel = false)
        assertTrue(apiCount > localCount)

        val localCost = ToolTokenEstimator.totalEnabledToolsCost(settings, emptyList(), emptyMap(), localModel = true)
        val apiCost = ToolTokenEstimator.totalEnabledToolsCost(settings, emptyList(), emptyMap(), localModel = false)
        assertTrue(apiCost.tokens > localCost.tokens)

        val webTools = listOf(SpokeTools.WEB_SEARCH)
        assertEquals(
            CostEstimate.ZERO,
            ToolTokenEstimator.sectionEnabledCost(settings, webTools, requireWebAccess = true, localModel = true),
        )
        assertTrue(
            ToolTokenEstimator.sectionEnabledCost(settings, webTools, requireWebAccess = true, localModel = false).tokens > 0,
        )
    }
}
