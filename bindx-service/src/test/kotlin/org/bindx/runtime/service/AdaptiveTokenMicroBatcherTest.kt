package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveTokenMicroBatcherTest {

    @Test
    fun `flushes when reaching max batch token count`() {
        val flushed = mutableListOf<String>()
        val batcher = AdaptiveTokenMicroBatcher(maxBatchTokens = 4, maxFlushDelayMs = 5000L) { chunk ->
            flushed.add(chunk)
            true
        }

        batcher.offer("The")
        batcher.offer(" quick")
        batcher.offer(" brown")
        assertEquals(0, flushed.size)

        batcher.offer(" fox")
        assertEquals(1, flushed.size)
        assertEquals("The quick brown fox", flushed[0])
    }

    @Test
    fun `flushes immediately on boundary punctuation`() {
        val flushed = mutableListOf<String>()
        val batcher = AdaptiveTokenMicroBatcher(maxBatchTokens = 10, maxFlushDelayMs = 5000L) { chunk ->
            flushed.add(chunk)
            true
        }

        batcher.offer("Hello")
        batcher.offer(" world")
        assertEquals(0, flushed.size)

        batcher.offer(".")
        assertEquals(1, flushed.size)
        assertEquals("Hello world.", flushed[0])

        batcher.offer("\nNext")
        assertEquals(2, flushed.size)
        assertEquals("\nNext", flushed[1])
    }

    @Test
    fun `flushes remaining tokens on explicit flush`() {
        val flushed = mutableListOf<String>()
        val batcher = AdaptiveTokenMicroBatcher(maxBatchTokens = 10, maxFlushDelayMs = 5000L) { chunk ->
            flushed.add(chunk)
            true
        }

        batcher.offer("Trailing")
        batcher.offer(" text")
        assertEquals(0, flushed.size)

        batcher.flush()
        assertEquals(1, flushed.size)
        assertEquals("Trailing text", flushed[0])

        // Second flush does nothing
        batcher.flush()
        assertEquals(1, flushed.size)
    }

    @Test
    fun `flushes on time delay threshold`() {
        val flushed = mutableListOf<String>()
        val batcher = AdaptiveTokenMicroBatcher(maxBatchTokens = 10, maxFlushDelayMs = 10L) { chunk ->
            flushed.add(chunk)
            true
        }

        batcher.offer("First")
        Thread.sleep(15)
        batcher.offer("Second")

        assertEquals(1, flushed.size)
        assertEquals("FirstSecond", flushed[0])
    }
}
