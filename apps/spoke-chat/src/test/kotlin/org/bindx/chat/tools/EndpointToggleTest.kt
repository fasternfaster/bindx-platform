package org.bindx.chat.tools

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointToggleTest {
    private class FakeEditor(
        private val storage: MutableMap<String, Any?>,
    ) : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
            pending[key] = values?.toMutableSet()
            return this
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            pending[key] = null
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            clearAll = true
            pending.clear()
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) storage.clear()
            pending.forEach { (key, value) ->
                if (value == null) storage.remove(key) else storage[key] = value
            }
            pending.clear()
            clearAll = false
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)

        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (map[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (map[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (map[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (map[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(map)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    @Test
    fun localScopeToggleActivationAndJsonMapping() {
        assertFalse(LocalScopeToggle.OFF.isActive(isLocalModel = true))
        assertFalse(LocalScopeToggle.OFF.isActive(isLocalModel = false))
        assertTrue(LocalScopeToggle.ON.isActive(isLocalModel = true))
        assertTrue(LocalScopeToggle.ON.isActive(isLocalModel = false))
        assertTrue(LocalScopeToggle.LOCAL.isActive(isLocalModel = true))
        assertFalse(LocalScopeToggle.LOCAL.isActive(isLocalModel = false))

        assertEquals(false, LocalScopeToggle.OFF.toSettingsJsonValue())
        assertEquals(true, LocalScopeToggle.ON.toSettingsJsonValue())
        assertEquals("local", LocalScopeToggle.LOCAL.toSettingsJsonValue())
    }

    @Test
    fun apiScopeToggleActivationAndJsonMapping() {
        assertFalse(ApiScopeToggle.OFF.isActive(isLocalModel = true))
        assertFalse(ApiScopeToggle.OFF.isActive(isLocalModel = false))
        assertTrue(ApiScopeToggle.ON.isActive(isLocalModel = true))
        assertTrue(ApiScopeToggle.ON.isActive(isLocalModel = false))
        assertFalse(ApiScopeToggle.API.isActive(isLocalModel = true))
        assertTrue(ApiScopeToggle.API.isActive(isLocalModel = false))

        assertEquals(false, ApiScopeToggle.OFF.toSettingsJsonValue())
        assertEquals(true, ApiScopeToggle.ON.toSettingsJsonValue())
        assertEquals("api", ApiScopeToggle.API.toSettingsJsonValue())
    }

    @Test
    fun parseAcceptsBooleansAndCaseInsensitiveStrings() {
        assertEquals(LocalScopeToggle.OFF, LocalScopeToggle.parse(false))
        assertEquals(LocalScopeToggle.ON, LocalScopeToggle.parse(true))
        assertEquals(LocalScopeToggle.OFF, LocalScopeToggle.parse(" OFF "))
        assertEquals(LocalScopeToggle.ON, LocalScopeToggle.parse("On"))
        assertEquals(LocalScopeToggle.LOCAL, LocalScopeToggle.parse("LOCAL"))
        assertEquals(LocalScopeToggle.ON, LocalScopeToggle.parse("true"))
        assertEquals(LocalScopeToggle.OFF, LocalScopeToggle.parse("false"))
        assertNull(LocalScopeToggle.parse("api"))
        assertNull(LocalScopeToggle.parse(42))

        assertEquals(ApiScopeToggle.OFF, ApiScopeToggle.parse(false))
        assertEquals(ApiScopeToggle.ON, ApiScopeToggle.parse(true))
        assertEquals(ApiScopeToggle.OFF, ApiScopeToggle.parse("off"))
        assertEquals(ApiScopeToggle.ON, ApiScopeToggle.parse("ON"))
        assertEquals(ApiScopeToggle.API, ApiScopeToggle.parse("Api"))
        assertEquals(ApiScopeToggle.ON, ApiScopeToggle.parse("true"))
        assertEquals(ApiScopeToggle.OFF, ApiScopeToggle.parse("false"))
        assertNull(ApiScopeToggle.parse("local"))
        assertNull(ApiScopeToggle.parse(42))
    }

    @Test
    fun prefsFallbackReadsLegacyBooleansAndRoundTripsThreeState() {
        val prefs = FakeSharedPreferences()
        assertEquals(LocalScopeToggle.OFF, EndpointTogglePrefs.readLocalScope(prefs, "k1", defaultOn = false))
        assertEquals(LocalScopeToggle.ON, EndpointTogglePrefs.readLocalScope(prefs, "k1", defaultOn = true))
        assertEquals(ApiScopeToggle.OFF, EndpointTogglePrefs.readApiScope(prefs, "k2", defaultOn = false))
        assertEquals(ApiScopeToggle.ON, EndpointTogglePrefs.readApiScope(prefs, "k2", defaultOn = true))

        prefs.edit().putBoolean("k1", true).putBoolean("k2", true).apply()
        assertEquals(LocalScopeToggle.ON, EndpointTogglePrefs.readLocalScope(prefs, "k1", defaultOn = false))
        assertEquals(ApiScopeToggle.ON, EndpointTogglePrefs.readApiScope(prefs, "k2", defaultOn = false))

        EndpointTogglePrefs.writeLocalScope(prefs.edit(), "k1", LocalScopeToggle.LOCAL).apply()
        EndpointTogglePrefs.writeApiScope(prefs.edit(), "k2", ApiScopeToggle.API).apply()

        assertEquals(LocalScopeToggle.LOCAL, EndpointTogglePrefs.readLocalScope(prefs, "k1"))
        assertEquals(ApiScopeToggle.API, EndpointTogglePrefs.readApiScope(prefs, "k2"))
        assertTrue(prefs.getBoolean("k1", false))
        assertTrue(prefs.getBoolean("k2", false))

        EndpointTogglePrefs.writeLocalScope(prefs.edit(), "k1", LocalScopeToggle.OFF).apply()
        EndpointTogglePrefs.writeApiScope(prefs.edit(), "k2", ApiScopeToggle.OFF).apply()
        assertEquals(LocalScopeToggle.OFF, EndpointTogglePrefs.readLocalScope(prefs, "k1"))
        assertEquals(ApiScopeToggle.OFF, EndpointTogglePrefs.readApiScope(prefs, "k2"))
        assertFalse(prefs.getBoolean("k1", true))
        assertFalse(prefs.getBoolean("k2", true))
    }

    @Test
    fun spokeToolsReadMigratesLegacyWorkspaceAndCodeAccessGates() {
        val fresh = FakeSharedPreferences()
        val freshRead = SpokeTools.read(fresh)
        assertFalse(freshRead.workspaceAccess)
        assertFalse(freshRead.codeAccess)

        val legacy = FakeSharedPreferences()
        legacy.edit()
            .putBoolean(SpokeTools.KEY_READ_FILE, true)
            .putBoolean(SpokeTools.KEY_RUN_PYTHON, true)
            .apply()
        val migrated = SpokeTools.read(legacy)
        assertTrue(migrated.workspaceAccess)
        assertTrue(migrated.codeAccess)
        assertTrue(migrated.readFile)
        assertTrue(migrated.runPython)

        val explicitOff = SpokeTools.withCodeAccessMode(
            SpokeTools.withWorkspaceAccessMode(migrated, ApiScopeToggle.OFF),
            ApiScopeToggle.OFF,
        )
        SpokeTools.write(legacy, explicitOff)
        val reloaded = SpokeTools.read(legacy)
        assertFalse(reloaded.workspaceAccess)
        assertFalse(reloaded.codeAccess)
        assertTrue(reloaded.readFile)
        assertTrue(reloaded.runPython)
    }
}
