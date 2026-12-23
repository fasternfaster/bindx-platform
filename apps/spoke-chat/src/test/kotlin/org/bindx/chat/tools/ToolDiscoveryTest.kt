package org.bindx.chat.tools

import android.content.SharedPreferences
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDiscoveryTest {
    @Test
    fun partitionStaysEagerBelowActivationThreshold() {
        val small = listOf(
            SpokeTools.CLOCK,
            SpokeTools.CALCULATOR,
            SpokeTools.SEARCH_CHAT,
            SpokeTools.REMEMBER,
            SpokeTools.FORGET,
        )
        val part = ToolDiscovery.partition(small, discoveryEnabled = true)
        assertFalse(part.deferredActive)
        assertEquals(small, part.eagerTools)
        assertTrue(part.deferredTools.isEmpty())
        assertEquals("", part.catalogPrompt)
    }

    @Test
    fun partitionDefersTier2ToolsWhenAboveThreshold() {
        val large = listOf(
            SpokeTools.CLOCK,
            SpokeTools.CALCULATOR,
            SpokeTools.SEARCH_CHAT,
            SpokeTools.REMEMBER,
            SpokeTools.FORGET,
            SpokeTools.SEARCH_CONTACTS,
            SpokeTools.SEARCH_CALENDAR,
            SpokeTools.READ_CLIPBOARD,
            SpokeTools.WRITE_CLIPBOARD,
        )
        val part = ToolDiscovery.partition(large, discoveryEnabled = true)
        assertTrue(part.deferredActive)
        assertTrue(part.eagerTools.any { it.functionName == SpokeTools.CLOCK.functionName })
        assertTrue(part.eagerTools.any { it.functionName == ToolDiscovery.LOAD_TOOLS_FUNCTION_NAME })
        assertFalse(part.eagerTools.any { it.functionName == SpokeTools.SEARCH_CALENDAR.functionName })
        assertTrue(part.deferredTools.any { it.functionName == SpokeTools.SEARCH_CALENDAR.functionName })
        assertTrue(part.catalogPrompt.contains("search_calendar"))
        assertTrue(part.catalogPrompt.contains("load_tools"))
        assertTrue(part.catalogPrompt.contains("Do NOT call these directly"))
    }

    @Test
    fun deferredCanvasCatalogHidesFunctionNameAndLoadsByQueryOrAlias() {
        val catalog = ToolDiscovery.buildCatalogPrompt(listOf(SpokeTools.CANVAS_WRITE))
        assertFalse(catalog.contains("canvas_write"))
        assertTrue(catalog.contains("""load_tools(query="canvas")"""))

        val byQueryUnlocked = LinkedHashSet<String>()
        val byQuery = ToolDiscovery.executeLoadTools(
            argumentsJson = """{"query":"canvas"}""",
            deferredTools = listOf(SpokeTools.CANVAS_WRITE),
            unlockedOut = byQueryUnlocked,
        )
        assertFalse(byQuery.error)
        assertTrue("canvas_write" in byQueryUnlocked)

        val byAliasUnlocked = LinkedHashSet<String>()
        val byAlias = ToolDiscovery.executeLoadTools(
            argumentsJson = """{"names":["canvas"]}""",
            deferredTools = listOf(SpokeTools.CANVAS_WRITE),
            unlockedOut = byAliasUnlocked,
        )
        assertFalse(byAlias.error)
        assertTrue("canvas_write" in byAliasUnlocked)
    }

    @Test
    fun tier0FollowerToolsAreGatedByChatAndTurnState() {
        val settings = SpokeToolSettings(
            master = true,
            webAccess = true,
            openPage = true,
            viewPage = true,
            canvas = true,
            categoryWeb = true,
        )
        val pictures = PictureAvailability(centerSeesImages = true)

        val gatedOff = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = pictures,
            localModel = false,
            pagesOpenedInChat = false,
            canvasActiveInChat = false,
            viewedPageActive = false,
        ).map { it.functionName }.toSet()

        assertTrue(SpokeTools.OPEN_PAGE.functionName in gatedOff)
        assertTrue(SpokeTools.VIEW_PAGE.functionName in gatedOff)
        assertTrue(SpokeTools.CANVAS_WRITE.functionName in gatedOff)
        assertFalse(SpokeTools.SEARCH_PAGE.functionName in gatedOff)
        assertFalse(SpokeTools.READ_PAGE.functionName in gatedOff)
        assertFalse(SpokeTools.CANVAS_EDIT.functionName in gatedOff)
        assertFalse(SpokeTools.CANVAS_READ.functionName in gatedOff)
        assertFalse(SpokeTools.SCROLL_PAGE.functionName in gatedOff)
        assertFalse(SpokeTools.CLICK_PAGE.functionName in gatedOff)
        assertFalse(SpokeTools.TYPE_PAGE.functionName in gatedOff)

        val gatedOn = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = pictures,
            localModel = false,
            pagesOpenedInChat = true,
            canvasActiveInChat = true,
            viewedPageActive = true,
        ).map { it.functionName }.toSet()

        assertTrue(SpokeTools.SEARCH_PAGE.functionName in gatedOn)
        assertTrue(SpokeTools.READ_PAGE.functionName in gatedOn)
        assertTrue(SpokeTools.CANVAS_EDIT.functionName in gatedOn)
        assertTrue(SpokeTools.CANVAS_READ.functionName in gatedOn)
        assertTrue(SpokeTools.SCROLL_PAGE.functionName in gatedOn)
        assertTrue(SpokeTools.CLICK_PAGE.functionName in gatedOn)
        assertTrue(SpokeTools.TYPE_PAGE.functionName in gatedOn)
    }

    @Test
    fun loadToolsReturnsOnlyEnabledDeferredToolsAndNeverLeaksDisabled() {
        val deferred = listOf(SpokeTools.SEARCH_CALENDAR, SpokeTools.REMEMBER)
        val unlocked = LinkedHashSet<String>()

        val byName = ToolDiscovery.executeLoadTools(
            argumentsJson = """{"names":["search_calendar","run_python"]}""",
            deferredTools = deferred,
            unlockedOut = unlocked,
        )
        assertFalse(byName.error)
        val json = JSONObject(byName.text)
        val loaded = json.getJSONArray("loaded_tools")
        assertEquals(1, loaded.length())
        assertEquals("search_calendar", loaded.getJSONObject(0).getJSONObject("function").getString("name"))
        assertEquals("run_python", json.getJSONArray("unavailable").getString(0))
        assertTrue("search_calendar" in unlocked)
        assertFalse("run_python" in unlocked)

        val byQuery = ToolDiscovery.executeLoadTools(
            argumentsJson = """{"query":"fact"}""",
            deferredTools = deferred,
            unlockedOut = unlocked,
        )
        assertFalse(byQuery.error)
        assertTrue("remember" in unlocked)
    }

    @Test
    fun gateAllowsUnlockedAndSelfHealsDirectCallsWhileDenyingDisabled() {
        val settings = SpokeToolSettings(
            master = true,
            searchCalendar = true,
            remember = true,
            runPython = false,
        )
        val deferred = listOf(SpokeTools.SEARCH_CALENDAR, SpokeTools.REMEMBER)
        val unlocked = LinkedHashSet<String>()

        // Valid direct call to an enabled Tier 2 tool self-heals and unlocks it.
        val validDirect = ToolCallGate.check(
            callName = SpokeTools.REMEMBER.functionName,
            offeredTools = listOf(ToolDiscovery.LOAD_TOOLS_TOOL),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
            deferredTools = deferred,
            unlockedDeferredNames = unlocked,
            argumentsJson = """{"name":"city","text":"Seattle"}""",
        )
        assertNull(validDirect)
        assertTrue(SpokeTools.REMEMBER.functionName in unlocked)

        // Missing required args returns full schema in error and unlocks for next round.
        val missingArgs = ToolCallGate.check(
            callName = SpokeTools.REMEMBER.functionName,
            offeredTools = listOf(ToolDiscovery.LOAD_TOOLS_TOOL),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
            deferredTools = deferred,
            unlockedDeferredNames = LinkedHashSet(),
            argumentsJson = """{"name":"city"}""",
        )
        assertNotNull(missingArgs)
        assertTrue(missingArgs!!.error)
        assertTrue(missingArgs.text.contains("text"))
        assertTrue(missingArgs.text.contains("parameters"))

        // Disabled tool remains strictly denied.
        val disabled = ToolCallGate.check(
            callName = SpokeTools.RUN_PYTHON.functionName,
            offeredTools = listOf(ToolDiscovery.LOAD_TOOLS_TOOL),
            settings = settings,
            mcpServers = emptyList(),
            mcpStates = emptyMap(),
            localModel = true,
            deferredTools = deferred,
            unlockedDeferredNames = unlocked,
            argumentsJson = """{"code":"print(1)"}""",
        )
        assertNotNull(disabled)
        assertTrue(disabled!!.error)
        assertTrue(disabled.text.contains("denied"))
    }

    @Test
    fun estimatorReflectsDeferredTokenReductionOnLocalModel() {
        val settings = SpokeToolSettings(
            master = true,
            clock = true,
            calculator = true,
            searchChat = true,
            remember = true,
            forget = true,
            searchContacts = true,
            searchCalendar = true,
            webAccess = true,
            webSearch = true,
            openPage = true,
            webRequest = true,
            codeAccess = true,
            runPython = true,
            deferredDiscovery = LocalScopeToggle.LOCAL,
        )
        val eagerApiCost = ToolTokenEstimator.totalEnabledToolsCost(
            settings = settings,
            mcpServers = emptyList<McpServerConfig>(),
            mcpStates = emptyMap<String, McpServerState>(),
            localModel = false,
        )
        val deferredLocalCost = ToolTokenEstimator.totalEnabledToolsCost(
            settings = settings,
            mcpServers = emptyList<McpServerConfig>(),
            mcpStates = emptyMap<String, McpServerState>(),
            localModel = true,
        )
        assertTrue(
            "Expected deferred local cost (${deferredLocalCost.tokens}) < eager API cost (${eagerApiCost.tokens})",
            deferredLocalCost.tokens < eagerApiCost.tokens,
        )
    }

    @Test
    fun deferredDiscoveryModeDefaultsToLocalAndPersists() {
        val prefs = InMemorySharedPreferences()
        val initial = SpokeTools.read(prefs)
        assertEquals(LocalScopeToggle.LOCAL, initial.deferredDiscovery)

        SpokeTools.write(prefs, initial.copy(deferredDiscovery = LocalScopeToggle.ON))
        assertEquals(LocalScopeToggle.ON, SpokeTools.read(prefs).deferredDiscovery)

        SpokeTools.write(prefs, initial.copy(deferredDiscovery = LocalScopeToggle.OFF))
        assertEquals(LocalScopeToggle.OFF, SpokeTools.read(prefs).deferredDiscovery)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clear = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
    }
}
