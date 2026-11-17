package org.bindx.runtime.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.BindXError
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.worker.InferenceWorkerService
import org.bindx.runtime.internal.IInferenceWorker

enum class WorkerConnectionState {
    DISCONNECTED,
    CONNECTING,
    READY,
    RECYCLING,
}

interface WorkerTurnListener {
    fun onWorkerCrashed(errorCode: Int, message: String)

    fun onStatusIdle()
}

internal interface WorkerSession {
    val pid: Int
}

/**
 * Open Lane 2 write-end held by the daemon for one turn.
 * Unexpected death writes 0x04 and closes. A normal finish only closes.
 */
internal interface DaemonWriteEnd {
    fun writeWorkerCrashed()

    fun close()
}

/**
 * Binds `:inference_worker` and owns the death-versus-recycle decision.
 * The daemon keeps each turn's pipe write-end until the turn ends, so a
 * worker crash is an in-band 510 frame rather than pipe EOF.
 * [recycleWorker] publishes [WorkerConnectionState.RECYCLING] before the kill,
 * so [binderDied] on the binder thread suppresses a second error 510.
 * Unexpected death unbinds. The next [awaitWorker] binds again.
 * This manager does not rebind itself.
 */
class WorkerProcessManager(
    private val killer: (Int) -> Unit = { pid -> Process.killProcess(pid) },
    private val unbind: () -> Unit = {},
    private val onUnexpectedDeath: () -> Unit = {},
) : IBinder.DeathRecipient {
    private val gate = Any()
    private val state = AtomicReference(WorkerConnectionState.DISCONNECTED)
    private val session = AtomicReference<WorkerSession?>(null)
    private val worker = AtomicReference<IInferenceWorker?>(null)
    private val turnListeners = ArrayList<WorkerTurnListener>()
    private val turnPipes = ArrayList<TrackedPipe>()
    private val recycleBarrier = AtomicReference<CompletableDeferred<Unit>?>(null)
    private val recycleMutex = Mutex()
    private val pendingHardwareFailure = AtomicReference<Pair<Int, String>?>(null)
    private var appContext: Context? = null
    private var bound = false

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                binder: IBinder?,
            ) {
                if (state.get() != WorkerConnectionState.CONNECTING) {
                    return
                }
                if (binder == null) {
                    binderDied()
                    return
                }
                binder.linkToDeath(this@WorkerProcessManager, 0)
                val readyWorker = IInferenceWorker.Stub.asInterface(binder)
                onBinderReady(
                    object : WorkerSession {
                        override val pid: Int
                            get() = readyWorker.workerPid
                    },
                    readyWorker,
                )
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binderDied()
            }
        }

    fun state(): WorkerConnectionState = state.get()

    /** Replaces the listener list with one listener. Existing tests use this. */
    fun setTurnListener(listener: WorkerTurnListener?) {
        synchronized(gate) {
            turnListeners.clear()
            if (listener != null) turnListeners.add(listener)
        }
    }

    fun addTurnListener(listener: WorkerTurnListener) {
        synchronized(gate) {
            if (listener !in turnListeners) turnListeners.add(listener)
        }
    }

    fun removeTurnListener(listener: WorkerTurnListener) {
        synchronized(gate) {
            turnListeners.remove(listener)
        }
    }

    /** Daemon retains [writeEnd] until the turn ends or the worker dies. */
    fun attachTurnPipe(writeEnd: ParcelFileDescriptor) {
        attachTurnPipe(writeEnd, androidWriteEnd(writeEnd))
    }

    internal fun attachTurnPipe(end: DaemonWriteEnd) {
        attachTurnPipe(writeEnd = null, end = end)
    }

    /** Drop a write-end the caller is about to close. No-op if death already took it. */
    fun detachTurnPipe(writeEnd: ParcelFileDescriptor) {
        synchronized(gate) {
            turnPipes.removeAll { it.writeEnd === writeEnd }
        }
    }

    internal fun detachTurnPipe(end: DaemonWriteEnd) {
        synchronized(gate) {
            turnPipes.removeAll { it.end === end }
        }
    }

    fun bind(context: Context) {
        val app = context.applicationContext
        synchronized(gate) {
            val current = state.get()
            if (current == WorkerConnectionState.READY || current == WorkerConnectionState.CONNECTING) {
                return
            }
            appContext = app
            state.set(WorkerConnectionState.CONNECTING)
        }
        val intent = Intent(app, InferenceWorkerService::class.java)
        bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        if (!bound) {
            synchronized(gate) {
                if (state.get() == WorkerConnectionState.CONNECTING) {
                    state.set(WorkerConnectionState.DISCONNECTED)
                }
            }
        }
    }

    fun getWorker(): IInferenceWorker? = worker.get()

    suspend fun awaitWorker(context: Context, timeoutMs: Long = 10_000): IInferenceWorker {
        getWorker()?.let { ready ->
            if (state() == WorkerConnectionState.READY) return ready
        }
        bind(context)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = getWorker()
            if (ready != null && state() == WorkerConnectionState.READY) return ready
            delay(20)
        }
        throw IllegalStateException("Inference worker did not become ready")
    }

    internal fun onBindStarted() {
        synchronized(gate) {
            if (state.get() == WorkerConnectionState.DISCONNECTED) {
                state.set(WorkerConnectionState.CONNECTING)
            }
        }
    }

    internal fun onBinderReady(
        readySession: WorkerSession,
        readyWorker: IInferenceWorker? = null,
    ) {
        synchronized(gate) {
            if (state.get() != WorkerConnectionState.CONNECTING) {
                return
            }
            session.set(readySession)
            if (readyWorker != null) worker.set(readyWorker)
            state.set(WorkerConnectionState.READY)
        }
    }

    override fun binderDied() {
        val listeners: List<WorkerTurnListener>
        val pipes: List<TrackedPipe>
        val barrier: CompletableDeferred<Unit>?
        val unexpected: Boolean
        synchronized(gate) {
            val observed = state.get()
            session.set(null)
            worker.set(null)
            when (observed) {
                WorkerConnectionState.RECYCLING -> {
                    state.set(WorkerConnectionState.DISCONNECTED)
                    turnListeners.clear()
                    pipes = turnPipes.toList()
                    turnPipes.clear()
                    listeners = emptyList()
                    barrier = recycleBarrier.getAndSet(null)
                    unexpected = false
                }

                WorkerConnectionState.DISCONNECTED -> return

                else -> {
                    state.set(WorkerConnectionState.DISCONNECTED)
                    listeners = turnListeners.toList()
                    turnListeners.clear()
                    pipes = turnPipes.toList()
                    turnPipes.clear()
                    barrier = null
                    unexpected = true
                }
            }
        }
        if (unexpected) {
            dropBinding()
            try {
                onUnexpectedDeath()
            } catch (_: Exception) {
            }
            listeners.forEach { listener ->
                try {
                    listener.onStatusIdle()
                } catch (_: Exception) {
                }
            }
            pipes.forEach { pipe -> writeCrashFrame(pipe) }
            listeners.forEach { listener ->
                listener.onWorkerCrashed(
                    BindXError.ERROR_WORKER_CRASHED,
                    WORKER_CRASH_MESSAGE,
                )
            }
        } else {
            pipes.forEach { pipe ->
                try {
                    pipe.end.close()
                } catch (_: Exception) {
                }
            }
        }
        barrier?.complete(Unit)
    }

    /**
     * NPU or GPU delegate fault. [recycleWorker] marks RECYCLING, fails the
     * registered turn once, then kills the worker so the kernel reclaims vendor
     * driver allocations. Does not bind a replacement worker.
     */
    suspend fun onHardwareFailure(errorCode: Int, message: String) {
        synchronized(gate) {
            val observed = state.get()
            if (observed != WorkerConnectionState.READY && observed != WorkerConnectionState.CONNECTING) {
                return
            }
            pendingHardwareFailure.set(errorCode to message)
        }
        recycleWorker(forceKill = true)
    }

    suspend fun recycleWorker(forceKill: Boolean) {
        recycleMutex.withLock {
            recycleWorkerLocked(forceKill)
        }
    }

    private suspend fun recycleWorkerLocked(forceKill: Boolean) {
        val pid: Int
        val barrier = CompletableDeferred<Unit>()
        val reported: Pair<Int, String>?
        val listeners: List<WorkerTurnListener>
        val alreadyDown = synchronized(gate) {
            val current = state.get()
            val livePid = session.get()?.pid ?: -1
            current == WorkerConnectionState.DISCONNECTED && livePid <= 0 && worker.get() == null
        }
        if (alreadyDown) return
        synchronized(gate) {
            pid = session.get()?.pid ?: -1
            recycleBarrier.set(barrier)
            state.set(WorkerConnectionState.RECYCLING)
            reported = pendingHardwareFailure.getAndSet(null)
            listeners = if (reported != null) turnListeners.toList() else emptyList()
        }
        if (reported != null) {
            val (code, message) = reported
            listeners.forEach { listener ->
                listener.onWorkerCrashed(code, message)
                listener.onStatusIdle()
            }
        }
        dropBinding()
        if (forceKill && pid > 0) {
            killer(pid)
        }
        if (!barrier.isCompleted) {
            withTimeoutOrNull(RECYCLE_WAIT_MS) { barrier.await() }
        }
        synchronized(gate) {
            if (state.get() == WorkerConnectionState.RECYCLING) {
                state.set(WorkerConnectionState.DISCONNECTED)
                session.set(null)
                worker.set(null)
                recycleBarrier.compareAndSet(barrier, null)
            }
        }
    }

    private fun attachTurnPipe(writeEnd: ParcelFileDescriptor?, end: DaemonWriteEnd) {
        synchronized(gate) {
            turnPipes.add(TrackedPipe(writeEnd, end))
        }
    }

    private fun dropBinding() {
        if (bound) {
            val ctx = appContext
            if (ctx != null) {
                try {
                    ctx.unbindService(connection)
                } catch (_: Exception) {
                }
            }
            bound = false
        }
        try {
            unbind()
        } catch (_: Exception) {
        }
    }

    private fun writeCrashFrame(pipe: TrackedPipe) {
        try {
            pipe.end.writeWorkerCrashed()
        } catch (_: Exception) {
            try {
                pipe.end.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun androidWriteEnd(writeEnd: ParcelFileDescriptor): DaemonWriteEnd = object : DaemonWriteEnd {
        override fun writeWorkerCrashed() {
            try {
                writeEnd.close()
            } catch (_: Exception) {
            }
        }

        override fun close() {
            try {
                writeEnd.close()
            } catch (_: Exception) {
            }
        }
    }

    private class TrackedPipe(
        val writeEnd: ParcelFileDescriptor?,
        val end: DaemonWriteEnd,
    )

    private companion object {
        const val RECYCLE_WAIT_MS = 2_000L
        const val WORKER_CRASH_MESSAGE = "Inference worker process died"
    }
}
