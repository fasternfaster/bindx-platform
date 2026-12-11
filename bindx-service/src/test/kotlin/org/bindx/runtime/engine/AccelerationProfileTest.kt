package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccelerationProfileTest {
    @Test
    fun mapsProfilesToHubPreferences() {
        assertEquals(AccelerationPreference.AUTO, AccelerationProfile.preferenceOf("AUTO"))
        assertEquals(AccelerationPreference.PREFER_GPU, AccelerationProfile.preferenceOf("GPU"))
        assertEquals(AccelerationPreference.PREFER_NPU, AccelerationProfile.preferenceOf("NPU"))
        assertEquals(AccelerationPreference.CPU_ONLY, AccelerationProfile.preferenceOf("CPU"))
        assertNull(AccelerationProfile.preferenceOf("gpu"))
        for (p in listOf("AUTO", "GPU", "NPU", "CPU")) {
            assertEquals(p, AccelerationProfile.profileOf(AccelerationProfile.preferenceOf(p)!!))
        }
    }

    @Test
    fun ggufAllowsNpuAndRefusesGpuWithoutOpenCl() {
        assertNull(AccelerationProfile.problem("NPU", "m", "GGUF", qnnBin = false, ggufGpuAvailable = true))
        assertNotNull(AccelerationProfile.problem("GPU", "m", "GGUF", qnnBin = false, ggufGpuAvailable = false))
        assertNull(AccelerationProfile.problem("GPU", "m", "GGUF", qnnBin = false, ggufGpuAvailable = true))
        assertNull(AccelerationProfile.problem("CPU", "m", "GGUF", qnnBin = false, ggufGpuAvailable = false))
        assertNull(AccelerationProfile.problem("AUTO", "m", "GGUF", qnnBin = false, ggufGpuAvailable = false))
    }

    @Test
    fun liteRtAllowsAllAndQnnIsNpuOnly() {
        for (p in listOf("AUTO", "GPU", "NPU", "CPU")) {
            assertNull(AccelerationProfile.problem(p, "m", "LITERT", qnnBin = false, ggufGpuAvailable = false))
        }
        assertNotNull(AccelerationProfile.problem("GPU", "m", "QNN", qnnBin = true, ggufGpuAvailable = false))
        assertNotNull(AccelerationProfile.problem("CPU", "m", "QNN", qnnBin = true, ggufGpuAvailable = false))
        assertNull(AccelerationProfile.problem("NPU", "m", "QNN", qnnBin = true, ggufGpuAvailable = false))
        assertTrue(AccelerationProfile.problem("FAST", "m", "LITERT", qnnBin = false, ggufGpuAvailable = false)!!.contains("Unknown"))
    }

    @Test
    fun tiersFromBackendLabels() {
        assertEquals("GPU", AccelerationProfile.tierOf("Qualcomm Adreno GPU (OpenCL)"))
        assertEquals("NPU", AccelerationProfile.tierOf("Qualcomm Hexagon NPU"))
        assertEquals("NPU", AccelerationProfile.tierOf("QNN HTP NPU"))
        assertEquals("CPU", AccelerationProfile.tierOf("CPU"))
        assertEquals("", AccelerationProfile.tierOf(""))
        assertEquals("", AccelerationProfile.requiredTier("AUTO"))
        assertEquals("", AccelerationProfile.requiredTier(null))
        assertEquals("GPU", AccelerationProfile.requiredTier("GPU"))
    }
}
