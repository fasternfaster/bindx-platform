package org.bindx.runtime.engine.worker

import org.bindx.core.InferenceStatus

/**
 * When the next liveness beat is due. The first beat is one interval after start,
 * then about every [intervalMs], including while the caller is blocked in native code.
 */
internal class AliveBeatClock(
    private val intervalMs: Long,
    private val startedAtMs: Long,
) {
    private var nextAtMs: Long = startedAtMs + intervalMs

    fun take(nowMs: Long, open: Boolean): Long? {
        if (!open || nowMs < nextAtMs) return null
        nextAtMs = nowMs + intervalMs
        return (nowMs - startedAtMs).coerceAtLeast(0L)
    }

    fun millisUntil(nowMs: Long): Long = (nextAtMs - nowMs).coerceAtLeast(0L)
}

/**
 * Daemon thread that emits [onBeat] on its own. The engine thread can sit inside
 * a long native call and this loop still runs.
 */
internal class WorkerAlivePulse(
    private val startedAtMs: Long,
    intervalMs: Long = INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onBeat: (Long) -> Unit,
) : AutoCloseable {
    private val schedule = AliveBeatClock(intervalMs, startedAtMs)

    @Volatile
    private var open = true
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        thread = Thread(this::loop, THREAD_NAME).apply {
            isDaemon = true
            start()
        }
    }

    private fun loop() {
        while (open) {
            val elapsed = schedule.take(clock(), open)
            if (!open) return
            if (elapsed != null) {
                try {
                    onBeat(elapsed)
                } catch (_: Exception) {
                }
            }
            if (!open) return
            val wait = schedule.millisUntil(clock())
            if (wait <= 0L) continue
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                if (!open) return
            }
        }
    }

    override fun close() {
        open = false
        thread?.interrupt()
        thread?.join(JOIN_MS)
    }

    companion object {
        const val INTERVAL_MS = 10_000L
        const val THREAD_NAME = "bindx-worker-alive"
        private const val JOIN_MS = 500L
    }
}

/**
 * Forwards turn events and emits code 5 on a side thread until the turn is terminal.
 * Code 5 does not replace codes 0–4. Idle, error, and finish stop the beat.
 */
internal class WorkerAliveGate(
    private val downstream: WorkerTurnEvents,
    private val detail: String,
    private val startedAtMs: Long,
    intervalMs: Long = WorkerAlivePulse.INTERVAL_MS,
    clock: () -> Long = System::currentTimeMillis,
    startPulse: Boolean = true,
) : WorkerTurnEvents by downstream,
    AutoCloseable {
    private val lock = Any()
    private var open = true
    private val pulse: WorkerAlivePulse? = if (startPulse) {
        WorkerAlivePulse(
            startedAtMs = startedAtMs,
            intervalMs = intervalMs,
            clock = clock,
            onBeat = { elapsed -> beat(elapsed) },
        ).also { it.start() }
    } else {
        null
    }

    internal fun beat(elapsedMs: Long) {
        synchronized(lock) {
            if (!open) return
            downstream.onStatus(InferenceStatus.WORKER_ALIVE, detail, elapsedMs)
        }
    }

    override fun close() {
        synchronized(lock) { open = false }
        pulse?.close()
    }

    override fun onStatus(code: Int, detail: String, elapsedMs: Long) {
        synchronized(lock) {
            if (code == InferenceStatus.IDLE) open = false
            if (!open && code == InferenceStatus.WORKER_ALIVE) return
            downstream.onStatus(code, detail, elapsedMs)
        }
    }

    override fun onError(code: Int, message: String) {
        synchronized(lock) {
            open = false
            downstream.onError(code, message)
        }
    }

    override fun onFinished(chunksWritten: Int, promptTokens: Int, durationMs: Long, auditJson: String) {
        synchronized(lock) {
            open = false
            downstream.onFinished(chunksWritten, promptTokens, durationMs, auditJson)
        }
    }
}
