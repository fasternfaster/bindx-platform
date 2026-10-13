package org.bindx.runtime.engine

import android.util.Log
import java.io.File

/**
 * SD 1.5 9-channel inpainting on the Hexagon NPU from an EPContext model folder
 * (text_encoder_npu, vae_encoder_npu, unet, vae_decoder_npu), with DPM-Solver++ 2M Karras and
 * classifier-free guidance. Each stage is opened, run, and closed in turn to keep peak RAM to
 * one graph. Nothing runs on the CPU execution provider.
 */
class EpContextInpaintPipeline(private val dir: File) {

    companion object {
        private const val TAG = "EpContextInpaint"
    }

    class Result(val argb: IntArray, val timingsMs: Map<String, Long>)

    /**
     * Image-to-image on the inpaint UNet, as diffusers StableDiffusionInpaintPipeline with a mask of
     * all ones: the source latent is noised to the start sigma for [strength] and denoised from there,
     * with the full-repaint mask and the masked-image latent of the all-masked (zero) image.
     */
    fun imageToImage(
        prompt: String,
        negativePrompt: String,
        imageArgb: IntArray,
        strength: Float,
        steps: Int = 28,
        guidance: Float = 7.5f,
        seed: Long = 42L,
        onStep: ((step: Int, total: Int) -> Unit)? = null,
    ): Result = generate(
        prompt, negativePrompt, imageArgb,
        IntArray(InpaintConditioning.SIZE * InpaintConditioning.SIZE) { -1 },
        steps, guidance, seed, strength, onStep,
    )

    fun generate(
        prompt: String,
        negativePrompt: String,
        imageArgb: IntArray,
        maskArgb: IntArray,
        steps: Int = 28,
        guidance: Float = 7.5f,
        seed: Long = 42L,
        strength: Float = 1f,
        onStep: ((step: Int, total: Int) -> Unit)? = null,
    ): Result {
        val timings = linkedMapOf<String, Long>()
        fun <T> timed(name: String, block: () -> T): T {
            val t0 = System.nanoTime()
            return block().also { timings[name] = (System.nanoTime() - t0) / 1_000_000 }
        }

        val (cond, uncond) = timed("text_encoder_load") {
            EpContextModel.open(File(dir, "text_encoder_npu"), EpContextModel.CLIP_L_TEXT_ENCODER_77)
        }.use { te ->
            timed("text_encoder_run") {
                val out = te.outputs.keys.single()
                te.run(mapOf("tokens" to ClipTokenizer.encode(prompt))).getValue(out) to
                    te.run(mapOf("tokens" to ClipTokenizer.encode(negativePrompt))).getValue(out)
            }
        }
        val enc = timed("vae_encoder_load") {
            EpContextModel.open(File(dir, "vae_encoder_npu"), EpContextModel.SD15_VAE_ENCODER_512)
        }.use { timed("vae_encoder_run") { InpaintConditioning.encode(it, imageArgb, maskArgb) } }
        val scheduler = DpmSolverMultistepKarras(steps)
        val rng = java.util.Random(seed)
        val noise = FloatArray(4 * 64 * 64) { rng.nextGaussian().toFloat() }
        var latents = if (strength >= 1f) {
            FloatArray(noise.size) { noise[it] * scheduler.initNoiseSigma }
        } else {
            scheduler.startAtStrength(strength)
            scheduler.addNoise(enc.imageLatent, noise)
        }
        timed("unet_load") {
            EpContextModel.open(File(dir, "unet"), EpContextModel.SD15_INPAINT_UNET_512)
        }.use { unet ->
            var npuNs = 0L
            var glueNs = 0L
            timed("unet_loop") {
                val out = unet.outputs.keys.single()
                val active = scheduler.activeTimesteps
                for ((k, t) in active.withIndex()) {
                    var g0 = System.nanoTime()
                    val sample = InpaintConditioning.unetSample(latents, enc.latentMask, enc.maskedImageLatent)
                    val ts = floatArrayOf(t.toFloat())
                    var n0 = System.nanoTime()
                    glueNs += n0 - g0
                    val epsC = unet.run(mapOf("sample" to sample, "timestep" to ts, "encoder_hidden_states" to cond)).getValue(out)
                    val epsU = if (guidance == 1f) null else {
                        unet.run(mapOf("sample" to sample, "timestep" to ts, "encoder_hidden_states" to uncond)).getValue(out)
                    }
                    g0 = System.nanoTime()
                    npuNs += g0 - n0
                    val eps = if (epsU == null) epsC else FloatArray(epsC.size) { epsU[it] + guidance * (epsC[it] - epsU[it]) }
                    latents = scheduler.step(eps, latents)
                    n0 = System.nanoTime()
                    glueNs += n0 - g0
                    onStep?.invoke(k + 1, active.size)
                }
            }
            timings["unet_npu_runs"] = npuNs / 1_000_000
            timings["unet_scheduler_cfg"] = glueNs / 1_000_000
        }
        val image = timed("vae_decoder_load") {
            EpContextModel.open(File(dir, "vae_decoder_npu"), EpContextModel.SD15_VAE_DECODER_512)
        }.use { dec ->
            timed("vae_decoder_run") {
                val z = FloatArray(latents.size) { latents[it] / InpaintConditioning.VAE_SCALE }
                dec.run(mapOf("latent_sample" to z)).getValue(dec.outputs.keys.single())
            }
        }
        val n = InpaintConditioning.SIZE * InpaintConditioning.SIZE
        fun px(v: Float) = (((v + 1f) * 127.5f) + 0.5f).toInt().coerceIn(0, 255)
        val argb = timed("postprocess") {
            IntArray(n) { i ->
                (0xFF shl 24) or (px(image[i]) shl 16) or (px(image[n + i]) shl 8) or px(image[2 * n + i])
            }
        }
        Log.i(TAG, "inpaint steps=$steps strength=$strength guidance=$guidance timesteps=${scheduler.activeTimesteps.toList()} timings=$timings")
        return Result(argb, timings)
    }
}
