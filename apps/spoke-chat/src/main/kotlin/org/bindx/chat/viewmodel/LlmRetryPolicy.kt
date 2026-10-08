package org.bindx.chat.viewmodel

import org.bindx.core.BindXError
import org.bindx.core.Modality

/**
 * Chat-side TEXT_LLM retry after BindX onError.
 * Initial attempt is silent; each retry shows [retryMessage].
 *
 * 508 (ERROR_PIPE_TRUNCATED) remains retryable for TEXT_LLM — it is a real
 * truncate/mismatch signal. Hub must emit COMPLETE.completionTokens equal to
 * CHUNK frames written (see PipedCallback.chunksWritten). Do not mask 508.
 */
object LlmRetryPolicy {
    /** Number of retries after the first failed attempt (not counting the first try). */
    const val MAX_RETRIES = 3

    /** Total stream attempts = 1 initial + MAX_RETRIES. */
    const val MAX_ATTEMPTS = 1 + MAX_RETRIES

    fun delayMsBeforeRetry(retryIndex: Int): Long {
        // retryIndex is 1..MAX_RETRIES
        return when (retryIndex) {
            1 -> 400L
            2 -> 800L
            else -> 1200L
        }
    }

    /**
     * @param retryIndex 1-based retry number (1..MAX_RETRIES)
     */
    fun retryMessage(retryIndex: Int): String {
        val n = retryIndex.coerceIn(1, MAX_RETRIES)
        return "Retrying $n/$MAX_RETRIES..."
    }

    fun shouldRetry(
        attemptIndex: Int,
        errorCode: Int?,
        modality: String = Modality.TEXT_LLM,
    ): Boolean {
        // Never automatically retry diffusion / text-to-image (SPOKE-07.5)
        if (modality == Modality.TEXT_TO_IMAGE) return false
        // attemptIndex is 1-based completed attempts so far
        if (attemptIndex >= MAX_ATTEMPTS) return false
        // Do not retry user cancel
        if (errorCode == 499) return false
        // A stalled Lane 2 reader would block the worker again.
        if (errorCode == BindXError.ERROR_TIMEOUT) return false
        // Worker death keeps the daemon binding. The turn card offers a manual Retry.
        if (errorCode == BindXError.ERROR_WORKER_CRASHED) return false
        return true
    }
}
