package org.bindx.manager.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import org.bindx.manager.ui.MainActivity
import org.bindx.runtime.common.ui.AppUpdateReminderPolicy

/**
 * Rate-limited background update check for BindX Manager, triggered by BindX over a
 * signature-protected broadcast when a spoke app connects.
 */
object ManagerUpdateNotifier {
    private const val TAG = "ManagerUpdateNotifier"
    const val ACTION_CHECK_UPDATE = "org.bindx.manager.action.CHECK_UPDATE"
    const val EXTRA_TRIGGER_UPDATE = "org.bindx.manager.EXTRA_TRIGGER_UPDATE"
    private const val UPDATE_CHANNEL_ID = "bindx_manager_updates"
    private const val UPDATE_NOTIFICATION_ID = 2004

    fun checkIfDue(context: Context) {
        val appContext = context.applicationContext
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

    private fun ensureChannel(
        context: Context,
        manager: NotificationManager,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                UPDATE_CHANNEL_ID,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Notifies when a BindX Manager update is available on Google Play"
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun postNotification(
        context: Context,
        downloaded: Boolean,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        ensureChannel(context, manager)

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
        val dismissIntent = Intent(context, ManagerUpdateDismissReceiver::class.java)
        val deletePendingIntent = PendingIntent.getBroadcast(
            context,
            UPDATE_NOTIFICATION_ID,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = if (downloaded) "BindX Manager update ready" else "BindX Manager update available"
        val body = if (downloaded) {
            "Tap to open BindX Manager and restart to finish installing."
        } else {
            "A newer version of BindX Manager is available on Google Play. Tap to update."
        }

        val notification = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        manager.notify(UPDATE_NOTIFICATION_ID, notification)
    }
}

class ManagerUpdateCheckReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action == ManagerUpdateNotifier.ACTION_CHECK_UPDATE) {
            ManagerUpdateNotifier.checkIfDue(context)
        }
    }
}

class ManagerUpdateDismissReceiver : BroadcastReceiver() {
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
