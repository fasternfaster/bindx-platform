package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LmkdContextPrefsTest {
    @Test
    fun recordKeepsTheRejectedContextAndTheContextThatLoaded() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val stored = mutableMapOf<String, Any>()
        every { prefs.edit() } returns editor
        every { editor.putInt(any(), any()) } answers {
            stored[invocation.args[0] as String] = invocation.args[1] as Int
            editor
        }
        every { editor.putBoolean(any(), any()) } answers {
            stored[invocation.args[0] as String] = invocation.args[1] as Boolean
            editor
        }
        every { prefs.getBoolean(ModelTuningPrefs.lmkdFlagKey("gemma"), false) } answers {
            stored[ModelTuningPrefs.lmkdFlagKey("gemma")] == true
        }
        every { prefs.contains(ModelTuningPrefs.lmkdRejectedKey("gemma")) } answers {
            stored.containsKey(ModelTuningPrefs.lmkdRejectedKey("gemma"))
        }
        every { prefs.getInt(any(), any()) } answers {
            stored[invocation.args[0] as String] as? Int ?: invocation.args[1] as Int
        }

        ModelTuningPrefs.recordLmkdBackoff(prefs, "gemma", loaded = 10240, rejected = 16384)

        val flag = ModelTuningPrefs.lmkdContext(prefs, "gemma")
        assertEquals(16384, flag?.rejected)
        assertEquals(10240, flag?.loaded)
    }

    @Test
    fun savingADifferentContextClearsTheFlag() {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        ModelTuningPrefs.applyContextSave(editor, "gemma", contextSize = 8192, previousLoaded = 10240, flagSet = true)
        verify { editor.putInt(ModelTuningPrefs.ctxKey("gemma"), 8192) }
        verify { editor.putBoolean(ModelTuningPrefs.lmkdFlagKey("gemma"), false) }
        verify { editor.remove(ModelTuningPrefs.lmkdRejectedKey("gemma")) }
    }

    @Test
    fun savingTheLoadedContextKeepsTheFlag() {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        ModelTuningPrefs.applyContextSave(editor, "gemma", contextSize = 10240, previousLoaded = 10240, flagSet = true)
        verify { editor.putInt(ModelTuningPrefs.ctxKey("gemma"), 10240) }
        verify(exactly = 0) { editor.putBoolean(any(), any()) }
        verify(exactly = 0) { editor.remove(any()) }
    }

    @Test
    fun noFlagWhenTheBackoffWasNotRecorded() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getBoolean(any(), false) } returns false
        assertNull(ModelTuningPrefs.lmkdContext(prefs, "gemma"))
    }
}
