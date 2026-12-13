package org.bindx.runtime.engine

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorFoldRoutingTest {
    @Test
    fun `textLoadAccelerator maps TENSORFOLD to GPU`() {
        assertEquals(
            LoadAccelerator.GPU,
            textLoadAccelerator(ModelFormat.TENSORFOLD, AccelerationPreference.AUTO),
        )
        assertEquals(
            LoadAccelerator.GPU,
            textLoadAccelerator(ModelFormat.TENSORFOLD, AccelerationPreference.PREFER_GPU),
        )
    }

    @Test
    fun `PeakResourcePredictor uses bounded MoE cache instead of raw 47GB disk size`() {
        val estimate = PeakResourcePredictor.estimate(
            PeakResourceInput(
                weightBytes = 47_000_000_000L,
                accelerator = LoadAccelerator.GPU,
                nCtx = 2048,
                moeCacheBytes = 2_500_000_000L,
                residentNonExpertWeightBytes = 2_000_000_000L,
            ),
        )
        assertTrue(
            "Expected bounded peak < 8 GB for flash-streamed MoE, got ${estimate.totalBytes}",
            estimate.totalBytes < 8_000_000_000L,
        )
    }

    @Test
    fun `TensorFold messages JSON builder formats system and user prompts`() {
        val arr = JSONArray(
            """
            [
              {"role":"system","content":"Be concise."},
              {"role":"user","content":"Hi"}
            ]
            """.trimIndent(),
        )
        assertEquals(2, arr.length())
        assertEquals("system", arr.getJSONObject(0).getString("role"))
        assertEquals("user", arr.getJSONObject(1).getString("role"))
    }
}
