package org.bindx.runtime.engine

import android.util.Log

/**
 * Debug-build wall clock for the stages of one turn. Each [mark] records the time since the
 * previous mark; [log] writes one `BindXStageTiming` line. Release builds record nothing.
 */
class StageTimer(
    private val label: String,
    private val enabled: Boolean = org.bindx.runtime.BuildConfig.DEBUG,
) {
    private val start = System.nanoTime()
    private var last = start
    private val marks = ArrayList<Pair<String, Long>>()

    fun mark(stage: String) {
        if (!enabled) return
        val now = System.nanoTime()
        marks += stage to (now - last) / 1_000_000
        last = now
    }

    /** Absolute duration, not a delta. Used for pipeline stage times such as `unet_load`. */
    fun record(stage: String, millis: Long) {
        if (!enabled) return
        marks += stage to millis
    }

    fun log() {
        if (!enabled) return
        val total = (last - start) / 1_000_000
        Log.i(TAG, "$label total=${total}ms " + marks.joinToString(" ") { "${it.first}=${it.second}" })
    }

    private companion object {
        const val TAG = "BindXStageTiming"
    }
}
