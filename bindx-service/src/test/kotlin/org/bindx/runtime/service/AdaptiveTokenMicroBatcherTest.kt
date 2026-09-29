package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveTokenMicroBatcherTest {
    @Test
    fun `flushes when reaching max batch token count`() {
        val flushed = mutableListOf<String>()
        val manual = ManualSchedule()
        val batcher = batcher(maxBatchTokens = 4, maxFlushDelayMs = 5000L, manual = manual, flushed = flushed)

        batcher.offer("The")
        batcher.offer(" quick")
        batcher.offer(" brown")
        assertEquals(0, flushed.size)

        batcher.offer(" fox")
        assertEquals(listOf("The quick brown fox"), flushed)

        manual.fire()
        assertEquals(listOf("The quick brown fox"), flushed)
    }

    @Test
    fun `flushes immediately on boundary punctuation`() {
        val flushed = mutableListOf<String>()
        val batcher = batcher(maxBatchTokens = 10, maxFlushDelayMs = 5000L, flushed = flushed)

        batcher.offer("Hello")
        batcher.offer(" world")
        assertEquals(0, flushed.size)

        batcher.offer(".")
        assertEquals(listOf("Hello world."), flushed)

        batcher.offer("\nNext")
        assertEquals(listOf("Hello world.", "\nNext"), flushed)
    }

    @Test
    fun `flushes remaining tokens on explicit flush`() {
        val flushed = mutableListOf<String>()
        val batcher = batcher(maxBatchTokens = 10, maxFlushDelayMs = 5000L, flushed = flushed)

        batcher.offer("Trailing")
        batcher.offer(" text")
        assertEquals(0, flushed.size)

        batcher.flush()
        assertEquals(listOf("Trailing text"), flushed)

        batcher.flush()
        assertEquals(listOf("Trailing text"), flushed)
    }

    @Test
    fun `flushes a lone token when the deadline fires`() {
        val flushed = mutableListOf<String>()
        var now = 1_000L
        val manual = ManualSchedule()
        val batcher =
            batcher(
                maxBatchTokens = 10,
                maxFlushDelayMs = 25L,
                clock = { now },
                manual = manual,
                flushed = flushed,
            )

        batcher.offer("First")
        assertEquals(0, flushed.size)

        now = 1_025L
        manual.fire()
        assertEquals(listOf("First"), flushed)
    }

    @Test
    fun `flushes a token immediately after the quiet gap`() {
        val flushed = mutableListOf<String>()
        var now = 1_000L
        val manual = ManualSchedule()
        val batcher =
            batcher(
                maxBatchTokens = 10,
                maxFlushDelayMs = 25L,
                clock = { now },
                manual = manual,
                flushed = flushed,
            )

        batcher.offer("One")
        now = 1_025L
        manual.fire()

        now = 1_050L
        batcher.offer("Two")
        assertEquals(listOf("One", "Two"), flushed)
    }

    @Test
    fun `coalesces tokens that arrive inside the window`() {
        val flushed = mutableListOf<String>()
        var now = 1_000L
        val manual = ManualSchedule()
        val batcher =
            batcher(
                maxBatchTokens = 10,
                maxFlushDelayMs = 25L,
                clock = { now },
                manual = manual,
                flushed = flushed,
            )

        batcher.offer("skip")
        now = 1_025L
        manual.fire()
        flushed.clear()

        now = 1_030L
        batcher.offer("A")
        batcher.offer("B")
        batcher.offer("C")
        assertEquals(0, flushed.size)

        now = 1_050L
        manual.fire()
        assertEquals(listOf("ABC"), flushed)
    }

    private fun batcher(
        maxBatchTokens: Int,
        maxFlushDelayMs: Long,
        clock: () -> Long = { 1_000L },
        manual: ManualSchedule = ManualSchedule(),
        flushed: MutableList<String>,
    ): AdaptiveTokenMicroBatcher = AdaptiveTokenMicroBatcher(
        maxBatchTokens = maxBatchTokens,
        maxFlushDelayMs = maxFlushDelayMs,
        clock = clock,
        schedule = manual::schedule,
    ) { chunk ->
        flushed.add(chunk)
        true
    }

    private class ManualSchedule {
        private var generation = 0
        private var pending: (() -> Unit)? = null

        fun schedule(
            delayMs: Long,
            task: () -> Unit,
        ): () -> Unit {
            val gen = ++generation
            pending = task
            return {
                if (gen == generation) pending = null
            }
        }

        fun fire() {
            val task = pending
            pending = null
            generation++
            task?.invoke()
        }
    }
}
