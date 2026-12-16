package org.bindx.chat.ui.components

import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeToolId
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.chat.viewmodel.coordinators.PersonaPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private fun mcpTool(
        serverId: String = "s1",
        serverName: String = "Termux",
        remoteName: String,
        description: String = "",
    ) = McpBoundTool(
        serverId = serverId,
        serverName = serverName,
        remoteName = remoteName,
        functionName = "mcp_${serverName.lowercase()}_${remoteName.lowercase()}",
        description = description,
        inputSchemaJson = """{"type":"object","properties":{}}""",
        leavesPhone = false,
    )

    @Test
    fun getLocationQueryMatchesBuiltInAndMcpVariantsByNameAndDescription() {
        val server = McpServerConfig(id = "s1", name = "Phone Bridge", url = "http://127.0.0.1:8080/mcp")
        val state = McpServerState(
            status = McpConnectionStatus.CONNECTED,
            tools = listOf(
                mcpTool(serverName = server.name, remoteName = "get_weather", description = "Check forecast"),
                mcpTool(serverName = server.name, remoteName = "getLocation", description = "Camel case tool"),
                mcpTool(serverName = server.name, remoteName = "get-location", description = "Hyphenated tool"),
                mcpTool(serverName = server.name, remoteName = "gps_lookup", description = "Get current GPS location"),
                mcpTool(serverName = server.name, remoteName = "get_location", description = "Snake case tool"),
            ),
        )

        for (query in listOf("get location", "get_location")) {
            val toolsMatches = SettingsSearch.matchTools(
                query = query,
                settings = SpokeToolSettings(),
                mcpServers = listOf(server),
                mcpStates = mapOf(server.id to state),
            )
            assertEquals(listOf(SpokeToolId.GET_LOCATION), toolsMatches.generalTools.map { it.id })
            assertFalse(toolsMatches.documents)
            assertTrue(toolsMatches.memoryTools.isEmpty())
            assertTrue(toolsMatches.workspaceTools.isEmpty())
            assertTrue(toolsMatches.webTools.isEmpty())

            val matchedRemoteNames = toolsMatches.mcpServers.single().tools.map { it.remoteName }
            assertEquals(
                listOf("get-location", "get_location", "getLocation", "gps_lookup"),
                matchedRemoteNames,
            )
            assertFalse("get_weather" in matchedRemoteNames)
        }
    }

    @Test
    fun incrementalTypingAndDescriptionMatching() {
        val server = McpServerConfig(id = "s1", name = "Device", url = "http://127.0.0.1:8080/mcp")
        val state = McpServerState(
            status = McpConnectionStatus.CONNECTED,
            tools = listOf(
                mcpTool(serverName = server.name, remoteName = "getLocation", description = "Current fix"),
                mcpTool(serverName = server.name, remoteName = "gps_lookup", description = "Get current GPS location"),
            ),
        )

        val getLoc = SettingsSearch.matchTools("get loc", SpokeToolSettings(), listOf(server), mapOf(server.id to state))
        assertEquals(listOf(SpokeToolId.GET_LOCATION), getLoc.generalTools.map { it.id })
        assertEquals(listOf("getLocation", "gps_lookup"), getLoc.mcpServers.single().tools.map { it.remoteName })

        val clip = SettingsSearch.matchTools("clip", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(
            listOf(SpokeToolId.READ_CLIPBOARD, SpokeToolId.WRITE_CLIPBOARD),
            clip.generalTools.map { it.id },
        )

        val duck = SettingsSearch.matchTools("duckduckgo", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.WEB_SEARCH), duck.webTools.map { it.id })

        val micropython = SettingsSearch.matchTools("micropython", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.RUN_PYTHON), micropython.codeTools.map { it.id })
        assertTrue(micropython.generalTools.isEmpty())

        val codeGate = SettingsSearch.matchTools("code", SpokeToolSettings(), emptyList(), emptyMap())
        assertTrue(codeGate.codeAccessGate)
        assertEquals(listOf(SpokeToolId.RUN_JAVASCRIPT, SpokeToolId.RUN_PYTHON), codeGate.codeTools.map { it.id })

        val pdf = SettingsSearch.matchTools("pdf", SpokeToolSettings(), emptyList(), emptyMap())
        assertTrue(pdf.documents)
        assertTrue(pdf.generalTools.isEmpty())

        val scrollPage = SettingsSearch.matchTools("scroll_page", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.VIEW_PAGE), scrollPage.webTools.map { it.id })

        val readPage = SettingsSearch.matchTools("read page", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.WEB_SEARCH, SpokeToolId.OPEN_PAGE), readPage.webTools.map { it.id })

        val headingIndex = SettingsSearch.matchTools("heading index", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.OPEN_PAGE), headingIndex.webTools.map { it.id })

        val anchorChat = SettingsSearch.matchChat("memory anchor", PersonaPresets.DEFAULTS, "")
        assertTrue(anchorChat.autoCompress)
        assertFalse(anchorChat.includeTime)
    }

    @Test
    fun sectionTitleSearchDoesNotLeakOnNarrowToolQuery() {
        val generalHit = SettingsSearch.matchTools("General", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(SettingsSearch.generalTools(), generalHit.generalTools)
        assertTrue(generalHit.documents)

        val narrow = SettingsSearch.matchTools("location", SpokeToolSettings(), emptyList(), emptyMap())
        assertEquals(listOf(SpokeToolId.GET_LOCATION), narrow.generalTools.map { it.id })
        assertFalse(narrow.documents)
        assertFalse(narrow.master)
    }

    @Test
    fun mcpServerSearchAndAlphabeticalSorting() {
        val server = McpServerConfig(id = "s1", name = "Termux Tools", url = "http://127.0.0.1:8080/mcp")
        val state = McpServerState(
            status = McpConnectionStatus.CONNECTED,
            tools = listOf(
                mcpTool(serverName = server.name, remoteName = "zeta"),
                mcpTool(serverName = server.name, remoteName = "Beta"),
                mcpTool(serverName = server.name, remoteName = "alpha"),
            ),
        )

        val allSorted = SettingsSearch.filterMcpServers("", listOf(server), mapOf(server.id to state))
        assertEquals(listOf("alpha", "Beta", "zeta"), allSorted.single().tools.map { it.remoteName })

        for (query in listOf("termux", "127.0.0.1")) {
            val serverHit = SettingsSearch.filterMcpServers(query, listOf(server), mapOf(server.id to state)).single()
            assertTrue(serverHit.serverMatched)
            assertEquals(listOf("alpha", "Beta", "zeta"), serverHit.tools.map { it.remoteName })
        }

        val toolHit = SettingsSearch.filterMcpServers("alpha", listOf(server), mapOf(server.id to state)).single()
        assertFalse(toolHit.serverMatched)
        assertEquals(listOf("alpha"), toolHit.tools.map { it.remoteName })

        val emptyMcpMatch = SettingsSearch.matchTools("MCP", SpokeToolSettings(), emptyList(), emptyMap())
        assertTrue(emptyMcpMatch.showMcpSection)

        val hiddenMcp = SettingsSearch.matchTools("location", SpokeToolSettings(), listOf(server), mapOf(server.id to state))
        assertFalse(hiddenMcp.showMcpSection)
    }

    @Test
    fun displayChatAndSkillsMatchingIgnoresGuideSkillBody() {
        val metrics = SettingsSearch.matchDisplay("t/s")
        assertTrue(metrics.showMetrics)
        assertFalse(metrics.backgroundAnimations)

        val latency = SettingsSearch.matchDisplay("latency")
        assertTrue(latency.showMetrics)
        assertFalse(latency.backgroundAnimations)
        assertFalse(latency.warnCloudSpeechFallback)

        assertTrue(SettingsSearch.matchDisplay("aurora").backgroundAnimations)
        assertTrue(SettingsSearch.matchDisplay("theme").backgroundTheme)
        assertTrue(SettingsSearch.matchDisplay("daybreak").backgroundTheme)
        assertTrue(SettingsSearch.matchDisplay("abyss").backgroundTheme)
        assertTrue(SettingsSearch.matchDisplay("background").backgroundTheme)
        assertTrue(SettingsSearch.matchDisplay("compact").compactCodeBlocks)
        assertTrue(SettingsSearch.matchDisplay("pinch").compactCodeBlocks)
        assertTrue(SettingsSearch.matchDisplay("cloud speech").warnCloudSpeechFallback)

        assertTrue(SettingsSearch.matchChat("compaction", PersonaPresets.DEFAULTS, "").compactionPrompt)
        assertTrue(SettingsSearch.matchChat("preserved", PersonaPresets.DEFAULTS, "").preservedSteps)
        assertTrue(SettingsSearch.matchChat("verbose", PersonaPresets.DEFAULTS, "").verboseTranscript)
        assertTrue(SettingsSearch.matchChat("thinking", PersonaPresets.DEFAULTS, "").expandThinking)
        assertTrue(SettingsSearch.matchChat("include time", PersonaPresets.DEFAULTS, "").includeTime)
        assertTrue(SettingsSearch.matchChat("concise", PersonaPresets.DEFAULTS, "").persona)
        assertTrue(SettingsSearch.matchChat("pirate captain", PersonaPresets.DEFAULTS, "Speak like a pirate captain.").persona)

        val guide = SpokeSkills.defaultGuideSkill()
        val settingsSkill = SpokeSkills.defaultSettingsSkill()
        val customWithLocationBody = SpokeSkill(
            id = "custom_notes",
            name = "Meeting Notes",
            functionName = "meeting_notes",
            description = "Format action items.",
            body = "Includes location and time.",
            kind = org.bindx.chat.tools.SkillKind.CUSTOM,
            enabled = true,
        )
        val skills = listOf(guide, settingsSkill, customWithLocationBody)

        assertEquals(listOf(guide.id), SettingsSearch.matchSkills("guide", skills).skills.map { it.id })
        assertEquals(listOf(guide.id, settingsSkill.id), SettingsSearch.matchSkills("settings", skills).skills.map { it.id })

        val locationSkills = SettingsSearch.matchSkills("get location", skills)
        assertFalse(locationSkills.any)
        assertTrue(locationSkills.skills.isEmpty())
    }

    @Test
    fun unknownAndPunctuationQueriesReturnZeroMatches() {
        val skills = listOf(SpokeSkills.defaultGuideSkill(), SpokeSkills.defaultSettingsSkill())
        for (query in listOf("zzzz_nonexistent", "???")) {
            assertEquals(0, SettingsSearch.matchDisplay(query).count)
            assertEquals(0, SettingsSearch.matchChat(query, PersonaPresets.DEFAULTS, "").count)
            assertEquals(0, SettingsSearch.matchTools(query, SpokeToolSettings(), emptyList(), emptyMap()).count)
            assertEquals(0, SettingsSearch.matchSkills(query, skills).count)
        }
    }

    @Test
    fun aboutCardMatchesOpenSourceAndWebsiteQueries() {
        val openSource = SettingsSearch.matchDisplay("open source")
        assertTrue(openSource.about)
        assertTrue(openSource.any)

        val website = SettingsSearch.matchDisplay("bindx.dev")
        assertTrue(website.about)
        assertTrue(website.any)

        for (legal in listOf("About Spoke Chat", "privacy", "terms", "disclaimer")) {
            val match = SettingsSearch.matchDisplay(legal)
            assertTrue("Expected '$legal' to match about", match.about)
            assertTrue("Expected '$legal' to set any", match.any)
        }
    }
}
