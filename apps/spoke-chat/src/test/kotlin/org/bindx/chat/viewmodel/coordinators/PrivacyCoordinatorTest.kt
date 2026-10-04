package org.bindx.chat.viewmodel.coordinators

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyCoordinatorTest {

    private class FakeEditor(private val storage: MutableMap<String, Any>) : SharedPreferences.Editor {
        private val temp = mutableMapOf<String, Any>()

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            temp[key] = value
            return this
        }

        override fun apply() {
            storage.putAll(temp)
        }

        override fun commit(): Boolean {
            storage.putAll(temp)
            return true
        }

        override fun putString(key: String, value: String?): SharedPreferences.Editor = this
        override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = this
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = this
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = this
        override fun remove(key: String): SharedPreferences.Editor {
            temp.remove(key)
            storage.remove(key)
            return this
        }
        override fun clear(): SharedPreferences.Editor {
            temp.clear()
            storage.clear()
            return this
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        val map = mutableMapOf<String, Any>()

        override fun getBoolean(key: String, defValue: Boolean): Boolean {
            return (map[key] as? Boolean) ?: defValue
        }

        override fun edit(): SharedPreferences.Editor = FakeEditor(map)
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = null
        override fun getInt(key: String, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun testRequestVoiceActionWhenNotDegradedExecutesImmediately() {
        val prefs = FakeSharedPreferences()
        var degraded = false
        val coordinator = PrivacyCoordinator(prefs) { degraded }

        var executed = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            executed = true
        }

        assertTrue("Action must execute immediately when not degraded", executed)
        assertFalse("Dialog should not be shown when not degraded", coordinator.showPrivacyDegradationDialog)
    }

    @Test
    fun testRequestVoiceActionWhenDegradedAndNotAcceptedShowsDialog() {
        val prefs = FakeSharedPreferences()
        val coordinator = PrivacyCoordinator(prefs) { true }

        var executed = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            executed = true
        }

        assertFalse("Action should be pending, not executed immediately", executed)
        assertTrue("Dialog must be displayed when degraded and unaccepted", coordinator.showPrivacyDegradationDialog)
    }

    @Test
    fun testDismissPrivacyDegradationExecutesActionWithoutBlocking() {
        val prefs = FakeSharedPreferences()
        val coordinator = PrivacyCoordinator(prefs) { true }

        var executed = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            executed = true
        }

        assertFalse(executed)
        assertTrue(coordinator.showPrivacyDegradationDialog)

        // Dismissing the advisory notice must NOT block user interaction
        coordinator.dismissPrivacyDegradation()

        assertFalse("Dialog must be closed on dismiss", coordinator.showPrivacyDegradationDialog)
        assertTrue("Action must proceed on dismiss without blocking interaction", executed)
    }

    @Test
    fun testAcceptPrivacyDegradationExecutesActionAndPersistsChoice() {
        val prefs = FakeSharedPreferences()
        val coordinator = PrivacyCoordinator(prefs) { true }

        var executed = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            executed = true
        }

        coordinator.acceptPrivacyDegradation(dontAskAgain = true)

        assertFalse(coordinator.showPrivacyDegradationDialog)
        assertTrue(executed)
        assertTrue(prefs.getBoolean("privacy_audio_cloud_accepted", false))
        assertFalse(coordinator.warnCloudSpeechFallback)

        // Subsequent requests should not show dialog
        var secondExecuted = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            secondExecuted = true
        }
        assertTrue(secondExecuted)
        assertFalse(coordinator.showPrivacyDegradationDialog)
    }

    @Test
    fun testClearPendingCancelsWithoutExecuting() {
        val prefs = FakeSharedPreferences()
        val coordinator = PrivacyCoordinator(prefs) { true }

        var executed = false
        coordinator.requestVoiceActionWithPrivacyCheck(isVoiceOverlayVisible = false) {
            executed = true
        }

        coordinator.clearPending()

        assertFalse("Dialog must be hidden", coordinator.showPrivacyDegradationDialog)
        assertFalse("Action should not be executed when explicitly cleared", executed)
    }

    @Test
    fun testSettingsToggleUpdatesPreference() {
        val prefs = FakeSharedPreferences()
        val coordinator = PrivacyCoordinator(prefs) { true }

        coordinator.setWarnCloudSpeechFallbackSetting(false)
        assertFalse(coordinator.warnCloudSpeechFallback)
        assertTrue(prefs.getBoolean("privacy_audio_cloud_accepted", false))

        coordinator.setWarnCloudSpeechFallbackSetting(true)
        assertTrue(coordinator.warnCloudSpeechFallback)
        assertFalse(prefs.getBoolean("privacy_audio_cloud_accepted", true))
    }
}
