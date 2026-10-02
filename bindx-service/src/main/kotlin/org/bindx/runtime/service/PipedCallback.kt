package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.util.Log
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceStatusDetail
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

    private val pipeWriter: TokenPipeWriter? by lazy {
        tokenPipe?.let { TokenPipeWriter(TokenPipeHelper.openOutputStream(it)) }
    }

    private fun activeWriter(): TokenPipeWriter? = if (workerOwnsPipe) null else pipeWriter

    /** IPC-01.2 emitter for this request. Terminal phases fire before the pipe trailer. */
    var status: InferenceStatusNotifier? = null

    /** CHUNK frames actually written on the token pipe (drain assertion uses this, not LLM token count). */
    private var chunksWritten = 0

    fun onRoutingDecided(route: String) {
        try {
            callback.onRoutingDecided(route)
        } catch (_: Exception) {}
    }

    fun onToken(token: String) {
        val w = activeWriter() ?: return
        try {
            w.writeChunk(token)
            chunksWritten++
        } catch (e: Exception) {
            Log.w("InferencePipeline", "Pipe writeChunk error: ${e.message}")
        }
    }

    fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
        val modality = InferenceStatusDetail.decode(detailMessage)?.modality.orEmpty()
        Log.i("InferencePipeline", "TEST_IPC_01_2_STATUS code=$statusCode modality=$modality")
        try {
            callback.onStatusUpdate(statusCode, detailMessage, elapsedMillis)
        } catch (_: Exception) {}
    }

    fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int, durationMs: Long = 0L) {
        // Queue IDLE on Binder before the pipe trailer closes the client channel.
        status?.onTerminal()
        try {
            // IPC-02.3: COMPLETE.completionTokens MUST equal CHUNK frames on the wire.
            // AdaptiveTokenMicroBatcher merges LLM tokens into fewer CHUNKs; image gen used a
            // hardcoded audit "4". Client BindXClient counts CHUNKs — mismatch was a false 508.
            activeWriter()?.writeComplete(promptTokens, chunksWritten, durationMs, finishReason)
        } catch (_: Exception) {}
        try {
            activeWriter()?.close()
        } catch (_: Exception) {}
        if (!workerOwnsPipe) TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onComplete(finishReason, promptTokens, completionTokens)
        } catch (_: Exception) {}
    }

    fun onError(errorCode: Int, errorMessage: String) {
        status?.onTerminal()
        try {
            activeWriter()?.writeError(errorCode, errorMessage)
        } catch (_: Exception) {}
        try {
            activeWriter()?.close()
        } catch (_: Exception) {}
        if (!workerOwnsPipe) TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onError(errorCode, errorMessage)
        } catch (_: Exception) {}
    }

    fun onParamsAcknowledged(ack: InferenceAck) {
        try {
            callback.onParamsAcknowledged(ack)
        } catch (_: Exception) {}
    }
}
