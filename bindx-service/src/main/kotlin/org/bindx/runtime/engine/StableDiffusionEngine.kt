package org.bindx.runtime.engine

import android.graphics.Bitmap
import android.util.Log
import java.nio.ByteBuffer
import org.bindx.runtime.BuildConfig

/**
 * JNI wrapper around stable-diffusion.cpp (libbindx_sd). One warm context at a time.
 *
 * Native build is gated by [BuildConfig.BINDX_BUILD_SD] (gradle `bindx.buildSd`).
 * When false, loadLibrary is skipped so Hub still starts; QNN image path is unaffected.
 */
class StableDiffusionEngine {
    companion object {
        private const val TAG = "StableDiffusionEngine"

        /** True only when the Vulkan SD .so was built and loaded. */
        @JvmField
        val isNativeAvailable: Boolean

        init {
            isNativeAvailable =
                if (!BuildConfig.BINDX_BUILD_SD) {
                    Log.i(TAG, "bindx_sd skipped (BINDX_BUILD_SD=false; Vulkan SD paused)")
                    false
                } else {
                    try {
                        System.loadLibrary("bindx_sd")
                        Log.i(TAG, "bindx_sd loaded")
                        true
                    } catch (e: UnsatisfiedLinkError) {
                        Log.e(TAG, "bindx_sd loadLibrary failed: ${e.message}", e)
                        false
                    }
                }
        }
    }

    @Volatile private var ctx: Long = 0L

    @Volatile private var loadedPath: String? = null

    fun isResident(): Boolean = ctx != 0L

    @Synchronized
    fun load(
        path: String,
        nThreads: Int = 4,
    ): Boolean {
        if (!isNativeAvailable) {
            Log.w(TAG, "load skipped: bindx_sd native unavailable")
            return false
        }
        if (ctx != 0L && loadedPath == path) return true
        unloadLocked()
        ctx =
            try {
                nativeInit(path, nThreads)
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "nativeInit UnsatisfiedLinkError: ${e.message}")
                0L
            }
        loadedPath = if (ctx != 0L) path else null
        if (ctx == 0L) {
            Log.e(TAG, "new_sd_ctx failed path=$path")
            return false
        }
        Log.i(TAG, "sd model loaded path=$path")
        return true
    }

    @Synchronized
    fun txt2img(
        prompt: String,
        negativePrompt: String = "",
        steps: Int = 1,
        width: Int = 512,
        height: Int = 512,
        seed: Long = -1L,
    ): Bitmap? {
        if (!isNativeAvailable || ctx == 0L || prompt.isBlank()) return null
        val rgbaBytes =
            try {
                nativeTxt2Img(ctx, prompt, negativePrompt, steps, width, height, seed)
            } catch (e: Exception) {
                Log.e(TAG, "nativeTxt2Img failed: ${e.message}", e)
                null
            } ?: return null

        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgbaBytes))
            bitmap
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating bitmap from rgba: ${e.message}", e)
            null
        }
    }

    @Synchronized
    fun unload() {
        unloadLocked()
    }

    private fun unloadLocked() {
        if (ctx != 0L) {
            try {
                nativeFree(ctx)
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "nativeFree UnsatisfiedLinkError: ${e.message}")
            }
            ctx = 0L
            loadedPath = null
            Log.i(TAG, "sd model unloaded")
        }
    }

    private external fun nativeInit(
        modelPath: String,
        nThreads: Int,
    ): Long

    private external fun nativeFree(ctxPtr: Long)

    private external fun nativeTxt2Img(
        ctxPtr: Long,
        prompt: String,
        negativePrompt: String,
        steps: Int,
        width: Int,
        height: Int,
        seed: Long,
    ): ByteArray?
}
