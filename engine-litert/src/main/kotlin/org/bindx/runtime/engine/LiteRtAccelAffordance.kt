package org.bindx.runtime.engine

import android.content.Context

/**
 * GPU/NPU load is allowed when the process is not in low-memory state and
 * available RAM covers the model file plus configured headroom margin.
 * File size alone does not force CPU.
 */
object LiteRtAccelAffordance {
    const val PREFS = "bindx_prefs"
    const val PREF_GPU_MARGIN_MB = "litert_gpu_margin_mb"

    /** Presets for GPU headroom margin in megabytes */
    val MARGIN_OPTIONS = listOf(0, 100, 250, 500)

    /** Default headroom margin: 100 MiB (ENG-01.3.4) */
    const val DEFAULT_MARGIN_MB: Int = 100

    /** Peak GPU/NPU load needs weights plus workspace beyond the file size. Default fallback 500 MiB. */
    const val MARGIN_BYTES: Long = 500L * 1024 * 1024

    fun getMarginBytes(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mb = prefs.getInt(PREF_GPU_MARGIN_MB, DEFAULT_MARGIN_MB)
        return mb.toLong() * 1024L * 1024L
    }

    fun getMarginMb(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt(PREF_GPU_MARGIN_MB, DEFAULT_MARGIN_MB)
    }

    fun setMarginMb(context: Context, marginMb: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putInt(PREF_GPU_MARGIN_MB, marginMb.coerceAtLeast(0)).apply()
    }

    fun allowed(
        lowMemory: Boolean,
        availMem: Long,
        modelSizeBytes: Long,
        marginBytes: Long = MARGIN_BYTES,
    ): Boolean {
        if (lowMemory) return false
        return availMem >= modelSizeBytes + marginBytes
    }
}
