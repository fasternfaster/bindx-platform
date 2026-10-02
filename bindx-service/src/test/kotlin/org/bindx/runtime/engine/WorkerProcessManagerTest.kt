package org.bindx.runtime.engine

import kotlinx.coroutines.runBlocking
import org.bindx.core.BindXError
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkerProcessManagerTest {
    @Test
    fun stateMovesFromDisconnectedToReadyToDeath() {
        val manager = WorkerProcessManager()
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())

        manager.onBindStarted()
        assertEquals(WorkerConnectionState.CONNECTING, manager.state())

        manager.onBinderReady(session(pid = 11))
        assertEquals(WorkerConnectionState.READY, manager.state())

        manager.binderDied()
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
    }

    @Test
    fun binderDiedNotifiesTheActiveTurn() {
        val manager = WorkerProcessManager()
        val crashes = mutableListOf<Int>()
        var idles = 0
        manager.setTurnListener(
            object : WorkerTurnListener {
                override fun onWorkerCrashed(errorCode: Int, message: String) {
                    crashes += errorCode
                }

                override fun onStatusIdle() {
                    idles++
                }
            },
        )
        manager.onBindStarted()
        manager.onBinderReady(session(pid = 11))

        manager.binderDied()

        assertEquals(listOf(BindXError.ERROR_WORKER_CRASHED), crashes)
        assertEquals(1, idles)
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
    }

    @Test
    fun recycleSetsRecyclingBeforeKillAndSuppressesWorkerCrashed() = runBlocking {
        lateinit var manager: WorkerProcessManager
        manager =
            WorkerProcessManager(
                killer = { pid ->
                    assertEquals(42, pid)
                    assertEquals(WorkerConnectionState.RECYCLING, manager.state())
                    Thread { manager.binderDied() }.apply { start() }.join()
                },
            )
        var crashes = 0
        var idles = 0
        manager.setTurnListener(
            object : WorkerTurnListener {
                override fun onWorkerCrashed(errorCode: Int, message: String) {
                    crashes++
                }

                override fun onStatusIdle() {
                    idles++
                }
            },
        )
        manager.onBindStarted()
        manager.onBinderReady(session(pid = 42))

        manager.recycleWorker(forceKill = true)

        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
        assertEquals(0, crashes)
        assertEquals(0, idles)
    }

    @Test
    fun binderDiedNotifiesEveryRegisteredTurnAndSkipsPlannedRecycle() {
        val crashes = mutableListOf<String>()
        var deaths = 0
        val manager = WorkerProcessManager(onUnexpectedDeath = { deaths++ })
        manager.addTurnListener(namedListener("a", crashes))
        manager.addTurnListener(namedListener("b", crashes))
        manager.onBindStarted()
        manager.onBinderReady(session(pid = 7))
        manager.binderDied()
        assertEquals(listOf("a", "b"), crashes)
        assertEquals(1, deaths)
    }

    private fun namedListener(name: String, crashes: MutableList<String>): WorkerTurnListener =
        object : WorkerTurnListener {
            override fun onWorkerCrashed(errorCode: Int, message: String) {
                crashes += name
            }

            override fun onStatusIdle() = Unit
        }

    private fun session(pid: Int): WorkerSession =
        object : WorkerSession {
            override val pid: Int = pid
        }
}
