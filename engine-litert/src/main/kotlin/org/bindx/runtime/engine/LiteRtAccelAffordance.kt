package org.bindx.runtime.engine

import android.content.Context

/**
 * GPU/NPU load is attempted when Android does not report low memory.
 * Weight-file size does not force CPU. The headroom margin is recorded for
 * diagnostics and is not a skip threshold.
 */
object LiteRtAccelAffordance {
    const val PREFS = "bindx_prefs"
    const val PREF_GPU_MARGIN_MB = "litert_gpu_margin_mb"

    /** Presets for GPU headroom margin in megabytes */
    val MARGIN_OPTIONS = listOf(0, 100, 250, 500)

    /** Default headroom margin: 100 MiB (ENG-01.3.4) */
    const val DEFAULT_MARGIN_MB: Int = 100

    /** Recorded headroom preset. It does not skip a GPU or NPU attempt. */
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

    /**
     * GPU and NPU are attempted unless Android already reports [lowMemory].
     * [availMem], [modelSizeBytes], and [marginBytes] are logged by the caller.
     * They do not decide the attempt.
     */
    fun allowed(
        lowMemory: Boolean,
        @Suppress("UNUSED_PARAMETER") availMem: Long,
        @Suppress("UNUSED_PARAMETER") modelSizeBytes: Long,
        @Suppress("UNUSED_PARAMETER") marginBytes: Long = MARGIN_BYTES,
    ): Boolean = !lowMemory
}
