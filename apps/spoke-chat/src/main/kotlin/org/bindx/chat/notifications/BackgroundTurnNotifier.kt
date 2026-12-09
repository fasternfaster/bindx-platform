package org.bindx.chat.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.bindx.chat.MainActivity
import org.bindx.core.ExecutionMode

internal enum class BackgroundNotificationKind {
    NONE,
    REPLY_FINISHED,
    INPUT_REQUIRED,
}

internal fun resolveExecutionMode(finishInBackground: Boolean): String =
    if (finishInBackground) ExecutionMode.BACKGROUND_BATCH else ExecutionMode.INTERACTIVE

internal fun shouldNotifyBackgroundEvent(
    finishInBackground: Boolean,
    inForeground: Boolean,
    kind: BackgroundNotificationKind,
): Boolean = finishInBackground && !inForeground && kind != BackgroundNotificationKind.NONE

/**
 * Local Android notifications for opt-in `FINISH_IN_BACKGROUND` turns (`SPOKE-27`, `RT-01.4`).
 */
internal object BackgroundTurnNotifier {
    const val CHANNEL_ID = "spoke_background_turns"
    const val EXTRA_OPEN_SESSION_ID = "org.bindx.chat.EXTRA_OPEN_SESSION_ID"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Background Replies",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Notifies when a background reply finishes or needs your input."
        }
        mgr.createNotificationChannel(channel)
    }

    fun notifyReplyFinished(
        context: Context,
        sessionId: String,
        chatTitle: String,
        preview: String,
    ) {
        val cleanPreview = preview.replace(Regex("""\s+"""), " ").trim().take(120)
        val body = cleanPreview.ifBlank { "Reply is ready." }
        postNotification(
            context = context,
            sessionId = sessionId,
            title = chatTitle.ifBlank { "Spoke Chat" },
            body = body,
        )
    }

    fun notifyInputRequired(
        context: Context,
        sessionId: String,
        chatTitle: String,
        reason: String,
    ) {
        postNotification(
            context = context,
            sessionId = sessionId,
            title = "${chatTitle.ifBlank { "Spoke Chat" }} — Input required",
            body = reason.ifBlank { "Waiting for your confirmation to continue." },
        )
    }

    fun cancelForSession(context: Context, sessionId: String) {
        if (sessionId.isBlank()) return
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdFor(sessionId))
        }
    }

    private fun postNotification(
        context: Context,
        sessionId: String,
        title: String,
        body: String,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SESSION_ID, sessionId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationIdFor(sessionId),
            intent,
            flags,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(notificationIdFor(sessionId), notification)
        }
    }

    private fun notificationIdFor(sessionId: String): Int =
        10_000 + (sessionId.hashCode() and 0x7FFF)
}
