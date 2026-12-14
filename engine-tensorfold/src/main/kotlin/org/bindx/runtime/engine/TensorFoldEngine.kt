package org.bindx.runtime.engine

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

data class TensorFoldTuning(
    val maxTokens: Int = 512,
    val fastMode: Boolean = true,
    val expBits: Int = 4,
    val cacheMib: Int = 0,
    val mtpEnabled: Boolean = true,
    val prefillChunk: Int = 0,
    val ioThreads: Int = 12,
    val ioMode: String = "",
    val ioChunks: Int = 1,
    val q2Pack: Boolean = false,
    val maxCtx: Int = 4096,
)

/**
 * TensorFold Vulkan inference engine (`ENG-01.9`) for sharded Qwen 4 MoE NVFP4 checkpoints.
 * Wraps `libtensorfold_vulkan.so` (cross-compiled from ThinkOffApp/TensorFold@android-0.4.2)
 * via `libbindx_tensorfold_jni.so` inside `:inference_worker`.
 */
class TensorFoldEngine(
    @Suppress("unused") private val context: Context,
) : InferenceEngine {
    companion object {
        private const val TAG = "TensorFoldEngine"
        private var jniLoaded = false

        init {
            try {
                System.loadLibrary("bindx_tensorfold_jni")
                jniLoaded = true
                runCatching { Log.d(TAG, "libbindx_tensorfold_jni.so loaded.") }
            } catch (t: Throwable) {
                runCatching { Log.w(TAG, "Could not load libbindx_tensorfold_jni.so: ${t.message}") }
            }
        }

        internal fun buildSingleUserMessagesJson(prompt: String): String =
            JSONArray()
                .put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", prompt),
                ).toString()
    }

    /** Receives cumulative-delta UTF-8 byte slices from JNI and flushes complete UTF-8 characters. */
    internal class Utf8DeltaBridge(
        private val listener: TokenListener,
        private val onPrefillProgress: (Int, Int) -> Unit = { _, _ -> },
        private val onStopRequested: () -> Unit,
    ) {
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private val pending = ByteArrayOutputStream()
        private val cancelled = AtomicBoolean(false)

        fun onDeltaBytes(bytes: ByteArray): Boolean {
            if (cancelled.get()) return false
            if (bytes.isEmpty()) return true
            pending.write(bytes)
            val all = pending.toByteArray()
            val inBuf = ByteBuffer.wrap(all)
            val outBuf = CharBuffer.allocate(all.size + 4)
            val res = decoder.decode(inBuf, outBuf, false)
            outBuf.flip()
            val text = outBuf.toString()

            pending.reset()
            if (inBuf.hasRemaining()) {
                val rem = ByteArray(inBuf.remaining())
                inBuf.get(rem)
                pending.write(rem)
            }
            if (res.isError) {
                decoder.reset()
            }
            if (text.isNotEmpty()) {
                val keepGoing = listener.onToken(text)
                if (!keepGoing) {
                    cancelled.set(true)
                    onStopRequested()
                    return false
                }
            }
            return true
        }

        fun flushRemaining() {
            if (cancelled.get()) return
            val all = pending.toByteArray()
            if (all.isEmpty()) return
            pending.reset()
            val text = String(all, Charsets.UTF_8)
            if (text.isNotEmpty()) {
                listener.onToken(text)
            }
        }

        @Suppress("unused")
        fun onPrefillProgress(done: Int, total: Int) {
            if (!cancelled.get()) {
                onPrefillProgress.invoke(done, total)
            }
        }
    }

    /** Tracks prefill duration, streamed token count, and throttled context beats for one TensorFold call. */
    internal class TurnTracker(
        private val promptTokens: Int,
        private val priorCounts: EngineTurnCounts? = null,
        private val nowMs: () -> Long = System::currentTimeMillis,
        private val prefillBeat: ((Int, Long) -> Unit)? = null,
        private val contextBeat: ((Int) -> Unit)? = null,
        private val downstream: TokenListener,
    ) : TokenListener {
        private val startedAt = nowMs()
        private var firstTokenMs = -1L
        private var completionPieces = 0
        private val beat = ContextTokenBeat(nowMs = nowMs)

        override fun onToken(token: String): Boolean {
            if (token.isNotEmpty()) {
                if (firstTokenMs < 0L) {
                    firstTokenMs = (nowMs() - startedAt).coerceAtLeast(1L)
                    if (priorCounts == null) {
                        prefillBeat?.invoke(promptTokens, firstTokenMs)
                        beat.forceNext()
                    }
                }
                completionPieces++
                if (promptTokens > 0) {
                    val currentContext = (priorCounts?.contextTokens ?: promptTokens) + completionPieces
                    beat.observe(currentContext)?.let { contextBeat?.invoke(it) }
                }
            }
            return downstream.onToken(token)
        }

        fun finish(): EngineTurnCounts {
            return if (priorCounts == null) {
                val prefillMs = if (firstTokenMs > 0L) firstTokenMs else (nowMs() - startedAt).coerceAtLeast(1L)
                val totalContext = if (promptTokens > 0) promptTokens + completionPieces else 0
                if (totalContext > 0) {
                    beat.finish(totalContext)?.let { contextBeat?.invoke(it) }
                }
                EngineTurnCounts(
                    promptTokens = promptTokens,
                    completionTokens = completionPieces,
                    contextTokens = totalContext,
                    prefillMs = prefillMs,
                )
            } else {
                val totalCompletion = priorCounts.completionTokens + completionPieces
                val totalContext = if (priorCounts.contextTokens > 0) priorCounts.contextTokens + completionPieces else 0
                if (totalContext > 0) {
                    beat.finish(totalContext)?.let { contextBeat?.invoke(it) }
                }
                priorCounts.copy(
                    completionTokens = totalCompletion,
                    contextTokens = totalContext,
                )
            }
        }
    }

    var contextBeat: ((Int) -> Unit)? = null
    var prefillBeat: ((Int, Long) -> Unit)? = null
    var prefillProgressBeat: ((Int, Int) -> Unit)? = null

    @Volatile
    private var turnCounts: EngineTurnCounts? = null

    fun takeTurnCounts(): EngineTurnCounts? = turnCounts.also { turnCounts = null }

    @Volatile
    private var loadedModelDir: String? = null

    @Volatile
    private var activeConfig: EngineConfig? = null

    private external fun nativeIsAvailable(): Boolean

    private external fun nativeGenerateMessages(
        modelDir: String,
        messagesUtf8: ByteArray,
        bridge: Utf8DeltaBridge,
        maxTokens: Int,
        fastMode: Boolean,
        expBits: Int,
        cacheMib: Int,
        mtpEnabled: Boolean,
        prefillChunk: Int,
        ioThreads: Int,
        ioMode: String,
        ioChunks: Int,
        q2Pack: Boolean,
        maxCtx: Int,
    ): Int

    private external fun nativeGenerateRaw(
        modelDir: String,
        promptUtf8: ByteArray,
        bridge: Utf8DeltaBridge,
        maxTokens: Int,
        fastMode: Boolean,
        expBits: Int,
        cacheMib: Int,
        mtpEnabled: Boolean,
        prefillChunk: Int,
        ioThreads: Int,
        ioMode: String,
        ioChunks: Int,
        q2Pack: Boolean,
        maxCtx: Int,
    ): Int

    private external fun nativeStop()

    private external fun nativeGetLastStats(): LongArray?

    fun isAvailable(): Boolean = jniLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    fun getActiveBackendName(): String = "TensorFold Vulkan"

    fun getLoadedModelDir(): String? = loadedModelDir

    fun loadDirectory(
        dirPath: String,
        params: EngineConfig = EngineConfig(modelFormat = ModelFormat.TENSORFOLD),
    ): Boolean {
        val dir = File(dirPath)
        if (!dir.isDirectory) {
            Log.e(TAG, "TensorFold model directory does not exist: $dirPath")
            return false
        }
        val hasConfig = File(dir, "config.json").isFile
        val hasTokenizer = File(dir, "tokenizer.json").isFile || File(dir, "tokenizer-compat/tokenizer.json").isFile
        if (!hasConfig || !hasTokenizer) {
            Log.e(TAG, "TensorFold directory missing config.json or tokenizer.json: $dirPath")
            return false
        }
        if (!isAvailable()) {
            Log.e(TAG, "libtensorfold_vulkan.so is unavailable on this ABI/device.")
            return false
        }
        loadedModelDir = dir.absolutePath
        activeConfig = params
        Log.i(TAG, "TensorFoldEngine staged directory=${dir.absolutePath}")
        return true
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        val rawUri = params.modelUri?.trim().orEmpty()
        if (rawUri.isEmpty()) {
            Log.e(TAG, "TensorFoldEngine requires modelUri directory path.")
            return false
        }
        val path = rawUri.removePrefix("file://")
        return loadDirectory(path, params)
    }

    override fun streamInference(
        prompt: String,
        callback: TokenListener,
    ) {
        generateMessages(buildSingleUserMessagesJson(prompt), callback)
    }

    fun generateMessages(
        messagesJson: String,
        callback: TokenListener,
        tuning: TensorFoldTuning = TensorFoldTuning(),
    ) {
        val dir = loadedModelDir ?: throw InferenceException("TensorFoldEngine is not loaded.")
        turnCounts = null
        val tracker = TurnTracker(
            promptTokens = 0,
            priorCounts = null,
            prefillBeat = null,
            contextBeat = contextBeat,
            downstream = callback,
        )
        var prefillReported = false
        val bridge = Utf8DeltaBridge(
            listener = tracker,
            onPrefillProgress = { done, total ->
                prefillProgressBeat?.invoke(done, total)
                if (!prefillReported && done >= total && total > 0) {
                    val s = runCatching { nativeGetLastStats() }.getOrNull()
                    if (s != null && s.size >= 5 && s[0] > 0L) {
                        prefillReported = true
                        prefillBeat?.invoke(s[0].toInt(), s[2].coerceAtLeast(1L))
                    }
                }
            },
        ) { stop() }
        val rc = nativeGenerateMessages(
            dir,
            messagesJson.toByteArray(Charsets.UTF_8),
            bridge,
            tuning.maxTokens,
            tuning.fastMode,
            tuning.expBits,
            tuning.cacheMib,
            tuning.mtpEnabled,
            tuning.prefillChunk,
            tuning.ioThreads,
            tuning.ioMode,
            tuning.ioChunks,
            tuning.q2Pack,
            tuning.maxCtx,
        )
        bridge.flushRemaining()
        val nativeStats = runCatching { nativeGetLastStats() }.getOrNull()
        val tracked = tracker.finish()
        turnCounts = mergeNativeStats(tracked, prior = null, nativeStats = nativeStats)
        if (rc == -2) {
            throw InferenceException("TensorFold Vulkan initialization or allocation failed (rc=-2).")
        } else if (rc != 0) {
            throw InferenceException("TensorFold generation failed (rc=$rc).")
        }
    }

    fun generateRaw(
        renderedPrompt: String,
        callback: TokenListener,
        tuning: TensorFoldTuning = TensorFoldTuning(maxTokens = 1024),
        continuation: Boolean = false,
    ) {
        val dir = loadedModelDir ?: throw InferenceException("TensorFoldEngine is not loaded.")
        val prior = if (continuation) turnCounts else null
        if (!continuation) {
            turnCounts = null
        }
        val tracker = TurnTracker(
            promptTokens = 0,
            priorCounts = prior,
            prefillBeat = null,
            contextBeat = contextBeat,
            downstream = callback,
        )
        var prefillReported = continuation
        val bridge = Utf8DeltaBridge(
            listener = tracker,
            onPrefillProgress = { done, total ->
                prefillProgressBeat?.invoke(done, total)
                if (!prefillReported && done >= total && total > 0) {
                    val s = runCatching { nativeGetLastStats() }.getOrNull()
                    if (s != null && s.size >= 5 && s[0] > 0L) {
                        prefillReported = true
                        prefillBeat?.invoke(s[0].toInt(), s[2].coerceAtLeast(1L))
                    }
                }
            },
        ) { stop() }
        val rc = nativeGenerateRaw(
            dir,
            renderedPrompt.toByteArray(Charsets.UTF_8),
            bridge,
            tuning.maxTokens,
            tuning.fastMode,
            tuning.expBits,
            tuning.cacheMib,
            tuning.mtpEnabled,
            tuning.prefillChunk,
            tuning.ioThreads,
            tuning.ioMode,
            tuning.ioChunks,
            tuning.q2Pack,
            tuning.maxCtx,
        )
        bridge.flushRemaining()
        val nativeStats = runCatching { nativeGetLastStats() }.getOrNull()
        val tracked = tracker.finish()
        turnCounts = mergeNativeStats(tracked, prior = prior, nativeStats = nativeStats)
        if (rc == -2) {
            throw InferenceException("TensorFold Vulkan initialization or allocation failed (rc=-2).")
        } else if (rc != 0) {
            throw InferenceException("TensorFold generation failed (rc=$rc).")
        }
    }

    private fun mergeNativeStats(
        tracked: EngineTurnCounts,
        prior: EngineTurnCounts?,
        nativeStats: LongArray?,
    ): EngineTurnCounts {
        if (nativeStats == null || nativeStats.size < 5) return tracked
        val prefillTok = nativeStats[0].toInt().coerceAtLeast(0)
        val totalPromptTok = nativeStats[1].toInt().coerceAtLeast(0)
        val prefillMs = nativeStats[2].coerceAtLeast(0L)
        val genTok = nativeStats[3].toInt().coerceAtLeast(0)
        if (prefillTok == 0 && totalPromptTok == 0 && genTok == 0) return tracked
        return if (prior == null) {
            val ctx = if (totalPromptTok > 0) totalPromptTok + genTok else 0
            if (ctx > 0) contextBeat?.invoke(ctx)
            EngineTurnCounts(
                promptTokens = prefillTok,
                completionTokens = if (genTok > 0) genTok else tracked.completionTokens,
                contextTokens = ctx,
                prefillMs = if (prefillMs > 0L) prefillMs else tracked.prefillMs,
            )
        } else {
            val addedGen = if (genTok > 0) genTok else (tracked.completionTokens - prior.completionTokens).coerceAtLeast(0)
            val totalGen = prior.completionTokens + addedGen
            val ctx = if (prior.contextTokens > 0) prior.contextTokens + addedGen else if (totalPromptTok > 0) totalPromptTok + addedGen else 0
            if (ctx > 0) contextBeat?.invoke(ctx)
            prior.copy(
                completionTokens = totalGen,
                contextTokens = ctx,
            )
        }
    }

    fun stop() {
        if (jniLoaded) {
            runCatching { nativeStop() }
        }
    }

    override fun unload() {
        stop()
        loadedModelDir = null
        activeConfig = null
        turnCounts = null
    }

    override fun isReady(): Boolean = loadedModelDir != null && isAvailable()
}
