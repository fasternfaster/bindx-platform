package org.bindx.runtime.engine

/**
 * Whether llama.cpp (GGUF) has a GPU to offload to on this phone: the Adreno OpenCL device
 * registered by libbindx_llama. Asked once per process, no kernel compile. Null/false on the
 * x86_64 emulator, on a phone without a vendor libOpenCL.so, and in JVM unit tests.
 */
object LlamaGpuSupport {
    private val device: String? by lazy {
        try {
            LlamaEngine.gpuDeviceNameNative()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    fun deviceName(): String? = device

    fun isAvailable(): Boolean = device != null

    /** Label for the tuning card, e.g. "GPUOpenCL (Adreno (TM) 830)". */
    fun deviceLabel(): String = device ?: "none"

    /**
     * Where the OpenCL program-binary cache lives. It is under `filesDir`, never `cacheDir`:
     * Android evicts `cacheDir` under storage pressure, and rebuilding the kernels costs seconds
     * of every GPU load.
     */
    fun kernelCacheDir(filesDir: java.io.File): java.io.File = java.io.File(filesDir, "opencl-kernel-cache")
}
