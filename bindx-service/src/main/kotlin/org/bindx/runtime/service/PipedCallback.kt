package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.util.Log
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter

class PipedCallback(
    val callback: IInferenceCallback,
    val tokenPipe: ParcelFileDescriptor?,
) {
    val writer: TokenPipeWriter? = tokenPipe?.let {
        TokenPipeWriter(TokenPipeHelper.openOutputStream(it))
    }

    /** CHUNK frames actually written on the token pipe (drain assertion uses this, not LLM token count). */
    private var chunksWritten = 0

    fun onRoutingDecided(route: String) {
        try {
            callback.onRoutingDecided(route)
        } catch (_: Exception) {}
    }

    fun onToken(token: String) {
        val w = writer ?: return
        try {
            w.writeChunk(token)
            chunksWritten++
        } catch (e: Exception) {
            Log.w("InferencePipeline", "Pipe writeChunk error: ${e.message}")
        }
    }

    fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int, durationMs: Long = 0L) {
        try {
            // IPC-02.3: COMPLETE.completionTokens MUST equal CHUNK frames on the wire.
            // AdaptiveTokenMicroBatcher merges LLM tokens into fewer CHUNKs; image gen used a
            // hardcoded audit "4". Client BindXClient counts CHUNKs — mismatch was a false 508.
            writer?.writeComplete(promptTokens, chunksWritten, durationMs, finishReason)
        } catch (_: Exception) {}
        try {
            writer?.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
        try {
            callback.onComplete(finishReason, promptTokens, completionTokens)
        } catch (_: Exception) {}
    }

    fun onError(errorCode: Int, errorMessage: String) {
        try {
            writer?.writeError(errorCode, errorMessage)
        } catch (_: Exception) {}
        try {
            writer?.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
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
