package org.bindx.runtime.engine

import kotlinx.coroutines.runBlocking
import org.bindx.core.BindXError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun hardwareFaultRecyclesWithForceKillAndSkipsCpu() = runBlocking {
        lateinit var manager: WorkerProcessManager
        var kills = 0
        manager = WorkerProcessManager(
            killer = { pid ->
                kills++
                assertEquals(77, pid)
                assertEquals(WorkerConnectionState.RECYCLING, manager.state())
                Thread { manager.binderDied() }.apply { start() }.join()
            },
        )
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
        manager.onBinderReady(session(pid = 77))

        val attempted = mutableListOf<AcceleratorTier>()
        val thrown = runCatching {
            AcceleratorCascade.run(
                AcceleratorCascade.order(
                    AccelerationPreference.PREFER_GPU,
                    flagship = true,
                    hasAuxNpu = false,
                ),
            ) { tier ->
                attempted += tier
                if (tier == AcceleratorTier.GPU) AcceleratorStep.FAULT else AcceleratorStep.SUCCESS
            }
        }.exceptionOrNull()

        assertTrue(thrown is HardwareDelegateFault)
        assertEquals(AcceleratorTier.GPU, (thrown as HardwareDelegateFault).tier)
        manager.onHardwareFailure(BindXError.ERROR_WORKER_CRASHED, thrown.message ?: "")

        assertEquals(listOf(AcceleratorTier.GPU), attempted)
        assertEquals(1, kills)
        assertEquals(listOf(BindXError.ERROR_WORKER_CRASHED), crashes)
        assertEquals(1, idles)
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
        assertNull(manager.getWorker())

        manager.onHardwareFailure(BindXError.ERROR_WORKER_CRASHED, "again")
        assertEquals(1, kills)
    }

    @Test
    fun skippedGpuStillAttemptsCpuAndNpuFaultStopsTheCascade() {
        val skipped = mutableListOf<AcceleratorTier>()
        val winner = AcceleratorCascade.run(
            AcceleratorCascade.order(AccelerationPreference.PREFER_GPU, flagship = true, hasAuxNpu = false),
        ) { tier ->
            skipped += tier
            if (tier == AcceleratorTier.GPU) AcceleratorStep.SKIPPED else AcceleratorStep.SUCCESS
        }
        assertEquals(AcceleratorTier.CPU, winner)
        assertEquals(listOf(AcceleratorTier.GPU, AcceleratorTier.CPU), skipped)

        val npu = mutableListOf<AcceleratorTier>()
        val fault = runCatching {
            AcceleratorCascade.run(
                AcceleratorCascade.order(AccelerationPreference.PREFER_NPU, flagship = true, hasAuxNpu = true),
            ) { tier ->
                npu += tier
                if (tier == AcceleratorTier.NPU) AcceleratorStep.FAULT else AcceleratorStep.SUCCESS
            }
        }.exceptionOrNull()
        assertTrue(fault is HardwareDelegateFault)
        assertEquals(listOf(AcceleratorTier.NPU), npu)
    }

    @Test
    fun binderDiedWritesCrashFrameUnbindsAndDoesNotAdoptARestart() {
        var unbound = 0
        val manager = WorkerProcessManager(unbind = { unbound++ })
        var writes = 0
        var closes = 0
        manager.attachTurnPipe(
            object : DaemonWriteEnd {
                override fun writeWorkerCrashed() {
                    writes++
                    closes++
                }

                override fun close() {
                    closes++
                }
            },
        )
        manager.onBindStarted()
        manager.onBinderReady(session(pid = 4))
        manager.binderDied()

        assertEquals(1, writes)
        assertEquals(1, closes)
        assertEquals(1, unbound)
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
        assertNull(manager.getWorker())

        manager.onBinderReady(session(pid = 5))
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
        assertNull(manager.getWorker())
    }

    @Test
    fun plannedRecycleClosesThePipeWithoutASecondCrashFrame() = runBlocking {
        lateinit var manager: WorkerProcessManager
        manager = WorkerProcessManager(
            killer = {
                Thread { manager.binderDied() }.apply { start() }.join()
            },
        )
        var writes = 0
        var closes = 0
        manager.attachTurnPipe(
            object : DaemonWriteEnd {
                override fun writeWorkerCrashed() {
                    writes++
                }

                override fun close() {
                    closes++
                }
            },
        )
        manager.onBindStarted()
        manager.onBinderReady(session(pid = 3))

        manager.recycleWorker(forceKill = true)

        assertEquals(0, writes)
        assertEquals(1, closes)
        assertEquals(WorkerConnectionState.DISCONNECTED, manager.state())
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
