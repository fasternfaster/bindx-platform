package org.bindx.runtime.service

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.internal.IInferenceWorkerCallback

/**
 * Helpers shared by the per-modality inference paths (Sprint 26 D11).
 */

/** Adds [tokens] to the app's usage counter. A failure is logged and does not fail the turn. */
internal suspend fun recordTurnTokens(
    app: BindXApplication,
    recordAppTokens: (suspend (String, String, Long) -> Unit)?,
    appInfo: AuthorizedApp,
    tokens: Long,
    tag: String,
) {
    try {
        if (recordAppTokens != null) {
            recordAppTokens.invoke(appInfo.packageName, appInfo.certHash, tokens)
        } else {
            app.database.authorizedAppDao().recordTokens(appInfo.packageName, appInfo.certHash, tokens)
        }
    } catch (e: Exception) {
        Log.e(tag, "token counter update failed: ${e.message}")
    }
}

/**
 * Worker callback for a one-shot audio turn (STT or TTS): forwards status, marks [kind] resident
 * on load/ready status, and completes [done] on error or finish. Image-only events are ignored.
 */
internal fun audioWorkerCallback(
    app: BindXApplication,
    kind: String,
    callback: PipedCallback,
    done: CompletableDeferred<WorkerTurnEnd>,
    defaultError: String,
): IInferenceWorkerCallback.Stub = object : IInferenceWorkerCallback.Stub() {
    override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
        val detail = detailMessage.orEmpty()
        callback.status?.forward(statusCode, detail, elapsedMillis)
            ?: callback.onStatusUpdate(statusCode, detail, elapsedMillis)
        if (statusCode == 1 || statusCode == 3 || statusCode == 4) {
            app.workerResidency.mark(kind)
        }
    }

    override fun onPartialTranscript(requestId: String?, text: String?) {}

    // TEXT_TO_IMAGE-only typed events; never sent on this path.
    override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}

    override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}

    override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}

    override fun onContextTokens(contextTokens: Int) {}

    override fun onPrefill(promptTokens: Int, prefillMs: Long) {}

    override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}

    override fun onError(errorCode: Int, errorMessage: String?) {
        done.complete(WorkerTurnEnd.Failed(errorCode, errorMessage ?: defaultError))
    }

    override fun onExecutionFinished(
        chunksWritten: Int,
        promptTokens: Int,
        durationMs: Long,
        auditJson: String?,
    ) {
        done.complete(WorkerTurnEnd.Finished(chunksWritten, promptTokens, durationMs, auditJson))
    }
}
