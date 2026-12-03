package org.bindx.runtime.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.ui.ConsentActivity

/**
 * Coalesces rapid per-modality consent probes into one consent dialog,
 * listing every modality the spoke has asked for in the current pending batch.
 */
class ConsentNotificationManager(private val context: Context) {

    private val TAG = "ConsentNotificationMgr"
    private val app by lazy { context.applicationContext as BindXApplication }

    companion object {
        /** Avoid stacking multiple ConsentActivity instances for the same package. */
        private const val RELAUNCH_GUARD_MS = 2500L

        /** Shared across Service + ConsentActivity instances. */
        private val pendingModalities = ConcurrentHashMap<String, MutableSet<String>>()
        private val lastActivityLaunchMs = ConcurrentHashMap<String, Long>()
        private val sessionModalities = ConcurrentHashMap<String, List<String>>()

        fun peekPendingModalities(packageName: String): List<String> = pendingModalities[packageName]?.toList()?.sorted() ?: emptyList()

        fun clearPending(packageName: String) {
            pendingModalities.remove(packageName)
        }

        fun rememberSessionModalities(packageName: String, modalities: List<String>) {
            val cleaned = modalities
                .flatMap { it.split(",") }
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (cleaned.isNotEmpty()) {
                sessionModalities[packageName] = cleaned
            }
        }

        fun getSessionModalities(packageName: String): List<String> = sessionModalities[packageName] ?: emptyList()

        fun clearSessionModalities(packageName: String) {
            sessionModalities.remove(packageName)
        }
    }

    fun createConsentIntent(
        packageName: String,
        certHash: String,
        appName: String,
        modalities: List<String>,
    ): Intent {
        val cleaned = modalities.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val primary = cleaned.firstOrNull() ?: "TEXT_LLM"
        return Intent(context, ConsentActivity::class.java).apply {
            putExtra(ConsentActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(ConsentActivity.EXTRA_CERT_HASH, certHash)
            putExtra(ConsentActivity.EXTRA_APP_NAME, appName)
            putExtra(ConsentActivity.EXTRA_MODALITY, primary)
            putExtra(ConsentActivity.EXTRA_MODALITIES, cleaned.joinToString(","))
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
    }

    fun getPendingModalities(packageName: String): List<String> = peekPendingModalities(packageName)

    fun clearPendingModalities(packageName: String) {
        clearPending(packageName)
    }

    fun rememberSessionModalities(packageName: String, modalities: List<String>) {
        Companion.rememberSessionModalities(packageName, modalities)
    }

    fun getSessionModalities(packageName: String): List<String> = Companion.getSessionModalities(packageName)

    fun triggerConsentFlow(auth: AppAuthenticator.AuthResult.RequiresConsent, modalities: List<String>) {
        val set = pendingModalities.getOrPut(auth.packageName) {
            ConcurrentHashMap.newKeySet()
        }
        var addedNew = false
        modalities.flatMap { it.split(",") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { if (set.add(it)) addedNew = true }

        val allModalities = set.toList().sorted()
        val consentIntent = createConsentIntent(
            packageName = auth.packageName,
            certHash = auth.certHash,
            appName = auth.appName,
            modalities = allModalities,
        )

        val now = System.currentTimeMillis()
        val lastLaunch = lastActivityLaunchMs[auth.packageName] ?: 0L
        if (!addedNew && now - lastLaunch < RELAUNCH_GUARD_MS) {
            Log.d(TAG, "Skipping ConsentActivity relaunch for ${auth.packageName} (guard)")
            return
        }
        lastActivityLaunchMs[auth.packageName] = now
        try {
            context.startActivity(consentIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not launch ConsentActivity directly: ${e.message}")
        }
    }

    suspend fun awaitUserConsent(
        packageName: String,
        certHash: String,
        requiredModality: String? = null,
        timeoutMs: Long = 600_000L,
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

    fun dismissConsentNotification(packageName: String) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.cancel(packageName.hashCode())
        } catch (_: Exception) {
        }
        lastActivityLaunchMs.remove(packageName)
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
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(context, BindXApplication.AUTH_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("No Models Installed in BindX")
                .setContentText("Tap to open BindX and configure a model for ${friendlyModalityLabel(modality)}")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "No neural models installed for ${friendlyModalityLabel(modality)}. " +
                            "Tap to open BindX and select a model folder or import local models.",
                    ),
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
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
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
