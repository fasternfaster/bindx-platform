package org.bindx.runtime.engine.worker

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkerPeakRssTest {
    private val status = "Name:\tbindx\nVmPeak:\t 9000 kB\nVmHWM:\t   812345 kB\nVmRSS:\t  700000 kB\n"

    @Test
    fun parsesVmHwmInKb() {
        assertEquals(812345L, WorkerPeakRss.statusKb(status, "VmHWM"))
        assertEquals(700000L, WorkerPeakRss.statusKb(status, "VmRSS"))
        assertEquals(0L, WorkerPeakRss.statusKb(status, "VmSwap"))
    }

    @Test
    fun resetWritesFiveThenReadsPeak() {
        val dir = createTempDir()
        val refs = File(dir, "clear_refs")
        val st = File(dir, "status").apply { writeText(status) }
        val peak = WorkerPeakRss(refs, st)
        peak.begin()
        assertEquals("5", refs.readText())
        assertEquals(812345L, peak.end())
        assertEquals(0L, peak.end())
        dir.deleteRecursively()
    }

    @Test
    fun failedResetReportsZeroNotLifetimePeak() {
        val dir = createTempDir()
        val st = File(dir, "status").apply { writeText(status) }
        val peak = WorkerPeakRss(File(dir, "missing/clear_refs"), st)
        peak.begin()
        assertEquals(0L, peak.end())
        dir.deleteRecursively()
    }
}
