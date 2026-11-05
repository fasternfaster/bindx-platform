package org.bindx.manager.ui

import android.content.SharedPreferences
import org.bindx.manager.ui.components.FeatureTutorials
import org.bindx.manager.ui.components.TutorialMarkdown
import org.bindx.manager.ui.components.TutorialPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureTutorialPrefsTest {
    /** Minimal in-memory SharedPreferences (booleans only, which is all the tutorials use). */
    private class MemPrefs : SharedPreferences {
        val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?) = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String?) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }

    @Test
    fun dontShowAgainPersistsAndUncheckingReenablesAutoShow() {
        FeatureTutorials.ALL.forEach { t ->
            val prefs = MemPrefs()
            assertTrue(t.id, TutorialPrefs.autoShow(prefs, t))
            assertFalse("checkbox starts unchecked", TutorialPrefs.isHidden(prefs, t))

            TutorialPrefs.onClose(prefs, t, dontShowAgain = true)
            assertFalse(t.id, TutorialPrefs.autoShow(prefs, t))
            assertTrue("reopened card shows it checked", TutorialPrefs.isHidden(prefs, t))

            TutorialPrefs.onClose(prefs, t, dontShowAgain = false)
            assertTrue("unchecking re-enables auto-show", TutorialPrefs.autoShow(prefs, t))
        }
    }

    @Test
    fun closingWithoutTheCheckboxKeepsAutoShow() {
        val prefs = MemPrefs()
        TutorialPrefs.onClose(prefs, FeatureTutorials.CATALOG, dontShowAgain = false)
        assertTrue(TutorialPrefs.autoShow(prefs, FeatureTutorials.CATALOG))
    }

    @Test
    fun tutorialsUseSeparateKeysAndBenchmarkKeepsItsEarlierKey() {
        assertEquals(FeatureTutorials.ALL.size, FeatureTutorials.ALL.map { it.prefsName to it.hiddenKey }.toSet().size)
        val b = FeatureTutorials.BENCHMARK
        assertEquals("bindx_benchmarks_store", b.prefsName)
        assertEquals("hide_benchmark_guidance", b.hiddenKey)
        // An earlier "Don't show again" on the old notice still hides the tutorial.
        val prefs = MemPrefs().apply { map["hide_benchmark_guidance"] = true }
        assertFalse(TutorialPrefs.autoShow(prefs, b))
        // Hiding one tutorial leaves the others alone.
        val shared = MemPrefs()
        TutorialPrefs.onClose(shared, FeatureTutorials.CATALOG, true)
        assertTrue(TutorialPrefs.autoShow(shared, FeatureTutorials.PLAYGROUND))
    }

    @Test
    fun everyTutorialHasAReadableMarkdownFile() {
        FeatureTutorials.ALL.forEach { t ->
            val file = java.io.File("src/main/assets/" + t.asset)
            assertTrue("${t.asset} exists", file.isFile)
            val blocks = org.bindx.runtime.common.ui.markdown.MarkdownParser.parseMarkdownBlocks(TutorialMarkdown.check(t, file.readText()))
            assertTrue(t.id, blocks.any { it is org.bindx.runtime.common.ui.markdown.MarkdownBlock.BulletItem })
            assertTrue(t.id, blocks.any { it is org.bindx.runtime.common.ui.markdown.MarkdownBlock.Paragraph })
        }
    }

    @Test
    fun emptyTutorialFileFailsNamingTheAsset() {
        val msg = runCatching { TutorialMarkdown.check(FeatureTutorials.CATALOG, "  \n") }.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg, msg.contains("tutorials/catalog.md") && msg.contains("empty"))
    }
}
