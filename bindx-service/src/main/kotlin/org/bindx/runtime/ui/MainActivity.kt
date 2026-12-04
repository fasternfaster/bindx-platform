package org.bindx.runtime.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ui.AppUpdateCheckPrompt
import org.bindx.runtime.ui.dashboard.HubDashboard

class MainActivity : ComponentActivity() {
    companion object {
        private const val PREFS_NAME = "bindx_prefs"
        private const val KEY_NOTIF_RATIONALE_SHOWN = "notif_rationale_shown"
        private const val KEY_NOTIF_PERMISSION_REQUESTED = "notif_permission_requested"
    }

    private var requestedModalityState = mutableStateOf<String?>(null)
    private var tuneModelIdState = mutableStateOf<String?>(null)
    private var tuneFocusState = mutableStateOf<String?>(null)
    private var isManagerInstalledState = mutableStateOf(false)
    private var notificationsEnabledState = mutableStateOf(true)
    private var showNotificationRationaleState = mutableStateOf(false)
    private var triggerUpdateFromNotifState = mutableStateOf(false)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsEnabledState.value = granted || hasNotificationPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationsEnabledState.value = hasNotificationPermission()
        if (savedInstanceState == null && !notificationsEnabledState.value) {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_NOTIF_RATIONALE_SHOWN, false)) {
                showNotificationRationaleState.value = true
            }
        }
        isManagerInstalledState.value = isAppInstalled("org.bindx.manager")
        requestedModalityState.value = intent?.getStringExtra("EXTRA_MODALITY")
        triggerUpdateFromNotifState.value =
            intent?.getBooleanExtra(org.bindx.runtime.service.HubUpdateNotifier.EXTRA_TRIGGER_UPDATE, false) == true
        readTuneRequest(intent)

        val app = application as BindXApplication
        org.bindx.runtime.service.InstallReferrerSeeder.fetchAndSeedOnce(this, app)
        org.bindx.runtime.service.InstallReferrerSeeder.seedFromDebugReferrer(
            app,
            intent?.getStringExtra(org.bindx.runtime.service.InstallReferrerSeeder.EXTRA_DEBUG_REFERRER),
        )

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
                    AppUpdateCheckPrompt(ignoreSnooze = triggerUpdateFromNotifState.value)
                    HubDashboard(
                        app = app,
                        isManagerInstalled = isManagerInstalledState.value,
                        requestedModality = requestedModalityState.value,
                        onClearRequestedModality = { requestedModalityState.value = null },
                        requestedTuneModelId = tuneModelIdState.value,
                        requestedTuneFocus = tuneFocusState.value,
                        onClearRequestedTune = {
                            tuneModelIdState.value = null
                            tuneFocusState.value = null
                        },
                        onDownloadModel = { modelId, modality ->
                            val intent = Intent(org.bindx.client.BindXClient.ACTION_DOWNLOAD_MODEL).apply {
                                setPackage(org.bindx.client.BindXClient.BINDX_MANAGER_PACKAGE)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                if (!modelId.isNullOrBlank()) putExtra(org.bindx.client.BindXClient.EXTRA_MODEL_ID, modelId)
                                if (!modality.isNullOrBlank()) putExtra(org.bindx.client.BindXClient.EXTRA_MODALITY, modality)
                                putExtra(org.bindx.client.BindXClient.EXTRA_CALLING_APP_NAME, "BindX Service")
                            }
                            try {
                                startActivity(intent)
                            } catch (_: Exception) {
                                openApp(org.bindx.client.BindXClient.BINDX_MANAGER_PACKAGE)
                            }
                        },
                        onInstallManager = {
                            org.bindx.client.BindXClient.openManagerInstallPage(this@MainActivity)
                        },
                        notificationsEnabled = notificationsEnabledState.value,
                        onEnableNotifications = { requestOrOpenNotificationSettings() },
                    )

                    if (showNotificationRationaleState.value) {
                        AlertDialog(
                            onDismissRequest = {
                                markRationaleShown()
                                showNotificationRationaleState.value = false
                            },
                            containerColor = Color(0xFF1E1E1E),
                            titleContentColor = Color.White,
                            textContentColor = Color(0xFFCCCCCC),
                            title = {
                                Text("Allow BindX notifications?", fontWeight = FontWeight.SemiBold)
                            },
                            text = {
                                Text(
                                    "BindX uses a silent notification to show which app is running an on-device AI model and gives you a one-tap Unload button to free memory.\n\nWithout notifications, AI still works, but you won't see active-model status or background app access alerts.",
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        markRationaleShown()
                                        markPermissionRequested()
                                        showNotificationRationaleState.value = false
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    },
                                ) {
                                    Text("Continue", color = Color(0xFF00E676), fontWeight = FontWeight.SemiBold)
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        markRationaleShown()
                                        showNotificationRationaleState.value = false
                                    },
                                ) {
                                    Text("Not now", color = Color(0xFF9E9E9E))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isManagerInstalledState.value = isAppInstalled("org.bindx.manager")
        notificationsEnabledState.value = hasNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedModalityState.value = intent.getStringExtra("EXTRA_MODALITY")
        if (intent.getBooleanExtra(org.bindx.runtime.service.HubUpdateNotifier.EXTRA_TRIGGER_UPDATE, false)) {
            triggerUpdateFromNotifState.value = true
        }
        readTuneRequest(intent)
        val app = application as BindXApplication
        org.bindx.runtime.service.InstallReferrerSeeder.seedFromDebugReferrer(
            app,
            intent.getStringExtra(org.bindx.runtime.service.InstallReferrerSeeder.EXTRA_DEBUG_REFERRER),
        )
    }

    private fun readTuneRequest(intent: Intent?) {
        val modelId = intent?.getStringExtra(org.bindx.client.BindXClient.EXTRA_TUNE_MODEL_ID)
            ?: intent?.getStringExtra("EXTRA_TUNE_MODEL_ID")
            ?: return
        tuneModelIdState.value = modelId
        tuneFocusState.value = intent?.getStringExtra(org.bindx.client.BindXClient.EXTRA_TUNE_FOCUS)
            ?: intent?.getStringExtra("EXTRA_TUNE_FOCUS")
    }

    private fun isAppInstalled(packageName: String): Boolean = try {
        packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun openApp(packageName: String) {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun markRationaleShown() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIF_RATIONALE_SHOWN, true)
            .apply()
    }

    private fun markPermissionRequested() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIF_PERMISSION_REQUESTED, true)
            .apply()
    }

    private fun requestOrOpenNotificationSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission()) return
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_NOTIF_PERMISSION_REQUESTED, false) ||
            shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            markRationaleShown()
            markPermissionRequested()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            runCatching { startActivity(settingsIntent) }.onFailure {
                val fallback = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                )
                runCatching { startActivity(fallback) }
            }
        }
    }
}
