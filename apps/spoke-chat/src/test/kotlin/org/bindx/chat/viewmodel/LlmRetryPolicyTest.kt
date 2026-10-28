package org.bindx.chat.viewmodel

import org.bindx.client.ReconnectBudget
import org.bindx.core.BindXRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmRetryPolicyTest {
    @Test
    fun pipeRetryAndDaemonReconnectShareOneLimitOfThree() {
        assertEquals(3, LlmRetryPolicy.MAX_RETRIES)
        assertEquals(BindXRetry.MAX_RETRIES, LlmRetryPolicy.MAX_RETRIES)
        assertEquals(LlmRetryPolicy.MAX_RETRIES, ReconnectBudget().maxRetries)
    }

    @Test
    fun retryMessagesAreOneThroughThreeOfThree() {
        assertEquals("Retrying 1/3...", LlmRetryPolicy.retryMessage(1))
        assertEquals("Retrying 2/3...", LlmRetryPolicy.retryMessage(2))
        assertEquals("Retrying 3/3...", LlmRetryPolicy.retryMessage(3))
    }

    @Test
    fun allowsThreeRetriesAfterFirstFailureOfATruncatedPipe() {
        assertTrue(LlmRetryPolicy.shouldRetry(1, 508))
        assertTrue(LlmRetryPolicy.shouldRetry(2, 508))
        assertTrue(LlmRetryPolicy.shouldRetry(3, 508))
        assertFalse(LlmRetryPolicy.shouldRetry(4, 508))
    }

    @Test
    fun internalErrorFailsAtOnceWithoutRetry() {
        // Phone log 2026-10-27 12:10:54 ET: a follow-up that produced no tokens (500) was retried silently.
        assertFalse(LlmRetryPolicy.shouldRetry(1, org.bindx.core.BindXError.ERROR_INTERNAL))
        assertFalse(LlmRetryPolicy.shouldRetry(1, 500))
    }

    @Test
    fun noOtherErrorIsRetried() {
        for (code in listOf(400, 401, 403, 404, 405, 429, 507, 509, null)) {
            assertFalse("code $code", LlmRetryPolicy.shouldRetry(1, code))
        }
    }

    @Test
    fun doesNotRetryCancelled() {
        assertFalse(LlmRetryPolicy.shouldRetry(1, 499))
    }

    @Test
    fun doesNotRetryWorkerCrashed() {
        assertFalse(LlmRetryPolicy.shouldRetry(1, org.bindx.core.BindXError.ERROR_WORKER_CRASHED))
    }

    @Test
    fun doesNotRetryLane2WriteTimeout() {
        assertFalse(LlmRetryPolicy.shouldRetry(1, org.bindx.core.BindXError.ERROR_TIMEOUT))
        assertFalse(LlmRetryPolicy.shouldRetry(2, 408))
    }

    @Test
    fun doesNotRetryTextToImage() {
        assertFalse(LlmRetryPolicy.shouldRetry(1, 500, org.bindx.core.Modality.TEXT_TO_IMAGE))
        assertFalse(LlmRetryPolicy.shouldRetry(2, 500, org.bindx.core.Modality.TEXT_TO_IMAGE))
        assertFalse(LlmRetryPolicy.shouldRetry(1, 408, org.bindx.core.Modality.TEXT_TO_IMAGE))
    }

    @Test
    fun pipeTruncatedRemainsRetryableForTextLlm() {
        // 508 is a real truncate/mismatch; Hub must fix accounting. Do not special-case skip.
        assertTrue(LlmRetryPolicy.shouldRetry(1, 508))
        assertTrue(LlmRetryPolicy.shouldRetry(1, org.bindx.core.BindXError.ERROR_PIPE_TRUNCATED))
    }
}
