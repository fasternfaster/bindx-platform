package org.bindx.manager.downloader

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A download the user paused. It outlives the worker so the percent stays on screen. */
data class PausedDownload(
    val modelId: String,
    val name: String,
    val percent: Int,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
)

/**
 * Pause or cancel for a running model download. Set the choice before cancelling the work.
 * [clear] drops only that in-flight choice. A paused record stays until resume or cancel.
 */
object DownloadControl {
    private const val PREFS = "model_manager_prefs"
    private const val KEY = "paused_downloads"

    private val pauseRequested = ConcurrentHashMap.newKeySet<String>()
    private val paused = LinkedHashMap<String, PausedDownload>()
    private val tick = MutableStateFlow(0)
    private val lock = Any()
    private var loaded = false

    val updates: StateFlow<Int> = tick

    fun requestPause(modelId: String) {
        if (modelId.isNotBlank()) pauseRequested.add(modelId)
    }

    fun requestCancel(modelId: String) {
        pauseRequested.remove(modelId)
    }

    fun isPause(modelId: String): Boolean = modelId in pauseRequested

    fun clear(modelId: String) {
        pauseRequested.remove(modelId)
    }

    fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loaded) return
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null).orEmpty()
            decodePausedDownloads(raw).forEach { paused[it.modelId] = it }
            loaded = true
        }
        tick.value = tick.value + 1
    }

    fun markPaused(
        context: Context,
        modelId: String,
        name: String,
        percent: Int,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 0L,
    ) {
        if (modelId.isBlank()) return
        ensureLoaded(context)
        val shown = percent.coerceIn(0, 100)
        val label = name.ifBlank { modelId }
        synchronized(lock) {
            paused.remove(modelId)
            paused[modelId] = PausedDownload(
                modelId,
                label,
                shown,
                downloadedBytes.coerceAtLeast(0L),
                totalBytes.coerceAtLeast(0L),
            )
            persistLocked(context)
        }
        tick.value = tick.value + 1
    }

    fun forgetPaused(context: Context, modelId: String) {
        if (modelId.isBlank()) return
        ensureLoaded(context)
        synchronized(lock) {
            paused.remove(modelId)
            persistLocked(context)
        }
        DownloadStatusNotifier.cancelLegacy(context, modelId)
        tick.value = tick.value + 1
    }

    fun pausedOf(modelId: String): PausedDownload? = synchronized(lock) { paused[modelId] }

    fun pausedList(): List<PausedDownload> = synchronized(lock) { paused.values.toList() }

    /** Deletes `*.partial` left in the model folder after a paused download is cancelled. */
    fun deletePartialFiles(context: Context, treeUri: Uri?, modelId: String) {
        if (treeUri == null || modelId.isBlank()) return
        try {
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return
            val dir = root.findFile(modelId) ?: return
            for (file in dir.listFiles()) {
                val name = file.name ?: continue
                if (name.endsWith(".partial", ignoreCase = true)) file.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun persistLocked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, encodePausedDownloads(paused.values.toList()))
            .apply()
    }
}

internal fun formatByteCount(bytes: Long): String {
    if (bytes < 0L) return ""
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format(java.util.Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(java.util.Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

internal fun formatDownloadSizes(downloaded: Long, total: Long): String {
    if (total > 0L) return "${formatByteCount(downloaded.coerceAtLeast(0L))} / ${formatByteCount(total)}"
    if (downloaded > 0L) return formatByteCount(downloaded)
    return ""
}

/** A real file length wins. A missing or tiny reported length falls back to the catalog size. */
internal fun preferDownloadTotal(reported: Long, expected: Long): Long {
    if (reported >= 1024L * 1024L) return reported
    if (expected > 0L) return expected
    return reported.coerceAtLeast(0L)
}

/** Green progress accent shared by the shade notification. Compose bars use the same hex. */
internal const val DOWNLOAD_PROGRESS_COLOR = 0xFF00E676.toInt()

internal data class DownloadStatusText(val label: String, val sizes: String)

/** Label plus the downloaded/total size. "Starting" until bytes or percent move. */
internal fun downloadStatusText(
    paused: Boolean,
    percent: Int,
    downloadedBytes: Long,
    totalBytes: Long,
): DownloadStatusText {
    val shown = percent.coerceIn(0, 100)
    val moving = downloadedBytes > 0L || shown > 0
    val label = when {
        paused -> "Paused $shown%"
        !moving -> "Starting"
        else -> "Downloading $shown%"
    }
    return DownloadStatusText(label, formatDownloadSizes(downloadedBytes, totalBytes))
}

/** One row: "Downloading 42% 323.5 MB / 770.2 MB". */
internal fun downloadStatusLine(
    paused: Boolean,
    percent: Int,
    downloadedBytes: Long,
    totalBytes: Long,
): String {
    val text = downloadStatusText(paused, percent, downloadedBytes, totalBytes)
    return if (text.sizes.isBlank()) text.label else "${text.label} ${text.sizes}"
}

internal fun encodePausedDownloads(items: Collection<PausedDownload>): String {
    val arr = JSONArray()
    items.forEach { item ->
        arr.put(
            JSONObject().apply {
                put("id", item.modelId)
                put("name", item.name)
                put("percent", item.percent)
                put("downloaded", item.downloadedBytes)
                put("total", item.totalBytes)
            },
        )
    }
    return arr.toString()
}

internal fun decodePausedDownloads(raw: String): List<PausedDownload> {
    if (raw.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(raw)
        buildList {
            for (index in 0 until arr.length()) {
                val obj = arr.optJSONObject(index) ?: continue
                val id = obj.optString("id")
                if (id.isBlank()) continue
                add(
                    PausedDownload(
                        modelId = id,
                        name = obj.optString("name").ifBlank { id },
                        percent = obj.optInt("percent").coerceIn(0, 100),
                        downloadedBytes = obj.optLong("downloaded").coerceAtLeast(0L),
                        totalBytes = obj.optLong("total").coerceAtLeast(0L),
                    ),
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}
