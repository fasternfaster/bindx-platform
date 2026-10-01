package org.bindx.runtime.engine

import android.util.Log

/**
 * JNI wrapper around whisper.cpp (libbindx_whisper). One warm context at a time.
 */
class WhisperEngine {
    companion object {
        private const val TAG = "WhisperEngine"

        init {
            try {
                System.loadLibrary("bindx_whisper")
                Log.e(TAG, "bindx_whisper loaded")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "bindx_whisper loadLibrary failed: ${e.message}", e)
            }
        }
    }

    @Volatile private var ctx: Long = 0L

    @Volatile private var loadedKey: String? = null

    fun isResident(): Boolean = ctx != 0L

    fun isResident(key: String): Boolean = ctx != 0L && loadedKey == key

    @Synchronized
    fun load(
        path: String?,
        fd: Int,
        key: String,
    ): Boolean {
        if (ctx != 0L && loadedKey == key) return true
        unloadLocked()
        ctx =
            try {
                nativeInit(path, fd)
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "nativeInit UnsatisfiedLinkError: ${e.message}")
                0L
            }
        loadedKey = if (ctx != 0L) key else null
        if (ctx == 0L) {
            Log.e(TAG, "whisper_init failed path=$path fd=$fd")
            return false
        }
        Log.i(TAG, "whisper loaded key=$key")
        return true
    }

    @Synchronized
    fun transcribe(
        samples: FloatArray,
        nThreads: Int = 4,
    ): String? {
        if (ctx == 0L || samples.isEmpty()) return null
        val threads = nThreads.coerceIn(1, 8)
        // tiny.en can drop the last word on very short clips; 240ms pad (not 500ms).
        val pad = 3_840
        val padded = FloatArray(samples.size + pad * 2)
        System.arraycopy(samples, 0, padded, pad, samples.size)
        return try {
            nativeTranscribe(ctx, padded, threads)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "native transcribe unavailable: ${e.message}")
            null
        } catch (e: Exception) {
            Log.e(TAG, "transcribe failed: ${e.message}")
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
            } catch (_: UnsatisfiedLinkError) {
            }
            ctx = 0L
            loadedKey = null
            Log.i(TAG, "whisper unloaded")
        }
    }

    private external fun nativeInit(
        path: String?,
        fd: Int,
    ): Long

    private external fun nativeFree(ctx: Long)

    private external fun nativeTranscribe(
        ctx: Long,
        samples: FloatArray,
        nThreads: Int,
    ): String?
}
