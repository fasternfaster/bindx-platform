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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import okhttp3.Call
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
    private var activeCall: Call? = null
    private var lastProgressAtMs = 0L
    private var lastProgressBytes = 0L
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
        const val KEY_BYTES = "KEY_BYTES"
        const val KEY_TOTAL = "KEY_TOTAL"
        const val KEY_RATE = "KEY_RATE"
        const val KEY_EXPECTED_BYTES = "KEY_EXPECTED_BYTES"
        const val KEY_ERROR_MESSAGE = "KEY_ERROR_MESSAGE"
        const val KEY_AUTH_TOKEN = "KEY_AUTH_TOKEN"
        const val KEY_KEEP_MANIFEST = "KEY_KEEP_MANIFEST"

        fun storedBytes(context: Context, file: DocumentFile): Long {
            val stat = try {
                context.contentResolver.openFileDescriptor(file.uri, "r")?.use { it.statSize } ?: -1L
            } catch (_: Exception) {
                -1L
            }
            return storedByteCount(stat, file.length())
        }
        const val CHANNEL_ID = "bindx_downloads"
        const val NOTIFICATION_ID = 2001
        const val MANIFEST_FILE_NAME = "bindx.json"
        private const val IGNORE_SUFFIX = ".ignore"

        internal fun tryDebugFastRestoreIgnoredModel(
            root: DocumentFile,
            modelId: String,
            targetDirName: String?,
            modelUrl: String?,
        ): String? {
            val rawFileName = modelUrl
                ?.substringBefore('?')
                ?.substringBefore('#')
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() }
            val candidates = buildSet {
                targetDirName?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.lowercase()) }
                modelId.trim().takeIf { it.isNotEmpty() }?.let { add(it.lowercase()) }
                rawFileName?.let {
                    add(it.lowercase())
                    val stem = it.substringBeforeLast('.').trim()
                    if (stem.isNotEmpty()) add(stem.lowercase())
                }
            }
            if (candidates.isEmpty()) return null
            val cleanModelId = modelId.trim().lowercase()

            for (entry in root.listFiles()) {
                val entryName = entry.name ?: continue
                if (!entryName.endsWith(IGNORE_SUFFIX, ignoreCase = true)) continue
                val restoredName = entryName.dropLast(IGNORE_SUFFIX.length)
                if (restoredName.isBlank()) continue
                val restoredLower = restoredName.lowercase()
                val restoredStem = restoredName.substringBeforeLast('.').lowercase()
                val isExactMatch = restoredLower in candidates || restoredStem in candidates
                val isDirSubstringMatch = entry.isDirectory &&
                    cleanModelId.length >= 6 &&
                    restoredLower.length >= 6 &&
                    (restoredLower.contains(cleanModelId) || cleanModelId.contains(restoredLower))
                if ((isExactMatch || isDirSubstringMatch) && entry.renameTo(restoredName)) {
                    return restoredName
                }
            }
            return null
        }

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
            openInputStream: ((file: DocumentFile) -> InputStream?)? = null,
            authToken: String? = null,
            onProgress: suspend (progressPercent: Int) -> Unit = {},
            onBytes: suspend (downloaded: Long, total: Long) -> Unit = { _, _ -> },
            expectedTotalBytes: Long = 0L,
            storedBytes: (DocumentFile) -> Long = { it.length() },
            onError: ((errorMessage: String) -> Unit)? = null,
            shouldStop: () -> Boolean = { false },
            discardPartialOnStop: () -> Boolean = { true },
            openAppendStream: ((DocumentFile) -> OutputStream?)? = null,
            activeCall: ((Call) -> Unit)? = null,
            keepExistingManifest: Boolean = false,
        ): Boolean {
            val existingManifest = targetDir.findFile(MANIFEST_FILE_NAME)
            if (existingManifest != null && existingManifest.length() > 0) {
                val allPresent = entries.isNotEmpty() && entries.all { entry ->
                    if (TarBz2Extract.isArchiveName(entry.path)) {
                        archivePackReady(targetDir, manifestJson, storedBytes)
                    } else {
                        val doc = findNestedDocumentFile(targetDir, entry.path)
                        doc != null && weightIsComplete(storedBytes(doc), entry.sizeBytes, hasManifest = true)
                    }
                }
                if (allPresent) {
                    return true
                }
            }

            // A first install replaces a stale manifest. An add-on leaves the installed model's manifest in place.
            val preserveManifest = keepExistingManifest && existingManifest != null && existingManifest.length() > 0L
            if (!preserveManifest) {
                existingManifest?.delete()
            }

            try {
                val totalExpectedBytes = entries.sumOf { it.sizeBytes }
                var totalBytesDownloadedAcrossFiles = 0L

                fun finishArchive(archive: DocumentFile, entry: PackageFileEntry): Boolean {
                    val opener = openInputStream
                    if (opener == null) {
                        onError?.invoke("Cannot extract ${entry.path}")
                        return false
                    }
                    val written = try {
                        unpackTarBz2(archive, targetDir, opener, createTargetFile, openOutputStream)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onError?.invoke("Could not extract ${entry.path}: ${e.message ?: e.javaClass.simpleName}")
                        return false
                    }
                    val missing = manifestEntryPointPaths(manifestJson).filter { path ->
                        findNestedDocumentFile(targetDir, path) == null
                    }
                    if (written.isEmpty() || missing.isNotEmpty()) {
                        val detail = if (missing.isNotEmpty()) missing.joinToString() else "no files"
                        onError?.invoke("Archive ${entry.path} did not contain $detail")
                        return false
                    }
                    archive.delete()
                    return true
                }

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

                    if (TarBz2Extract.isArchiveName(fileName) && archivePackReady(targetDir, manifestJson, storedBytes)) {
                        totalBytesDownloadedAcrossFiles += entry.sizeBytes
                        continue
                    }
                    val existing = parentDir.findFile(fileName)
                    val have = if (existing != null) storedBytes(existing) else 0L
                    if (existing != null && entry.sizeBytes > 0 && have >= entry.sizeBytes) {
                        if (TarBz2Extract.isArchiveName(fileName) && !finishArchive(existing, entry)) return false
                        totalBytesDownloadedAcrossFiles += entry.sizeBytes
                        continue
                    }
                    var from = if (
                        existing != null &&
                        openAppendStream != null &&
                        resumeFromByte(have, entry.sizeBytes) > 0L
                    ) {
                        have
                    } else {
                        0L
                    }
                    if (from == 0L) existing?.delete()
                    var targetFile = if (from > 0) {
                        existing ?: return false
                    } else {
                        createTargetFile(parentDir, fileName) ?: return false
                    }

                    var success = false
                    var tries = 0
                    while (tries < 2 && !success) {
                        tries++
                        val reqBuilder = Request.Builder()
                            .url(entry.url)
                            .header("User-Agent", "BindX-Model-Manager/1.0")
                            .header("Accept-Encoding", "identity")
                        if (!authToken.isNullOrBlank() && entry.url.contains("huggingface.co")) {
                            reqBuilder.header("Authorization", "Bearer $authToken")
                        }
                        if (from > 0) reqBuilder.header("Range", "bytes=$from-")
                        val capture = DownloadSizeCapture()
                        val call = httpClient.newBuilder().addNetworkInterceptor(capture).build().newCall(reqBuilder.build())
                        activeCall?.invoke(call)
                        val outcome = try {
                            call.execute().use { response ->
                                val bodyLength = response.body?.contentLength() ?: -1L
                                if (from > 0 && response.code == 200 && !rangeWasIgnored(from, response.code, bodyLength)) {
                                    "restart"
                                } else if (shouldStop()) {
                                    "stopped"
                                } else if (response.code == 416 && from > 0) {
                                    if (rangeUnsatisfiedMeansComplete(from, response.header("Content-Range"), entry.sizeBytes)) {
                                        totalBytesDownloadedAcrossFiles += if (entry.sizeBytes > 0) entry.sizeBytes else from
                                        "ok"
                                    } else {
                                        onError?.invoke("Download failed HTTP 416 for ${entry.path}")
                                        "keep"
                                    }
                                } else if (!response.isSuccessful) {
                                    onError?.invoke("Download failed HTTP ${response.code} for ${entry.path}")
                                    "fail"
                                } else {
                                    val body = response.body
                                    if (body == null) {
                                        onError?.invoke("Empty response body for ${entry.path}")
                                        "fail"
                                    } else {
                                        val fileLength = body.contentLength()
                                        val inputStream = body.byteStream()
                                        val outputStream: OutputStream = (
                                            if (from > 0) openAppendStream?.invoke(targetFile) else openOutputStream(targetFile)
                                            ) ?: run {
                                            onError?.invoke("Failed to open output stream for ${entry.path}")
                                            return@use "fail"
                                        }
                                        val httpTotal = httpDownloadTotal(from, response.code, fileLength, response.header("Content-Range"))
                                        val observed = bestObservedTotal(httpTotal, capture.best())
                                        val reportedTotal = packageReportedTotal(
                                            entrySizes = entries.map { it.sizeBytes },
                                            index = index,
                                            httpTotal = observed,
                                            expectedTotal = expectedTotalBytes,
                                            completedBytes = totalBytesDownloadedAcrossFiles,
                                        )
                                        val buffer = ByteArray(128 * 1024)
                                        var bytesRead: Int
                                        var currentFileRead = 0L
                                        var skipLeft = if (rangeWasIgnored(from, response.code, fileLength)) from else 0L
                                        var halted = false
                                        outputStream.use { os ->
                                            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                                                if (shouldStop()) {
                                                    halted = true
                                                    break
                                                }
                                                var offset = 0
                                                var count = bytesRead
                                                if (skipLeft > 0L) {
                                                    val drop = minOf(skipLeft, count.toLong()).toInt()
                                                    skipLeft -= drop
                                                    offset += drop
                                                    count -= drop
                                                }
                                                if (count <= 0) continue
                                                os.write(buffer, offset, count)
                                                currentFileRead += count
                                                val carried = from + currentFileRead
                                                val progressPercent: Int = if (reportedTotal > 0L) {
                                                    val totalSoFar = totalBytesDownloadedAcrossFiles + carried
                                                    ((totalSoFar * 100) / reportedTotal).toInt().coerceIn(0, 99)
                                                } else if (fileLength > 0) {
                                                    val fileFraction = carried.toDouble() / (from + fileLength)
                                                    (((index + fileFraction) / entries.size) * 100).toInt().coerceIn(0, 99)
                                                } else {
                                                    (((index.toDouble() + (if (carried > 0) 0.5 else 0.0)) / entries.size) * 100).toInt().coerceIn(0, 99)
                                                }
                                                onBytes(totalBytesDownloadedAcrossFiles + carried, reportedTotal)
                                                onProgress(progressPercent)
                                            }
                                            os.flush()
                                        }
                                        if (halted || shouldStop()) {
                                            "stopped"
                                        } else if (skipLeft > 0L) {
                                            "keep"
                                        } else {
                                            totalBytesDownloadedAcrossFiles += if (entry.sizeBytes > 0) entry.sizeBytes else from + currentFileRead
                                            "ok"
                                        }
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            if (discardPartialOnStop()) targetFile.delete()
                            throw e
                        } catch (e: Exception) {
                            if (shouldStop()) {
                                "stopped"
                            } else {
                                onError?.invoke("Download error for ${entry.path}: ${e.message ?: e.javaClass.simpleName}")
                                "fail"
                            }
                        }
                        when (outcome) {
                            "ok" -> success = true

                            "restart" -> {
                                targetFile.delete()
                                from = 0L
                                targetFile = createTargetFile(parentDir, fileName) ?: return false
                            }

                            "stopped" -> {
                                if (discardPartialOnStop()) targetFile.delete()
                                return false
                            }

                            "keep" -> return false

                            else -> {
                                targetFile.delete()
                                return false
                            }
                        }
                    }
                    if (!success) return false
                    if (TarBz2Extract.isArchiveName(fileName) && !finishArchive(targetFile, entry)) return false
                }

                // Atomically serialize manifest to target_dir/bindx.json
                val manifestContent = buildPackageManifestJson(
                    manifestJson = manifestJson,
                    sidecarJson = sidecarJson,
                    modelId = modelId,
                    displayName = displayName,
                    entries = entries,
                )

                if (!preserveManifest) {
                    val manifestFile = targetDir.createFile("application/json", MANIFEST_FILE_NAME) ?: return false
                    val manifestOut = openOutputStream(manifestFile) ?: run {
                        manifestFile.delete()
                        return false
                    }
                    manifestOut.use { os ->
                        os.write(manifestContent.toByteArray(Charsets.UTF_8))
                        os.flush()
                    }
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

    internal suspend fun updateProgress(
        progressPercent: Int,
        displayName: String,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 0L,
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        val done = progressPercent >= 100
        if (!done && lastProgressAtMs != 0L && now - lastProgressAtMs < 1000L) return
        val elapsed = if (lastProgressAtMs == 0L) 0L else now - lastProgressAtMs
        val rate = if (elapsed > 0L) {
            ((downloadedBytes - lastProgressBytes).coerceAtLeast(0L) * 1000.0) / elapsed
        } else {
            0.0
        }
        lastProgressAtMs = now
        lastProgressBytes = downloadedBytes
        try {
            setProgress(
                workDataOf(
                    KEY_PROGRESS to progressPercent,
                    KEY_BYTES to downloadedBytes.coerceAtLeast(0L),
                    KEY_TOTAL to totalBytes.coerceAtLeast(0L),
                    KEY_RATE to rate.toLong(),
                ),
            )
            val modelId = inputData.getString(KEY_MODEL_ID).orEmpty()
            setForeground(
                createForegroundInfo(displayName, progressPercent, modelId, downloadedBytes, totalBytes, rate),
            )
        } catch (_: IllegalStateException) {
            // Standalone execution without WorkManager queue
        } catch (_: Exception) {
            // Non-fatal notification failure
        }
    }

    override suspend fun doWork(): Result {
        kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { activeCall?.cancel() }
        return try {
            val result = download()
            val modelId = inputData.getString(KEY_MODEL_ID)
            if (isStopped) {
                modelId?.let { DownloadControl.clear(it) }
                Result.success()
            } else {
                if (result is Result.Failure) recordFailure(result.outputData.getString(KEY_ERROR_MESSAGE))
                result
            }
        } catch (e: CancellationException) {
            inputData.getString(KEY_MODEL_ID)?.let { DownloadControl.clear(it) }
            throw e
        }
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
        val expectedTotal = inputData.getLong(KEY_EXPECTED_BYTES, 0L)

        updateProgress(0, displayName, 0L, expectedTotal)

        val root = rootResolver(treeUriString) ?: return Result.failure()

        val isDebuggable =
            (applicationContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            val restored = tryDebugFastRestoreIgnoredModel(
                root = root,
                modelId = modelId,
                targetDirName = inputData.getString(KEY_TARGET_DIR_NAME),
                modelUrl = inputData.getString(KEY_MODEL_URL),
            )
            if (restored != null) {
                android.util.Log.i("ModelDownload", "DEBUG_FAST_RESTORE restored '$restored' for modelId=$modelId")
                updateProgress(100, displayName, expectedTotal, expectedTotal)
                return Result.success()
            }
        }

        return if (!packageFilesJson.isNullOrBlank()) {
            downloadPackage(root, modelId, displayName, packageFilesJson, expectedTotal)
        } else {
            downloadSingleFile(root, modelId, displayName, expectedTotal)
        }
    }

    private suspend fun downloadPackage(
        root: DocumentFile,
        modelId: String,
        displayName: String,
        packageFilesJson: String,
        expectedTotal: Long,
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
        var downloadedBytes = 0L
        var totalBytes = 0L
        var keepPartial = false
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
            openInputStream = { file -> applicationContext.contentResolver.openInputStream(file.uri) },
            onBytes = { downloaded, total ->
                downloadedBytes = downloaded
                totalBytes = total
            },
            expectedTotalBytes = expectedTotal,
            storedBytes = { byteSize(it) },
            onProgress = { pct -> updateProgress(pct, displayName, downloadedBytes, totalBytes) },
            authToken = inputData.getString(KEY_AUTH_TOKEN),
            onError = { err -> lastError = err },
            keepExistingManifest = inputData.getBoolean(KEY_KEEP_MANIFEST, false),
            shouldStop = {
                if (!isStopped) {
                    false
                } else {
                    if (DownloadControl.isPause(modelId)) keepPartial = true
                    true
                }
            },
            discardPartialOnStop = { !(keepPartial || DownloadControl.isPause(modelId)) },
            openAppendStream = { file -> applicationContext.contentResolver.openOutputStream(file.uri, "wa") },
            activeCall = { activeCall = it },
        )

        if (isStopped) {
            DownloadControl.clear(modelId)
            return Result.success()
        }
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
        expectedTotal: Long,
    ): Result {
        val modelUrl = inputData.getString(KEY_MODEL_URL)?.trim()
        if (modelUrl.isNullOrBlank()) {
            val msg = "No downloadable weight file was found for $displayName"
            showFailureNotification(displayName, msg)
            return Result.failure(workDataOf(KEY_ERROR_MESSAGE to msg))
        }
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
            val existingBytes = if (existingFile != null) byteSize(existingFile) else 0L
            val existingManifest = targetDir.findFile(MANIFEST_FILE_NAME)
            if (existingFile != null && weightIsComplete(existingBytes, expectedTotal, existingManifest != null && existingManifest.length() > 0)) {
                val manifest = existingManifest ?: targetDir.createFile("application/json", MANIFEST_FILE_NAME)
                if (manifest != null) {
                    applicationContext.contentResolver.openOutputStream(manifest.uri, "wt")?.use { os ->
                        os.write(generateBindxJson(sidecarJson, modelId, displayName, fileName).toByteArray(Charsets.UTF_8))
                        os.flush()
                    }
                }
                return Result.success()
            } else if (existingFile != null && existingBytes <= 0L) {
                existingFile.delete()
            } else if (existingFile != null) {
                existingManifest?.delete()
                android.util.Log.i("ModelDownload", "Continuing $fileName at $existingBytes of $expectedTotal")
            }

            val partialName = "$fileName.partial"
            var from = 0L
            val shortFinal = existingFile?.takeIf {
                existingBytes > 0L && !weightIsComplete(existingBytes, expectedTotal)
            }
            val existingPartial = if (shortFinal != null) null else targetDir.findFile(partialName)
            val have = when {
                shortFinal != null -> existingBytes
                existingPartial != null -> byteSize(existingPartial)
                else -> 0L
            }
            var weightFile: DocumentFile = if (shortFinal != null) {
                from = existingBytes
                shortFinal
            } else if (existingPartial != null && have > 0L) {
                from = have
                existingPartial
            } else {
                existingPartial?.delete()
                targetDir.createFile("application/octet-stream", partialName) ?: return Result.failure()
            }
            var keepPartial = false
            fun stopping(): Boolean {
                if (!isStopped) return false
                if (DownloadControl.isPause(modelId)) keepPartial = true
                return true
            }
            fun dropPartial(): Boolean = !(keepPartial || DownloadControl.isPause(modelId))

            val authToken = inputData.getString(KEY_AUTH_TOKEN)
            var tries = 0
            var finished = false
            while (tries < 2 && !finished) {
                tries++
                val reqBuilder =
                    Request
                        .Builder()
                        .url(modelUrl)
                        .header("User-Agent", "BindX-Model-Manager/1.0")
                        .header("Accept-Encoding", "identity")
                if (!authToken.isNullOrBlank() && modelUrl.contains("huggingface.co")) {
                    reqBuilder.header("Authorization", "Bearer $authToken")
                }
                if (from > 0) reqBuilder.header("Range", "bytes=$from-")
                val capture = DownloadSizeCapture()
                val call = httpClient.newBuilder().addNetworkInterceptor(capture).build().newCall(reqBuilder.build())
                activeCall = call
                val outcome = try {
                    call.execute().use { response ->
                        val peekedLength = response.body?.contentLength() ?: -1L
                        if (from > 0 && response.code == 200 && !rangeWasIgnored(from, response.code, peekedLength)) {
                            "restart"
                        } else if (stopping()) {
                            "stopped"
                        } else if (response.code == 416 && from > 0) {
                            if (rangeUnsatisfiedMeansComplete(from, response.header("Content-Range"), expectedTotal)) {
                                "ok"
                            } else {
                                "unsatisfied"
                            }
                        } else if (!response.isSuccessful) {
                            val reason = "Download failed HTTP ${response.code} for $displayName"
                            showFailureNotification(displayName, reason)
                            "fail:$reason"
                        } else {
                            val body = response.body ?: run {
                                val reason = "Empty response body for $displayName"
                                showFailureNotification(displayName, reason)
                                return@use "fail:$reason"
                            }
                            val remaining = body.contentLength()
                            val httpTotal = httpDownloadTotal(from, response.code, remaining, response.header("Content-Range"))
                            val totalBytes = resolvedDownloadTotal(bestObservedTotal(httpTotal, capture.best()), expectedTotal)
                            val mode = if (from > 0) "wa" else "wt"
                            val outputStream = applicationContext.contentResolver.openOutputStream(weightFile.uri, mode)
                                ?: return@use "fail:stream"
                            val inputStream = body.byteStream()
                            val buffer = ByteArray(128 * 1024)
                            var bytesRead: Int
                            var added = 0L
                            var skipLeft = if (rangeWasIgnored(from, response.code, remaining)) from else 0L
                            var halted = false
                            outputStream.use { os ->
                                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                                    if (stopping()) {
                                        halted = true
                                        break
                                    }
                                    var offset = 0
                                    var count = bytesRead
                                    if (skipLeft > 0L) {
                                        val drop = minOf(skipLeft, count.toLong()).toInt()
                                        skipLeft -= drop
                                        offset += drop
                                        count -= drop
                                    }
                                    if (count <= 0) continue
                                    os.write(buffer, offset, count)
                                    added += count
                                    if (totalBytes > 0L || added > 0L) {
                                        val progressPercent = if (totalBytes > 0L) {
                                            (((from + added) * 100) / totalBytes).toInt().coerceIn(0, 99)
                                        } else {
                                            0
                                        }
                                        updateProgress(progressPercent, displayName, from + added, totalBytes)
                                    }
                                }
                                os.flush()
                            }
                            if (halted || stopping()) {
                                "stopped"
                            } else if (skipLeft > 0L) {
                                "keep"
                            } else {
                                "ok"
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    if (dropPartial()) weightFile.delete()
                    DownloadControl.clear(modelId)
                    throw e
                } catch (e: Exception) {
                    if (stopping()) "stopped" else throw e
                }
                when (outcome) {
                    "ok" -> finished = true

                    "restart" -> {
                        weightFile.delete()
                        from = 0L
                        weightFile = targetDir.createFile("application/octet-stream", partialName)
                            ?: return Result.failure()
                    }

                    "keep" -> return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "The download closed before the saved bytes could be continued"))

                    "unsatisfied" -> {
                        val reason = "Download failed HTTP 416 for $displayName"
                        showFailureNotification(displayName, reason)
                        return Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
                    }

                    "stopped" -> {
                        if (dropPartial()) weightFile.delete()
                        DownloadControl.clear(modelId)
                        return Result.success()
                    }

                    else -> {
                        weightFile.delete()
                        val reason = outcome.removePrefix("fail:").ifBlank { "Download failed for $displayName" }
                        return Result.failure(workDataOf(KEY_ERROR_MESSAGE to reason))
                    }
                }
            }
            if (!finished) return Result.failure()

            if (weightFile.name != fileName && !weightFile.renameTo(fileName)) {
                weightFile.delete()
                return Result.failure(workDataOf(KEY_ERROR_MESSAGE to "Could not finish $displayName"))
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isStopped) {
                DownloadControl.clear(modelId)
                return Result.success()
            }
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
        val entryKey = if (weightFileName.endsWith(".gguf", ignoreCase = true)) "weights" else "model"
        return try {
            val obj = JSONObject(sidecarJson)
            if (obj.optInt("manifest_version", 0) < 1) obj.put("manifest_version", 1)
            if (!obj.has("id") || obj.optString("id").isBlank()) obj.put("id", modelId)
            if (!obj.has("display_name") || obj.optString("display_name").isBlank()) obj.put("display_name", displayName)
            val ep = obj.optJSONObject("entry_points") ?: JSONObject()
            if (ep.length() == 0) {
                ep.put(entryKey, weightFileName)
                obj.put("entry_points", ep)
            }
            obj.toString()
        } catch (_: Exception) {
            JSONObject().apply {
                put("manifest_version", 1)
                put("id", modelId)
                put("display_name", displayName)
                put("entry_points", JSONObject().apply { put(entryKey, weightFileName) })
            }.toString()
        }
    }

    private fun createForegroundInfo(
        displayName: String,
        progress: Int,
        modelId: String,
        downloadedBytes: Long,
        totalBytes: Long,
        bytesPerSecond: Double,
    ): ForegroundInfo {
        createNotificationChannel()
        val text = downloadStatusLine(
            paused = false,
            percent = progress,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            bytesPerSecond = bytesPerSecond,
        )
        val barMax = 1000
        val bar = if (totalBytes > 0L) {
            ((downloadedBytes.coerceAtLeast(0L) * barMax) / totalBytes).toInt().coerceIn(0, barMax)
        } else {
            progress.coerceIn(0, 100) * (barMax / 100)
        }
        val notification: Notification =
            NotificationCompat
                .Builder(applicationContext, CHANNEL_ID)
                .setContentTitle("BindX Manager: $displayName")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setColor(DOWNLOAD_PROGRESS_COLOR)
                .setProgress(barMax, bar, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(DownloadStatusNotifier.openModelPendingIntent(applicationContext, modelId))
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

    private fun byteSize(file: DocumentFile): Long = storedBytes(applicationContext, file)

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

internal fun buildPackageManifestJson(
    manifestJson: String?,
    sidecarJson: String?,
    modelId: String,
    displayName: String,
    entries: List<ModelDownloadWorker.PackageFileEntry>,
): String {
    val rawManifest = manifestJson?.takeIf { it.isNotBlank() } ?: sidecarJson?.takeIf { it.isNotBlank() }
    val obj = if (!rawManifest.isNullOrBlank()) {
        runCatching { JSONObject(rawManifest) }.getOrNull() ?: JSONObject()
    } else {
        JSONObject()
    }
    if (obj.optInt("manifest_version", 0) < 1) obj.put("manifest_version", 1)
    if (obj.optString("id").isBlank()) obj.put("id", modelId)
    if (obj.optString("display_name").isBlank()) obj.put("display_name", displayName)

    val existingEp = obj.optJSONObject("entry_points")
    if (existingEp == null || existingEp.length() == 0) {
        val paths = entries.map { it.path.replace('\\', '/').trimStart('/') }
            .filter { it.isNotBlank() && !TarBz2Extract.isArchiveName(it) }
        val (inferredEngine, inferredModality, ep) = synthesizePackageEntryPoints(paths)
        if (ep.length() > 0) obj.put("entry_points", ep)
        if (obj.optString("engine").isBlank() && inferredEngine != null) {
            obj.put("engine", inferredEngine)
        }
        if (obj.optString("modality").isBlank() && inferredModality != null) {
            obj.put("modality", inferredModality)
        }
    }
    return obj.toString()
}

private fun synthesizePackageEntryPoints(paths: List<String>): Triple<String?, String?, JSONObject> {
    val ep = JSONObject()
    if (paths.isEmpty()) return Triple(null, null, ep)

    fun leaf(p: String) = p.substringAfterLast('/')
    val lowerMap = paths.associateWith { it.lowercase() }

    // 1. Sherpa-ONNX transducer pack
    val encoders = paths.filter { leaf(it).endsWith(".onnx", true) && leaf(it).contains("encoder", true) }
    val decoders = paths.filter { leaf(it).endsWith(".onnx", true) && leaf(it).contains("decoder", true) }
    val joiners = paths.filter { leaf(it).endsWith(".onnx", true) && leaf(it).contains("joiner", true) }
    val tokens = paths.firstOrNull { leaf(it).equals("tokens.txt", true) }
    if (encoders.isNotEmpty() && decoders.isNotEmpty() && joiners.isNotEmpty() && tokens != null) {
        val enc = encoders.firstOrNull { leaf(it).contains(".int8.onnx", true) } ?: encoders.first()
        val dec = decoders.firstOrNull { leaf(it).contains(".int8.onnx", true) } ?: decoders.first()
        val joi = joiners.firstOrNull { leaf(it).contains(".int8.onnx", true) } ?: joiners.first()
        ep.put("encoder", enc)
        ep.put("decoder", dec)
        ep.put("joiner", joi)
        ep.put("tokens", tokens)
        return Triple("SHERPA_ONNX", "STT", ep)
    }

    // 2. EPContext Inpaint pack
    val inpaintTe = paths.firstOrNull { lowerMap[it] == "text_encoder_npu/model.onnx" }
    val inpaintVaeEnc = paths.firstOrNull { lowerMap[it] == "vae_encoder_npu/model.onnx" }
    val inpaintUnet = paths.firstOrNull { lowerMap[it] == "unet/model.onnx" }
    val inpaintVaeDec = paths.firstOrNull { lowerMap[it] == "vae_decoder_npu/model.onnx" }
    if (inpaintTe != null && inpaintVaeEnc != null && inpaintUnet != null && inpaintVaeDec != null) {
        ep.put("text_encoder", inpaintTe)
        ep.put("vae_encoder", inpaintVaeEnc)
        ep.put("unet", inpaintUnet)
        ep.put("vae_decoder", inpaintVaeDec)
        return Triple("EPCONTEXT_INPAINT", "IMAGE_EDIT", ep)
    }

    // 3. QNN Diffusion pack
    val qnnTe = paths.firstOrNull { leaf(it).endsWith(".bin", true) && leaf(it).contains("text_encoder", true) }
    val qnnUnet = paths.firstOrNull { leaf(it).endsWith(".bin", true) && leaf(it).contains("unet", true) }
    val qnnVae = paths.firstOrNull {
        leaf(it).endsWith(".bin", true) && leaf(it).contains("vae", true) && !leaf(it).contains("encoder", true)
    }
    if (qnnTe != null && qnnUnet != null && qnnVae != null) {
        ep.put("text_encoder", qnnTe)
        ep.put("unet", qnnUnet)
        ep.put("vae", qnnVae)
        return Triple("QNN", "TEXT_TO_IMAGE", ep)
    }

    // 4. Phonon TTS pack
    val flowLm = paths.firstOrNull { leaf(it).equals("flow_lm.onnx", true) }
    val mimi = paths.firstOrNull { leaf(it).equals("mimi_decoder.onnx", true) }
    if (flowLm != null && mimi != null) {
        ep.put("flow_lm", flowLm)
        ep.put("mimi_decoder", mimi)
        paths.firstOrNull { leaf(it).equals("tokenizer.json", true) }?.let { ep.put("tokenizer", it) }
        paths.firstOrNull { it.endsWith(".safetensors", true) }?.let { ep.put("default_voice", it) }
        return Triple("PHONON_ONNX", "TTS", ep)
    }

    // 5. Piper TTS pack (.onnx + .onnx.json / .json)
    val piperOnnx = paths.firstOrNull { leaf(it).endsWith(".onnx", true) }
    val piperConfig = paths.firstOrNull { leaf(it).endsWith(".onnx.json", true) }
    if (piperOnnx != null && piperConfig != null) {
        ep.put("model", piperOnnx)
        ep.put("config", piperConfig)
        return Triple("PIPER", "TTS", ep)
    }

    // 6. GGUF + optional mmproj / draft
    val ggufs = paths.filter { leaf(it).endsWith(".gguf", true) }
    if (ggufs.isNotEmpty()) {
        val mtpRegex = Regex("""(?i)(^|[-_.])(mtp|dflash2?)([-_.]|$)""")
        val mmproj = ggufs.firstOrNull { leaf(it).contains("mmproj", true) }
        val draft = ggufs.firstOrNull { !leaf(it).contains("mmproj", true) && mtpRegex.containsMatchIn(leaf(it)) }
        val weights = ggufs.firstOrNull { it != mmproj && it != draft } ?: ggufs.first()
        ep.put("weights", weights)
        mmproj?.let { ep.put("mmproj", it) }
        draft?.let { ep.put("draft", it) }
        return Triple("LLAMA_CPP", null, ep)
    }

    // 7. Single primary fallback weight
    paths.firstOrNull {
        val l = leaf(it).lowercase()
        l.endsWith(".litertlm") || l.endsWith(".tflite") || l.endsWith(".bin") || l.endsWith(".onnx")
    }?.let { ep.put("model", it) }
    return Triple(null, null, ep)
}

internal fun manifestEntryPointPaths(manifestJson: String?): List<String> {
    if (manifestJson.isNullOrBlank()) return emptyList()
    val points = runCatching { JSONObject(manifestJson).optJSONObject("entry_points") }.getOrNull() ?: return emptyList()
    val paths = mutableListOf<String>()
    val keys = points.keys()
    while (keys.hasNext()) {
        val value = points.optString(keys.next())
        if (value.isNotBlank() && !value.startsWith("https://") && !value.startsWith("http://")) {
            paths += value
        }
    }
    return paths
}

internal fun archivePackReady(
    targetDir: DocumentFile,
    manifestJson: String?,
    storedBytes: (DocumentFile) -> Long,
): Boolean {
    val paths = manifestEntryPointPaths(manifestJson)
    if (paths.isEmpty()) return false
    return paths.all { path ->
        val doc = ModelDownloadWorker.findNestedDocumentFile(targetDir, path)
        doc != null && storedBytes(doc) > 0L
    }
}

internal fun unpackTarBz2(
    archive: DocumentFile,
    targetDir: DocumentFile,
    openInputStream: (DocumentFile) -> InputStream?,
    createTargetFile: (DocumentFile, String) -> DocumentFile?,
    openOutputStream: (DocumentFile) -> OutputStream?,
): List<String> = TarBz2Extract.extract(
    open = {
        openInputStream(archive) ?: throw IOException("Could not read ${archive.name}")
    },
    write = { relativePath, source ->
        val slash = relativePath.lastIndexOf('/')
        val parent = if (slash >= 0) {
            ModelDownloadWorker.getOrCreateSubdirectory(targetDir, relativePath.substring(0, slash))
                ?: throw IOException("Could not create a folder for $relativePath")
        } else {
            targetDir
        }
        val name = if (slash >= 0) relativePath.substring(slash + 1) else relativePath
        parent.findFile(name)?.delete()
        val file = createTargetFile(parent, name) ?: throw IOException("Could not create $relativePath")
        val out = openOutputStream(file) ?: throw IOException("Could not write $relativePath")
        out.use { source.copyTo(it) }
    },
)

internal fun storedByteCount(statSize: Long, reportedLength: Long): Long {
    if (statSize > 0L) return statSize
    if (reportedLength > 0L) return reportedLength
    return 0L
}

/**
 * A file already in the folder is finished only when its size reaches the expected size.
 * An unknown size counts as finished only when a manifest was written for it.
 */
internal fun weightIsComplete(stored: Long, expected: Long, hasManifest: Boolean = false): Boolean {
    if (stored <= 0L) return false
    if (expected > 0L) return stored >= expected
    return hasManifest
}

/** -1 when [stored] already covers [expectedSize]. */
internal fun resumeFromByte(stored: Long, expectedSize: Long): Long {
    if (stored <= 0L) return 0L
    if (expectedSize > 0L && stored >= expectedSize) return -1L
    return stored
}

internal fun contentRangeTotal(header: String?): Long {
    if (header.isNullOrBlank()) return -1L
    val slash = header.lastIndexOf('/')
    if (slash < 0 || slash >= header.lastIndex) return -1L
    val total = header.substring(slash + 1).trim()
    if (total == "*") return -1L
    return total.toLongOrNull()?.takeIf { it > 0L } ?: -1L
}

/** Sees each redirect hop, including Hugging Face `X-Linked-Size` on the 302. */
internal class DownloadSizeCapture : okhttp3.Interceptor {
    @Volatile var linkedBytes: Long = -1L

    @Volatile var contentBytes: Long = -1L

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val response = chain.proceed(chain.request())
        val linked = response.header("X-Linked-Size")?.toLongOrNull() ?: -1L
        if (linked > linkedBytes) linkedBytes = linked
        if (response.code == 200 || response.code == 206) {
            val length = response.header("Content-Length")?.toLongOrNull() ?: -1L
            if (length > contentBytes) contentBytes = length
        }
        return response
    }

    fun best(): Long = maxOf(linkedBytes, contentBytes)
}

internal fun bestObservedTotal(httpTotal: Long, captured: Long): Long {
    if (httpTotal > 0L) return httpTotal
    if (captured > 0L) return captured
    return -1L
}

/**
 * Whole-download length. Declared file sizes and the catalog size win when every part is known.
 * Otherwise the bytes already stored plus this response's length is the total so far.
 */
internal fun packageReportedTotal(
    entrySizes: List<Long>,
    index: Int,
    httpTotal: Long,
    expectedTotal: Long,
    completedBytes: Long,
): Long {
    val sizes = entrySizes.map { it.coerceAtLeast(0L) }
    if (sizes.isNotEmpty() && sizes.all { it > 0L }) return sizes.sum()
    if (expectedTotal > 0L) return expectedTotal
    val current = when {
        index in sizes.indices && sizes[index] > 0L -> sizes[index]
        httpTotal > 0L -> httpTotal
        else -> 0L
    }
    if (sizes.size <= 1) return current
    val knownOthers = sizes.foldIndexed(0L) { i, acc, size ->
        if (i == index || size <= 0L) acc else acc + size
    }
    val finished = maxOf(completedBytes.coerceAtLeast(0L), knownOthers)
    return if (current > 0L || finished > 0L) finished + current else 0L
}

internal fun httpDownloadTotal(from: Long, code: Int, contentLength: Long, contentRange: String?): Long {
    val ranged = contentRangeTotal(contentRange)
    if (code == 206 && ranged > 0L) return ranged
    if (code == 206 && contentLength > 0L) return from + contentLength
    if (code == 200 && contentLength > 0L) return contentLength
    return -1L
}

internal fun resolvedDownloadTotal(httpTotal: Long, expectedTotal: Long): Long {
    if (httpTotal > 0L) return httpTotal
    if (expectedTotal > 0L) return expectedTotal
    return 0L
}

/**
 * A 416 on a resume that starts at [from] is the end of the object only when that can be proved.
 * The stored prefix already covers a known [expectedSize], or Content-Range names a total equal to the
 * bytes on disk and the catalog size is unknown. A 416 with no length is not proof: the partial stays.
 */
internal fun rangeUnsatisfiedMeansComplete(from: Long, contentRange: String?, expectedSize: Long = 0L): Boolean {
    if (from <= 0L) return false
    if (expectedSize > 0L && from >= expectedSize) return true
    val total = contentRangeTotal(contentRange)
    return expectedSize <= 0L && total > 0L && from >= total
}

/** A 200 answer to a Range request is the whole file, so the saved prefix can be skipped instead of deleted. */
internal fun rangeWasIgnored(from: Long, code: Int, contentLength: Long): Boolean {
    if (from <= 0L || code != 200) return false
    if (contentLength in 1 until from) return false
    return true
}
