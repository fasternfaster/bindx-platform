package org.bindx.runtime.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.system.Os
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import org.bindx.runtime.storage.SafPackAccessor
import org.json.JSONObject

class QnnEngine(
    private val context: Context? = null,
) : InferenceEngine {
    companion object {
        private const val TAG = "QnnEngine"
        private var isNativeLoaded = false

        /**
         * Resolves search paths for FastRPC (ADSP_LIBRARY_PATH) so Qualcomm's libcdsprpc.so
         * can locate Hexagon skel files (e.g. libQnnHtpV79Skel.so) on the DSP.
         *
         * Priority order:
         * 1. App's nativeLibraryDir
         * 2. System & vendor DSP driver paths (/vendor/lib64/rfs/dsp/snap, /vendor/lib64/snap, etc.)
         */
        fun resolveFastRpcSearchPaths(context: Context?): String {
            val paths = linkedSetOf<String>()

            // Staged QNN private libraries directory
            context?.getDir("qnn_libs", Context.MODE_PRIVATE)?.let { dir ->
                if (dir.exists() && dir.isDirectory) {
                    paths.add(dir.absolutePath)
                }
            }

            // 1. App native library directory
            context?.applicationInfo?.nativeLibraryDir?.let {
                val dir = File(it)
                if (dir.exists() && dir.isDirectory) {
                    paths.add(dir.absolutePath)
                }
            }

            // 2. System DSP and FastRPC paths
            // Directly targets existing Hexagon V79 driver on device (/vendor/lib64/rfs/dsp/snap/)
            val systemDspPaths =
                listOf(
                    "/vendor/lib64/rfs/dsp/snap",
                    "/vendor/lib64/snap",
                    "/vendor/lib64/hw/audio",
                    "/vendor/dsp/cdsp",
                    "/vendor/lib/rfsa/adsp",
                    "/system/lib/rfsa/adsp",
                    "/system/vendor/lib64/snap",
                    "/vendor/lib64",
                    "/system/lib64",
                )
            for (p in systemDspPaths) {
                val f = File(p)
                if (f.exists() && f.isDirectory) {
                    paths.add(p)
                }
            }

            // FastRPC ADSP_LIBRARY_PATH uses ';' delimiter
            val resolved = paths.joinToString(";")
            Log.i(TAG, "resolveFastRpcSearchPaths: $resolved")
            return resolved
        }

        fun stageQnnDspLibs(context: Context?): File? {
            if (context == null) return null
            try {
                val qnnDir = context.getDir("qnn_libs", Context.MODE_PRIVATE)

                // Purge any obsolete vendor libraries staged from older 2.20 attempts
                val obsolete = listOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV79Stub.so")
                for (name in obsolete) {
                    val f = File(qnnDir, name)
                    if (f.exists()) {
                        f.delete()
                        Log.i(TAG, "Removed obsolete staged library: ${f.name}")
                    }
                }

                // Stage bundled Hexagon DSP Skel binaries from assets
                val dspAssets = context.assets.list("qnn_dsp") ?: emptyArray()
                for (fName in dspAssets) {
                    val dst = File(qnnDir, fName)
                    try {
                        context.assets.open("qnn_dsp/$fName").use { input ->
                            val assetSize = input.available().toLong()
                            if (!dst.exists() || dst.length() != assetSize) {
                                dst.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                                dst.setReadable(true, false)
                                dst.setExecutable(true, false)
                                Log.i(TAG, "Staged bundled QNN DSP library: ${dst.absolutePath} (${dst.length()} bytes)")
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed staging DSP asset $fName: ${e.message}")
                    }
                }
                return qnnDir
            } catch (t: Throwable) {
                Log.w(TAG, "Error staging bundled QNN DSP libraries: ${t.message}", t)
                return null
            }
        }

        /**
         * Ensures that ADSP_LIBRARY_PATH is set in the environment BEFORE
         * libbindx_qnn.so or any Qualcomm QNN / FastRPC libraries are loaded,
         * preventing libcdsprpc.so from caching an empty or default search path.
         */
        @Synchronized
        fun ensureNativeLoaded(context: Context?) {
            if (isNativeLoaded) return
            try {
                stageQnnDspLibs(context)
                val fastRpcPaths = resolveFastRpcSearchPaths(context)
                if (fastRpcPaths.isNotEmpty()) {
                    try {
                        Os.setenv("ADSP_LIBRARY_PATH", fastRpcPaths, true)
                        Log.i(TAG, "Configured ADSP_LIBRARY_PATH environment variable: $fastRpcPaths")
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed to setenv ADSP_LIBRARY_PATH via Os.setenv", t)
                    }
                }
                System.loadLibrary("bindx_qnn")
                isNativeLoaded = true
                Log.i(TAG, "libbindx_qnn.so shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "libbindx_qnn.so not found or dependencies missing (host or non-Qualcomm device).", e)
                isNativeLoaded = false
            } catch (t: Throwable) {
                Log.w(TAG, "Unexpected error loading libbindx_qnn", t)
                isNativeLoaded = false
            }
        }
    }

    private var mockLoaded = false

    @Volatile
    private var diffusionDir: String? = null

    init {
        stageQnnDspLibs(context)
        ensureNativeLoaded(context)
        val libDir = context?.applicationInfo?.nativeLibraryDir
        if (libDir != null) {
            initEnvironment(libDir)
        }
    }

    fun isAvailable(): Boolean {
        stageQnnDspLibs(context)
        val libDir = context?.applicationInfo?.nativeLibraryDir
        if (libDir != null) {
            initEnvironment(libDir)
        }
        ensureNativeLoaded(context)
        if (!isNativeLoaded) return false
        return try {
            isBackendAvailableNative()
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        if (!isAvailable()) {
            mockLoaded = true
            return true
        }
        return try {
            val ok = loadModelNative(fd, fileSize, params.contextLength, params.threadCount)
            if (!ok) npuFault("Hexagon NPU initialize failed")
            true
        } catch (t: HardwareDelegateFault) {
            throw t
        } catch (t: Throwable) {
            npuFault("Hexagon NPU initialize failed", t)
        }
    }

    override fun streamInference(
        prompt: String,
        callback: TokenListener,
    ) {
        if (!isAvailable()) {
            val tokens = "QNN HTP NPU mock response for: $prompt".split(" ")
            for (t in tokens) {
                if (!callback.onToken("$t ")) break
            }
            return
        }
        try {
            streamInferenceNative(prompt, callback)
        } catch (t: HardwareDelegateFault) {
            throw t
        } catch (t: Throwable) {
            npuFault("Hexagon NPU generation failed", t)
        }
    }

    fun loadDiffusionModel(dirPath: String): Boolean {
        val key = runCatching { File(dirPath).canonicalPath }.getOrDefault(dirPath)
        if (isDiffusionResident() && diffusionDir == key) {
            Log.i(TAG, "diffusion already warm; skip reload dir=$key")
            return true
        }
        if (!isAvailable()) {
            mockLoaded = true
            diffusionDir = key
            return true
        }
        return try {
            val ok = loadDiffusionModelNative(dirPath)
            if (!ok) npuFault("Hexagon NPU diffusion initialize failed")
            diffusionDir = key
            true
        } catch (t: HardwareDelegateFault) {
            throw t
        } catch (t: Throwable) {
            npuFault("Hexagon NPU diffusion initialize failed", t)
        }
    }

    fun loadDiffusionModelFromUri(
        packUri: Uri,
        callerContext: Context,
    ): Boolean {
        val accessor = SafPackAccessor.fromUri(callerContext, packUri)
        accessor.resolveReadableFile("bindx.json")?.parentFile
            ?.takeIf { org.bindx.runtime.storage.ManifestPackGrouper.isQnnDiffusionPack(it) }
            ?.let { readableDir ->
                return loadDiffusionModel(readableDir.absolutePath)
            }
        val key = packUri.toString()
        if (isDiffusionResident() && diffusionDir == key) {
            Log.i(TAG, "diffusion already warm; skip reload uri=$key")
            return true
        }
        if (!isAvailable()) {
            mockLoaded = true
            diffusionDir = key
            return true
        }
        val metadataJson = accessor.readText("bindx.json")
            ?: npuFault("Missing bindx.json in $key")
        val entryPoints = runCatching { JSONObject(metadataJson).optJSONObject("entry_points") }.getOrNull()
            ?: npuFault("bindx.json has no entry_points in $key")

        var teName: String? = null
        var unetName: String? = null
        var vaeName: String? = null
        val keys = entryPoints.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = entryPoints.optString(k)
            if (!v.endsWith(".bin") || v.contains('/') || v.contains('\\')) continue
            val lk = k.lowercase(java.util.Locale.US)
            val lv = v.lowercase(java.util.Locale.US)
            when {
                lk == "text_encoder" || lv.contains("text_encoder") -> if (teName == null) teName = v
                lk == "unet" || lv.contains("unet") -> if (unetName == null) unetName = v
                lk == "vae" || (lv.contains("vae") && !lv.contains("encoder")) -> if (vaeName == null) vaeName = v
            }
        }
        if (teName == null || unetName == null || vaeName == null) {
            npuFault("bindx.json entry_points must name text_encoder, unet and vae .bin")
        }

        val tePfd = accessor.openFileDescriptor(teName)
            ?: npuFault("Could not open QNN stage $teName from $key")
        return tePfd.use { te ->
            val unetPfd = accessor.openFileDescriptor(unetName)
                ?: npuFault("Could not open QNN stage $unetName from $key")
            unetPfd.use { unet ->
                val vaePfd = accessor.openFileDescriptor(vaeName)
                    ?: npuFault("Could not open QNN stage $vaeName from $key")
                vaePfd.use { vae ->
                    try {
                        val ok = loadDiffusionModelFdsNative(key, metadataJson, te.fd, unet.fd, vae.fd)
                        if (!ok) npuFault("Hexagon NPU diffusion initialize failed")
                        diffusionDir = key
                        true
                    } catch (t: HardwareDelegateFault) {
                        throw t
                    } catch (t: Throwable) {
                        npuFault("Hexagon NPU diffusion initialize failed", t)
                    }
                }
            }
        }
    }

    fun generateImage(
        prompt: String,
        steps: Int = 15,
        seed: Long = 42L,
        cfgScale: Float = 7.5f,
        negativePrompt: String = "",
        inspectAllSteps: Boolean = false,
        progressListener: DiffusionProgressListener? = null,
    ): Bitmap? {
        if (!isAvailable()) {
            val width = 512
            val height = 512
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint =
                android.graphics.Paint().apply {
                    color = android.graphics.Color.WHITE
                    textSize = 28f
                }
            canvas.drawColor(android.graphics.Color.DKGRAY)
            canvas.drawText("QNN Mock SD: $prompt", 20f, 256f, paint)
            // Simulate sparse progress for UI development without NPU
            val total = steps.coerceAtLeast(1)
            val interval = maxOf(1, total / 5)
            for (s in 0 until total) {
                val wantPreview = inspectAllSteps || (s + 1) % interval == 0 || s == 0
                val preview =
                    if (wantPreview) {
                        val previewBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        val c = android.graphics.Canvas(previewBmp)
                        c.drawColor(android.graphics.Color.rgb(40 + s * 10, 40, 80))
                        c.drawText("preview ${s + 1}/$total", 20f, 256f, paint)
                        val buf = ByteArray(width * height * 4)
                        previewBmp.copyPixelsToBuffer(ByteBuffer.wrap(buf))
                        previewBmp.recycle()
                        buf
                    } else {
                        null
                    }
                if (progressListener?.onProgress(s, total, preview) == false) break
            }
            return bitmap
        }
        val debugLatentDumpPath =
            context?.takeIf { (it.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
                ?.cacheDir?.resolve("sd21-final-latent.f32")?.absolutePath
        val rgbaBytes = try {
            generateImageNative(prompt, steps, seed, cfgScale, negativePrompt, inspectAllSteps, progressListener, debugLatentDumpPath)
        } catch (t: HardwareDelegateFault) {
            throw t
        } catch (t: Throwable) {
            npuFault("Hexagon NPU generation failed", t)
        } ?: npuFault("Hexagon NPU generation failed")

        return try {
            val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgbaBytes))
            bitmap
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating bitmap from QNN rgba buffer: ${e.message}", e)
            null
        }
    }

    fun isDiffusionResident(): Boolean = try {
        isDiffusionResidentNative()
    } catch (_: UnsatisfiedLinkError) {
        mockLoaded
    }

    fun unloadDiffusionModel() {
        diffusionDir = null
        try {
            unloadDiffusionModelNative()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
        }
    }

    /** Drops the QNN text graph and leaves diffusion mapped. */
    fun unloadLlm() {
        try {
            unloadLlmNative()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
        }
    }

    override fun unload() {
        unloadDiffusionModel()
        try {
            unloadNative()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
        }
    }

    override fun isReady(): Boolean = try {
        isResidentNative() || isDiffusionResidentNative()
    } catch (_: UnsatisfiedLinkError) {
        mockLoaded
    }

    private fun npuFault(message: String, cause: Throwable? = null): Nothing {
        Log.e(TAG, "HARDWARE_DELEGATE_FAULT tier=NPU $message", cause)
        throw HardwareDelegateFault(AcceleratorTier.NPU, message, cause)
    }

    fun initEnvironment(nativeLibraryDir: String) {
        try {
            initEnvironmentNative(nativeLibraryDir)
        } catch (_: UnsatisfiedLinkError) {
            // Ignored in mock/host test mode
        }
    }

    private external fun initEnvironmentNative(nativeLibraryDir: String)

    private external fun isBackendAvailableNative(): Boolean

    private external fun loadModelNative(
        fd: Int,
        fileSize: Long,
        nCtx: Int,
        nThreads: Int,
    ): Boolean

    private external fun loadDiffusionModelNative(dirPath: String): Boolean

    private external fun loadDiffusionModelFdsNative(
        label: String,
        metadataJson: String,
        teFd: Int,
        unetFd: Int,
        vaeFd: Int,
    ): Boolean

    private external fun generateImageNative(
        prompt: String,
        steps: Int,
        seed: Long,
        cfgScale: Float,
        negativePrompt: String,
        inspectAllSteps: Boolean,
        progressListener: DiffusionProgressListener?,
        debugLatentDumpPath: String?,
    ): ByteArray?

    private external fun unloadDiffusionModelNative()

    private external fun isDiffusionResidentNative(): Boolean

    private external fun streamInferenceNative(
        prompt: String,
        listener: TokenListener,
    ): Boolean

    private external fun unloadLlmNative()

    private external fun unloadNative()

    private external fun isResidentNative(): Boolean
}
