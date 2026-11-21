package org.bindx.chat.tools.mcp

import android.content.SharedPreferences
import org.bindx.chat.tools.ApiScopeToggle
import org.json.JSONArray
import org.json.JSONObject

/** Persisted user configuration for one MCP HTTP JSON-RPC server (`SPOKE-17`). */
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val allowSelfSignedTls: Boolean = false,
    val enabledTools: Set<String> = emptySet(),
    val autoConnect: Boolean = false,
    val apiOnlyTools: Set<String> = emptySet(),
) {
    /** Effective three-state mode for one remote tool on this server (`SPOKE-19.2`). */
    fun toolMode(remoteName: String): ApiScopeToggle = when {
        remoteName !in enabledTools -> ApiScopeToggle.OFF
        remoteName in apiOnlyTools -> ApiScopeToggle.API
        else -> ApiScopeToggle.ON
    }

    override fun toString(): String {
        val redacted = headers.keys.associateWith { "***" }
        return "McpServerConfig(id=$id, name=$name, url=$url, headers=$redacted, allowSelfSignedTls=$allowSelfSignedTls, enabledTools=$enabledTools, autoConnect=$autoConnect, apiOnlyTools=$apiOnlyTools)"
    }
}

/** SharedPreferences persistence for configured MCP server endpoints in `spoke_chat_prefs`. */
internal object McpStore {
    const val PREFS_KEY_MCP_SERVERS = "spoke_mcp_servers_json"

    /** Reads configured MCP servers from [prefs], ignoring malformed entries. */
    fun read(prefs: SharedPreferences): List<McpServerConfig> {
        val raw = prefs.getString(PREFS_KEY_MCP_SERVERS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val list = ArrayList<McpServerConfig>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            val url = obj.optString("url").trim()
            if (id.isEmpty() || name.isEmpty() || url.isEmpty()) continue
            val headers = LinkedHashMap<String, String>()
            val headersObj = obj.optJSONObject("headers")
            if (headersObj != null) {
                val keys = headersObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next().trim()
                    if (key.isEmpty()) continue
                    headers[key] = headersObj.optString(key)
                }
            } else {
                val legacyToken = obj.optString("authToken").trim()
                if (legacyToken.isNotEmpty()) {
                    val legacyHeader = obj.optString("authHeaderName").trim().ifEmpty { "Authorization" }
                    headers[legacyHeader] = if (
                        legacyHeader.equals("Authorization", ignoreCase = true) &&
                        !legacyToken.startsWith("Bearer ", ignoreCase = true)
                    ) {
                        "Bearer $legacyToken"
                    } else {
                        legacyToken
                    }
                }
            }
            val allowSelfSignedTls = obj.optBoolean("allowSelfSignedTls", false)
            val autoConnect = obj.optBoolean("autoConnect", false)
            val enabledArr = obj.optJSONArray("enabledTools")
            val enabled = LinkedHashSet<String>()
            if (enabledArr != null) {
                for (j in 0 until enabledArr.length()) {
                    val toolName = enabledArr.optString(j).trim()
                    if (toolName.isNotEmpty()) enabled.add(toolName)
                }
            }
            val apiArr = obj.optJSONArray("apiOnlyTools")
            val apiOnly = LinkedHashSet<String>()
            if (apiArr != null) {
                for (j in 0 until apiArr.length()) {
                    val toolName = apiArr.optString(j).trim()
                    if (toolName.isNotEmpty() && toolName in enabled) apiOnly.add(toolName)
                }
            }
            list.add(
                McpServerConfig(
                    id = id,
                    name = name,
                    url = url,
                    headers = headers,
                    allowSelfSignedTls = allowSelfSignedTls,
                    enabledTools = enabled,
                    autoConnect = autoConnect,
                    apiOnlyTools = apiOnly,
                ),
            )
        }
        return list
    }

    /** Writes [servers] to [prefs]. */
    fun write(prefs: SharedPreferences, servers: List<McpServerConfig>) {
        val arr = JSONArray()
        for (server in servers) {
            val enabledArr = JSONArray()
            server.enabledTools.forEach { enabledArr.put(it) }
            val obj = JSONObject()
                .put("id", server.id)
                .put("name", server.name)
                .put("url", server.url)
                .put("enabledTools", enabledArr)
            if (server.headers.isNotEmpty()) {
                val headersObj = JSONObject()
                server.headers.forEach { (k, v) ->
                    val key = k.trim()
                    if (key.isNotEmpty()) headersObj.put(key, v)
                }
                if (headersObj.length() > 0) {
                    obj.put("headers", headersObj)
                }
            }
            if (server.allowSelfSignedTls) {
                obj.put("allowSelfSignedTls", true)
            }
            if (server.autoConnect) {
                obj.put("autoConnect", true)
            }
            val activeApiOnly = server.apiOnlyTools.filter { it in server.enabledTools }
            if (activeApiOnly.isNotEmpty()) {
                val apiArr = JSONArray()
                activeApiOnly.forEach { apiArr.put(it) }
                obj.put("apiOnlyTools", apiArr)
            }
            arr.put(obj)
        }
        prefs.edit()
            .putString(PREFS_KEY_MCP_SERVERS, arr.toString())
            .apply()
    }
}
