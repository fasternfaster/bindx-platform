package org.bindx.runtime.common.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

private const val TAG = "AppUpdateCheckPrompt"

object AppUpdateReminderPolicy {
    const val PREFS_NAME = "bindx_app_update_prefs"
    const val KEY_DISMISSED_AT_MS = "dismissed_at_ms"
    const val KEY_LAST_BG_CHECK_AT_MS = "last_bg_check_at_ms"
    const val SNOOZE_DURATION_MS = 24L * 60L * 60L * 1000L
    const val BACKGROUND_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun shouldPrompt(
        nowMs: Long,
        dismissedAtMs: Long,
    ): Boolean = dismissedAtMs <= 0L || (nowMs - dismissedAtMs) >= SNOOZE_DURATION_MS

    fun shouldRunBackgroundCheck(
        nowMs: Long,
        lastCheckAtMs: Long,
        dismissedAtMs: Long,
    ): Boolean = shouldPrompt(nowMs, dismissedAtMs) &&
        (lastCheckAtMs <= 0L || (nowMs - lastCheckAtMs) >= BACKGROUND_CHECK_INTERVAL_MS)
}

private fun openPlayStoreListing(context: Context) {
    val pkg = context.packageName
    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(marketIntent) }
        .onFailure { runCatching { context.startActivity(webIntent) } }
}

/**
 * Checks Google Play on startup for a newer release via local Binder IPC (no INTERNET permission).
 * Shows an update prompt if an update is available and the user has not dismissed it within 24 hours.
 */
@Composable
fun AppUpdateCheckPrompt(ignoreSnooze: Boolean = false) {
    val context = LocalContext.current
    val appName = remember(context) {
        runCatching {
            context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "BindX"
    }
    val prefs = remember(context) {
        context.getSharedPreferences(AppUpdateReminderPolicy.PREFS_NAME, Context.MODE_PRIVATE)
    }
    val appUpdateManager = remember(context) { AppUpdateManagerFactory.create(context) }
    val updateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { }

    var pendingUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var showRestartPrompt by remember { mutableStateOf(false) }

    DisposableEffect(appUpdateManager) {
        val listener = InstallStateUpdatedListener { state ->
            if (state.installStatus() == InstallStatus.DOWNLOADED) {
                showRestartPrompt = true
            }
        }
        appUpdateManager.registerListener(listener)
        onDispose {
            appUpdateManager.unregisterListener(listener)
        }
    }

    LaunchedEffect(appUpdateManager) {
        runCatching {
            appUpdateManager.appUpdateInfo
                .addOnSuccessListener { info ->
                    if (info.installStatus() == InstallStatus.DOWNLOADED) {
                        showRestartPrompt = true
                    } else if (info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE) {
                        val dismissedAt = prefs.getLong(AppUpdateReminderPolicy.KEY_DISMISSED_AT_MS, 0L)
                        if (ignoreSnooze || AppUpdateReminderPolicy.shouldPrompt(System.currentTimeMillis(), dismissedAt)) {
                            pendingUpdateInfo = info
                        }
                    }
                }
                .addOnFailureListener { e ->
                    Log.d(TAG, "Play update check skipped: ${e.message}")
                }
        }.onFailure { e ->
            Log.d(TAG, "Play update check unavailable: ${e.message}")
        }
    }

    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val dialogBg = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E1E)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val bodyColor = if (isLight) Color(0xFF424E5C) else Color(0xFFCCCCCC)
    val accentBlue = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    val dismissColor = if (isLight) Color(0xFF5A6675) else Color(0xFF9E9E9E)

    val info = pendingUpdateInfo
    if (info != null) {
        val dismiss = {
            prefs.edit().putLong(AppUpdateReminderPolicy.KEY_DISMISSED_AT_MS, System.currentTimeMillis()).apply()
            pendingUpdateInfo = null
        }
        AlertDialog(
            onDismissRequest = dismiss,
            containerColor = dialogBg,
            titleContentColor = titleColor,
            textContentColor = bodyColor,
            title = {
                Text("Update available", fontWeight = FontWeight.SemiBold)
            },
            text = {
                Text("A newer version of $appName is available on Google Play.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUpdateInfo = null
                        val started = runCatching {
                            if (info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                                appUpdateManager.startUpdateFlowForResult(
                                    info,
                                    updateLauncher,
                                    AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE),
                                )
                                true
                            } else {
                                false
                            }
                        }.getOrDefault(false)
                        if (!started) {
                            openPlayStoreListing(context)
                        }
                    },
                ) {
                    Text("Update", color = accentBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = dismiss) {
                    Text("Not now", color = dismissColor)
                }
            },
        )
    } else if (showRestartPrompt) {
        AlertDialog(
            onDismissRequest = { showRestartPrompt = false },
            containerColor = dialogBg,
            titleContentColor = titleColor,
            textContentColor = bodyColor,
            title = {
                Text("Update ready", fontWeight = FontWeight.SemiBold)
            },
            text = {
                Text("An update for $appName has finished downloading. Restart to finish installing.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartPrompt = false
                        runCatching { appUpdateManager.completeUpdate() }
                    },
                ) {
                    Text("Restart", color = accentBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestartPrompt = false }) {
                    Text("Later", color = dismissColor)
                }
            },
        )
    }
}
