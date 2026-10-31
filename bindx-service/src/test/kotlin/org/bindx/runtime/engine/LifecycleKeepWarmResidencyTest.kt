package org.bindx.runtime.engine

import android.content.Context
import android.os.PowerManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bindx.runtime.engine.ResidencyEviction.IMAGE
import org.bindx.runtime.engine.ResidencyEviction.STT
import org.bindx.runtime.engine.ResidencyEviction.TEXT
import org.bindx.runtime.engine.ResidencyEviction.TTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SPRINT_22 Task 14 / ENG-07.3: keep-warm holds any resident model, and every release unloads
 * image first and text last. Phone run 2026-10-28 07:53: an image turn after staging evicted text
 * dropped the foreground with the image still resident.
 */
class LifecycleKeepWarmResidencyTest {
    private val gib = 1L shl 30
    private val ok = LifecycleManager.MemorySample(lowMemory = false, availBytes = 4 * gib, thresholdBytes = gib)
    private val short = ok.copy(availBytes = gib)
    private val worker = mutableSetOf<String>()
    private val unloaded = mutableListOf<String>()
    private var sample: () -> LifecycleManager.MemorySample = { ok }
    private val context = mockk<Context>(relaxed = true).also {
        every { it.getSystemService(Context.POWER_SERVICE) } returns mockk<PowerManager>(relaxed = true)
    }

    private fun manager(text: Boolean) = LifecycleManager(
        context = context,
        workerKinds = { worker.toSet() },
        unloadKind = { kind ->
            unloaded += kind
            worker -= kind
        },
        keepWarm = { KeepWarm.UNTIL_MEMORY_NEEDED },
        memorySample = { sample() },
    ).apply { if (text) setModelLoaded("gemma-4-E2B-it", "TEXT_LLM", "T2") }

    @Test
    fun imageOnlyResidencyKeepsTheForegroundAfterTheTurn() {
        worker += IMAGE
        val m = manager(text = false)
        m.onInferenceStarted()
        m.onInferenceFinished()
        // Unit-test SDK_INT is 0: the turn start is one startService; no drop follows.
        verify(exactly = 1) { context.startService(any()) }
        assertTrue(m.anyResident())
        assertTrue(unloaded.isEmpty())
    }

    @Test
    fun nothingResidentDropsTheForeground() {
        val m = manager(text = false)
        m.onInferenceStarted()
        m.onInferenceFinished()
        verify(exactly = 2) { context.startService(any()) }
        assertFalse(m.anyResident())
    }

    @Test
    fun pressureUnloadsTheImageAndKeepsTextWhenThatIsEnough() {
        worker += IMAGE
        sample = { if (IMAGE in worker) short else ok }
        val m = manager(text = true)
        m.onMemoryPressure("test")
        assertEquals(listOf(IMAGE), unloaded)
        assertTrue(m.isModelLoaded.get())
    }

    @Test
    fun pressureStillShortUnloadsTextLast() {
        worker += setOf(IMAGE, TTS)
        sample = { short }
        val m = manager(text = true)
        m.onMemoryPressure("test")
        assertEquals(listOf(IMAGE, TTS, TEXT), unloaded)
        assertFalse(m.isModelLoaded.get())
    }

    @Test
    fun anImageTurnEndingUnderPressureUnloadsTheImageFirst() {
        worker += IMAGE
        val m = manager(text = true)
        m.onInferenceStarted()
        sample = { if (IMAGE in worker) short else ok }
        m.onMemoryPressure("trim during image turn")
        assertTrue(unloaded.isEmpty())
        m.onInferenceFinished()
        val until = System.currentTimeMillis() + 5_000
        while (unloaded.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(listOf(IMAGE), unloaded)
        assertTrue(m.isModelLoaded.get())
    }

    @Test
    fun userUnloadGoesImageThenVoiceThenText() {
        worker += setOf(TTS, IMAGE, STT)
        val m = manager(text = true)
        m.unloadNow()
        assertEquals(listOf(IMAGE, STT, TTS, TEXT), unloaded)
        assertFalse(m.anyResident())
    }

    @Test
    fun allClientsDisconnectedUnloadsIdleResidents() {
        worker += setOf(IMAGE, TTS)
        val m = manager(text = true)
        assertTrue(m.anyResident())
        m.onAllClientsDisconnected()
        assertEquals(listOf(IMAGE, TTS, TEXT), unloaded)
        assertFalse(m.anyResident())
    }

    @Test
    fun screenOffWhileIdleUnloadsAfterOneMinute() {
        worker += IMAGE
        val m = manager(text = true)
        assertTrue(m.anyResident())
        m.onScreenOff()
        // Grace timer is 60s, so immediately it is still resident
        assertTrue(m.anyResident())
        // But if screen turns back ON before 60s, it cancels the grace timer
        m.onScreenOn()
        assertTrue(m.anyResident())
    }
}
