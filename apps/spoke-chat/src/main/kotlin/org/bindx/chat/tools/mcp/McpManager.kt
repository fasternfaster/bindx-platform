package org.bindx.chat.tools.mcp

import android.content.SharedPreferences
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.DynamicTool
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolRun
import org.json.JSONArray

/** Connection status for one configured MCP server (`SPOKE-17`). */
enum class McpConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/** One discovered MCP tool bound to a collision-free local function name. */
data class McpBoundTool(
    val serverId: String,
    val serverName: String,
    val remoteName: String,
    val functionName: String,
    val description: String,
    val inputSchemaJson: String,
    val leavesPhone: Boolean,
)

/** Runtime connection state for one MCP server (not persisted across app launches). */
data class McpServerState(
    val status: McpConnectionStatus = McpConnectionStatus.DISCONNECTED,
    val sessionId: String? = null,
    val errorMessage: String? = null,
    val tools: List<McpBoundTool> = emptyList(),
)

/**
 * Manages persisted MCP server configurations, live HTTP JSON-RPC connections,
 * collision-free tool bindings, Web-access gating, and tool-loop execution (`SPOKE-17`).
 */
internal class McpManager(
    private val prefs: SharedPreferences,
    private val client: McpJsonRpcClient = McpJsonRpcClient(),
    private val extraReservedFunctions: () -> Set<String> = { emptySet() },
    private val onChange: () -> Unit = {},
) {
    private val lock = Any()
    private var serverConfigs: List<McpServerConfig> = McpStore.read(prefs)
    private val serverStates = LinkedHashMap<String, McpServerState>().apply {
        serverConfigs.forEach { put(it.id, McpServerState()) }
    }
    private val connectGenerations = HashMap<String, Long>()

    /** Current persisted server configurations. */
    fun servers(): List<McpServerConfig> = synchronized(lock) { serverConfigs }

    /** Current runtime connection states keyed by server ID. */
    fun states(): Map<String, McpServerState> = synchronized(lock) { HashMap(serverStates) }

    /** Current runtime state for [serverId]. */
    fun stateOf(serverId: String): McpServerState = synchronized(lock) {
        serverStates[serverId] ?: McpServerState()
    }

    /** Validates and persists a new MCP server configuration; discovered tools start empty (default off). */
    fun addServer(
        name: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        allowSelfSignedTls: Boolean = false,
    ): Result<McpServerConfig> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Server name is required."))
        }
        val check = McpAddressPolicy.validate(url).getOrElse {
            return Result.failure(it)
        }
        if (allowSelfSignedTls && (!check.normalizedUrl.startsWith("https://", ignoreCase = true) || !check.isLocalOrLan)) {
            return Result.failure(
                IllegalArgumentException("Self-signed HTTPS is only allowed for loopback or LAN https:// servers."),
            )
        }
        val normalizedHeaders = normalizeHeaders(headers).getOrElse {
            return Result.failure(it)
        }
        val created = synchronized(lock) {
            val existingIds = serverConfigs.mapTo(HashSet()) { it.id }
            var id = "mcp_${UUID.randomUUID()}"
            while (id in existingIds) {
                id = "mcp_${UUID.randomUUID()}"
            }
            val config = McpServerConfig(
                id = id,
                name = trimmedName,
                url = check.normalizedUrl,
                headers = normalizedHeaders,
                allowSelfSignedTls = allowSelfSignedTls,
                enabledTools = emptySet(),
            )
            serverConfigs = serverConfigs + config
            serverStates[id] = McpServerState()
            McpStore.write(prefs, serverConfigs)
            config
        }
        onChange()
        return Result.success(created)
    }

    /** Updates an existing server's name, base URL, custom headers, and TLS mode, disconnecting if connection settings changed. */
    fun updateServer(
        id: String,
        name: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        allowSelfSignedTls: Boolean = false,
    ): Result<McpServerConfig> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Server name is required."))
        }
        val check = McpAddressPolicy.validate(url).getOrElse {
            return Result.failure(it)
        }
        if (allowSelfSignedTls && (!check.normalizedUrl.startsWith("https://", ignoreCase = true) || !check.isLocalOrLan)) {
            return Result.failure(
                IllegalArgumentException("Self-signed HTTPS is only allowed for loopback or LAN https:// servers."),
            )
        }
        val normalizedHeaders = normalizeHeaders(headers).getOrElse {
            return Result.failure(it)
        }
        val updated = synchronized(lock) {
            val existing = serverConfigs.firstOrNull { it.id == id }
                ?: return Result.failure(IllegalArgumentException("MCP server not found."))
            val urlChanged = check.normalizedUrl != existing.url
            val headersChanged = normalizedHeaders != existing.headers
            val tlsChanged = allowSelfSignedTls != existing.allowSelfSignedTls
            val connectionChanged = urlChanged || headersChanged || tlsChanged
            val next = existing.copy(
                name = trimmedName,
                url = check.normalizedUrl,
                headers = normalizedHeaders,
                allowSelfSignedTls = allowSelfSignedTls,
                autoConnect = if (connectionChanged) false else existing.autoConnect,
            )
            serverConfigs = serverConfigs.map { if (it.id == id) next else it }
            McpStore.write(prefs, serverConfigs)
            if (connectionChanged) {
                bumpGenerationLocked(id)
                serverStates[id] = McpServerState()
            } else {
                val currentState = serverStates[id]
                if (currentState != null && currentState.status == McpConnectionStatus.CONNECTED) {
                    val discovered = currentState.tools.map { tool ->
                        McpDiscoveredTool(
                            remoteName = tool.remoteName,
                            description = tool.description,
                            inputSchemaJson = tool.inputSchemaJson,
                        )
                    }
                    serverStates[id] = currentState.copy(
                        tools = bindDiscoveredToolsLocked(
                            server = next,
                            discovered = discovered,
                            leavesPhone = check.requiresWebAccess,
                        ),
                    )
                }
            }
            next
        }
        onChange()
        return Result.success(updated)
    }

    /** Removes [id] from persistence and clears any active state. */
    fun removeServer(id: String) {
        synchronized(lock) {
            bumpGenerationLocked(id)
            serverConfigs = serverConfigs.filterNot { it.id == id }
            serverStates.remove(id)
            McpStore.write(prefs, serverConfigs)
        }
        onChange()
    }

    /** Toggles whether [remoteName] on [serverId] is enabled when offered on the tool loop. */
    fun toggleTool(serverId: String, remoteName: String, enabled: Boolean) {
        toggleToolMode(serverId, remoteName, ApiScopeToggle.fromBoolean(enabled))
    }

    /** Sets the three-state mode (`OFF`/`ON`/`API`) for [remoteName] on [serverId]. */
    fun toggleToolMode(serverId: String, remoteName: String, mode: ApiScopeToggle) {
        var changed = false
        synchronized(lock) {
            serverConfigs = serverConfigs.map { server ->
                if (server.id != serverId) {
                    server
                } else {
                    val nextEnabled = if (mode.isEnabled()) {
                        server.enabledTools + remoteName
                    } else {
                        server.enabledTools - remoteName
                    }
                    val nextApiOnly = when (mode) {
                        ApiScopeToggle.API -> server.apiOnlyTools + remoteName
                        ApiScopeToggle.OFF, ApiScopeToggle.ON -> server.apiOnlyTools - remoteName
                    }
                    if (nextEnabled != server.enabledTools || nextApiOnly != server.apiOnlyTools) {
                        changed = true
                    }
                    server.copy(enabledTools = nextEnabled, apiOnlyTools = nextApiOnly)
                }
            }
            if (changed) {
                McpStore.write(prefs, serverConfigs)
            }
        }
        if (changed) onChange()
    }

    /** Enables all currently discovered tools on [serverId], or disables all tools on it. */
    fun toggleAllTools(serverId: String, enabled: Boolean) {
        toggleAllToolsMode(serverId, ApiScopeToggle.fromBoolean(enabled))
    }

    /** Sets the three-state mode (`OFF`/`ON`/`API`) for all discovered tools on [serverId]. */
    fun toggleAllToolsMode(serverId: String, mode: ApiScopeToggle) {
        var changed = false
        synchronized(lock) {
            val discovered = serverStates[serverId]?.tools?.map { it.remoteName }?.toSet().orEmpty()
            serverConfigs = serverConfigs.map { server ->
                if (server.id != serverId) {
                    server
                } else {
                    val nextEnabled = if (mode.isEnabled()) {
                        server.enabledTools + discovered
                    } else {
                        emptySet()
                    }
                    val nextApiOnly = when (mode) {
                        ApiScopeToggle.API -> server.apiOnlyTools + discovered
                        ApiScopeToggle.ON -> server.apiOnlyTools - discovered
                        ApiScopeToggle.OFF -> emptySet()
                    }
                    if (nextEnabled != server.enabledTools || nextApiOnly != server.apiOnlyTools) {
                        changed = true
                    }
                    server.copy(enabledTools = nextEnabled, apiOnlyTools = nextApiOnly)
                }
            }
            if (changed) {
                McpStore.write(prefs, serverConfigs)
            }
        }
        if (changed) onChange()
    }

    /**
     * Connects to [serverId], runs `initialize` and `tools/list` on [Dispatchers.IO],
     * and preserves existing `enabledTools` (newly discovered tools default OFF).
     */
    suspend fun connect(serverId: String, webAccess: Boolean): Result<Unit> {
        val snapshot = synchronized(lock) {
            val server = serverConfigs.firstOrNull { it.id == serverId }
                ?: return@synchronized null to Result.failure<Unit>(
                    IllegalArgumentException("MCP server not found."),
                )
            val check = McpAddressPolicy.validate(server.url).getOrElse { err ->
                bumpGenerationLocked(serverId)
                serverStates[serverId] = McpServerState(
                    status = McpConnectionStatus.DISCONNECTED,
                    errorMessage = err.message ?: McpAddressPolicy.PUBLIC_HTTPS_REQUIRED,
                )
                return@synchronized null to Result.failure<Unit>(err)
            }
            if (check.requiresWebAccess && !webAccess) {
                bumpGenerationLocked(serverId)
                serverStates[serverId] = McpServerState(
                    status = McpConnectionStatus.DISCONNECTED,
                    errorMessage = McpAddressPolicy.WEB_ACCESS_REQUIRED,
                )
                return@synchronized null to Result.failure<Unit>(
                    IllegalStateException(McpAddressPolicy.WEB_ACCESS_REQUIRED),
                )
            }
            val gen = bumpGenerationLocked(serverId)
            serverStates[serverId] = McpServerState(status = McpConnectionStatus.CONNECTING)
            Triple(server, check, gen) to null
        }
        val immediateFailure = snapshot.second
        if (immediateFailure != null) {
            onChange()
            return immediateFailure
        }
        onChange()
        val (server, check, gen) = snapshot.first!!
        val outcome = withContext(Dispatchers.IO) {
            client.connectAndListTools(server, webAccess)
        }
        var stale = false
        val result: Result<Unit> = synchronized(lock) {
            val latestServer = serverConfigs.firstOrNull { it.id == serverId }
            if (latestServer == null || connectGenerations[serverId] != gen) {
                stale = true
                Result.failure(IllegalStateException("Connection cancelled."))
            } else {
                outcome.fold(
                    onSuccess = { connectResult ->
                        val updatedServer = if (!latestServer.autoConnect) {
                            val persisted = latestServer.copy(autoConnect = true)
                            serverConfigs = serverConfigs.map { if (it.id == serverId) persisted else it }
                            McpStore.write(prefs, serverConfigs)
                            persisted
                        } else {
                            latestServer
                        }
                        val boundTools = bindDiscoveredToolsLocked(
                            server = updatedServer,
                            discovered = connectResult.tools,
                            leavesPhone = check.requiresWebAccess,
                        )
                        serverStates[serverId] = McpServerState(
                            status = McpConnectionStatus.CONNECTED,
                            sessionId = connectResult.sessionId,
                            errorMessage = null,
                            tools = boundTools,
                        )
                        Result.success(Unit)
                    },
                    onFailure = { err ->
                        val detail = err.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                            .ifEmpty { "Could not connect to MCP server." }
                        serverStates[serverId] = McpServerState(
                            status = McpConnectionStatus.ERROR,
                            sessionId = null,
                            errorMessage = detail,
                            tools = emptyList(),
                        )
                        Result.failure(err)
                    },
                )
            }
        }
        if (!stale) onChange()
        return result
    }

    /** IDs of previously connected servers that are currently permitted by [webAccess] to reconnect on startup. */
    fun autoConnectServerIds(webAccess: Boolean): List<String> = synchronized(lock) {
        serverConfigs
            .filter { it.autoConnect && McpAddressPolicy.isAllowedNow(it.url, webAccess) }
            .map { it.id }
    }

    /** Disconnects [serverId], clearing its session ID and active tools. */
    fun disconnect(serverId: String) {
        synchronized(lock) {
            bumpGenerationLocked(serverId)
            val existing = serverConfigs.firstOrNull { it.id == serverId }
            if (existing != null) {
                if (existing.autoConnect) {
                    serverConfigs = serverConfigs.map {
                        if (it.id == serverId) it.copy(autoConnect = false) else it
                    }
                    McpStore.write(prefs, serverConfigs)
                }
                serverStates[serverId] = McpServerState(status = McpConnectionStatus.DISCONNECTED)
            } else {
                serverStates.remove(serverId)
            }
        }
        onChange()
    }

    /**
     * Immediately disconnects all non-loopback servers when [webAccess] turns off,
     * while leaving loopback servers connected.
     */
    fun onWebAccessChanged(webAccess: Boolean) {
        var changed = false
        synchronized(lock) {
            for (server in serverConfigs) {
                val check = McpAddressPolicy.validate(server.url).getOrNull()
                val isLoopback = check?.isLoopback == true
                if (!webAccess && !isLoopback) {
                    val prev = serverStates[server.id] ?: McpServerState()
                    bumpGenerationLocked(server.id)
                    if (prev.status != McpConnectionStatus.DISCONNECTED ||
                        prev.tools.isNotEmpty() ||
                        prev.sessionId != null
                    ) {
                        serverStates[server.id] = McpServerState(status = McpConnectionStatus.DISCONNECTED)
                        changed = true
                    }
                } else if (webAccess && !isLoopback) {
                    val prev = serverStates[server.id]
                    if (prev != null &&
                        prev.status == McpConnectionStatus.DISCONNECTED &&
                        prev.errorMessage == McpAddressPolicy.WEB_ACCESS_REQUIRED
                    ) {
                        serverStates[server.id] = prev.copy(errorMessage = null)
                        changed = true
                    }
                }
            }
        }
        if (changed) onChange()
    }

    /** Returns enabled tools from currently connected, policy-allowed servers as [DynamicTool]s. */
    fun offeredTools(
        masterEnabled: Boolean,
        webAccess: Boolean,
        localModel: Boolean = false,
    ): List<DynamicTool> {
        val (configs, stateCopy) = synchronized(lock) { serverConfigs to HashMap(serverStates) }
        return offeredTools(configs, stateCopy, masterEnabled, webAccess, localModel)
    }

    /** Maps active MCP function names to display labels (`"<tool> · <server>"`). */
    fun toolTitles(): Map<String, String> = synchronized(lock) { toolTitles(serverStates) }

    /** True when [functionName] belongs to a currently connected MCP server. */
    fun isMcpTool(functionName: String): Boolean = synchronized(lock) {
        serverStates.values.any { state ->
            state.status == McpConnectionStatus.CONNECTED &&
                state.tools.any { it.functionName == functionName }
        }
    }

    /** Executes one connected, enabled MCP tool call on [Dispatchers.IO]. */
    suspend fun callTool(
        functionName: String,
        argumentsJson: String,
        webAccess: Boolean,
        contextTokens: Int,
        localModel: Boolean = false,
    ): Pair<Boolean, ToolRun> {
        val match = synchronized(lock) {
            var found: Triple<McpServerConfig, String?, McpBoundTool>? = null
            for (server in serverConfigs) {
                val state = serverStates[server.id] ?: continue
                if (state.status != McpConnectionStatus.CONNECTED) continue
                val tool = state.tools.firstOrNull { it.functionName == functionName } ?: continue
                found = Triple(server, state.sessionId, tool)
                break
            }
            found
        } ?: return false to ToolRun("MCP tool '$functionName' is not connected.", error = true)

        val (server, sessionId, boundTool) = match
        if (!server.toolMode(boundTool.remoteName).isActive(localModel)) {
            return boundTool.leavesPhone to ToolRun(
                text = "MCP tool '${boundTool.remoteName}' is disabled.",
                error = true,
            )
        }
        if (!McpAddressPolicy.isAllowedNow(server.url, webAccess)) {
            return boundTool.leavesPhone to ToolRun(
                text = McpAddressPolicy.WEB_ACCESS_REQUIRED,
                error = true,
            )
        }
        val run = withContext(Dispatchers.IO) {
            client.callTool(
                server = server,
                sessionId = sessionId,
                remoteToolName = boundTool.remoteName,
                argumentsJson = argumentsJson,
                webAccess = webAccess,
                contextTokens = contextTokens,
            )
        }
        return boundTool.leavesPhone to run
    }

    private fun normalizeHeaders(raw: Map<String, String>): Result<Map<String, String>> {
        val out = LinkedHashMap<String, String>(raw.size)
        val seenLower = HashSet<String>(raw.size)
        for ((rawKey, rawValue) in raw) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() && value.isEmpty()) continue
            if (key.isEmpty()) {
                return Result.failure(IllegalArgumentException("Header name is required."))
            }
            if (key.any { it.isWhitespace() || it == ':' || it == '\r' || it == '\n' }) {
                return Result.failure(IllegalArgumentException("Header name '$key' cannot contain spaces or colons."))
            }
            if (value.any { it == '\r' || it == '\n' }) {
                return Result.failure(IllegalArgumentException("Header value for '$key' cannot contain line breaks."))
            }
            if (!seenLower.add(key.lowercase())) {
                return Result.failure(IllegalArgumentException("Duplicate header name '$key'."))
            }
            out[key] = value
        }
        return Result.success(out)
    }

    private fun bumpGenerationLocked(serverId: String): Long {
        val next = (connectGenerations[serverId] ?: 0L) + 1L
        connectGenerations[serverId] = next
        return next
    }

    private fun bindDiscoveredToolsLocked(
        server: McpServerConfig,
        discovered: List<McpDiscoveredTool>,
        leavesPhone: Boolean,
    ): List<McpBoundTool> {
        val reserved = collectReservedFunctionsLocked(excludeServerId = server.id)
        val sortedDiscovered = discovered.sortedWith(DISCOVERED_TOOL_COMPARATOR)
        val bound = ArrayList<McpBoundTool>(sortedDiscovered.size)
        for (tool in sortedDiscovered) {
            val fn = allocateFunctionName(server.name, tool.remoteName, reserved)
            reserved.add(fn.lowercase())
            bound.add(
                McpBoundTool(
                    serverId = server.id,
                    serverName = server.name,
                    remoteName = tool.remoteName,
                    functionName = fn,
                    description = tool.description,
                    inputSchemaJson = tool.inputSchemaJson,
                    leavesPhone = leavesPhone,
                ),
            )
        }
        return bound
    }

    private fun collectReservedFunctionsLocked(excludeServerId: String): HashSet<String> {
        val reserved = HashSet<String>()
        SpokeTools.CATALOG.forEach { reserved.add(it.functionName.lowercase()) }
        reserved.add("grep")
        reserved.add(SpokeSkills.GUIDE_FUNCTION_NAME.lowercase())
        reserved.add(SpokeSkills.SETTINGS_FUNCTION_NAME.lowercase())
        extraReservedFunctions().forEach { fn ->
            val clean = fn.trim().lowercase()
            if (clean.isNotEmpty()) reserved.add(clean)
        }
        val rawSkills = prefs.getString(SpokeSkills.PREFS_KEY_SKILLS, null).orEmpty()
        if (rawSkills.isNotBlank()) {
            val arr = runCatching { JSONArray(rawSkills) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val fn = arr.optJSONObject(i)?.optString("functionName")?.trim()?.lowercase().orEmpty()
                    if (fn.isNotEmpty()) reserved.add(fn)
                }
            }
        }
        serverStates.forEach { (id, state) ->
            if (id != excludeServerId && state.status == McpConnectionStatus.CONNECTED) {
                state.tools.forEach { reserved.add(it.functionName.lowercase()) }
            }
        }
        return reserved
    }

    companion object {
        private const val MAX_FUNCTION_NAME_LENGTH = 64

        val BOUND_TOOL_COMPARATOR: Comparator<McpBoundTool> = compareBy(
            { it.remoteName.lowercase(Locale.ROOT) },
            { it.remoteName },
            { it.functionName },
        )

        private val DISCOVERED_TOOL_COMPARATOR: Comparator<McpDiscoveredTool> = compareBy(
            { it.remoteName.lowercase(Locale.ROOT) },
            { it.remoteName },
        )

        /** Maps enabled tools of connected, policy-allowed servers into [DynamicTool] definitions. */
        fun offeredTools(
            servers: List<McpServerConfig>,
            states: Map<String, McpServerState>,
            masterEnabled: Boolean,
            webAccess: Boolean,
            localModel: Boolean = false,
        ): List<DynamicTool> {
            if (!masterEnabled) return emptyList()
            val offered = ArrayList<DynamicTool>()
            for (server in servers) {
                val state = states[server.id] ?: continue
                if (state.status != McpConnectionStatus.CONNECTED) continue
                if (!McpAddressPolicy.isAllowedNow(server.url, webAccess)) continue
                for (tool in state.tools.sortedWith(BOUND_TOOL_COMPARATOR)) {
                    if (!server.toolMode(tool.remoteName).isActive(localModel)) continue
                    val desc = if (tool.description.isBlank()) {
                        "[${server.name}] ${tool.remoteName}"
                    } else {
                        "[${server.name}] ${tool.description}"
                    }
                    offered.add(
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
            return offered
        }

        /** Maps active bound MCP function names to `"<tool> · <server>"` titles. */
        fun toolTitles(states: Map<String, McpServerState>): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            states.values.forEach { state ->
                if (state.status == McpConnectionStatus.CONNECTED) {
                    state.tools.forEach { tool ->
                        map[tool.functionName] = "${tool.remoteName} · ${tool.serverName}"
                    }
                }
            }
            return map
        }

        internal fun allocateFunctionName(
            serverName: String,
            remoteName: String,
            reservedLowercase: Set<String>,
        ): String {
            val serverSlug = slugify(serverName, "server")
            val toolSlug = slugify(remoteName, "tool")
            val base = "mcp_${serverSlug}_$toolSlug"
                .take(MAX_FUNCTION_NAME_LENGTH)
                .trimEnd('_')
                .ifEmpty { "mcp_tool" }
            if (base.lowercase() !in reservedLowercase) return base
            var index = 2
            while (true) {
                val suffix = "_$index"
                val head = base.take(MAX_FUNCTION_NAME_LENGTH - suffix.length)
                    .trimEnd('_')
                    .ifEmpty { "mcp_tool" }
                val candidate = "$head$suffix"
                if (candidate.lowercase() !in reservedLowercase) return candidate
                index++
            }
        }

        private fun slugify(raw: String, fallback: String): String = raw
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { fallback }
    }
}
