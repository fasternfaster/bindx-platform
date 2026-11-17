package org.bindx.runtime.service

import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.bindx.core.ExecutionMode
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.WorkerConnectionState

private const val TAG = "LocalWorkerRelease"

internal fun isTextModality(modality: String): Boolean {
    val name = modality.trim()
    return name.equals(Modality.TEXT_LLM, ignoreCase = true) || name.equals("TEXT", ignoreCase = true)
}

internal fun workerHoldsPages(state: WorkerConnectionState): Boolean = state == WorkerConnectionState.READY ||
    state == WorkerConnectionState.CONNECTING ||
    state == WorkerConnectionState.RECYCLING

/**
 * The model whose weights the worker is mapping. A finished load is [residentModelId].
 * A load that has started but not finished is [inflightModelId].
 */
internal fun heldTextModelId(residentModelId: String?, inflightModelId: String?): String? =
    residentModelId?.takeIf { it.isNotBlank() } ?: inflightModelId?.takeIf { it.isNotBlank() }

/**
 * A text preload, or a Web API text model, must not start while a different model's
 * worker is still mapped. The same model keeps the worker. Speech-in and speech-out do not.
 */
internal fun shouldReleaseLocalWorker(
    modality: String,
    executionMode: String,
    nextModelId: String,
    nextIsWebApi: Boolean,
    residentModelId: String?,
    inflightModelId: String?,
    workerUp: Boolean,
): Boolean {
    if (!workerUp || nextModelId.isBlank() || !isTextModality(modality)) return false
    if (executionMode != ExecutionMode.PRELOAD && !nextIsWebApi) return false
    val held = heldTextModelId(residentModelId, inflightModelId)
    return held == null || held != nextModelId
}

/**
 * Cancelling a text preload releases the worker only when that preload is the model
 * the worker is loading or holding. Cancelling speech-in or speech-out does not.
 * A preload that never took the worker leaves the previous model mapped.
 */
internal fun shouldReleaseOnPreloadCancel(
    modality: String,
    executionMode: String,
    cancelledModelId: String?,
    residentModelId: String?,
    inflightModelId: String?,
    workerUp: Boolean,
): Boolean {
    if (!workerUp || executionMode != ExecutionMode.PRELOAD || !isTextModality(modality)) return false
    val id = cancelledModelId?.takeIf { it.isNotBlank() } ?: return false
    val held = heldTextModelId(residentModelId, inflightModelId)
    return held == null || held == id
}

internal suspend fun releaseLocalTextWorkerIfNeeded(
    app: BindXApplication,
    modality: String,
    executionMode: String,
    nextModelId: String,
    nextIsWebApi: Boolean,
    clearTtsWarm: () -> Unit,
) {
    val state = try {
        app.workerProcessManager.state()
    } catch (e: Exception) {
        Log.w(TAG, "worker state before release failed: ${e.message}")
        return
    }
    val resident = try {
        app.lifecycleManager.loadedModelId
    } catch (_: Exception) {
        null
    }
    val inflight = try {
        app.lifecycleManager.inflightTextModelId
    } catch (_: Exception) {
        null
    }
    if (!shouldReleaseLocalWorker(modality, executionMode, nextModelId, nextIsWebApi, resident, inflight, workerHoldsPages(state))) {
        return
    }
    releaseLocalTextWorker(app, clearTtsWarm, "before $modality $executionMode $nextModelId")
}

internal suspend fun releaseCancelledTextPreload(
    app: BindXApplication,
    modality: String,
    executionMode: String,
    cancelledModelId: String?,
    clearTtsWarm: () -> Unit,
) {
    val state = try {
        app.workerProcessManager.state()
    } catch (_: Exception) {
        return
    }
    val resident = try {
        app.lifecycleManager.loadedModelId
    } catch (_: Exception) {
        null
    }
    val inflight = try {
        app.lifecycleManager.inflightTextModelId
    } catch (_: Exception) {
        null
    }
    if (!shouldReleaseOnPreloadCancel(modality, executionMode, cancelledModelId, resident, inflight, workerHoldsPages(state))) {
        return
    }
    releaseLocalTextWorker(app, clearTtsWarm, "cancelled text preload $cancelledModelId")
}

private suspend fun releaseLocalTextWorker(
    app: BindXApplication,
    clearTtsWarm: () -> Unit,
    reason: String,
) {
    withContext(NonCancellable) {
        Log.i(TAG, "Releasing :inference_worker so the kernel can reclaim its memory ($reason)")
        try {
            app.workerProcessManager.recycleWorker(forceKill = true)
        } catch (e: Exception) {
            Log.w(TAG, "worker release failed: ${e.message}")
        }
        try {
            app.lifecycleManager.inflightTextModelId = null
            app.lifecycleManager.evictModel()
        } catch (e: Exception) {
            Log.w(TAG, "evict after worker release failed: ${e.message}")
        }
        try {
            clearTtsWarm()
        } catch (_: Exception) {
        }
        try {
            app.workerResidency.clearKind("ALL")
        } catch (_: Exception) {
        }
    }
}
