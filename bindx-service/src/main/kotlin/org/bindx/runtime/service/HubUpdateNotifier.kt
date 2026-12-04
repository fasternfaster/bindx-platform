package org.bindx.runtime.service

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.R
import org.bindx.runtime.common.ui.AppUpdateReminderPolicy
import org.bindx.runtime.ui.MainActivity

/**
 * Rate-limited background update check triggered when a spoke app binds to [BindXService].
 * Queries Google Play over local Binder IPC (no INTERNET permission) at most once every 6 hours,
 * respecting the user's 24-hour dismissal snooze.
 */
object HubUpdateNotifier {
    private const val TAG = "HubUpdateNotifier"
    const val EXTRA_TRIGGER_UPDATE = "org.bindx.runtime.EXTRA_TRIGGER_UPDATE"
    private const val UPDATE_NOTIFICATION_ID = 1004
    private const val KEY_LAST_MANAGER_PING_AT_MS = "last_manager_ping_at_ms"
    private const val MANAGER_PACKAGE = "org.bindx.manager"
    private const val MANAGER_UPDATE_RECEIVER = "org.bindx.manager.service.ManagerUpdateCheckReceiver"
    private const val ACTION_MANAGER_CHECK_UPDATE = "org.bindx.manager.action.CHECK_UPDATE"
    private const val PERMISSION_BIND_CLOUD = "org.bindx.manager.permission.BIND_CLOUD"

    fun checkIfDue(context: Context) {
        val appContext = context.applicationContext
        triggerManagerUpdateCheckIfDue(appContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val prefs = appContext.getSharedPreferences(
            AppUpdateReminderPolicy.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val nowMs = System.currentTimeMillis()
        val lastCheckAtMs = prefs.getLong(AppUpdateReminderPolicy.KEY_LAST_BG_CHECK_AT_MS, 0L)
        val dismissedAtMs = prefs.getLong(AppUpdateReminderPolicy.KEY_DISMISSED_AT_MS, 0L)
        if (!AppUpdateReminderPolicy.shouldRunBackgroundCheck(nowMs, lastCheckAtMs, dismissedAtMs)) {
            return
        }

        prefs.edit().putLong(AppUpdateReminderPolicy.KEY_LAST_BG_CHECK_AT_MS, nowMs).apply()

        runCatching {
            AppUpdateManagerFactory.create(appContext).appUpdateInfo
                .addOnSuccessListener { info ->
                    val downloaded = info.installStatus() == InstallStatus.DOWNLOADED
                    val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                    if (downloaded || available) {
                        postNotification(appContext, downloaded = downloaded)
                    }
                }
                .addOnFailureListener { e ->
                    Log.d(TAG, "Background Play update check skipped: ${e.message}")
                }
        }.onFailure { e ->
            Log.d(TAG, "Background Play update check unavailable: ${e.message}")
        }
    }

    private fun postNotification(
        context: Context,
        downloaded: Boolean,
    ) {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_TRIGGER_UPDATE, true)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            UPDATE_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = Intent(context, UpdateNotificationDismissReceiver::class.java)
        val deletePendingIntent = PendingIntent.getBroadcast(
            context,
            UPDATE_NOTIFICATION_ID,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = if (downloaded) "BindX update ready" else "BindX update available"
        val body = if (downloaded) {
            "Tap to open BindX and restart to finish installing."
        } else {
            "A newer version of BindX is available on Google Play. Tap to update."
        }

        val notification = NotificationCompat.Builder(context, BindXApplication.UPDATE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_task_text)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(UPDATE_NOTIFICATION_ID, notification)
    }

    private fun triggerManagerUpdateCheckIfDue(appContext: Context) {
        val prefs = appContext.getSharedPreferences(
            AppUpdateReminderPolicy.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val nowMs = System.currentTimeMillis()
        val lastPingAtMs = prefs.getLong(KEY_LAST_MANAGER_PING_AT_MS, 0L)
        if (lastPingAtMs > 0L && (nowMs - lastPingAtMs) < AppUpdateReminderPolicy.BACKGROUND_CHECK_INTERVAL_MS) {
            return
        }
        prefs.edit().putLong(KEY_LAST_MANAGER_PING_AT_MS, nowMs).apply()
        runCatching {
            val intent = Intent(ACTION_MANAGER_CHECK_UPDATE).apply {
                component = ComponentName(MANAGER_PACKAGE, MANAGER_UPDATE_RECEIVER)
            }
            appContext.sendBroadcast(intent, PERMISSION_BIND_CLOUD)
        }.onFailure { e ->
            Log.d(TAG, "Manager update check broadcast skipped: ${e.message}")
        }
    }
}

class UpdateNotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        context.getSharedPreferences(
            AppUpdateReminderPolicy.PREFS_NAME,
            Context.MODE_PRIVATE,
        ).edit().putLong(AppUpdateReminderPolicy.KEY_DISMISSED_AT_MS, System.currentTimeMillis()).apply()
    }
}
