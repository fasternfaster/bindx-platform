package org.bindx.runtime.engine

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * DPM-Solver++ 2M with Karras sigmas for SD 1.5 epsilon models, matching diffusers
 * DPMSolverMultistepScheduler(algorithm_type="dpmsolver++", solver_order=2, use_karras_sigmas=True)
 * with the SD 1.5 betas (scaled_linear 0.00085..0.012, 1000 steps), midpoint solver, final sigma 0,
 * and first-order first and last steps. Latents stay in VP space: init noise sigma is 1 and
 * model inputs are not rescaled.
 */
class DpmSolverMultistepKarras(val numSteps: Int) {

    companion object {
        const val TRAIN_STEPS = 1000
        private const val BETA_START = 0.00085
        private const val BETA_END = 0.012
        private const val RHO = 7.0

        /** sqrt((1 - alphaBar) / alphaBar) for every training timestep. */
        val trainSigmas: DoubleArray by lazy {
            val a = sqrt(BETA_START)
            val b = sqrt(BETA_END)
            var cum = 1.0
            DoubleArray(TRAIN_STEPS) { i ->
                val beta = (a + (b - a) * i / (TRAIN_STEPS - 1)).pow(2)
                cum *= 1.0 - beta
                sqrt((1.0 - cum) / cum)
            }
        }

        /** Continuous timestep for [sigma] by log-sigma interpolation over [trainSigmas]. */
        fun sigmaToT(sigma: Double): Double {
            val logS = ln(sigma)
            val logs = DoubleArray(TRAIN_STEPS) { ln(trainSigmas[it]) }
            var low = 0
            for (i in 0 until TRAIN_STEPS) if (logS - logs[i] >= 0) low = i
            low = low.coerceAtMost(TRAIN_STEPS - 2)
            val high = low + 1
            val w = ((logs[low] - logS) / (logs[low] - logs[high])).coerceIn(0.0, 1.0)
            return (1 - w) * low + w * high
        }
    }

    /** Karras sigmas, then 0. Size numSteps + 1. */
    val sigmas: DoubleArray

    /** Integer timesteps fed to the UNet, high to low. Size numSteps. */
    val timesteps: IntArray

    private var stepIndex = 0
    private var prevX0: FloatArray? = null

    init {
        require(numSteps >= 1)
        val sMin = trainSigmas.first()
        val sMax = trainSigmas.last()
        val minInv = sMin.pow(1 / RHO)
        val maxInv = sMax.pow(1 / RHO)
        sigmas = DoubleArray(numSteps + 1) { i ->
            if (i == numSteps) {
                0.0
            } else {
                val ramp = if (numSteps == 1) 0.0 else i.toDouble() / (numSteps - 1)
                (maxInv + ramp * (minInv - maxInv)).pow(RHO)
            }
        }
        timesteps = IntArray(numSteps) { sigmaToT(sigmas[it]).roundToInt() }
    }

    val initNoiseSigma = 1.0f

    /** First step index; above 0 after [startAtStrength]. */
    var startIndex = 0
        private set

    /** Timesteps still to run, from [startIndex]. */
    val activeTimesteps: IntArray get() = timesteps.copyOfRange(startIndex, numSteps)

    /**
     * Image-to-image start as diffusers get_timesteps: skip numSteps - int(numSteps * strength)
     * steps. Call before the first [step]; returns the start index.
     */
    fun startAtStrength(strength: Float): Int {
        require(strength > 0f && strength <= 1f) { "strength must be in (0, 1]" }
        check(stepIndex == startIndex && prevX0 == null) { "scheduler already stepped" }
        val init = minOf((numSteps * strength.toDouble()).toInt(), numSteps)
        require(init >= 1) { "strength $strength gives no steps at $numSteps steps" }
        startIndex = numSteps - init
        stepIndex = startIndex
        return startIndex
    }

    /** diffusers add_noise at the start sigma: alpha * x0 + sigmaT * noise. */
    fun addNoise(x0: FloatArray, noise: FloatArray): FloatArray {
        require(x0.size == noise.size)
        val s = sigmas[startIndex]
        val a = alpha(s)
        val st = sigmaT(s)
        return FloatArray(x0.size) { (a * x0[it] + st * noise[it]).toFloat() }
    }

    private fun alpha(s: Double) = 1.0 / sqrt(s * s + 1.0)
    private fun sigmaT(s: Double) = s * alpha(s)
    private fun lambda(s: Double) = ln(alpha(s)) - ln(sigmaT(s))

    /** One solver step: [eps] is the (guided) noise prediction at timesteps[stepIndex] for [sample]. */
    fun step(eps: FloatArray, sample: FloatArray): FloatArray {
        check(stepIndex < numSteps) { "all $numSteps steps already taken" }
        require(eps.size == sample.size)
        val i = stepIndex
        val s0 = sigmas[i]
        val s = sigmas[i + 1]
        val a0 = alpha(s0)
        val st0 = sigmaT(s0)
        val x0 = FloatArray(sample.size) { ((sample[it] - st0 * eps[it]) / a0).toFloat() }
        val firstOrder = i == 0 || i == numSteps - 1 || prevX0 == null
        val out = FloatArray(sample.size)
        if (s == 0.0) {
            x0.copyInto(out)
        } else {
            val at = alpha(s)
            val h = lambda(s) - lambda(s0)
            val ratio = sigmaT(s) / st0
            val k = at * (exp(-h) - 1.0)
            if (firstOrder) {
                for (j in out.indices) out[j] = (ratio * sample[j] - k * x0[j]).toFloat()
            } else {
                val h0 = lambda(s0) - lambda(sigmas[i - 1])
                val r0 = h0 / h
                val m1 = prevX0!!
                for (j in out.indices) {
                    val d1 = (x0[j] - m1[j]) / r0
                    out[j] = (ratio * sample[j] - k * x0[j] - 0.5 * k * d1).toFloat()
                }
            }
        }
        prevX0 = x0
        stepIndex++
        return out
    }
}
