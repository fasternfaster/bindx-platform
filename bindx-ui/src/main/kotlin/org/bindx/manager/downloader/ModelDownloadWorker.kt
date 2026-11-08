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
import org.bindx.manager.data.db.DownloadFailure
import org.bindx.manager.data.db.DownloadFailureDatabase
import org.json.JSONArray
import org.json.JSONObject

class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    internal var httpClient: OkHttpClient = defaultHttpClient
    internal var rootResolver: (String) -> DocumentFile? = { uriStr ->
        DocumentFile.fromTreeUri(applicationContext, Uri.parse(uriStr))
    }

    companion object {
        const val KEY_MODEL_URL = "KEY_MODEL_URL"
        const val KEY_MODEL_ID = "KEY_MODEL_ID"
        const val KEY_DISPLAY_NAME = "KEY_DISPLAY_NAME"
        const val KEY_SAF_URI = "KEY_SAF_URI"
        const val KEY_SIDECAR_JSON = "KEY_SIDECAR_JSON"
        const val KEY_PACKAGE_FILES_JSON = "KEY_PACKAGE_FILES_JSON"
        const val KEY_MANIFEST_JSON = "KEY_MANIFEST_JSON"
        const val KEY_TARGET_DIR_NAME = "KEY_TARGET_DIR_NAME"
        const val KEY_PROGRESS = "KEY_PROGRESS"
        const val KEY_ERROR_MESSAGE = "KEY_ERROR_MESSAGE"
        const val KEY_AUTH_TOKEN = "KEY_AUTH_TOKEN"
        const val CHANNEL_ID = "bindx_downloads"
        const val NOTIFICATION_ID = 2001
        const val MANIFEST_FILE_NAME = "bindx.json"

        internal val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

        fun getOrCreateSubdirectory(baseDir: DocumentFile, relativeDirPath: String): DocumentFile? {
            val segments = relativeDirPath.split('/', '\\').filter { it.isNotBlank() }
            var current: DocumentFile = baseDir
            for (segment in segments) {
                val next = current.findFile(segment)
                current = when {
                    next != null && next.isDirectory -> next
                    next != null -> return null
                    else -> current.createDirectory(segment) ?: return null
                }
            }
            return current
        }

        fun findNestedDocumentFile(baseDir: DocumentFile, relativePath: String): DocumentFile? {
            val segments = relativePath.split('/', '\\').filter { it.isNotBlank() }
            if (segments.isEmpty()) return null
            var current: DocumentFile = baseDir
            for (i in 0 until segments.size - 1) {
                val next = current.findFile(segments[i]) ?: return null
                if (!next.isDirectory) return null
                current = next
            }
            return current.findFile(segments.last())
        }

        suspend fun executePackageDownload(
            httpClient: OkHttpClient,
            targetDir: DocumentFile,
            modelId: String,
            displayName: String,
            entries: List<PackageFileEntry>,
            manifestJson: String?,
            sidecarJson: String?,
            createTargetFile: (parentDir: DocumentFile, fileName: String) -> DocumentFile?,
            openOutputStream: (file: DocumentFile) -> OutputStream?,
            authToken: String? = null,
            onProgress: suspend (progressPercent: Int) -> Unit = {},
            onError: ((errorMessage: String) -> Unit)? = null,
        ): Boolean {
            val existingManifest = targetDir.findFile(MANIFEST_FILE_NAME)
            if (existingManifest != null && existingManifest.length() > 0) {
                val allPresent = entries.all { entry ->
                    val doc = findNestedDocumentFile(targetDir, entry.path)
                    doc != null && doc.length() > 0
                }
                if (allPresent) {
                    return true
                }
            }

            // Stale or incomplete manifest is cleared before streaming begins
            existingManifest?.delete()

            try {
                val totalExpectedBytes = entries.sumOf { it.sizeBytes }
                var totalBytesDownloadedAcrossFiles = 0L

                for ((index, entry) in entries.withIndex()) {
                    val hasDir = entry.path.contains('/') || entry.path.contains('\\')
                    val parentDir = if (hasDir) {
                        val dirPart = if (entry.path.contains('/')) {
                            entry.path.substringBeforeLast('/')
                        } else {
                            entry.path.substringBeforeLast('\\')
                        }
                        getOrCreateSubdirectory(targetDir, dirPart) ?: return false
                    } else {
                        targetDir
                    }
                    val fileName = entry.path.substringAfterLast('/').substringAfterLast('\\')

                    val existing = parentDir.findFile(fileName)
                    existing?.delete()

                    val targetFile = createTargetFile(parentDir, fileName) ?: return false

                    val reqBuilder = Request.Builder()
                        .url(entry.url)
                        .header("User-Agent", "BindX-Model-Manager/1.0")
                    if (!authToken.isNullOrBlank() && entry.url.contains("huggingface.co")) {
                        reqBuilder.header("Authorization", "Bearer $authToken")
                    }
                    val request = reqBuilder.build()

                    val success = try {
                        httpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                targetFile.delete()
                                onError?.invoke("Download failed HTTP ${response.code} for ${entry.path}")
                                return@use false
                            }
                            val body = response.body ?: run {
                                targetFile.delete()
                                onError?.invoke("Empty response body for ${entry.path}")
                                return@use false
                            }
                            val fileLength = body.contentLength()
                            val inputStream = body.byteStream()
                            val outputStream: OutputStream = openOutputStream(targetFile) ?: run {
                                targetFile.delete()
                                onError?.invoke("Failed to open output stream for ${entry.path}")
                                return@use false
                            }

                            val buffer = ByteArray(128 * 1024)
                            var bytesRead: Int
                            var currentFileRead = 0L

                            outputStream.use { os ->
                                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                                    os.write(buffer, 0, bytesRead)
                                    currentFileRead += bytesRead

                                    val progressPercent: Int = if (totalExpectedBytes > 0) {
                                        val totalSoFar = totalBytesDownloadedAcrossFiles + currentFileRead
                                        ((totalSoFar * 100) / totalExpectedBytes).toInt().coerceIn(0, 99)
                                    } else if (fileLength > 0) {
                                        val fileFraction = currentFileRead.toDouble() / fileLength
                                        (((index + fileFraction) / entries.size) * 100).toInt().coerceIn(0, 99)
                                    } else {
                                        (((index.toDouble() + (if (currentFileRead > 0) 0.5 else 0.0)) / entries.size) * 100).toInt().coerceIn(0, 99)
                                    }

                                    onProgress(progressPercent)
                                }
                                os.flush()
                            }
                            totalBytesDownloadedAcrossFiles += if (entry.sizeBytes > 0) entry.sizeBytes else currentFileRead
                            true
                        }
                    } catch (e: Exception) {
                        targetFile.delete()
                        onError?.invoke("Download error for ${entry.path}: ${e.message ?: e.javaClass.simpleName}")
                        false
                    }

                    if (!success) {
                        return false
                    }
                }

                // Atomically serialize manifest to target_dir/bindx.json
                val rawManifest = manifestJson?.takeIf { it.isNotBlank() }
                    ?: sidecarJson?.takeIf { it.isNotBlank() }

                val manifestContent = if (!rawManifest.isNullOrBlank()) {
                    try {
                        val parsed = JSONObject(rawManifest)
                        if (!parsed.has("manifest_version")) {
                            parsed.put("manifest_version", 1)
                        }
                        parsed.toString()
                    } catch (_: Exception) {
                        rawManifest
                    }
                } else {
                    JSONObject().apply {
                        put("manifest_version", 1)
                        put("id", modelId)
                        put("display_name", displayName)
                    }.toString()
                }

                val manifestFile = targetDir.createFile("application/json", MANIFEST_FILE_NAME) ?: return false
                val manifestOut = openOutputStream(manifestFile) ?: run {
                    manifestFile.delete()
                    return false
                }
                manifestOut.use { os ->
                    os.write(manifestContent.toByteArray(Charsets.UTF_8))
                    os.flush()
                }

                onProgress(100)
                return true
            } catch (_: Exception) {
                return false
            }
        }
    }

    data class PackageFileEntry(
        val path: String,
        val url: String,
        val sizeBytes: Long = 0L,
    )

    internal suspend fun updateProgress(progressPercent: Int, displayName: String) {
        try {
            setProgress(workDataOf(KEY_PROGRESS to progressPercent))
            setForeground(createForegroundInfo(displayName, progressPercent))
        } catch (_: IllegalStateException) {
            // Standalone execution without WorkManager queue
        } catch (_: Exception) {
            // Non-fatal notification failure
        }
    }

    override suspend fun doWork(): Result {
        val result = download()
        if (result is Result.Failure) recordFailure(result.outputData.getString(KEY_ERROR_MESSAGE))
        return result
    }

    private suspend fun recordFailure(message: String?) {
        DownloadFailureDatabase.getInstance(applicationContext).downloadFailureDao().record(
            DownloadFailure.record(
                workId = getId().toString(),
                displayName = inputData.getString(KEY_DISPLAY_NAME),
                modelId = inputData.getString(KEY_MODEL_ID),
                message = message,
            ),
        )
    }

    private suspend fun download(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return Result.failure()
        val displayName = inputData.getString(KEY_DISPLAY_NAME) ?: modelId
        val treeUriString = inputData.getString(KEY_SAF_URI) ?: return Result.failure()
        val packageFilesJson = inputData.getString(KEY_PACKAGE_FILES_JSON)

        updateProgress(0, displayName)

        val root = rootResolver(treeUriString) ?: return Result.failure()

        return if (!packageFilesJson.isNullOrBlank()) {
            downloadPackage(root, modelId, displayName, packageFilesJson)
        } else {
            downloadSingleFile(root, modelId, displayName)
        }
    }

    private suspend fun downloadPackage(
        root: DocumentFile,
        modelId: String,
        displayName: String,
        packageFilesJson: String,
    ): Result {
        val entries = try {
            val arr = JSONArray(packageFilesJson)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                PackageFileEntry(
                    path = o.getString("path"),
                    url = o.getString("url"),
                    sizeBytes = o.optLong("size_bytes", o.optLong("size", 0L)),
                )
            }
        } catch (_: Exception) {
            return Result.failure()
        }

        if (entries.isEmpty()) return Result.failure()

        val targetDirName = inputData.getString(KEY_TARGET_DIR_NAME)?.ifBlank { null } ?: modelId
        var targetDir = root.findFile(targetDirName)
        if (targetDir != null && !targetDir.isDirectory) {
            return Result.failure()
        }
        if (targetDir == null) {
            targetDir = root.createDirectory(targetDirName) ?: return Result.failure()
        }

        var lastError: String? = null
        val success = executePackageDownload(
            httpClient = httpClient,
            targetDir = targetDir,
            modelId = modelId,
            displayName = displayName,
            entries = entries,
            manifestJson = inputData.getString(KEY_MANIFEST_JSON),
            sidecarJson = inputData.getString(KEY_SIDECAR_JSON),
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> applicationContext.contentResolver.openOutputStream(file.uri, "wt") },
            onProgress = { pct -> updateProgress(pct, displayName) },
            authToken = inputData.getString(KEY_AUTH_TOKEN),
            onError = { err -> lastError = err },
        )

        return if (success) {
            Result.success()
        } else {
            val reason = lastError ?: "Package download failed for $displayName"
            showFailureNotification(displayName, reason)
            Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
        }
    }

    private suspend fun downloadSingleFile(
        root: DocumentFile,
        modelId: String,
        displayName: String,
    ): Result {
        val modelUrl = inputData.getString(KEY_MODEL_URL) ?: return Result.failure()
        val sidecarJson = inputData.getString(KEY_SIDECAR_JSON) ?: return Result.failure()

        try {
            val targetDirName = inputData.getString(KEY_TARGET_DIR_NAME)?.ifBlank { null } ?: modelId
            var targetDir = root.findFile(targetDirName)
            if (targetDir != null && !targetDir.isDirectory) {
                return Result.failure()
            }
            if (targetDir == null) {
                targetDir = root.createDirectory(targetDirName) ?: return Result.failure()
            }

            val rawFileName = modelUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
            val fileName = when {
                rawFileName.endsWith(".gguf", ignoreCase = true) -> rawFileName
                rawFileName.endsWith(".bin", ignoreCase = true) -> rawFileName
                rawFileName.endsWith(".onnx", ignoreCase = true) -> rawFileName
                rawFileName.endsWith(".safetensors", ignoreCase = true) -> rawFileName
                rawFileName.endsWith(".litertlm", ignoreCase = true) -> rawFileName
                rawFileName.endsWith(".tflite", ignoreCase = true) -> rawFileName
                else -> "$modelId.gguf"
            }

            val existingFile = targetDir.findFile(fileName)
            if (existingFile != null && existingFile.length() > 0) {
                val manifestFile = targetDir.findFile(MANIFEST_FILE_NAME) ?: targetDir.createFile("application/json", MANIFEST_FILE_NAME)
                if (manifestFile != null) {
                    applicationContext.contentResolver.openOutputStream(manifestFile.uri, "wt")?.use { os ->
                        os.write(generateBindxJson(sidecarJson, modelId, displayName, fileName).toByteArray(Charsets.UTF_8))
                        os.flush()
                    }
                }
                return Result.success()
            } else if (existingFile != null) {
                existingFile.delete()
            }

            val weightFile =
                targetDir.createFile("application/octet-stream", fileName)
                    ?: return Result.failure()

            val authToken = inputData.getString(KEY_AUTH_TOKEN)
            val reqBuilder =
                Request
                    .Builder()
                    .url(modelUrl)
                    .header("User-Agent", "BindX-Model-Manager/1.0")
            if (!authToken.isNullOrBlank() && modelUrl.contains("huggingface.co")) {
                reqBuilder.header("Authorization", "Bearer $authToken")
            }
            val request = reqBuilder.build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    weightFile.delete()
                    val reason = "Download failed HTTP ${response.code} for $displayName"
                    showFailureNotification(displayName, reason)
                    return Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
                }
                val body =
                    response.body ?: run {
                        weightFile.delete()
                        val reason = "Empty response body for $displayName"
                        showFailureNotification(displayName, reason)
                        return Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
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
                            updateProgress(progressPercent, displayName)
                        }
                    }
                    os.flush()
                }
            }

            val manifestContent = generateBindxJson(sidecarJson, modelId, displayName, fileName)
            val manifestFile = targetDir.createFile("application/json", MANIFEST_FILE_NAME)
                ?: return Result.failure()
            applicationContext.contentResolver.openOutputStream(manifestFile.uri, "wt")?.use { os ->
                os.write(manifestContent.toByteArray(Charsets.UTF_8))
                os.flush()
            }

            updateProgress(100, displayName)
            return Result.success()
        } catch (e: Exception) {
            val reason = "Download error for $displayName: ${e.message ?: e.javaClass.simpleName}"
            showFailureNotification(displayName, reason)
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
        }
    }

    private fun generateBindxJson(
        sidecarJson: String,
        modelId: String,
        displayName: String,
        weightFileName: String,
    ): String {
        return try {
            val obj = JSONObject(sidecarJson)
            if (!obj.has("manifest_version")) obj.put("manifest_version", 1)
            if (!obj.has("id")) obj.put("id", modelId)
            if (!obj.has("display_name")) obj.put("display_name", displayName)
            if (!obj.has("entry_points")) {
                val ep = JSONObject()
                ep.put("model", weightFileName)
                obj.put("entry_points", ep)
            }
            obj.toString()
        } catch (_: Exception) {
            JSONObject().apply {
                put("manifest_version", 1)
                put("id", modelId)
                put("display_name", displayName)
                put("entry_points", JSONObject().apply { put("model", weightFileName) })
            }.toString()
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

    private fun showFailureNotification(displayName: String, reason: String) {
        try {
            createNotificationChannel()
            val notification: Notification =
                NotificationCompat
                    .Builder(applicationContext, CHANNEL_ID)
                    .setContentTitle("Download Failed: $displayName")
                    .setContentText(reason)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setAutoCancel(true)
                    .build()
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.notify(displayName.hashCode(), notification)
        } catch (_: Exception) {}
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
