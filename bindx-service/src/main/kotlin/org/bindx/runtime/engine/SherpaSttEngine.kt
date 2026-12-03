package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import org.bindx.runtime.storage.ManifestPackGrouper
import org.bindx.runtime.storage.SafPackAccessor
import org.json.JSONObject

/**
 * JNI wrapper around Sherpa-ONNX streaming STT (libbindx_stt / libsherpa-onnx-c-api).
 * Provides low-latency streaming Speech-to-Text inference (<50ms chunk processing latency)
 * and partial token emissions for on-device live voice loops.
 */
class SherpaSttEngine : StreamingSttEngine {
    override val routeName: String = "Sherpa-ONNX Streaming STT"

    companion object {
        private const val TAG = "SherpaSttEngine"

        init {
            try {
                System.loadLibrary("onnxruntime")
                Log.d(TAG, "onnxruntime loaded")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "onnxruntime loadLibrary: ${e.message}")
            }
            try {
                System.loadLibrary("sherpa-onnx-c-api")
                Log.d(TAG, "sherpa-onnx-c-api loaded")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "sherpa-onnx-c-api loadLibrary failed: ${e.message}", e)
            }
            try {
                System.loadLibrary("bindx_stt")
                Log.i(TAG, "bindx_stt loaded successfully")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "bindx_stt loadLibrary failed: ${e.message}", e)
            }
        }
    }

    @Volatile private var ctx: Long = 0L

    @Volatile private var loadedKey: String? = null

    fun isResident(): Boolean = ctx != 0L

    @Synchronized
    /** The Lane 4 entry point (SPEC STT-05.1): this engine loads a folder of ONNX files. */
    override fun load(
        modelDir: String,
    ): Boolean = loadFromDir(modelDir)

    fun loadFromDir(
        modelDir: String,
        numThreads: Int = 2,
        provider: String = "cpu",
        key: String = modelDir,
    ): Boolean {
        if (ctx != 0L && loadedKey == key) return true
        val ep = ManifestPackGrouper.readSherpaEntryPoints(File(modelDir))
        if (ep == null) {
            Log.e(
                TAG,
                "loadFromDir refused: missing or incomplete ${ManifestPackGrouper.MANIFEST_FILE} in $modelDir",
            )
            return false
        }
        return loadExplicit(
            encoder = ep.encoder.absolutePath,
            decoder = ep.decoder.absolutePath,
            joiner = ep.joiner.absolutePath,
            tokens = ep.tokens.absolutePath,
            numThreads = numThreads,
            provider = provider,
            key = key,
        )
    }

    @Synchronized
    fun loadExplicit(
        encoder: String,
        decoder: String,
        joiner: String,
        tokens: String,
        numThreads: Int = 2,
        provider: String = "cpu",
        key: String = encoder,
    ): Boolean {
        if (ctx != 0L && loadedKey == key) return true
        unloadLocked()
        ctx =
            try {
                nativeInit(encoder, decoder, joiner, tokens, numThreads, provider)
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "nativeInit UnsatisfiedLinkError: ${e.message}")
                0L
            } catch (e: Exception) {
                Log.e(TAG, "nativeInit failed: ${e.message}", e)
                0L
            }
        loadedKey = if (ctx != 0L) key else null
        if (ctx == 0L) {
            Log.e(TAG, "loadExplicit failed for encoder=$encoder")
            return false
        }
        Log.i(TAG, "SherpaSttEngine loaded successfully explicit (key=$key)")
        return true
    }

    @Synchronized
    fun loadFromUri(
        packUri: Uri,
        context: Context,
        numThreads: Int = 2,
        provider: String = "cpu",
        key: String = packUri.toString(),
    ): Boolean {
        if (ctx != 0L && loadedKey == key) return true
        val accessor = SafPackAccessor.fromUri(context, packUri)
        accessor.resolveReadableFile(ManifestPackGrouper.MANIFEST_FILE)?.parentFile
            ?.takeIf { ManifestPackGrouper.isSherpaPack(it) }
            ?.let { readableDir ->
                return loadFromDir(readableDir.absolutePath, numThreads, provider, key)
            }

        val manifestText = accessor.readText(ManifestPackGrouper.MANIFEST_FILE) ?: run {
            Log.e(TAG, "loadFromUri refused: missing ${ManifestPackGrouper.MANIFEST_FILE} at $packUri")
            return false
        }
        val json = runCatching { JSONObject(manifestText) }.getOrNull() ?: return false
        if (!json.optString("engine").equals(ManifestPackGrouper.ENGINE_SHERPA, ignoreCase = true)) {
            Log.e(TAG, "loadFromUri refused: engine is not SHERPA at $packUri")
            return false
        }
        val points = json.optJSONObject("entry_points") ?: return false
        val encRel = points.optString("encoder").takeIf { it.isNotBlank() } ?: return false
        val decRel = points.optString("decoder").takeIf { it.isNotBlank() } ?: return false
        val joinRel = points.optString("joiner").takeIf { it.isNotBlank() } ?: return false
        val tokRel = points.optString("tokens").takeIf { it.isNotBlank() } ?: return false

        val tokensBytes = accessor.openInputStream(tokRel)?.use { it.readBytes() } ?: run {
            Log.e(TAG, "loadFromUri refused: cannot read tokens $tokRel from $packUri")
            return false
        }

        val encPfd = accessor.openFileDescriptor(encRel) ?: return false
        return encPfd.use { enc ->
            val decPfd = accessor.openFileDescriptor(decRel) ?: return false
            decPfd.use { dec ->
                val joinPfd = accessor.openFileDescriptor(joinRel) ?: return false
                joinPfd.use { join ->
                    unloadLocked()
                    ctx = try {
                        nativeInitFromFds(enc.fd, dec.fd, join.fd, tokensBytes, numThreads, provider)
                    } catch (e: UnsatisfiedLinkError) {
                        Log.e(TAG, "nativeInitFromFds UnsatisfiedLinkError: ${e.message}")
                        0L
                    } catch (e: Exception) {
                        Log.e(TAG, "nativeInitFromFds failed: ${e.message}", e)
                        0L
                    }
                    loadedKey = if (ctx != 0L) key else null
                    if (ctx == 0L) {
                        Log.e(TAG, "loadFromUri failed for $packUri")
                        return false
                    }
                    Log.i(TAG, "SherpaSttEngine loaded via zero-copy SAF mmap (key=$key)")
                    true
                }
            }
        }
    }

    /**
     * Feeds 16 kHz 16-bit mono PCM float samples (-1.0f .. 1.0f) into the streaming recognizer.
     * Returns processing latency in milliseconds, or -1 on error.
     */
    @Synchronized
    override fun feedPcm(samples: FloatArray): Long {
        if (ctx == 0L || samples.isEmpty()) return 0L
        return try {
            nativeFeedPcm(ctx, samples)
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "nativeFeedPcm unavailable: ${e.message}")
            -1L
        } catch (e: Exception) {
            Log.e(TAG, "feedPcm failed: ${e.message}")
            -1L
        }
    }

    /**
     * Retrieves current intermediate or final transcript text tokens from the stream.
     */
    @Synchronized
    override fun getPartial(): String {
        if (ctx == 0L) return ""
        return try {
            nativeGetPartial(ctx)?.trim() ?: ""
        } catch (e: Exception) {
            Log.e(TAG, "getPartial failed: ${e.message}")
            ""
        }
    }

    /**
     * Queries whether trailing silence rules have detected the end of the user's utterance.
     */
    @Synchronized
    fun isEndpoint(): Boolean {
        if (ctx == 0L) return false
        return try {
            nativeIsEndpoint(ctx)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Signals that the audio input has finished and drains remaining recognition frames.
     */
    @Synchronized
    override fun inputFinished() {
        if (ctx == 0L) return
        try {
            nativeInputFinished(ctx)
        } catch (e: Exception) {
            Log.e(TAG, "inputFinished failed: ${e.message}")
        }
    }

    /**
     * Resets the active stream state for the next speech turn without unloading model weights.
     */
    @Synchronized
    override fun reset() {
        if (ctx == 0L) return
        try {
            nativeReset(ctx)
        } catch (e: Exception) {
            Log.e(TAG, "reset failed: ${e.message}")
        }
    }

    /** Sherpa has no session thread of its own. Resetting drops the utterance the same way a live cancel does. */
    @Synchronized
    override fun cancel() {
        reset()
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
            } catch (e: Exception) {
                Log.w(TAG, "nativeFree exception: ${e.message}")
            }
            ctx = 0L
            loadedKey = null
            Log.i(TAG, "SherpaSttEngine unloaded")
        }
    }

    private external fun nativeInit(
        encoder: String,
        decoder: String,
        joiner: String,
        tokens: String,
        numThreads: Int,
        provider: String,
    ): Long

    private external fun nativeInitFromFds(
        encFd: Int,
        decFd: Int,
        joinFd: Int,
        tokensBytes: ByteArray,
        numThreads: Int,
        provider: String,
    ): Long

    private external fun nativeFeedPcm(
        ctx: Long,
        samples: FloatArray,
    ): Long

    private external fun nativeGetPartial(ctx: Long): String?

    private external fun nativeIsEndpoint(ctx: Long): Boolean

    private external fun nativeInputFinished(ctx: Long)

    private external fun nativeReset(ctx: Long)

    private external fun nativeFree(ctx: Long)
}
