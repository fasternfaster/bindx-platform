package org.bindx.chat.viewmodel

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coalesces high-frequency streaming token/status refresh requests into at most
 * one UI snapshot update per [minIntervalMs] window while guaranteeing an immediate
 * flush on the leading edge and on [flushNow].
 */
internal class StreamRefreshCoalescer(
    private val scope: CoroutineScope,
    private val minIntervalMs: Long = 24L,
    private val nowMs: () -> Long = { SystemClock.uptimeMillis() },
    private val onFlush: () -> Unit,
) {
    private var lastFlushMs: Long = 0L
    private var pendingJob: Job? = null

    fun request() {
        if (pendingJob?.isActive == true) return
        val now = nowMs()
        val elapsed = now - lastFlushMs
        if (lastFlushMs == 0L || elapsed >= minIntervalMs) {
            lastFlushMs = now
            onFlush()
            return
        }
        val waitMs = (minIntervalMs - elapsed).coerceAtLeast(1L)
        pendingJob = scope.launch {
            delay(waitMs)
            pendingJob = null
            lastFlushMs = nowMs()
            onFlush()
        }
    }

    fun flushNow() {
        pendingJob?.cancel()
        pendingJob = null
        lastFlushMs = nowMs()
        onFlush()
    }

    fun cancel() {
        pendingJob?.cancel()
        pendingJob = null
    }
}
