package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.chat.tools.SafWorkspace
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeToolId
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpManager
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.chat.viewmodel.coordinators.PersonaPreset

/** Cross-tab search matching and ordering helpers for [ChatSettingsSheet]. */
internal object SettingsSearch {
    private val CAMEL_BOUNDARY_REGEX = Regex("([a-z0-9])([A-Z])")
    private val ACRONYM_BOUNDARY_REGEX = Regex("([A-Z]+)([A-Z][a-z])")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

    val MEMORY_TOOL_IDS = setOf(
        SpokeToolId.SEARCH_CHAT,
        SpokeToolId.SEARCH_ALL_CHATS,
        SpokeToolId.REMEMBER,
        SpokeToolId.RECALL_ALL,
        SpokeToolId.RECALL_ITEM,
        SpokeToolId.FORGET,
    )

    val VISION_TOOL_IDS = setOf(
        SpokeToolId.ZOOM_IMAGE,
        SpokeToolId.ZOOM_POINT,
        SpokeToolId.ZOOM_TILE,
        SpokeToolId.ASK_PICTURE,
        SpokeToolId.GENERATE_IMAGE,
    )

    val CODE_TOOL_IDS = setOf(
        SpokeToolId.RUN_JAVASCRIPT,
        SpokeToolId.RUN_PYTHON,
    )

    data class DisplayMatches(
        val showMetrics: Boolean,
        val backgroundAnimations: Boolean,
        val backgroundTheme: Boolean = false,
        val compactCodeBlocks: Boolean,
        val warnCloudSpeechFallback: Boolean,
        val about: Boolean = false,
    ) {
        val any: Boolean
            get() = showMetrics || backgroundAnimations || backgroundTheme || compactCodeBlocks || warnCloudSpeechFallback || about

        val count: Int
            get() = listOf(showMetrics, backgroundAnimations, backgroundTheme, compactCodeBlocks, warnCloudSpeechFallback, about).count { it }
    }

    data class ChatMatches(
        val autoCompress: Boolean,
        val compactionPrompt: Boolean,
        val preservedSteps: Boolean,
        val verboseTranscript: Boolean,
        val expandThinking: Boolean,
        val includeTime: Boolean,
        val visionResolution: Boolean = false,
        val autoNameChats: Boolean = false,
        val persona: Boolean,
    ) {
        val contextAny: Boolean
            get() = autoCompress || compactionPrompt || preservedSteps || includeTime

        val toolExecutionAny: Boolean
            get() = verboseTranscript || expandThinking

        val any: Boolean
            get() = contextAny || toolExecutionAny || visionResolution || autoNameChats || persona

        val count: Int
            get() = listOf(
                autoCompress,
                compactionPrompt,
                preservedSteps,
                verboseTranscript,
                expandThinking,
                includeTime,
                visionResolution,
                autoNameChats,
                persona,
            ).count { it }
    }

    data class McpServerMatch(
        val server: McpServerConfig,
        val serverMatched: Boolean,
        val tools: List<McpBoundTool>,
        val totalTools: Int,
    )

    data class ToolsMatches(
        val master: Boolean,
        val maxRounds: Boolean,
        val generalTools: List<SpokeTool>,
        val documents: Boolean,
        val canvas: Boolean = false,
        val memoryTools: List<SpokeTool>,
        val visionTools: List<SpokeTool>,
        val workspaceFolder: Boolean,
        val workspaceTools: List<SpokeTool>,
        val webAccessGate: Boolean,
        val webTools: List<SpokeTool>,
        val codeAccessGate: Boolean = false,
        val codeTools: List<SpokeTool> = emptyList(),
        val mcpSectionHeaderMatched: Boolean,
        val mcpServers: List<McpServerMatch>,
        val allMcpServersEmpty: Boolean,
    ) {
        val generalAny: Boolean
            get() = generalTools.isNotEmpty() || documents || canvas

        val memoryAny: Boolean
            get() = memoryTools.isNotEmpty()

        val visionAny: Boolean
            get() = visionTools.isNotEmpty()

        val workspaceAny: Boolean
            get() = workspaceFolder || workspaceTools.isNotEmpty()

        val webAny: Boolean
            get() = webAccessGate || webTools.isNotEmpty()

        val codeAny: Boolean
            get() = codeAccessGate || codeTools.isNotEmpty()

        val hasBuiltInMatches: Boolean
            get() = master || maxRounds || generalAny || memoryAny || visionAny || workspaceAny || webAny || codeAny

        val showMcpSection: Boolean
            get() = mcpServers.isNotEmpty() || (mcpSectionHeaderMatched && allMcpServersEmpty)

        val any: Boolean
            get() = hasBuiltInMatches || showMcpSection

        val count: Int
            get() = (if (master) 1 else 0) +
                (if (maxRounds) 1 else 0) +
                generalTools.size +
                (if (documents) 1 else 0) +
                (if (canvas) 1 else 0) +
                memoryTools.size +
                visionTools.size +
                (if (workspaceFolder) 1 else 0) +
                workspaceTools.size +
                (if (webAccessGate) 1 else 0) +
                webTools.size +
                (if (codeAccessGate) 1 else 0) +
                codeTools.size +
                mcpServers.sumOf { match -> if (match.tools.isNotEmpty()) match.tools.size else 1 } +
                (if (mcpServers.isEmpty() && mcpSectionHeaderMatched && allMcpServersEmpty) 1 else 0)
    }

    data class SkillsMatches(
        val master: Boolean,
        val folder: Boolean,
        val skills: List<SpokeSkill>,
        val sectionMatched: Boolean,
    ) {
        val any: Boolean
            get() = master || folder || skills.isNotEmpty()

        val count: Int
            get() = (if (master) 1 else 0) + (if (folder) 1 else 0) + skills.size
    }

    fun normalize(text: String): String = text
        .replace(CAMEL_BOUNDARY_REGEX, "$1 $2")
        .replace(ACRONYM_BOUNDARY_REGEX, "$1 $2")
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    fun tokenize(query: String): List<String> =
        normalize(query).split(' ').filter { it.isNotEmpty() }

    fun matches(query: String, vararg fields: String?): Boolean {
        val rawQuery = query.trim().lowercase(Locale.ROOT)
        if (rawQuery.isEmpty()) return true
        val nonBlankFields = fields.mapNotNull { value ->
            value?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (nonBlankFields.isEmpty()) return false
        val rawHaystack = nonBlankFields.joinToString(" ") { it.lowercase(Locale.ROOT) }
        if (rawHaystack.contains(rawQuery)) return true
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return false
        val normalizedHaystack = nonBlankFields.joinToString(" ") { normalize(it) }
        val normalizedWords by lazy(LazyThreadSafetyMode.NONE) {
            normalizedHaystack.split(' ').filter { it.isNotEmpty() }
        }
        return tokens.all { token ->
            if (token.length == 1) {
                normalizedWords.any { it.startsWith(token) }
            } else {
                normalizedHaystack.contains(token)
            }
        }
    }

    fun generalTools(): List<SpokeTool> = SpokeTools.CATALOG.filter {
        !it.leavesPhone &&
            !it.needsWorkspace &&
            !it.documentReader &&
            it.inSettings &&
            it.id !in MEMORY_TOOL_IDS &&
            it.id !in VISION_TOOL_IDS &&
            it.id !in CODE_TOOL_IDS
    }

    fun memoryTools(): List<SpokeTool> = SpokeTools.CATALOG.filter { it.id in MEMORY_TOOL_IDS }

    fun visionTools(): List<SpokeTool> = SpokeTools.CATALOG.filter { it.id in VISION_TOOL_IDS && it.inSettings }

    fun workspaceTools(): List<SpokeTool> = SpokeTools.CATALOG.filter { it.needsWorkspace }

    fun webTools(): List<SpokeTool> = SpokeTools.CATALOG.filter { it.leavesPhone }

    fun codeTools(): List<SpokeTool> = SpokeTools.CATALOG.filter { it.id in CODE_TOOL_IDS }

    private fun bundledFollowers(id: SpokeToolId): List<SpokeTool> = when (id) {
        SpokeToolId.OPEN_PAGE -> listOf(SpokeTools.SEARCH_PAGE, SpokeTools.READ_PAGE)
        SpokeToolId.VIEW_PAGE -> listOf(SpokeTools.SCROLL_PAGE, SpokeTools.CLICK_PAGE, SpokeTools.TYPE_PAGE)
        SpokeToolId.ZOOM_IMAGE -> listOf(SpokeTools.PAN_IMAGE)
        SpokeToolId.ZOOM_POINT -> listOf(SpokeTools.PAN_IMAGE)
        SpokeToolId.ZOOM_TILE -> listOf(SpokeTools.PAN_IMAGE)
        else -> emptyList()
    }

    fun matchesBuiltInTool(query: String, tool: SpokeTool): Boolean {
        val items = listOf(tool) + bundledFollowers(tool.id)
        val fields = ArrayList<String?>(items.size * 6)
        for (item in items) {
            fields.add(item.title)
            fields.add(item.functionName)
            fields.add(item.userDescription)
            fields.add(item.modelDescription)
            fields.add(item.touches)
            fields.add(item.compactSignature)
        }
        if (tool.id == SpokeToolId.WEB_SEARCH) {
            fields.add("Search engine")
            fields.add("DuckDuckGo")
            fields.add("Wikipedia")
            fields.add("SearXNG")
            fields.add("Custom search")
            fields.add("Results per search")
            fields.add("Custom headers")
        }
        return matches(query, *fields.toTypedArray())
    }

    fun matchesDocumentsRow(query: String): Boolean = matches(
        query,
        "Documents",
        SpokeTools.DOCUMENTS_INFO,
        SpokeTools.READ_DOCUMENT.title,
        SpokeTools.READ_DOCUMENT.functionName,
        SpokeTools.READ_DOCUMENT.userDescription,
        SpokeTools.READ_DOCUMENT.modelDescription,
        SpokeTools.READ_DOCUMENT.touches,
        SpokeTools.READ_DOCUMENT.compactSignature,
        SpokeTools.SEARCH_DOCUMENT.title,
        SpokeTools.SEARCH_DOCUMENT.functionName,
        SpokeTools.SEARCH_DOCUMENT.userDescription,
        SpokeTools.SEARCH_DOCUMENT.modelDescription,
        SpokeTools.SEARCH_DOCUMENT.touches,
        SpokeTools.SEARCH_DOCUMENT.compactSignature,
    )

    fun toolSearchCaption(tool: SpokeTool): String = "${tool.functionName} · ${tool.userDescription}"

    fun documentsSearchCaption(): String =
        "${SpokeTools.READ_DOCUMENT.functionName}, ${SpokeTools.SEARCH_DOCUMENT.functionName} · ${SpokeTools.DOCUMENTS_INFO}"

    fun matchesCanvasRow(query: String): Boolean = matches(
        query,
        "Interactive canvas",
        "Canvas",
        "HTML",
        SpokeTools.CANVAS_INFO,
        SpokeTools.CANVAS_WRITE.functionName,
        SpokeTools.CANVAS_EDIT.functionName,
        SpokeTools.CANVAS_READ.functionName,
        SpokeTools.CANVAS_SEARCH.functionName,
        SpokeTools.CANVAS_SNAPSHOT.functionName,
    )

    fun canvasSearchCaption(): String =
        "${SpokeTools.CANVAS_WRITE.functionName}, ${SpokeTools.CANVAS_EDIT.functionName} · ${SpokeTools.CANVAS_INFO}"

    fun matchesMcpSectionHeader(query: String): Boolean =
        matches(query, "MCP Servers", "Model Context Protocol")

    fun matchesMcpServer(query: String, server: McpServerConfig): Boolean =
        matches(query, server.name, server.url, "MCP")

    fun matchesMcpTool(query: String, server: McpServerConfig, tool: McpBoundTool): Boolean =
        matches(query, tool.remoteName, tool.functionName, tool.description, tool.serverName, server.name)

    fun filterMcpServers(
        query: String,
        servers: List<McpServerConfig>,
        states: Map<String, McpServerState>,
    ): List<McpServerMatch> {
        val trimmed = query.trim()
        val matchesOut = ArrayList<McpServerMatch>(servers.size)
        for (server in servers) {
            val state = states[server.id] ?: McpServerState()
            val sortedTools = state.tools.sortedWith(McpManager.BOUND_TOOL_COMPARATOR)
            if (trimmed.isEmpty()) {
                matchesOut.add(
                    McpServerMatch(
                        server = server,
                        serverMatched = true,
                        tools = sortedTools,
                        totalTools = sortedTools.size,
                    ),
                )
            } else {
                val serverHit = matchesMcpServer(trimmed, server)
                val matchingTools = if (serverHit) {
                    sortedTools
                } else {
                    sortedTools.filter { matchesMcpTool(trimmed, server, it) }
                }
                if (serverHit || matchingTools.isNotEmpty()) {
                    matchesOut.add(
                        McpServerMatch(
                            server = server,
                            serverMatched = serverHit,
                            tools = matchingTools,
                            totalTools = sortedTools.size,
                        ),
                    )
                }
            }
        }
        return matchesOut
    }

    fun matchDisplay(query: String): DisplayMatches {
        val sectionMatch = matches(query, "Display")
        return DisplayMatches(
            showMetrics = sectionMatch || matches(
                query,
                "Show Performance Metrics",
                "Display response latency (ms/s) and generation speed (t/s) below responses.",
            ),
            backgroundAnimations = sectionMatch || matches(
                query,
                "Background animations",
                "aurora prism shader visual",
            ),
            backgroundTheme = sectionMatch || matches(
                query,
                "Background theme",
                "wallpaper color appearance light dark shuffle daybreak overcast obsidian sandstone lichen marigold fjord wisteria studio mahogany abyss",
            ),
            compactCodeBlocks = sectionMatch || matches(
                query,
                "Generated code",
                "compact",
                "full",
                "code block",
                "pinch",
                "expand",
                "collapse",
            ),
            warnCloudSpeechFallback = sectionMatch || matches(
                query,
                "Warn on Cloud Speech Fallback",
                "Prompt for privacy confirmation when audio recording/TTS falls back to device cloud services.",
            ),
            about = sectionMatch || matches(
                query,
                "About Spoke Chat",
                "Open Source Licenses & Attributions",
                "www.bindx.dev",
                "Privacy policy",
                "Terms of use",
                "Disclaimer",
                "version",
                "license",
                "website",
            ),
        )
    }

    fun matchChat(
        query: String,
        personaPresets: List<PersonaPreset>,
        systemPrompt: String,
    ): ChatMatches {
        val tabMatch = matches(query, "Chat")
        val contextSection = tabMatch || matches(query, "Context")
        val toolExecSection = tabMatch || matches(query, "Tool Execution")
        val personaFields = buildList<String?> {
            add("Persona")
            add("Presets")
            add("Custom System Instructions")
            add("Persona and rules applied to every inference turn.")
            personaPresets.forEach { preset ->
                add(preset.name)
                add(preset.prompt)
            }
            if (systemPrompt.isNotBlank()) {
                add(systemPrompt)
            }
        }
        return ChatMatches(
            autoCompress = contextSection || matches(
                query,
                "Auto-Compress Context",
                "Automatically compacts historical turns into a memory anchor when approaching context limits.",
            ),
            compactionPrompt = contextSection || matches(
                query,
                "Compaction prompt",
                "One prompt for this app. A blank value uses the standard prompt when compacting.",
            ),
            preservedSteps = contextSection || matches(
                query,
                "Preserved steps",
                "Recent messages left verbatim under the anchor, from 0 to 32. The unanswered user turn is kept either way.",
            ),
            verboseTranscript = toolExecSection || matches(
                query,
                "Verbose transcript",
                "Shows each thought and tool step. Off keeps a short Working line and the answer.",
            ),
            expandThinking = toolExecSection || matches(
                query,
                "Expand thinking",
                "Opens each thought and leaves it open. Off shows a short line until you open it.",
            ),
            includeTime = contextSection || matches(
                query,
                "Include time",
                "Puts the device time at the end of each message the model sees. A later message shows that time moved.",
            ),
            visionResolution = tabMatch || matches(
                query,
                "Vision Resolution",
                "On-Device Token Budget",
                "Web API Max Image Edge",
                "High Resolution",
                "Max Image Edge",
                "Token Budget",
            ),
            autoNameChats = tabMatch || matches(
                query,
                "Auto-name chats",
                "Generate short session title from opening message",
                "session title",
            ),
            persona = tabMatch || matches(query, *personaFields.toTypedArray()),
        )
    }

    fun matchTools(
        query: String,
        settings: SpokeToolSettings,
        mcpServers: List<McpServerConfig>,
        mcpStates: Map<String, McpServerState>,
    ): ToolsMatches {
        val generalCatalog = generalTools()
        val memoryCatalog = memoryTools()
        val visionCatalog = visionTools()
        val workspaceCatalog = workspaceTools()
        val webCatalog = webTools()
        val codeCatalog = codeTools()

        val generalSection = matches(query, "General")
        val memorySection = matches(query, "Memory")
        val visionSection = matches(query, "Vision")
        val workspaceSection = matches(query, "Workspace")
        val webSection = matches(query, "Web Access")
        val codeSection = matches(query, "Code", "Code sandbox")
        val workspacePath = SafWorkspace.folderPath(settings.workspaceUri).ifBlank { settings.workspaceName }

        return ToolsMatches(
            master = matches(query, "Tools", "Enable tools"),
            maxRounds = matches(query, "Max tool rounds", "Unlimited", SpokeTools.ROUNDS_INFO),
            generalTools = if (generalSection) {
                generalCatalog
            } else {
                generalCatalog.filter { matchesBuiltInTool(query, it) }
            },
            documents = generalSection || matchesDocumentsRow(query),
            canvas = generalSection || matchesCanvasRow(query),
            memoryTools = if (memorySection) {
                memoryCatalog
            } else {
                memoryCatalog.filter { matchesBuiltInTool(query, it) }
            },
            visionTools = if (visionSection) {
                visionCatalog
            } else {
                visionCatalog.filter { matchesBuiltInTool(query, it) }
            },
            workspaceFolder = workspaceSection || matches(
                query,
                "Workspace folder",
                "Choose folder",
                SpokeTools.WORKSPACE_INFO,
                workspacePath,
            ),
            workspaceTools = if (workspaceSection) {
                workspaceCatalog
            } else {
                workspaceCatalog.filter { matchesBuiltInTool(query, it) }
            },
            webAccessGate = webSection || matches(query, "Web access", SpokeTools.WEB_ACCESS_INFO),
            webTools = if (webSection) {
                webCatalog
            } else {
                webCatalog.filter { matchesBuiltInTool(query, it) }
            },
            codeAccessGate = codeSection || matches(query, "Code", SpokeTools.CODE_ACCESS_INFO),
            codeTools = if (codeSection) {
                codeCatalog
            } else {
                codeCatalog.filter { matchesBuiltInTool(query, it) }
            },
            mcpSectionHeaderMatched = matchesMcpSectionHeader(query),
            mcpServers = filterMcpServers(query, mcpServers, mcpStates),
            allMcpServersEmpty = mcpServers.isEmpty(),
        )
    }

    fun matchSkills(
        query: String,
        skills: List<SpokeSkill>,
    ): SkillsMatches {
        val sectionMatched = matches(query, "Skills")
        return SkillsMatches(
            master = sectionMatched,
            folder = sectionMatched || matches(query, "Skills folder"),
            skills = if (sectionMatched) {
                skills
            } else {
                skills.filter { skill ->
                    matches(
                        query,
                        skill.name,
                        skill.functionName,
                        skill.description,
                        skill.kind.name,
                        "skill",
                    )
                }
            },
            sectionMatched = sectionMatched,
        )
    }
}

/** Collapsible search bar shown at the top of [ChatSettingsSheet] when opened. */
@Composable
internal fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onClose: (() -> Unit)? = null,
) {
    val spoke = LocalSpokeColors.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = spoke.surfaceCard,
        border = BorderStroke(1.dp, spoke.borderPill),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = spoke.iconMuted,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = spoke.textPrimary, fontSize = 13.sp),
                cursorBrush = SolidColor(spoke.accentCyan),
                modifier = Modifier
                    .weight(1f)
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .padding(vertical = 8.dp)
                    .semantics { contentDescription = "Search settings" },
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                text = "Search settings, tools, MCP, skills",
                                color = spoke.textMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
            )
            if (query.isNotEmpty() || onClose != null) {
                IconButton(
                    onClick = {
                        if (query.isNotEmpty()) {
                            onQueryChange("")
                        } else {
                            onClose?.invoke()
                        }
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (query.isNotEmpty()) "Clear settings search" else "Close settings search",
                        tint = spoke.iconMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

/** Compact uppercase section label used to group cross-tab search hits. */
@Composable
internal fun SettingsSearchGroupHeader(title: String) {
    Text(
        text = title.uppercase(Locale.ROOT),
        color = LocalSpokeColors.current.accentBlue,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}
