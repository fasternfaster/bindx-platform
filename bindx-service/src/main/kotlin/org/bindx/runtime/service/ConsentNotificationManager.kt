package org.bindx.runtime.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.ui.ConsentActivity
import org.bindx.runtime.ui.components.drawableToBitmap
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * Coalesces rapid per-modality consent probes into one heads-up + one dialog,
 * listing every modality the spoke has asked for in the current pending batch.
 */
class ConsentNotificationManager(private val context: Context) {

    private val TAG = "ConsentNotificationMgr"
    private val app by lazy { context.applicationContext as BindXApplication }

    companion object {
        /** Brief window so Chat's TEXT/TTS/STT probes land in one dialog. */
        private const val COALESCE_MS = 450L
        /** Avoid stacking multiple ConsentActivity instances for the same package. */
        private const val RELAUNCH_GUARD_MS = 2500L

        /** Shared across Service + ConsentActivity instances. */
        private val mainHandler = Handler(Looper.getMainLooper())
        private val pendingModalities = ConcurrentHashMap<String, MutableSet<String>>()
        private val coalesceRunnables = ConcurrentHashMap<String, Runnable>()
        private val lastActivityLaunchMs = ConcurrentHashMap<String, Long>()

        fun peekPendingModalities(packageName: String): List<String> {
            return pendingModalities[packageName]?.toList()?.sorted() ?: emptyList()
        }

        fun clearPending(packageName: String) {
            pendingModalities.remove(packageName)
            coalesceRunnables.remove(packageName)?.let { mainHandler.removeCallbacks(it) }
        }
    }

    fun createConsentIntent(
        packageName: String,
        certHash: String,
        appName: String,
        modality: String
    ): Intent = createConsentIntent(packageName, certHash, appName, listOf(modality))

    fun createConsentIntent(
        packageName: String,
        certHash: String,
        appName: String,
        modalities: List<String>
    ): Intent {
        val cleaned = modalities.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val primary = cleaned.firstOrNull() ?: "TEXT_LLM"
        return Intent(context, ConsentActivity::class.java).apply {
            putExtra(ConsentActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(ConsentActivity.EXTRA_CERT_HASH, certHash)
            putExtra(ConsentActivity.EXTRA_APP_NAME, appName)
            putExtra(ConsentActivity.EXTRA_MODALITY, primary)
            putExtra(ConsentActivity.EXTRA_MODALITIES, cleaned.joinToString(","))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
    }

    fun getPendingModalities(packageName: String): List<String> =
        peekPendingModalities(packageName)

    fun clearPendingModalities(packageName: String) {
        clearPending(packageName)
    }

    fun triggerConsentFlow(auth: AppAuthenticator.AuthResult.RequiresConsent, modality: String) {
        val set = pendingModalities.getOrPut(auth.packageName) {
            ConcurrentHashMap.newKeySet()
        }
        modality.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { set.add(it) }

        val modalities = set.toList().sorted()
        val consentIntent = createConsentIntent(
            packageName = auth.packageName,
            certHash = auth.certHash,
            appName = auth.appName,
            modalities = modalities
        )

        postConsentNotification(auth, consentIntent, modalities)

        // Coalesce rapid hasCapability / getAvailableModels probes into one launch.
        coalesceRunnables.remove(auth.packageName)?.let { mainHandler.removeCallbacks(it) }
        val launch = Runnable {
            coalesceRunnables.remove(auth.packageName)
            val latest = pendingModalities[auth.packageName]?.toList()?.sorted()
                ?: modalities
            val intent = createConsentIntent(
                packageName = auth.packageName,
                certHash = auth.certHash,
                appName = auth.appName,
                modalities = latest
            )
            // Refresh notification with the final modality list.
            postConsentNotification(auth, intent, latest)

            val now = System.currentTimeMillis()
            val lastLaunch = lastActivityLaunchMs[auth.packageName] ?: 0L
            if (now - lastLaunch < RELAUNCH_GUARD_MS) {
                Log.d(TAG, "Skipping ConsentActivity relaunch for ${auth.packageName} (guard)")
                return@Runnable
            }
            lastActivityLaunchMs[auth.packageName] = now
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not launch ConsentActivity directly: ${e.message}")
            }
        }
        coalesceRunnables[auth.packageName] = launch
        mainHandler.postDelayed(launch, COALESCE_MS)
    }

    suspend fun awaitUserConsent(
        packageName: String,
        certHash: String,
        requiredModality: String? = null,
        timeoutMs: Long = 600_000L
    ): AuthorizedApp? {
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val authorizedApp = app.database.authorizedAppDao().getApp(packageName, certHash)
            if (authorizedApp != null && !authorizedApp.isExpired() &&
                (requiredModality == null || authorizedApp.allowsModality(requiredModality))
            ) {
                clearPendingModalities(packageName)
                return authorizedApp
            }
            delay(400)
        }
        return null
    }

    fun postConsentNotification(
        auth: AppAuthenticator.AuthResult.RequiresConsent,
        consentIntent: Intent,
        modalities: List<String> = emptyList()
    ) {
        try {
            val pendingIntent = PendingIntent.getActivity(
                context,
                auth.packageName.hashCode(),
                consentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val mods = modalities.ifEmpty {
                consentIntent.getStringExtra(ConsentActivity.EXTRA_MODALITIES)
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?: listOfNotNull(consentIntent.getStringExtra(ConsentActivity.EXTRA_MODALITY))
            }
            val modSummary = if (mods.isEmpty()) {
                "on-device AI"
            } else {
                mods.joinToString(", ") { friendlyModalityLabel(it) }
            }

            val builder = NotificationCompat.Builder(context, BindXApplication.AUTH_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("${auth.appName} wants BindX access")
                .setContentText("Requests: $modSummary")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "${auth.appName} is requesting: $modSummary.\n" +
                            "Tap to review Have/Need status and approve once."
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setFullScreenIntent(pendingIntent, true)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_agenda, "Review & Authorize", pendingIntent)

            loadAppBitmap(auth.packageName)?.let { builder.setLargeIcon(it) }

            val manager = context.getSystemService(NotificationManager::class.java)
            manager.notify(auth.packageName.hashCode(), builder.build())
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post consent notification: ${e.message}")
        }
    }

    fun dismissConsentNotification(packageName: String) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.cancel(packageName.hashCode())
        } catch (_: Exception) {
        }
        clearPendingModalities(packageName)
    }

    fun postNoModelsNotification(modality: String) {
        try {
            val intent = Intent(context, org.bindx.runtime.ui.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("EXTRA_MODALITY", modality)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                9999,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, BindXApplication.AUTH_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("No Models Installed in BindX")
                .setContentText("Tap to open BindX and configure a model for ${friendlyModalityLabel(modality)}")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "No neural models installed for ${friendlyModalityLabel(modality)}. " +
                            "Tap to open BindX and select a model folder or import local models."
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(android.R.drawable.ic_menu_agenda, "Open BindX", pendingIntent)
                .build()

            val manager = context.getSystemService(NotificationManager::class.java)
            manager.notify(9999, notification)
        } catch (_: Exception) {
        }
    }

    /**
     * Posts persistent user guidance when inference is paused/terminated due to low memory (IPC-01.4).
     */
    fun postLowMemoryPauseNotification(appName: String) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                1001,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val text = "Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage."
            val notification = NotificationCompat.Builder(context, BindXApplication.INFERENCE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("BindX Memory Alert ($appName)")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(android.R.drawable.ic_menu_preferences, "Battery & RAM Settings", pendingIntent)
                .build()

            val manager = context.getSystemService(NotificationManager::class.java)
            manager.notify(1001, notification)
            Log.i(TAG, "NOTIFICATION_POSTED id=1001 text=\"$text\"")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post low memory notification: ${e.message}")
        }
    }

    private fun loadAppBitmap(packageName: String): android.graphics.Bitmap? {
        return try {
            val icon = context.packageManager.getApplicationIcon(packageName)
            if (icon is BitmapDrawable && icon.bitmap != null) icon.bitmap
            else drawableToBitmap(icon)
        } catch (_: Exception) {
            null
        }
    }

    private fun friendlyModalityLabel(modality: String): String = when (modality.uppercase()) {
        "TEXT_LLM", "TEXT", "TEXT-GENERATION", "TEXT_GENERATION" -> "Text Generation"
        "TEXT_TO_IMAGE", "TEXT-TO-IMAGE", "IMAGE_GENERATION" -> "Text-to-Image"
        "STT", "AUTOMATIC-SPEECH-RECOGNITION" -> "Speech Recognition"
        "TTS", "TEXT-TO-SPEECH" -> "Text-to-Speech"
        "VISION", "IMAGE-TEXT-TO-TEXT" -> "Vision"
        "EMBEDDINGS", "FEATURE-EXTRACTION" -> "Embeddings"
        else -> modality
    }
}
