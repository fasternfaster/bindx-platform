package org.bindx.chat.tools

import android.content.SharedPreferences
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.PlatformToolDescriptor
import org.json.JSONObject

/**
 * Discovers, persists per-tool toggles/options, and executes platform-brokered tools
 * exposed by BindX Manager over IBindXService (e.g. BYOK search/extract providers).
 */
internal class PlatformToolManager(
    private val prefs: SharedPreferences,
    private val onChange: () -> Unit = {},
) {
    private val lock = Any()

    @Volatile
    private var discovered: List<PlatformToolDescriptor> = emptyList()

    fun tools(): List<PlatformToolDescriptor> = discovered

    fun modes(): Map<String, ApiScopeToggle> = synchronized(lock) {
        discovered.associate { it.toolName to modeOf(it.toolName) }
    }

    fun options(): Map<String, Map<String, String>> = synchronized(lock) {
        discovered.associate { desc ->
            desc.toolName to desc.options.associate { opt ->
                val saved = prefs.getString(optionPrefKey(desc.toolName, opt.key), null)
                opt.key to (saved?.takeIf { it.isNotBlank() } ?: opt.defaultValue)
            }
        }
    }

    fun modeOf(toolName: String): ApiScopeToggle {
        val raw = prefs.getString(modePrefKey(toolName), null)?.trim()?.lowercase()
        return ApiScopeToggle.entries.firstOrNull { it.wireValue == raw } ?: ApiScopeToggle.OFF
    }

    fun toggleToolMode(toolName: String, mode: ApiScopeToggle) {
        synchronized(lock) {
            prefs.edit().putString(modePrefKey(toolName), mode.wireValue).apply()
        }
        onChange()
    }

    fun setToolOption(toolName: String, key: String, value: String) {
        synchronized(lock) {
            prefs.edit().putString(optionPrefKey(toolName, key), value).apply()
        }
        onChange()
    }

    suspend fun refresh(client: BindXClient?) {
        if (client == null) {
            discovered = emptyList()
            onChange()
            return
        }
        val list = withContext(Dispatchers.IO) {
            runCatching { client.getAvailablePlatformTools() }.getOrDefault(emptyList())
        }
        discovered = list
        onChange()
    }

    fun isPlatformTool(functionName: String): Boolean =
        discovered.any { it.toolName == functionName }

    fun toolTitles(): Map<String, String> =
        discovered.associate { it.toolName to it.title }

    fun offeredTools(
        masterEnabled: Boolean,
        webAccess: Boolean,
        localModel: Boolean,
    ): List<DynamicTool> {
        if (!masterEnabled) return emptyList()
        return discovered.mapNotNull { desc ->
            val mode = modeOf(desc.toolName)
            if (!mode.isActive(localModel)) return@mapNotNull null
            if (desc.leavesPhone && !webAccess) return@mapNotNull null
            DynamicTool(
                functionName = desc.toolName,
                title = desc.title,
                modelDescription = desc.description,
                parametersJson = desc.parametersSchemaJson,
                leavesPhone = desc.leavesPhone,
            )
        }
    }

    suspend fun callTool(
        client: BindXClient?,
        functionName: String,
        argumentsJson: String,
        webAccess: Boolean,
    ): Pair<Boolean, ToolRun> {
        val desc = discovered.firstOrNull { it.toolName == functionName }
            ?: return false to ToolRun("Unknown platform tool: $functionName", error = true)
        if (desc.leavesPhone && !webAccess) {
            return true to ToolRun("Web access is turned off in Spoke Chat.", error = true)
        }
        if (client == null) {
            return desc.leavesPhone to ToolRun("BindX service is not connected.", error = true)
        }
        val optionsJson = JSONObject().apply {
            desc.options.forEach { opt ->
                val value = prefs.getString(optionPrefKey(desc.toolName, opt.key), null)
                    ?.takeIf { it.isNotBlank() }
                    ?: opt.defaultValue
                if (value.isNotBlank()) {
                    put(opt.key, value)
                }
            }
        }.toString()

        val result = client.executePlatformTool(
            requestId = UUID.randomUUID().toString(),
            toolName = desc.toolName,
            argumentsJson = argumentsJson,
            optionsJson = optionsJson,
        )
        return if (result.ok) {
            desc.leavesPhone to ToolRun(result.content.ifBlank { "No output." }, error = false)
        } else {
            desc.leavesPhone to ToolRun(result.error ?: "Platform tool failed.", error = true)
        }
    }

    companion object {
        const val KEY_BUILTIN_WEB_SEARCH = "builtin:web_search"
        const val KEY_BUILTIN_OPEN_PAGE = "builtin:open_page"

        fun platformKey(toolName: String): String = "platform:$toolName"

        private fun modePrefKey(toolName: String): String = "platform_tool_mode_$toolName"
        private fun optionPrefKey(toolName: String, key: String): String = "platform_tool_opt_${toolName}_$key"

        /**
         * Returns a map from tool key ([KEY_BUILTIN_WEB_SEARCH], [KEY_BUILTIN_OPEN_PAGE], or
         * `platform:<toolName>`) to the display titles of OTHER currently-enabled tools sharing
         * the same `capability` (e.g., `web_search` or `web_extract`).
         */
        fun findCapabilityOverlaps(
            toolSettings: SpokeToolSettings,
            platformTools: List<PlatformToolDescriptor>,
            platformModes: Map<String, ApiScopeToggle>,
        ): Map<String, List<String>> {
            data class ActiveEntry(val key: String, val title: String, val capability: String)

            val entries = mutableListOf<ActiveEntry>()
            val webGateOn = SpokeTools.webAccessMode(toolSettings) != ApiScopeToggle.OFF
            if (webGateOn && SpokeTools.savedMode(toolSettings, SpokeToolId.WEB_SEARCH) != ApiScopeToggle.OFF) {
                entries += ActiveEntry(KEY_BUILTIN_WEB_SEARCH, SpokeTools.WEB_SEARCH.title, "web_search")
            }
            if (webGateOn && SpokeTools.savedMode(toolSettings, SpokeToolId.OPEN_PAGE) != ApiScopeToggle.OFF) {
                entries += ActiveEntry(KEY_BUILTIN_OPEN_PAGE, SpokeTools.OPEN_PAGE.title, "web_extract")
            }
            platformTools.forEach { tool ->
                val cap = tool.capability.trim()
                if (cap.isEmpty()) return@forEach
                val mode = platformModes[tool.toolName] ?: ApiScopeToggle.OFF
                if (mode != ApiScopeToggle.OFF) {
                    entries += ActiveEntry(platformKey(tool.toolName), tool.title, cap)
                }
            }

            val overlaps = LinkedHashMap<String, List<String>>()
            entries.groupBy { it.capability }.values.forEach { group ->
                if (group.size < 2) return@forEach
                group.forEach { entry ->
                    val others = group.filter { it.key != entry.key }.map { it.title }
                    if (others.isNotEmpty()) {
                        overlaps[entry.key] = others
                    }
                }
            }
            return overlaps
        }
    }
}
