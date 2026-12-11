package org.bindx.runtime.ui.models

import org.bindx.runtime.engine.AccelerationPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ENG-16.2: format -> allowed accelerators map + clamp. */
class FormatAccelerationOptionsTest {
    @Test
    fun `GGUF allows AUTO, NPU, and CPU_ONLY`() {
        val allowed = allowedAccelerationPreferences("GGUF")
        assertEquals(
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            ),
            allowed,
        )
        assertEquals(
            allowed,
            allowedAccelerationPreferences("gguf"),
        )
    }

    @Test
    fun `LiteRT keeps full accelerator set`() {
        val allowed = allowedAccelerationPreferences("LiteRT")
        assertEquals(
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_GPU,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            ),
            allowed,
        )
    }

    @Test
    fun `other formats keep full accelerator set`() {
        assertEquals(allowedAccelerationPreferences("LiteRT"), allowedAccelerationPreferences("ONNX"))
        assertEquals(allowedAccelerationPreferences("LiteRT"), allowedAccelerationPreferences("QNN"))
        assertEquals(allowedAccelerationPreferences("LiteRT"), allowedAccelerationPreferences("BIN"))
    }

    @Test
    fun `clamp invalid GGUF preference to AUTO`() {
        assertEquals(
            AccelerationPreference.PREFER_NPU,
            clampAccelerationForFormat(AccelerationPreference.PREFER_NPU, "GGUF"),
        )
        assertEquals(
            AccelerationPreference.AUTO,
            clampAccelerationForFormat(AccelerationPreference.PREFER_GPU, "GGUF"),
        )
        assertEquals(
            AccelerationPreference.AUTO,
            clampAccelerationForFormat(AccelerationPreference.AUTO, "GGUF"),
        )
        assertEquals(
            AccelerationPreference.CPU_ONLY,
            clampAccelerationForFormat(AccelerationPreference.CPU_ONLY, "GGUF"),
        )
    }

    @Test
    fun `clamp leaves LiteRT preferences unchanged`() {
        listOf(
            AccelerationPreference.AUTO,
            AccelerationPreference.PREFER_GPU,
            AccelerationPreference.PREFER_NPU,
            AccelerationPreference.CPU_ONLY,
        ).forEach { pref ->
            assertEquals(pref, clampAccelerationForFormat(pref, "LiteRT"))
        }
    }

    @Test
    fun `unavailable reason explains GGUF GPU and NPU`() {
        val gpuReason = unavailableAccelerationReason(AccelerationPreference.PREFER_GPU, "GGUF")
        assertTrue(gpuReason!!.contains("GGUF", ignoreCase = true))
        assertTrue(gpuReason.contains("CPU", ignoreCase = true))
        assertNull(unavailableAccelerationReason(AccelerationPreference.PREFER_NPU, "GGUF"))
        assertNull(unavailableAccelerationReason(AccelerationPreference.AUTO, "GGUF"))
        assertNull(unavailableAccelerationReason(AccelerationPreference.CPU_ONLY, "GGUF"))
        assertNull(unavailableAccelerationReason(AccelerationPreference.PREFER_NPU, "LiteRT"))
    }

    @Test
    fun `detectModelFormat feeds the GGUF gate`() {
        val format = detectModelFormat("file:///storage/models/bonsai-1.7.gguf")
        assertEquals("GGUF", format)
        assertEquals(
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            ),
            allowedAccelerationPreferences(format),
        )
    }

    @Test
    fun `GGUF offers GPU only when an OpenCL device is present`() {
        assertEquals(
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_GPU,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            ),
            allowedAccelerationPreferences("GGUF", ggufGpuAvailable = true),
        )
        assertEquals(
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            ),
            allowedAccelerationPreferences("GGUF", ggufGpuAvailable = false),
        )
        assertNull(unavailableAccelerationReason(AccelerationPreference.PREFER_GPU, "GGUF", ggufGpuAvailable = true))
    }

    @Test
    fun `GGUF offers NPU`() {
        assertNull(unavailableAccelerationReason(AccelerationPreference.PREFER_NPU, "GGUF", ggufGpuAvailable = true))
        assertEquals(
            AccelerationPreference.PREFER_NPU,
            clampAccelerationForFormat(AccelerationPreference.PREFER_NPU, "GGUF", ggufGpuAvailable = true),
        )
    }

    @Test
    fun `GGUF GPU choice survives the clamp only when the GPU exists`() {
        assertEquals(
            AccelerationPreference.PREFER_GPU,
            clampAccelerationForFormat(AccelerationPreference.PREFER_GPU, "GGUF", ggufGpuAvailable = true),
        )
        assertEquals(
            AccelerationPreference.AUTO,
            clampAccelerationForFormat(AccelerationPreference.PREFER_GPU, "GGUF", ggufGpuAvailable = false),
        )
        assertTrue(
            unavailableAccelerationReason(AccelerationPreference.PREFER_GPU, "GGUF", ggufGpuAvailable = false)!!
                .contains("OpenCL"),
        )
    }

    @Test
    fun `resolveAccelerationPreference clamps GGUF preference when format provided`() {
        val prefs = io.mockk.mockk<android.content.SharedPreferences>(relaxed = true)
        io.mockk.every { prefs.contains(ModelTuningPrefs.accelKey("bonsai")) } returns true
        io.mockk.every {
            prefs.getString(ModelTuningPrefs.accelKey("bonsai"), AccelerationPreference.AUTO.name)
        } returns AccelerationPreference.PREFER_NPU.name

        // Without format: returns raw stored PREFER_NPU
        assertEquals(AccelerationPreference.PREFER_NPU, ModelTuningPrefs.resolveAccelerationPreference(prefs, "bonsai"))

        // With format GGUF: Hexagon NPU stays selected.
        assertEquals(
            AccelerationPreference.PREFER_NPU,
            ModelTuningPrefs.resolveAccelerationPreference(prefs, "bonsai", format = "GGUF"),
        )
    }
}
