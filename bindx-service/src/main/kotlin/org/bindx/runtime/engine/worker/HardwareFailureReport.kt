package org.bindx.runtime.engine.worker

import org.bindx.core.BindXError
import org.bindx.core.InferenceStatus
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.HardwareDelegateFault

/** Lane 2 `0x04`, then idle, then error 510. The daemon recycles after that callback. */
internal fun reportHardwareDelegateFailure(
    writer: TokenPipeWriter?,
    events: WorkerTurnEvents,
    fault: HardwareDelegateFault,
    statusDetail: String,
    elapsedMs: Long,
) {
    val message = fault.message ?: "Hardware delegate failed"
    try {
        writer?.writeError(BindXError.ERROR_WORKER_CRASHED, message)
        writer?.close()
    } catch (_: Exception) {
    }
    events.onStatus(InferenceStatus.IDLE, statusDetail, elapsedMs)
    events.onError(BindXError.ERROR_WORKER_CRASHED, message)
}
