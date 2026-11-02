package org.bindx.runtime.common.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareThermalMonitorTest {
    @Test
    fun onlyOnDieZonesCountAsSoc() {
        listOf("cpu-0-4-0", "cpuss-1-0", "gpuss-3", "nsphvx-0", "aoss-1", "ddr", "video", "camera-0", "mdmss-2", "soc_thermal", "BIG", "g3d")
            .forEach { assertTrue(it, HardwareThermalMonitor.isSocZoneType(it)) }
        listOf("pm8550ve_f_tz", "pmr735d_tz", "sys-therm-0", "battery", "ac", "pm8550-bcl-lvl0", "sdr0_pa", "mmw0", "usb", "skin-therm")
            .forEach { assertFalse(it, HardwareThermalMonitor.isSocZoneType(it)) }
    }

    @Test
    fun hottestValidReadingWins() {
        assertEquals(39.3f, HardwareThermalMonitor.socTempFromRaw(listOf(35100f, 39300f, -273000f, 0f))!!, 0.001f)
        assertEquals(41.0f, HardwareThermalMonitor.socTempFromRaw(listOf(41f, 30f))!!, 0.001f)
        assertNull(HardwareThermalMonitor.socTempFromRaw(listOf(-273000f, 0f)))
    }
}
