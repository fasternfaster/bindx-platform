package org.bindx.runtime.engine

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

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

    private fun runFrom(n: Int, strength: Float): Pair<FloatArray, FloatArray> {
        val s = DpmSolverMultistepKarras(n)
        s.startAtStrength(strength)
        var x = s.addNoise(FloatArray(16) { sin(it * 0.37).toFloat() }, FloatArray(16) { cos(it * 0.53).toFloat() })
        val noised = x.copyOf()
        for (t in s.activeTimesteps) {
            val eps = FloatArray(16) { (tanh(x[it].toDouble()) * 0.8 + 0.001 * t).toFloat() }
            x = s.step(eps, x)
        }
        return noised to x
    }

    @Test
    fun strengthTimestepsMatchDiffusers() {
        val a = DpmSolverMultistepKarras(28)
        assertEquals(12, a.startAtStrength(0.6f))
        assertArrayEquals(intArrayOf(523, 460, 394, 327, 261, 200, 146, 101, 66, 41, 24, 13, 7, 3, 1, 0), a.activeTimesteps)
        val b = DpmSolverMultistepKarras(8)
        assertEquals(4, b.startAtStrength(0.5f))
        assertArrayEquals(intArrayOf(299, 90, 12, 0), b.activeTimesteps)
        val c = DpmSolverMultistepKarras(20)
        assertEquals(14, c.startAtStrength(0.3f))
        assertArrayEquals(intArrayOf(69, 35, 15, 6, 2, 0), c.activeTimesteps)
    }

    @Test
    fun strengthNoiseAndSolveMatchDiffusers() {
        val (n28, x28) = runFrom(28, 0.6f)
        assertArrayEquals(floatArrayOf(0.868173f, 0.928522f, 0.759049f, 0.42783f), n28.copyOf(4), 1e-4f)
        assertArrayEquals(floatArrayOf(0.434993f, 0.495864f, 0.332829f, 0.067965f, -0.207639f, -0.466762f), x28.copyOf(6), 2e-3f)
        val (n8, x8) = runFrom(8, 0.5f)
        assertArrayEquals(floatArrayOf(0.638155f, 0.829015f, 0.831116f, 0.677351f), n8.copyOf(4), 1e-4f)
        assertArrayEquals(floatArrayOf(0.390817f, 0.550787f, 0.552626f, 0.422577f, 0.232663f, 0.046769f), x8.copyOf(6), 2e-3f)
        val (_, x20) = runFrom(20, 0.3f)
        assertArrayEquals(floatArrayOf(0.214916f, 0.483964f, 0.665361f, 0.7382f, 0.705402f, 0.589534f), x20.copyOf(6), 2e-3f)
    }
}
