package org.bindx.chat.tools

import android.content.Context
import android.content.SharedPreferences
import org.bindx.client.PlatformToolDescriptor
import org.bindx.client.PlatformToolOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformToolManagerTest {
    private class InMemoryPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) removals.add(key) }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    private fun sampleDescriptor(
        toolName: String,
        title: String,
        capability: String,
    ) = PlatformToolDescriptor(
        toolName = toolName,
        providerId = toolName.substringBefore('_'),
        providerLabel = title,
        source = "search_provider",
        capability = capability,
        title = title,
        description = "Desc for $title",
        leavesPhone = true,
        parametersSchemaJson = """{"type":"object","properties":{}}""",
        options = listOf(PlatformToolOption("maxResults", "Max results", "enum", listOf("3", "5"), "5")),
    )

    @Test
    fun modeAndOptionPersistence_filtersOfferedTools() {
        val prefs = InMemoryPrefs()
        val manager = PlatformToolManager(prefs)
        manager.toggleToolMode("brave_search", ApiScopeToggle.API)
        manager.setToolOption("brave_search", "maxResults", "3")

        assertEquals(ApiScopeToggle.API, manager.modeOf("brave_search"))
        assertEquals("3", prefs.getString("platform_tool_opt_brave_search_maxResults", null))
    }

    @Test
    fun findCapabilityOverlaps_flagsBuiltinAndPlatformDuplicates() {
        val settings = SpokeToolSettings(
            master = true,
            webAccess = true,
            webSearch = true,
            openPage = true,
        )
        val platformTools = listOf(
            sampleDescriptor("brave_search", "Brave Search", "web_search"),
            sampleDescriptor("firecrawl_extract", "Firecrawl Extract", "web_extract"),
            sampleDescriptor("exa_search", "Exa Search", "web_search"),
        )
        val modes = mapOf(
            "brave_search" to ApiScopeToggle.ON,
            "firecrawl_extract" to ApiScopeToggle.API,
            "exa_search" to ApiScopeToggle.OFF,
        )

        val overlaps = PlatformToolManager.findCapabilityOverlaps(settings, platformTools, modes)
        assertEquals(listOf("Brave Search"), overlaps[PlatformToolManager.KEY_BUILTIN_WEB_SEARCH])
        assertEquals(listOf("Web search"), overlaps[PlatformToolManager.platformKey("brave_search")])
        assertEquals(listOf("Firecrawl Extract"), overlaps[PlatformToolManager.KEY_BUILTIN_OPEN_PAGE])
        assertEquals(listOf("Open page"), overlaps[PlatformToolManager.platformKey("firecrawl_extract")])
        assertFalse(overlaps.containsKey(PlatformToolManager.platformKey("exa_search")))
    }

    @Test
    fun findCapabilityOverlaps_noWarningWhenCapabilitiesDiffer() {
        val settings = SpokeToolSettings(
            master = true,
            webAccess = true,
            webSearch = true,
            openPage = false,
        )
        val platformTools = listOf(
            sampleDescriptor("firecrawl_extract", "Firecrawl Extract", "web_extract"),
        )
        val modes = mapOf("firecrawl_extract" to ApiScopeToggle.ON)

        val overlaps = PlatformToolManager.findCapabilityOverlaps(settings, platformTools, modes)
        assertTrue(overlaps.isEmpty())
    }
}
