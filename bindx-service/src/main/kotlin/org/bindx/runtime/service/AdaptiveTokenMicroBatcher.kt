package org.bindx.runtime.service

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Adaptive token micro-batcher for Binder `onToken` calls (`IPC-02.2`).
 * A token that arrives at least [maxFlushDelayMs] after the previous flush is sent alone.
 * Tokens that arrive inside that window accumulate and flush at the deadline,
 * or sooner at [maxBatchTokens] or a sentence boundary.
 */
class AdaptiveTokenMicroBatcher(
    private val maxBatchTokens: Int = 4,
    private val maxFlushDelayMs: Long = 25L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val schedule: (Long, () -> Unit) -> (() -> Unit) = ::defaultSchedule,
    private val onFlush: (String) -> Boolean,
) {
    private val buffer = StringBuilder()
    private var tokenCount = 0
    private var lastFlushTime = clock()
    private var cancelPending: (() -> Unit)? = null

    private fun isBoundary(token: String): Boolean = token.contains('\n') ||
        token.contains('.') ||
        token.contains('!') ||
        token.contains('?') ||
        token.contains('`') ||
        token.contains(':') ||
        token.contains(';') ||
        token.contains('，') ||
        token.contains('。') ||
        token.contains('！') ||
        token.contains('？')

    @Synchronized
    fun offer(token: String): Boolean {
        buffer.append(token)
        tokenCount++
        if (tokenCount >= maxBatchTokens || isBoundary(token)) {
            return flushLocked()
        }
        if (tokenCount == 1) {
            val since = (clock() - lastFlushTime).coerceAtLeast(0L)
            if (since >= maxFlushDelayMs) {
                return flushLocked()
            }
            armTimer(maxFlushDelayMs - since)
        }
        return true
    }

    @Synchronized
    fun flush(): Boolean = flushLocked()

    private fun armTimer(delayMs: Long) {
        cancelPending?.invoke()
        val task = {
            synchronized(this) {
                cancelPending = null
                flushLocked()
            }
            Unit
        }
        cancelPending = schedule(delayMs, task)
    }

    private fun flushLocked(): Boolean {
        val cancel = cancelPending
        cancelPending = null
        cancel?.invoke()
        if (buffer.isEmpty()) return true
        val text = buffer.toString()
        buffer.clear()
        tokenCount = 0
        lastFlushTime = clock()
        return try {
            onFlush(text)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val deadlineExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "bindx-token-batch").apply { isDaemon = true }
        }

        private fun defaultSchedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val future = deadlineExecutor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
            return {
                future.cancel(false)
                Unit
            }
        }
    }
}
