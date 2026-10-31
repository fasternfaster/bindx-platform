package org.bindx.runtime.telemetry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Rolling non-volatile telemetry logger writing events to `context.filesDir/telemetry/battery_lifecycle.jsonl`.
 *
 * SPRINT_24 Task 2:
 * Maximum file size is capped at 2 MB. When reaching this limit, the oldest ~50% of lines are pruned
 * to preserve a circular window of events across process restarts and reboots.
 */
class BatteryLifecycleTelemetryLogger(
    private val telemetryDir: File,
    private val maxBytes: Long = MAX_FILE_SIZE_BYTES,
) {
    companion object {
        private const val TAG = "BatteryLifecycleTel"
        const val TELEMETRY_DIR_NAME = "telemetry"
        const val TELEMETRY_FILE_NAME = "battery_lifecycle.jsonl"
        const val MAX_FILE_SIZE_BYTES = 2L * 1024L * 1024L // 2 MB

        // Event Types
        const val EVENT_KEEP_WARM_ENTER = "KEEP_WARM_ENTER"
        const val EVENT_KEEP_WARM_EXIT = "KEEP_WARM_EXIT"
        const val EVENT_WAKE_LOCK_ACQUIRE = "WAKE_LOCK_ACQUIRE"
        const val EVENT_WAKE_LOCK_RELEASE = "WAKE_LOCK_RELEASE"
        const val EVENT_TRIM_MEMORY = "TRIM_MEMORY"
        const val EVENT_LOW_MEMORY = "LOW_MEMORY"
        const val EVENT_BATTERY_CHANGED = "BATTERY_CHANGED"

        private val ISO_DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        @Volatile
        private var defaultInstance: BatteryLifecycleTelemetryLogger? = null

        fun getInstance(context: Context): BatteryLifecycleTelemetryLogger {
            return defaultInstance ?: synchronized(this) {
                defaultInstance ?: run {
                    val baseDir = try {
                        val dir = context.filesDir
                        if (dir != null && dir.path.isNotEmpty()) dir else File(System.getProperty("java.io.tmpdir", "."), "bindx_telemetry")
                    } catch (_: Throwable) {
                        File(System.getProperty("java.io.tmpdir", "."), "bindx_telemetry")
                    }
                    BatteryLifecycleTelemetryLogger(
                        File(baseDir, TELEMETRY_DIR_NAME),
                    ).also { defaultInstance = it }
                }
            }
        }
    }

    private val executor = Executors.newSingleThreadExecutor()
    val logFile = File(telemetryDir, TELEMETRY_FILE_NAME)

    init {
        if (!telemetryDir.exists()) {
            telemetryDir.mkdirs()
        }
    }

    /**
     * Records a telemetry event as a JSON line into the circular telemetry file.
     */
    fun logEvent(
        eventType: String,
        details: Map<String, Any?> = emptyMap(),
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val payload = JSONObject().apply {
            put("timestamp", synchronized(ISO_DATE_FORMAT) { ISO_DATE_FORMAT.format(Date(timestampMs)) })
            put("timestamp_ms", timestampMs)
            put("event", eventType)
            val detailsObj = JSONObject()
            for ((k, v) in details) {
                if (v != null) {
                    detailsObj.put(k, v)
                }
            }
            put("details", detailsObj)
        }
        val line = payload.toString() + "\n"

        executor.execute {
            writeLineSync(line)
        }
    }

    /**
     * Synchronously writes a line and handles rollover when the file exceeds maxBytes.
     */
    @Synchronized
    fun writeLineSync(line: String) {
        try {
            if (!telemetryDir.exists()) {
                telemetryDir.mkdirs()
            }
            if (logFile.exists() && logFile.length() + line.toByteArray(Charsets.UTF_8).size > maxBytes) {
                pruneOldestEntriesSync()
            }
            logFile.appendText(line, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing telemetry line: ${e.message}")
        }
    }

    /**
     * Prunes the first ~half of the lines from the file to keep within budget.
     */
    @Synchronized
    fun pruneOldestEntriesSync() {
        try {
            if (!logFile.exists() || logFile.length() == 0L) return
            val lines = logFile.readLines(Charsets.UTF_8)
            if (lines.size <= 1) {
                logFile.delete()
                return
            }
            val retainCount = lines.size / 2
            val retainedLines = lines.takeLast(retainCount)
            val tempFile = File(telemetryDir, "$TELEMETRY_FILE_NAME.tmp")
            tempFile.printWriter(Charsets.UTF_8).use { out ->
                for (l in retainedLines) {
                    out.println(l)
                }
            }
            if (tempFile.exists()) {
                if (logFile.exists()) logFile.delete()
                tempFile.renameTo(logFile)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed pruning telemetry buffer: ${e.message}")
        }
    }

    // --- Specialized event helper functions ---

    fun logKeepWarmEnter(
        policy: String,
        modelId: String?,
        residents: List<String>,
        availMemBytes: Long? = null,
        thresholdBytes: Long? = null,
    ) {
        logEvent(
            EVENT_KEEP_WARM_ENTER,
            mapOf(
                "policy" to policy,
                "model_id" to modelId,
                "residents" to residents.joinToString(","),
                "avail_mem_mb" to availMemBytes?.let { it shr 20 },
                "threshold_mb" to thresholdBytes?.let { it shr 20 },
            ),
        )
    }

    fun logKeepWarmExit(
        reason: String,
        unloadedKinds: List<String> = emptyList(),
        keptKinds: List<String> = emptyList(),
        availMemBytes: Long? = null,
        thresholdBytes: Long? = null,
    ) {
        logEvent(
            EVENT_KEEP_WARM_EXIT,
            mapOf(
                "reason" to reason,
                "unloaded" to unloadedKinds.joinToString(","),
                "kept" to keptKinds.joinToString(","),
                "avail_mem_mb" to availMemBytes?.let { it shr 20 },
                "threshold_mb" to thresholdBytes?.let { it shr 20 },
            ),
        )
    }

    fun logWakeLockAcquire(tag: String, caller: String?) {
        logEvent(
            EVENT_WAKE_LOCK_ACQUIRE,
            mapOf(
                "tag" to tag,
                "caller" to caller,
            ),
        )
    }

    fun logWakeLockRelease(tag: String, caller: String?, heldDurationMs: Long) {
        logEvent(
            EVENT_WAKE_LOCK_RELEASE,
            mapOf(
                "tag" to tag,
                "caller" to caller,
                "held_duration_ms" to heldDurationMs,
            ),
        )
    }

    fun logTrimMemory(level: Int, availBytes: Long? = null, thresholdBytes: Long? = null, lowMemory: Boolean? = null) {
        logEvent(
            EVENT_TRIM_MEMORY,
            mapOf(
                "level" to level,
                "avail_mem_mb" to availBytes?.let { it shr 20 },
                "threshold_mb" to thresholdBytes?.let { it shr 20 },
                "low_memory" to lowMemory,
            ),
        )
    }

    fun logLowMemory(availBytes: Long, thresholdBytes: Long, lowMemory: Boolean, ignored: Boolean) {
        logEvent(
            EVENT_LOW_MEMORY,
            mapOf(
                "avail_mem_mb" to (availBytes shr 20),
                "threshold_mb" to (thresholdBytes shr 20),
                "low_memory" to lowMemory,
                "ignored" to ignored,
            ),
        )
    }

    fun logBatteryChanged(levelPercent: Int, isPlugged: Boolean, status: Int, health: Int) {
        logEvent(
            EVENT_BATTERY_CHANGED,
            mapOf(
                "level_percent" to levelPercent,
                "plugged" to isPlugged,
                "status" to status,
                "health" to health,
            ),
        )
    }

    /**
     * Registers a broadcast receiver for battery status changes on the given context.
     * Returns the receiver so caller can unregister if needed.
     */
    fun registerBatteryMonitor(context: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            private var lastLevel = -1
            private var lastPlugged: Boolean? = null

            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_BATTERY_CHANGED) {
                    return
                }
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                val health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)

                val levelPercent = if (level >= 0 && scale > 0) (level * 100) / scale else level

                // Log whenever level or plugged state transitions
                if (levelPercent != lastLevel || plugged != lastPlugged) {
                    lastLevel = levelPercent
                    lastPlugged = plugged
                    logBatteryChanged(levelPercent, plugged, status, health)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        context.registerReceiver(receiver, filter)
        return receiver
    }
}
