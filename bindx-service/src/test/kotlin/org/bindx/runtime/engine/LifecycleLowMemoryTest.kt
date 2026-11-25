package org.bindx.runtime.engine

import android.content.Context
import android.os.PowerManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Application.onLowMemory is checked against a live MemoryInfo sample (phone run 2026-10-27:
 * a late low-memory report unloaded the warm model with nothing short).
 */
class LifecycleLowMemoryTest {
    private val gib = 1L shl 30
    private var releases = 0
    private var sample = LifecycleManager.MemorySample(lowMemory = false, availBytes = 4 * gib, thresholdBytes = gib)

    private fun manager(): LifecycleManager {
        val context = mockk<Context>(relaxed = true)
        every { context.getSystemService(Context.POWER_SERVICE) } returns mockk<PowerManager>(relaxed = true)
        return LifecycleManager(
            context = context,
            workerKinds = { emptySet() },
            unloadKind = { releases++ },
            keepWarm = { KeepWarm.UNTIL_MEMORY_NEEDED },
            memorySample = { sample },
        ).apply { setModelLoaded("gemma-4-E2B-it", "TEXT_LLM", "T2") }
    }

    @Test
    fun workerDeathForgetsTheResidentModelWithoutUnloading() {
        val m = manager()
        m.onWorkerGone("test")
        assertFalse(m.isModelLoaded.get())
        assertEquals(null, m.loadedModelId)
        assertEquals(0, releases)
        m.onWorkerGone("again")
        m.setModelLoaded("LFM3-Omni-2B-Q4_K_M", "TEXT_LLM", "T2")
        assertTrue(m.isModelLoaded.get())
    }

    @Test
    fun lowMemoryCallbackWithPlentyFreeKeepsTheModelWarm() {
        val m = manager()
        m.onLowMemoryCallback()
        assertEquals(0, releases)
        assertTrue(m.isModelLoaded.get())
    }

    @Test
    fun lowMemoryCallbackWithTheSystemFlagReleases() {
        val m = manager()
        sample = sample.copy(lowMemory = true)
        m.onLowMemoryCallback()
        assertEquals(1, releases)
        assertFalse(m.isModelLoaded.get())
    }

    @Test
    fun lowMemoryCallbackUnderOneAndAHalfThresholdsReleases() {
        val m = manager()
        sample = sample.copy(availBytes = gib + gib / 2 - 1)
        m.onLowMemoryCallback()
        assertEquals(1, releases)
    }

    @Test
    fun onMemoryPressureIgnoresBackgroundStartServiceFailure() {
        val context = mockk<Context>(relaxed = true)
        every { context.getSystemService(Context.POWER_SERVICE) } returns mockk<PowerManager>(relaxed = true)
        every { context.startService(any()) } throws IllegalStateException("Not allowed to start service: app is in background")
        val m = LifecycleManager(
            context = context,
            workerKinds = { emptySet() },
            unloadKind = { releases++ },
            keepWarm = { KeepWarm.UNTIL_MEMORY_NEEDED },
            memorySample = { sample },
        ).apply { setModelLoaded("gemma-4-E2B-it", "TEXT_LLM", "T2") }

        m.onMemoryPressure("onTrimMemory level 80")
        assertFalse(m.isModelLoaded.get())
    }
}
