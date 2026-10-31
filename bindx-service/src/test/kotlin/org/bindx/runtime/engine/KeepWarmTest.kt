package org.bindx.runtime.engine

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class KeepWarmTest {
    @Test
    fun defaultKeepsWarmForFiveMinutes() {
        assertEquals(KeepWarm.MINUTES_5, KeepWarm.fromPref(null))
        assertEquals(5L * 60_000L, KeepWarm.DEFAULT.holdMs)
        assertTrue(KeepWarm.DEFAULT.holds)
    }

    @Test
    fun noFixedSixtySecondUnload() {
        assertTrue(KeepWarm.entries.none { it.holdMs == 60_000L })
    }

    @Test
    fun offUnloadsAtOnceAndDoesNotHold() {
        assertEquals(0L, KeepWarm.OFF.holdMs)
        assertFalse(KeepWarm.OFF.holds)
    }

    @Test
    fun prefValuesRoundTrip() {
        KeepWarm.entries.forEach { assertEquals(it, KeepWarm.fromPref(it.prefValue)) }
        assertEquals(KeepWarm.entries.size, KeepWarm.entries.map { it.prefValue }.toSet().size)
    }

    @Test
    fun unknownPrefFailsFast() {
        assertThrows(IllegalArgumentException::class.java) { KeepWarm.fromPref("60000") }
    }

    @Test
    fun lowMemoryFlagReleases() {
        assertTrue(MemoryPressure.releases(lowMemory = true, availBytes = 8L shl 30, thresholdBytes = 1L shl 30))
    }

    @Test
    fun freeRamUnderOneAndAHalfThresholdsReleases() {
        val threshold = 1L shl 30
        assertTrue(MemoryPressure.releases(false, threshold + threshold / 2 - 1, threshold))
        assertFalse(MemoryPressure.releases(false, threshold + threshold / 2, threshold))
        assertFalse(MemoryPressure.releases(false, 4L shl 30, threshold))
    }

    @Test
    fun uiHiddenDoesNotRelease() {
        assertFalse(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }

    @Test
    fun backgroundAndOlderLowLevelsRelease() {
        assertTrue(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
        assertTrue(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(MemoryPressure.releasesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
    }
}
