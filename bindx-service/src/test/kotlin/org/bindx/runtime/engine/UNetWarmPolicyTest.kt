package org.bindx.runtime.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UNetWarmPolicyTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    private fun flagship() = MemoryBudget(availMemBytes = 6 * gib, totalMemBytes = 12 * gib, lowMemory = false)

    private fun input(
        folderBytes: Long = 2 * gib,
        unetBytes: Long = 1200 * mib,
        companionBytes: Long = 300 * mib,
        budget: MemoryBudget = flagship(),
        thermalThrottle: Boolean = false,
        lowBattery: Boolean = false,
        memoryTrim: Boolean = false,
    ) = UNetWarmPolicy.Input(
        folderBytes,
        unetBytes,
        companionBytes,
        budget,
        thermalThrottle,
        lowBattery,
        memoryTrim,
    )

    @Test
    fun holdsWhenPeakFitsAndFolderIsUnder4Gb() {
        val decision = UNetWarmPolicy.decide(input())
        assertTrue(decision.reason, decision.hold)
        assertTrue(decision.peakBytes < decision.permissibleBytes)
    }

    @Test
    fun releasesWhenFolderIsNotUnder4Gb() {
        val atLimit = UNetWarmPolicy.decide(input(folderBytes = UNetWarmPolicy.PER_MODEL_FOLDER_LIMIT_BYTES))
        assertFalse(atLimit.hold)
        val over = UNetWarmPolicy.decide(input(folderBytes = UNetWarmPolicy.PER_MODEL_FOLDER_LIMIT_BYTES + 1))
        assertFalse(over.hold)
    }

    @Test
    fun releasesWhenPeakDoesNotFit() {
        val budget = MemoryBudget(availMemBytes = 2 * gib, totalMemBytes = 2 * gib, lowMemory = false)
        val decision = UNetWarmPolicy.decide(input(unetBytes = 1500 * mib, companionBytes = 0L, budget = budget))
        assertFalse(decision.reason, decision.hold)
    }

    @Test
    fun releasesOnTrimThermalAndLowBattery() {
        assertFalse(UNetWarmPolicy.decide(input(memoryTrim = true)).hold)
        assertFalse(UNetWarmPolicy.decide(input(thermalThrottle = true)).hold)
        assertFalse(UNetWarmPolicy.decide(input(lowBattery = true)).hold)
    }

    @Test
    fun releasesWithoutAMemoryReadingOrUNetSize() {
        val unread = MemoryBudget(0, 0, false)
        assertFalse(UNetWarmPolicy.decide(input(budget = unread)).hold)
        assertFalse(UNetWarmPolicy.decide(input(unetBytes = 0L)).hold)
    }

    @Test
    fun thermalTrimAndBatteryHelpers() {
        assertFalse(UNetWarmPolicy.thermalThrottle(UNetWarmPolicy.THERMAL_STATUS_CRITICAL - 1))
        assertTrue(UNetWarmPolicy.thermalThrottle(UNetWarmPolicy.THERMAL_STATUS_CRITICAL))
        assertFalse(UNetWarmPolicy.memoryTrim(UNetWarmPolicy.TRIM_MEMORY_RUNNING_LOW - 1))
        assertTrue(UNetWarmPolicy.memoryTrim(UNetWarmPolicy.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(UNetWarmPolicy.lowBattery(powerSave = true, level = 90, scale = 100))
        assertTrue(UNetWarmPolicy.lowBattery(powerSave = false, level = 15, scale = 100))
        assertFalse(UNetWarmPolicy.lowBattery(powerSave = false, level = 16, scale = 100))
        assertFalse(UNetWarmPolicy.lowBattery(powerSave = false, level = -1, scale = 100))
    }

    @Test
    fun stageBytesUseTheLargestCompanionBin() {
        val root = File(System.getProperty("java.io.tmpdir"), "unet-warm-${System.nanoTime()}").apply { mkdirs() }
        try {
            File(root, "unet").mkdirs()
            File(root, "unet/model.bin").writeBytes(ByteArray(10))
            File(root, "text_encoder_npu").mkdirs()
            File(root, "text_encoder_npu/model.bin").writeBytes(ByteArray(4))
            File(root, "vae_decoder_npu").mkdirs()
            File(root, "vae_decoder_npu/model.bin").writeBytes(ByteArray(7))
            assertEquals(10L, UNetWarmPolicy.stageBinBytes(root, "unet"))
            assertEquals(7L, UNetWarmPolicy.companionBytes(root))
            assertTrue(UNetWarmPolicy.directoryBytes(root) >= 21L)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun parsesProcStatusKilobytes() {
        val status = "VmRSS:\t   12345 kB\nVmHWM:\t   23456 kB\n"
        assertEquals(12345L, UNetWarmPolicy.procStatusKb(status, "VmRSS"))
        assertEquals(23456L, UNetWarmPolicy.procStatusKb(status, "VmHWM"))
        assertEquals(-1L, UNetWarmPolicy.procStatusKb(status, "VmSize"))
    }
}

class WarmGraphHoldTest {
    private class FakeGraph : AutoCloseable {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    private class ManualScheduler : WarmGraphHold.IdleScheduler {
        var delayMs = -1L
        private var block: (() -> Unit)? = null

        override fun schedule(delayMs: Long, block: () -> Unit): WarmGraphHold.Cancel {
            this.delayMs = delayMs
            this.block = block
            return WarmGraphHold.Cancel { this.block = null }
        }

        fun fire() {
            block?.invoke()
        }
    }

    private fun hold(scheduler: ManualScheduler, timeoutMs: Long? = 60_000L): WarmGraphHold<FakeGraph> = WarmGraphHold(
        open = { FakeGraph() },
        idleTimeoutMs = { timeoutMs },
        scheduler = scheduler,
    )

    @Test
    fun idleTimeoutReleasesAHeldGraph() {
        val scheduler = ManualScheduler()
        val graphs = hold(scheduler)
        val dir = File("unet-a").absoluteFile
        val first = graphs.acquire(dir)
        assertFalse(first.warm)
        assertTrue(first.openMs >= 0L)
        graphs.finishTurn(hold = true)
        assertEquals(60_000L, scheduler.delayMs)
        assertTrue(graphs.isWarm(dir))
        scheduler.fire()
        assertFalse(graphs.isWarm(dir))
        assertTrue(first.model.closed)
    }

    @Test
    fun keepWarmUntilMemoryIsNeededArmsNoTimer() {
        val scheduler = ManualScheduler()
        val graphs = hold(scheduler, timeoutMs = null)
        val dir = File("unet-g").absoluteFile
        val held = graphs.acquire(dir)
        graphs.finishTurn(hold = true)
        assertEquals(-1L, scheduler.delayMs)
        assertTrue(graphs.isWarm(dir))
        graphs.evict("memory trim")
        assertFalse(graphs.isWarm(dir))
        assertTrue(held.model.closed)
    }

    @Test
    fun nextTurnCancelsTheIdleTimeout() {
        val scheduler = ManualScheduler()
        val graphs = hold(scheduler)
        val dir = File("unet-b").absoluteFile
        graphs.acquire(dir)
        graphs.finishTurn(hold = true)
        graphs.beginTurn()
        val again = graphs.acquire(dir)
        assertTrue(again.warm)
        assertEquals(0L, again.openMs)
        scheduler.fire()
        assertTrue(graphs.isWarm(dir))
        graphs.finishTurn(hold = true)
        assertTrue(graphs.isWarm(dir))
    }

    @Test
    fun trimDuringATurnReleasesWhenTheTurnEnds() {
        val graphs = hold(ManualScheduler())
        val dir = File("unet-c").absoluteFile
        val held = graphs.acquire(dir)
        graphs.evict("memory trim")
        assertTrue(graphs.isWarm(dir))
        graphs.finishTurn(hold = true)
        assertFalse(graphs.isWarm(dir))
        assertTrue(held.model.closed)
    }

    @Test
    fun immediateEvictDropsTheGraphEvenDuringATurn() {
        val graphs = hold(ManualScheduler())
        val dir = File("unet-d").absoluteFile
        val held = graphs.acquire(dir)
        graphs.evict("share vae_decoder", immediate = true)
        assertFalse(graphs.isWarm(dir))
        assertTrue(held.model.closed)
        graphs.finishTurn(hold = true)
        assertFalse(graphs.isWarm(dir))
    }

    @Test
    fun aDifferentDirectoryClosesThePreviousGraph() {
        val graphs = hold(ManualScheduler())
        val firstDir = File("unet-e").absoluteFile
        val secondDir = File("unet-f").absoluteFile
        val first = graphs.acquire(firstDir)
        graphs.finishTurn(hold = true)
        val second = graphs.acquire(secondDir)
        assertFalse(second.warm)
        assertTrue(first.model.closed)
        assertFalse(graphs.isWarm(firstDir))
        assertTrue(graphs.isWarm(secondDir))
    }
}
