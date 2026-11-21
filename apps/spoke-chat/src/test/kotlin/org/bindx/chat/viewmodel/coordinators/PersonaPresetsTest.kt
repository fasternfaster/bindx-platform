package org.bindx.chat.viewmodel.coordinators

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPresetsTest {
    private class FakeEditor(private val map: MutableMap<String, Any>) : SharedPreferences.Editor {
        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            if (value == null) map.remove(key) else map[key] = value
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = this
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = this
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = this
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = this
        override fun remove(key: String): SharedPreferences.Editor {
            map.remove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            map.clear()
            return this
        }

        override fun commit(): Boolean = true
        override fun apply() {}
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val map = mutableMapOf<String, Any>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): Set<String>? = null
        override fun getInt(key: String, defValue: Int): Int = defValue
        override fun getLong(key: String, defValue: Long): Long = defValue
        override fun getFloat(key: String, defValue: Float): Float = defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(map)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun seedsDefaultPersonasWhenEmpty() {
        val prefs = FakeSharedPreferences()
        val loaded = PersonaPresets.load(prefs)
        assertEquals(PersonaPresets.DEFAULTS, loaded)
        assertTrue(loaded.any { it.name == "Default" })
        assertTrue(loaded.any { it.name == "Coder" })
    }

    @Test
    fun addUpdateAndDeletePersistInPrefs() {
        val prefs = FakeSharedPreferences()
        val added = PersonaPresets.add(prefs, "Reviewer", "Review code carefully.")
        val created = added.last()
        assertEquals("Reviewer", created.name)
        assertEquals("Review code carefully.", created.prompt)
        assertEquals(added, PersonaPresets.load(prefs))

        val updated = PersonaPresets.update(prefs, created.id, "Strict Reviewer", "Check edge cases.")
        val edited = updated.first { it.id == created.id }
        assertEquals("Strict Reviewer", edited.name)
        assertEquals("Check edge cases.", edited.prompt)

        val remaining = PersonaPresets.delete(prefs, created.id)
        assertFalse(remaining.any { it.id == created.id })
        assertEquals(PersonaPresets.DEFAULTS.size, PersonaPresets.load(prefs).size)
    }
}
