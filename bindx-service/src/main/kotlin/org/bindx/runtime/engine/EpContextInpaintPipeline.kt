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

        val (cond, uncond) = timed("text_encoder") {
            EpContextModel.open(File(dir, "text_encoder_npu"), EpContextModel.CLIP_L_TEXT_ENCODER_77).use { te ->
                val out = te.outputs.keys.single()
                te.run(mapOf("tokens" to ClipTokenizer.encode(prompt))).getValue(out) to
                    te.run(mapOf("tokens" to ClipTokenizer.encode(negativePrompt))).getValue(out)
            }
        }
        val enc = timed("vae_encoder") {
            EpContextModel.open(File(dir, "vae_encoder_npu"), EpContextModel.SD15_VAE_ENCODER_512).use {
                InpaintConditioning.encode(it, imageArgb, maskArgb)
            }
        }
        val scheduler = DpmSolverMultistepKarras(steps)
        val rng = java.util.Random(seed)
        val noise = FloatArray(4 * 64 * 64) { rng.nextGaussian().toFloat() }
        var latents = if (strength >= 1f) {
            FloatArray(noise.size) { noise[it] * scheduler.initNoiseSigma }
        } else {
            scheduler.startAtStrength(strength)
            scheduler.addNoise(enc.imageLatent, noise)
        }
        timed("unet") {
            EpContextModel.open(File(dir, "unet"), EpContextModel.SD15_INPAINT_UNET_512).use { unet ->
                val out = unet.outputs.keys.single()
                val active = scheduler.activeTimesteps
                for ((k, t) in active.withIndex()) {
                    val sample = InpaintConditioning.unetSample(latents, enc.latentMask, enc.maskedImageLatent)
                    val ts = floatArrayOf(t.toFloat())
                    val epsC = unet.run(mapOf("sample" to sample, "timestep" to ts, "encoder_hidden_states" to cond)).getValue(out)
                    val eps = if (guidance == 1f) epsC else {
                        val epsU = unet.run(mapOf("sample" to sample, "timestep" to ts, "encoder_hidden_states" to uncond)).getValue(out)
                        FloatArray(epsC.size) { epsU[it] + guidance * (epsC[it] - epsU[it]) }
                    }
                    latents = scheduler.step(eps, latents)
                    onStep?.invoke(k + 1, active.size)
                }
            }
        }
        val image = timed("vae_decoder") {
            EpContextModel.open(File(dir, "vae_decoder_npu"), EpContextModel.SD15_VAE_DECODER_512).use { dec ->
                val z = FloatArray(latents.size) { latents[it] / InpaintConditioning.VAE_SCALE }
                dec.run(mapOf("latent_sample" to z)).getValue(dec.outputs.keys.single())
            }
        }
        val n = InpaintConditioning.SIZE * InpaintConditioning.SIZE
        fun px(v: Float) = (((v + 1f) * 127.5f) + 0.5f).toInt().coerceIn(0, 255)
        val argb = IntArray(n) { i ->
            (0xFF shl 24) or (px(image[i]) shl 16) or (px(image[n + i]) shl 8) or px(image[2 * n + i])
        }
        Log.i(TAG, "inpaint steps=$steps strength=$strength guidance=$guidance timesteps=${scheduler.activeTimesteps.toList()} timings=$timings")
        return Result(argb, timings)
    }
}
