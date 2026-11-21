package org.bindx.runtime.engine

import android.content.Context
import android.util.Log
import java.io.File
import org.bindx.runtime.storage.ManifestPackGrouper

/**
 * SD 1.5 9-channel inpainting on the Hexagon NPU from an EPContext model folder
 * (text_encoder_npu, vae_encoder_npu, unet, vae_decoder_npu), with DPM-Solver++ 2M Karras and
 * classifier-free guidance. Text and VAE stages are opened, run, and closed in turn.
 * The UNet stays mapped across turns when [UNetWarmPolicy] says the peak fits, so the next
 * turn's `unet_load` is 0. Nothing runs on the CPU execution provider.
 */
class EpContextInpaintPipeline(
    private val dir: File,
    private val context: Context,
    private val graphs: WarmGraphHold<EpContextModel> = EpContextUNetResidency.hold,
) {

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
        val entryPoints = ManifestPackGrouper.readInpaintEntryPoints(dir)
            ?: throw IllegalStateException(
                "Inpaint pack ${dir.name} is missing or has incomplete ${ManifestPackGrouper.MANIFEST_FILE}",
            )
        val timings = linkedMapOf<String, Long>()
        fun <T> timed(name: String, block: () -> T): T {
            val t0 = System.nanoTime()
            return block().also { timings[name] = (System.nanoTime() - t0) / 1_000_000 }
        }

        val decision = EpContextUNetResidency.decide(context, dir)
        var keep = decision.hold
        Log.i(TAG, "unet warm decision=${if (keep) "HOLD" else "RELEASE"} ${decision.reason}")
        val unetDir = entryPoints.unetDir
        graphs.beginTurn()
        if (!keep) graphs.evict("policy", immediate = true)
        // A stage open can fail while the UNet is still mapped. Drop it and try that stage once more.
        fun <T> openStage(name: String, block: () -> T): T {
            try {
                return block()
            } catch (e: Exception) {
                if (!graphs.isWarm(unetDir)) throw e
                Log.w(TAG, "unet warm released so $name can load: ${e.message}")
                graphs.evict("share $name", immediate = true)
                keep = false
                return block()
            }
        }

        var completed = false
        try {
            val (cond, uncond) = openStage("text_encoder") {
                timed("text_encoder_load") {
                    EpContextModel.open(entryPoints.textEncoderDir, EpContextModel.CLIP_L_TEXT_ENCODER_77)
                }.use { te ->
                    timed("text_encoder_run") {
                        val out = te.outputs.keys.single()
                        te.run(mapOf("tokens" to ClipTokenizer.encode(prompt))).getValue(out) to
                            te.run(mapOf("tokens" to ClipTokenizer.encode(negativePrompt))).getValue(out)
                    }
                }
            }
            val enc = openStage("vae_encoder") {
                timed("vae_encoder_load") {
                    EpContextModel.open(entryPoints.vaeEncoderDir, EpContextModel.SD15_VAE_ENCODER_512)
                }.use { timed("vae_encoder_run") { InpaintConditioning.encode(it, imageArgb, maskArgb) } }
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
            val held = graphs.acquire(unetDir)
            timings["unet_load"] = held.openMs
            Log.i(TAG, "unet warm=${held.warm} unet_load=${held.openMs}ms")
            val unet = held.model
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
                    val epsU = if (guidance == 1f) {
                        null
                    } else {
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
            val image = openStage("vae_decoder") {
                timed("vae_decoder_load") {
                    EpContextModel.open(entryPoints.vaeDecoderDir, EpContextModel.SD15_VAE_DECODER_512)
                }.use { dec ->
                    timed("vae_decoder_run") {
                        val z = FloatArray(latents.size) { latents[it] / InpaintConditioning.VAE_SCALE }
                        dec.run(mapOf("latent_sample" to z)).getValue(dec.outputs.keys.single())
                    }
                }
            }
            val n = InpaintConditioning.SIZE * InpaintConditioning.SIZE
            fun px(v: Float) = (((v + 1f) * 127.5f) + 0.5f).toInt().coerceIn(0, 255)
            val argb = timed("postprocess") {
                IntArray(n) { i ->
                    (0xFF shl 24) or (px(image[i]) shl 16) or (px(image[n + i]) shl 8) or px(image[2 * n + i])
                }
            }
            val status = runCatching { File("/proc/self/status").readText() }.getOrDefault("")
            val rssKb = UNetWarmPolicy.procStatusKb(status, "VmRSS")
            val hwmKb = UNetWarmPolicy.procStatusKb(status, "VmHWM")
            timings["rss_kb"] = rssKb
            timings["hwm_kb"] = hwmKb
            Log.i(
                TAG,
                "inpaint steps=$steps strength=$strength guidance=$guidance holdAfter=$keep " +
                    "timesteps=${scheduler.activeTimesteps.toList()} timings=$timings " +
                    "permissibleBytes=${decision.permissibleBytes} hwmKb=$hwmKb",
            )
            completed = true
            return Result(argb, timings)
        } finally {
            graphs.finishTurn(keep && completed)
        }
    }
}
