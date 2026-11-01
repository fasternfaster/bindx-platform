package org.bindx.runtime.engine.worker

import android.util.Log
import java.io.File
import org.json.JSONObject

/**
 * Per-turn peak memory of `:inference_worker` for [org.bindx.core.InferenceStats.peakRssKb] (ENG-13.4).
 *
 * [begin] writes `5` to `/proc/self/clear_refs`, which sets this process's `VmHWM` to its current RSS
 * (Linux 4.0+). [end] reads `VmHWM` from `/proc/self/status`. The value is the peak resident set of the
 * worker during the turn: weights already resident plus whatever the turn (and a cold load) added.
 * It counts anonymous, file-backed (mapped weights) and shared pages; GPU / NPU driver memory that is not
 * mapped into the process is not in it. When the reset fails the turn reports 0 (not measured), never the
 * process-lifetime peak. Turns run one at a time in the worker; a streaming audio session that overlaps a
 * turn shares the same process peak.
 */
internal class WorkerPeakRss(
    private val clearRefs: File = File("/proc/self/clear_refs"),
    private val status: File = File("/proc/self/status"),
) {
    @Volatile
    private var measuring = false

    /** Reset the peak right before the turn runs. */
    fun begin() {
        measuring = try {
            clearRefs.writeText("5")
            true
        } catch (e: Exception) {
            Log.e(TAG, "PEAK_RSS_RESET_FAILED ${e.message}")
            false
        }
    }

    /** Peak since [begin] in KiB, or 0 when the reset failed or VmHWM is missing. */
    fun end(): Long {
        if (!measuring) return 0L
        measuring = false
        val text = try {
            status.readText()
        } catch (e: Exception) {
            Log.e(TAG, "PEAK_RSS_READ_FAILED ${e.message}")
            return 0L
        }
        val kb = statusKb(text, "VmHWM")
        if (kb <= 0L) Log.e(TAG, "PEAK_RSS_READ_FAILED no VmHWM")
        return kb
    }

    /** [auditJson] with [AUDIT_KEY] added. */
    fun stamp(auditJson: String): String {
        val kb = end()
        Log.i(TAG, "PEAK_RSS hwmKb=$kb")
        return try {
            JSONObject(auditJson).put(AUDIT_KEY, kb).toString()
        } catch (e: Exception) {
            Log.e(TAG, "PEAK_RSS_STAMP_FAILED ${e.message}")
            auditJson
        }
    }

    companion object {
        private const val TAG = "WorkerPeakRss"
        const val AUDIT_KEY = "peakRssKb"

        /** `Key:   123 kB` from a `/proc/<pid>/status` body, in KiB; 0 when absent. */
        fun statusKb(status: String, key: String): Long = status.lineSequence()
            .firstOrNull { it.startsWith("$key:") }
            ?.substringAfter(':')
            ?.trim()
            ?.substringBefore(' ')
            ?.toLongOrNull()
            ?: 0L
    }
}
