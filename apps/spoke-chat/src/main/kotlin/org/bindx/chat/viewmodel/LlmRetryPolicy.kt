package org.bindx.chat.viewmodel

import org.bindx.core.BindXError
import org.bindx.core.BindXRetry
import org.bindx.core.Modality

/**
 * Chat-side TEXT_LLM retry after BindX onError.
 * Initial attempt is silent; each retry shows [retryMessage].
 *
 * Only a truncated pipe (508) is retried: it is a transport fault and the same request can succeed.
 * Every other error is deterministic or has its own handling, and a second attempt would hide it.
 * The turn fails at once and shows "Inference Error (code): message" (phone log 2026-10-27 12:10:54 ET:
 * a follow-up with no tokens, code 500, was silently retried and only "Retrying 1/3..." was visible).
 *
 * 508 (ERROR_PIPE_TRUNCATED) remains retryable for TEXT_LLM — it is a real
 * truncate/mismatch signal. Hub must emit COMPLETE.completionTokens equal to
 * CHUNK frames written (see PipedCallback.chunksWritten). Do not mask 508.
 */
object LlmRetryPolicy {
    /**
     * Number of retries after the first failed attempt (not counting the first try). The same limit as the
     * SDK's reconnect after the BindX daemon is killed ([BindXRetry.MAX_RETRIES]).
     */
    const val MAX_RETRIES = BindXRetry.MAX_RETRIES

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
        // Never automatically retry diffusion / text-to-image (IMG-02.5)
        if (modality == Modality.TEXT_TO_IMAGE) return false
        // attemptIndex is 1-based completed attempts so far
        if (attemptIndex >= MAX_ATTEMPTS) return false
        return errorCode == BindXError.ERROR_PIPE_TRUNCATED
    }
}
