package org.bindx.chat.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmRetryPolicyTest {
    @Test
    fun retryMessagesAreOneThroughThreeOfThree() {
        assertEquals("Retrying 1/3...", LlmRetryPolicy.retryMessage(1))
        assertEquals("Retrying 2/3...", LlmRetryPolicy.retryMessage(2))
        assertEquals("Retrying 3/3...", LlmRetryPolicy.retryMessage(3))
    }

    @Test
    fun allowsThreeRetriesAfterFirstFailure() {
        assertTrue(LlmRetryPolicy.shouldRetry(1, 500))
        assertTrue(LlmRetryPolicy.shouldRetry(2, 500))
        assertTrue(LlmRetryPolicy.shouldRetry(3, 500))
        assertFalse(LlmRetryPolicy.shouldRetry(4, 500))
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
