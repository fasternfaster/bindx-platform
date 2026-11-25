package org.bindx.runtime.engine

import android.content.Context
import android.os.Build

/**
 * Whether llama.cpp (GGUF) has a GPU to offload to on this phone: the Adreno OpenCL device
 * registered by libbindx_llama. Asked once per process (and persisted per OS build fingerprint),
 * no kernel compile. Null/false on the x86_64 emulator, on a phone without a vendor libOpenCL.so,
 * and in JVM unit tests.
 */
object LlamaGpuSupport {
    private const val PREFS_NAME = "bindx_gpu_caps"
    private const val NONE_SENTINEL = "__none__"

    @Volatile
    private var cachedResolved = false

    @Volatile
    private var cachedDevice: String? = null

    private val device: String? by lazy {
        probeNative()
    }

    private fun probeNative(): String? = try {
        LlamaEngine.gpuDeviceNameNative()
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    fun deviceName(): String? = if (cachedResolved) cachedDevice else device

    fun isAvailable(): Boolean = deviceName() != null

    /**
     * Persisted check for catalog builds so listing models on a daemon cold start does not
     * load `libbindx_llama.so` or probe OpenCL when this OS fingerprint has already been probed.
     */
    fun isAvailable(context: Context): Boolean {
        if (cachedResolved) return cachedDevice != null
        val key = "${Build.FINGERPRINT}|${Build.VERSION.SDK_INT}"
        val prefs = runCatching { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        val stored = prefs?.getString(key, null)
        if (stored != null) {
            cachedDevice = stored.takeUnless { it == NONE_SENTINEL }
            cachedResolved = true
            return cachedDevice != null
        }
        val probed = device
        cachedDevice = probed
        cachedResolved = true
        prefs?.edit()?.putString(key, probed ?: NONE_SENTINEL)?.apply()
        return probed != null
    }

    /** Label for the tuning card, e.g. "GPUOpenCL (Adreno (TM) 830)". */
    fun deviceLabel(): String = deviceName() ?: "none"

    /**
     * Where the OpenCL program-binary cache lives. It is under `filesDir`, never `cacheDir`:
     * Android evicts `cacheDir` under storage pressure, and rebuilding the kernels costs seconds
     * of every GPU load.
     */
    fun kernelCacheDir(filesDir: java.io.File): java.io.File = java.io.File(filesDir, "opencl-kernel-cache")
}
