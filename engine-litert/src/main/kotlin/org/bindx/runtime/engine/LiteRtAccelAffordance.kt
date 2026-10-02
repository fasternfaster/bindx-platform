package org.bindx.runtime.engine

/**
 * GPU/NPU load is allowed when the process is not in low-memory state and
 * available RAM covers the model file plus [MARGIN_BYTES] of workspace.
 * File size alone does not force CPU.
 */
object LiteRtAccelAffordance {
    /** Peak GPU/NPU load needs weights plus workspace beyond the file size. */
    const val MARGIN_BYTES: Long = 900L * 1024 * 1024

    fun allowed(
        lowMemory: Boolean,
        availMem: Long,
        modelSizeBytes: Long,
    ): Boolean {
        if (lowMemory) return false
        return availMem >= modelSizeBytes + MARGIN_BYTES
    }
}
