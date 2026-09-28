package org.bindx.runtime.engine

import android.graphics.Bitmap
import android.util.Log
import java.nio.ByteBuffer

/**
 * JNI wrapper around stable-diffusion.cpp (libbindx_sd). One warm context at a time.
 */
class StableDiffusionEngine {

    companion object {
        private const val TAG = "StableDiffusionEngine"

        init {
            try {
                System.loadLibrary("bindx_sd")
                Log.i(TAG, "bindx_sd loaded")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "bindx_sd loadLibrary failed: ${e.message}", e)
            }
        }
    }

    @Volatile private var ctx: Long = 0L
    @Volatile private var loadedPath: String? = null

    fun isResident(): Boolean = ctx != 0L

    @Synchronized
    fun load(path: String, nThreads: Int = 4): Boolean {
        if (ctx != 0L && loadedPath == path) return true
        unloadLocked()
        ctx = try {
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
        seed: Long = -1L
    ): Bitmap? {
        if (ctx == 0L || prompt.isBlank()) return null
        val rgbaBytes = try {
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

    private external fun nativeInit(modelPath: String, nThreads: Int): Long
    private external fun nativeFree(ctxPtr: Long)
    private external fun nativeTxt2Img(
        ctxPtr: Long,
        prompt: String,
        negativePrompt: String,
        steps: Int,
        width: Int,
        height: Int,
        seed: Long
    ): ByteArray?
}
