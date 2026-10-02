package org.bindx.runtime.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.BindXError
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
 * Binds `:inference_worker` and owns the death-versus-recycle decision.
 * [recycleWorker] publishes [WorkerConnectionState.RECYCLING] before the kill,
 * so [binderDied] on the binder thread suppresses error 510.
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
    private val recycleBarrier = AtomicReference<CompletableDeferred<Unit>?>(null)
    private var appContext: Context? = null
    private var bound = false

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                binder: IBinder?,
            ) {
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
            if (state.get() == WorkerConnectionState.RECYCLING) {
                return
            }
            session.set(readySession)
            if (readyWorker != null) worker.set(readyWorker)
            state.set(WorkerConnectionState.READY)
        }
    }

    override fun binderDied() {
        val listeners: List<WorkerTurnListener>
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
                    listeners = emptyList()
                    barrier = recycleBarrier.getAndSet(null)
                    unexpected = false
                }
                WorkerConnectionState.DISCONNECTED -> return
                else -> {
                    state.set(WorkerConnectionState.DISCONNECTED)
                    listeners = turnListeners.toList()
                    turnListeners.clear()
                    barrier = null
                    unexpected = true
                }
            }
        }
        if (unexpected) {
            try {
                onUnexpectedDeath()
            } catch (_: Exception) {
            }
        }
        listeners.forEach { listener ->
            listener.onWorkerCrashed(
                BindXError.ERROR_WORKER_CRASHED,
                "Inference worker process died",
            )
            listener.onStatusIdle()
        }
        barrier?.complete(Unit)
    }

    suspend fun recycleWorker(forceKill: Boolean) {
        val pid: Int
        val barrier = CompletableDeferred<Unit>()
        synchronized(gate) {
            pid = session.get()?.pid ?: -1
            recycleBarrier.set(barrier)
            state.set(WorkerConnectionState.RECYCLING)
        }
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
        unbind()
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

    private companion object {
        const val RECYCLE_WAIT_MS = 2_000L
    }
}
