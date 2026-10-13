package org.bindx.runtime.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin
import kotlin.math.tanh

/** Reference values from diffusers 0.41.0 DPMSolverMultistepScheduler (dpmsolver++, order 2, Karras). */
class DpmSolverMultistepKarrasTest {
    @Test
    fun timesteps28MatchDiffusers() {
        val s = DpmSolverMultistepKarras(28)
        assertArrayEquals(
            intArrayOf(999, 973, 946, 916, 885, 851, 815, 776, 733, 687, 637, 582, 523, 460, 394, 327, 261, 200, 146, 101, 66, 41, 24, 13, 7, 3, 1, 0),
            s.timesteps,
        )
        assertEquals(14.614647, s.sigmas[0], 1e-5)
        assertEquals(1.749423, s.sigmas[12], 1e-5)
        assertEquals(0.029168, s.sigmas[27], 1e-5)
        assertEquals(0.0, s.sigmas[28], 0.0)
    }

    @Test
    fun timesteps8MatchDiffusers() {
        val s = DpmSolverMultistepKarras(8)
        assertArrayEquals(intArrayOf(999, 890, 746, 549, 299, 90, 12, 0), s.timesteps)
        assertEquals(7.902945, s.sigmas[1], 1e-5)
        assertEquals(0.107199, s.sigmas[6], 1e-5)
    }

    private fun run(n: Int): FloatArray {
        val s = DpmSolverMultistepKarras(n)
        var x = FloatArray(16) { sin(it * 0.37).toFloat() }
        for (t in s.timesteps) {
            val eps = FloatArray(16) { (tanh(x[it].toDouble()) * 0.8 + 0.001 * t).toFloat() }
            x = s.step(eps, x)
        }
        return x
    }

    @Test
    fun stepsMatchDiffusers() {
        assertArrayEquals(floatArrayOf(-4.745154f, -2.573749f, -1.337444f, -0.772731f, -0.577144f, -0.641695f), run(28).copyOf(6), 2e-3f)
        assertArrayEquals(floatArrayOf(-4.316394f, -1.795831f, -0.618759f, -0.216661f, -0.088368f, -0.130502f), run(8).copyOf(6), 2e-3f)
    }
}
