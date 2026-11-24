package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter

class PipedCallback(
    val callback: IInferenceCallback,
    val tokenPipe: ParcelFileDescriptor?,
) {
    /**
     * Text turns set this before the worker binder call.
     * The worker owns Lane 2, so this callback only relays binder events.
     */
    var workerOwnsPipe: Boolean = false

    private val pipeFailed = AtomicBoolean(false)

    private val pipeWriter: TokenPipeWriter? by lazy {
        tokenPipe?.let { TokenPipeHelper.openWriter(it) }
    }

    private fun activeWriter(): TokenPipeWriter? = if (workerOwnsPipe) null else pipeWriter

    /** Opens the final image read-only for [onImageGenerated]; swappable in JVM tests. */
    internal var openImageFd: (String) -> ParcelFileDescriptor? = { path ->
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** IPC-01.2 emitter for this request. Terminal phases fire before the pipe trailer. */
    var status: InferenceStatusNotifier? = null

    /** Chunks written on the token pipe. */
    private var chunksWritten = 0

    fun onRoutingDecided(route: String) {
        TurnHeartbeat.beat()
        try {
            callback.onRoutingDecided(route)
        } catch (_: Exception) {}
    }

    fun onToken(token: String) {
        TurnHeartbeat.beat()
        if (pipeFailed.get()) return
        val w = activeWriter() ?: return
        try {
            w.writeRaw(token)
            chunksWritten++
        } catch (error: Lane2WriteTimeoutException) {
            if (pipeFailed.compareAndSet(false, true)) {
                Log.w("InferencePipeline", "TEST_IPC_02_3_WRITE_TIMEOUT")
                onError(BindXError.ERROR_TIMEOUT, error.message ?: "Lane 2 write timed out")
            }
        } catch (e: Exception) {
            Log.w("InferencePipeline", "Pipe writeRaw error: ${e.message}")
        }
    }

    fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
        TurnHeartbeat.beat()
        val modality = InferenceStatusDetail.decode(detailMessage)?.modality.orEmpty()
        Log.i("InferencePipeline", "TEST_IPC_01_2_STATUS code=$statusCode modality=$modality")
        try {
            callback.onStatusUpdate(statusCode, detailMessage, elapsedMillis)
        } catch (_: Exception) {}
    }

    fun onContextTokens(contextTokens: Int) {
        TurnHeartbeat.beat()
        try {
            callback.onContextTokens(contextTokens)
        } catch (_: Exception) {}
    }

    fun onPrefill(promptTokens: Int, prefillMs: Long) {
        TurnHeartbeat.beat()
        try {
            callback.onPrefill(promptTokens, prefillMs)
        } catch (_: Exception) {}
    }

    fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {
        TurnHeartbeat.beat()
        try {
            callback.onAudioChunk(pcm, sampleRate)
        } catch (_: Exception) {}
    }

    fun onModelAssigned(assigned: org.bindx.core.ModelAssigned) {
        TurnHeartbeat.beat()
        try {
            callback.onModelAssigned(assigned)
        } catch (_: Exception) {}
    }

    fun onComplete(
        finishReason: String,
        promptTokens: Int,
        completionTokens: Int,
        durationMs: Long = 0L,
        loadMs: Long = 0L,
        ttftMs: Long = 0L,
        isColdLoad: Boolean = false,
        contextTokens: Int = 0,
        prefillMs: Long = 0L,
        imageCount: Int = 0,
        imageTokens: Int = 0,
        imagePreprocessMs: Long = 0L,
        imageEncodeMs: Long = 0L,
        backend: String = "",
        audioCount: Int = 0,
        audioMs: Long = 0L,
        audioTokens: Int = 0,
        audioEncodeMs: Long = 0L,
        peakRssKb: Long = 0L,
        generationMs: Long = 0L,
        toolCallsJson: String = "",
        apiTimings: Boolean = false,
        loadedContextTokens: Int = 0,
        contextGrew: Boolean = false,
    ) {
        // Queue IDLE on Binder before the pipe closes.
        status?.onTerminal()
        try {
            activeWriter()?.close()
        } catch (_: Exception) {}
        if (!workerOwnsPipe) TokenPipeHelper.closePipe(tokenPipe)
        val stats = InferenceStats(
            finishReason = finishReason,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            durationMs = durationMs,
            loadMs = loadMs,
            ttftMs = ttftMs,
            isColdLoad = isColdLoad,
            contextTokens = contextTokens,
            prefillMs = prefillMs,
            imageCount = imageCount,
            imageTokens = imageTokens,
            imagePreprocessMs = imagePreprocessMs,
            imageEncodeMs = imageEncodeMs,
            backend = backend,
            audioCount = audioCount,
            audioMs = audioMs,
            audioTokens = audioTokens,
            audioEncodeMs = audioEncodeMs,
            peakRssKb = peakRssKb,
            generationMs = generationMs,
            toolCallsJson = toolCallsJson,
            apiTimings = apiTimings,
            loadedContextTokens = loadedContextTokens,
            contextGrew = contextGrew,
        )
        try {
            callback.onComplete(stats)
        } catch (_: Exception) {}
    }

    fun onError(errorCode: Int, errorMessage: String) {
        status?.onTerminal()
        try {
            activeWriter()?.close()
        } catch (_: Exception) {}
        if (!workerOwnsPipe) TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onError(errorCode, errorMessage)
        } catch (_: Exception) {}
    }

    fun onParamsAcknowledged(ack: InferenceAck) {
        TurnHeartbeat.beat()
        try {
            callback.onParamsAcknowledged(ack)
        } catch (_: Exception) {}
    }

    /** Typed TEXT_TO_IMAGE step progress (Lane 1, never Lane 2). */
    fun onDiffusionProgress(progress: DiffusionProgress) {
        TurnHeartbeat.beat()
        try {
            callback.onDiffusionProgress(progress)
        } catch (_: Exception) {}
    }

    /** Typed TEXT_TO_IMAGE preview JPEG bytes (Lane 1, no Base64). */
    fun onDiffusionPreview(preview: DiffusionPreview) {
        TurnHeartbeat.beat()
        try {
            callback.onDiffusionPreview(preview)
        } catch (_: Exception) {}
    }

    /**
     * Final image file. Attaches a read-only fd of [GeneratedImage.filePath]
     * so a client without access to Hub storage can copy the PNG; the Binder write dups it, so
     * the daemon closes its own copy right after the call.
     */
    fun onImageGenerated(image: GeneratedImage) {
        val fd = image.imageFd ?: try {
            openImageFd(image.filePath)
        } catch (e: Exception) {
            Log.w("InferencePipeline", "image fd open failed: ${e.message}")
            null
        }
        try {
            callback.onImageGenerated(image.copy(imageFd = fd))
        } catch (_: Exception) {
        } finally {
            try {
                fd?.close()
            } catch (_: Exception) {}
        }
    }
}
