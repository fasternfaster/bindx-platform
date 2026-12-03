package org.bindx.manager.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import org.bindx.client.BindXClient

/** The one shade entry for a model download. A running download uses the same id from the worker. */
object DownloadStatusNotifier {
    const val EXTRA_OPEN_MODEL_ID = BindXClient.EXTRA_OPEN_MODEL_ID

    fun openModelPendingIntent(context: Context, modelId: String): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        launch.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (modelId.isNotBlank()) launch.putExtra(EXTRA_OPEN_MODEL_ID, modelId)
        return PendingIntent.getActivity(
            context,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun showPaused(
        context: Context,
        modelId: String,
        name: String,
        percent: Int,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 0L,
    ) {
        try {
            val shown = percent.coerceIn(0, 100)
            val text = downloadStatusLine(paused = true, percent = shown, downloadedBytes = downloadedBytes, totalBytes = totalBytes)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureChannel(manager)
            cancelLegacy(manager, modelId)
            val notification: Notification =
                NotificationCompat.Builder(context, ModelDownloadWorker.CHANNEL_ID)
                    .setContentTitle("BindX Manager: $name")
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setColor(DOWNLOAD_PROGRESS_COLOR)
                    .setProgress(100, shown, false)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openModelPendingIntent(context, modelId))
                    .build()
            manager.notify(ModelDownloadWorker.NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    fun clearShade(context: Context) {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(ModelDownloadWorker.NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    fun cancelLegacy(context: Context, modelId: String) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            cancelLegacy(manager, modelId)
        } catch (_: Exception) {
        }
    }

    private fun cancelLegacy(manager: NotificationManager, modelId: String) {
        manager.cancel(0x50000000 or (modelId.hashCode() and 0x0FFFFFFF))
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel =
            NotificationChannel(
                ModelDownloadWorker.CHANNEL_ID,
                "Model Downloads",
                NotificationManager.IMPORTANCE_LOW,
            )
        manager.createNotificationChannel(channel)
    }
}
