package org.bindx.manager.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.OutputStream
import okhttp3.OkHttpClient
import okhttp3.Request

class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val httpClient =
        OkHttpClient
            .Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()

    companion object {
        const val KEY_MODEL_URL = "KEY_MODEL_URL"
        const val KEY_MODEL_ID = "KEY_MODEL_ID"
        const val KEY_DISPLAY_NAME = "KEY_DISPLAY_NAME"
        const val KEY_SAF_URI = "KEY_SAF_URI"
        const val KEY_SIDECAR_JSON = "KEY_SIDECAR_JSON"
        const val KEY_PROGRESS = "KEY_PROGRESS"
        const val CHANNEL_ID = "bindx_downloads"
        const val NOTIFICATION_ID = 2001
    }

    override suspend fun doWork(): Result {
        val modelUrl = inputData.getString(KEY_MODEL_URL) ?: return Result.failure()
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return Result.failure()
        val displayName = inputData.getString(KEY_DISPLAY_NAME) ?: modelId
        val treeUriString = inputData.getString(KEY_SAF_URI) ?: return Result.failure()
        val sidecarJson = inputData.getString(KEY_SIDECAR_JSON) ?: return Result.failure()

        setForeground(createForegroundInfo(displayName, 0))

        val root =
            DocumentFile.fromTreeUri(applicationContext, Uri.parse(treeUriString))
                ?: return Result.failure()

        try {
            // Check if weight file already exists to avoid redundant downloads or duplicate names
            val existingFile = root.findFile("$modelId.gguf")
            if (existingFile != null && existingFile.length() > 0) {
                // Already downloaded
                return Result.success()
            } else if (existingFile != null) {
                existingFile.delete()
            }

            // 1. Download Model Weights Binary (.gguf)
            val weightFile =
                root.createFile("application/octet-stream", "$modelId.gguf")
                    ?: return Result.failure()

            val request =
                Request
                    .Builder()
                    .url(modelUrl)
                    .header("User-Agent", "BindX-Model-Manager/1.0")
                    .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    weightFile.delete()
                    return Result.failure()
                }
                val body =
                    response.body ?: run {
                        weightFile.delete()
                        return Result.failure()
                    }

                val totalBytes = body.contentLength()
                val inputStream = body.byteStream()
                val outputStream: OutputStream =
                    applicationContext.contentResolver.openOutputStream(weightFile.uri, "wt")
                        ?: run {
                            weightFile.delete()
                            return Result.failure()
                        }

                val buffer = ByteArray(128 * 1024)
                var bytesRead: Int
                var totalRead = 0L

                outputStream.use { os ->
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        os.write(buffer, 0, bytesRead)
                        totalRead += bytesRead

                        if (totalBytes > 0) {
                            val progressPercent = ((totalRead * 100) / totalBytes).toInt()
                            setProgress(workDataOf(KEY_PROGRESS to progressPercent))
                            setForeground(createForegroundInfo(displayName, progressPercent))
                        }
                    }
                    os.flush()
                }
            }

            // 2. Write JSON Metadata Sidecar (.json)
            val existingSidecar = root.findFile("$modelId.json")
            existingSidecar?.delete()

            val sidecarFile =
                root.createFile("application/json", "$modelId.json")
                    ?: return Result.failure()
            applicationContext.contentResolver.openOutputStream(sidecarFile.uri, "wt")?.use { os ->
                os.write(sidecarJson.toByteArray(Charsets.UTF_8))
                os.flush()
            }

            return Result.success()
        } catch (e: Exception) {
            return Result.failure()
        }
    }

    private fun createForegroundInfo(
        displayName: String,
        progress: Int,
    ): ForegroundInfo {
        createNotificationChannel()
        val notification: Notification =
            NotificationCompat
                .Builder(applicationContext, CHANNEL_ID)
                .setContentTitle("Downloading AI Model: $displayName")
                .setContentText(if (progress > 0) "$progress% completed" else "Connecting...")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setProgress(100, progress, progress == 0)
                .setOngoing(true)
                .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    "Model Downloads",
                    NotificationManager.IMPORTANCE_LOW,
                )
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
}
