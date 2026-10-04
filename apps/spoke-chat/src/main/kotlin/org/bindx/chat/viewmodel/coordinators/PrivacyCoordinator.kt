package org.bindx.chat.viewmodel.coordinators

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class PrivacyCoordinator(
    private val prefs: SharedPreferences,
    private val isCloudDegradedProvider: () -> Boolean,
) {
    var showPrivacyDegradationDialog: Boolean by mutableStateOf(false)
        private set
    var warnCloudSpeechFallback: Boolean by mutableStateOf(!prefs.getBoolean("privacy_audio_cloud_accepted", false))
        private set
    var forcePlatformStt: Boolean = false
        private set

    private var pendingAudioAction: (() -> Unit)? = null

    fun requestVoiceActionWithPrivacyCheck(
        isVoiceOverlayVisible: Boolean,
        executeVoiceAction: () -> Unit,
    ) {
        val isDegraded: Boolean = isCloudDegradedProvider()
        val privacyAccepted: Boolean = prefs.getBoolean("privacy_audio_cloud_accepted", false)

        if (isDegraded && !privacyAccepted && !isVoiceOverlayVisible) {
            showPrivacyDegradationDialog = true
            pendingAudioAction = executeVoiceAction
            return
        }
        executeVoiceAction()
    }

    fun acceptPrivacyDegradation(
        dontAskAgain: Boolean,
        onAccepted: (() -> Unit)? = null,
    ) {
        if (dontAskAgain) {
            prefs.edit().putBoolean("privacy_audio_cloud_accepted", true).apply()
            warnCloudSpeechFallback = false
        }
        showPrivacyDegradationDialog = false
        val action: (() -> Unit)? = pendingAudioAction
        pendingAudioAction = null
        action?.invoke()
        onAccepted?.invoke()
    }

    fun dismissPrivacyDegradation() {
        showPrivacyDegradationDialog = false
        val action: (() -> Unit)? = pendingAudioAction
        pendingAudioAction = null
        action?.invoke()
    }

    fun clearPending() {
        showPrivacyDegradationDialog = false
        pendingAudioAction = null
    }

    fun setWarnCloudSpeechFallbackSetting(enabled: Boolean) {
        warnCloudSpeechFallback = enabled
        prefs.edit().putBoolean("privacy_audio_cloud_accepted", !enabled).apply()
    }

    fun enablePlatformSttTestMode() {
        forcePlatformStt = true
        prefs.edit().putBoolean("privacy_audio_cloud_accepted", false).apply()
        warnCloudSpeechFallback = true
    }

    fun disablePlatformSttTestMode() {
        forcePlatformStt = false
    }
}
