package org.bindx.runtime.service

import org.bindx.core.BindXError
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.WorkerConnectionState

/**
 * A worker-reported 510 while the worker is still bound is a hardware-delegate recycle.
 * Unexpected death has already moved the manager to [WorkerConnectionState.DISCONNECTED]
 * and must not kill again. The daemon binding is left up.
 */
internal suspend fun BindXApplication.recycleOnHardwareFault(code: Int, message: String) {
    if (code != BindXError.ERROR_WORKER_CRASHED) return
    val manager = workerProcessManager
    val alive = manager.state() == WorkerConnectionState.READY ||
        manager.state() == WorkerConnectionState.CONNECTING
    if (!alive) return
    try {
        manager.onHardwareFailure(code, message)
    } finally {
        workerResidency.clear()
        lifecycleManager.isModelLoaded.set(false)
        lifecycleManager.loadedModelId = null
        lifecycleManager.loadedModelTier = null
        lifecycleManager.loadedModelModality = null
        lifecycleManager.loadedAccelerationPreference = null
        lifecycleManager.loadedNCtx = 0
    }
}
