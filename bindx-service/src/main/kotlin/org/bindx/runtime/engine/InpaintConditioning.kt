package org.bindx.runtime.engine

/**
 * SD 1.5 inpainting conditioning at 512x512, matching diffusers StableDiffusionInpaintPipeline:
 * image in [-1, 1] NCHW, binary mask (1 = repaint), masked image = image where mask < 0.5 (0 elsewhere),
 * mask resized to the 64x64 latent grid by nearest neighbour, VAE latents scaled by [VAE_SCALE],
 * and the 9-channel UNet sample = cat(latent 4, mask 1, masked-image latent 4).
 */
object InpaintConditioning {
    const val SIZE = 512
    const val LATENT = 64
    const val VAE_SCALE = 0.18215f
    private const val PIXELS = SIZE * SIZE
    private const val LATENT_PIXELS = LATENT * LATENT

    /** ARGB_8888 pixels (row-major, 512x512) to [1, 3, 512, 512] in [-1, 1]. */
    fun imageToNchw(argb: IntArray): FloatArray {
        require(argb.size == PIXELS) { "expected ${SIZE}x$SIZE pixels, got ${argb.size}" }
        val out = FloatArray(3 * PIXELS)
        for (i in 0 until PIXELS) {
            val p = argb[i]
            out[i] = ((p shr 16) and 0xFF) / 127.5f - 1f
            out[PIXELS + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
            out[2 * PIXELS + i] = (p and 0xFF) / 127.5f - 1f
        }
        return out
    }

    /** Mask pixels (white = repaint) to a binary 512x512 mask, thresholded at 0.5 on luma. */
    fun maskFromPixels(argb: IntArray): FloatArray {
        require(argb.size == PIXELS) { "expected ${SIZE}x$SIZE mask pixels, got ${argb.size}" }
        return FloatArray(PIXELS) { i ->
            val p = argb[i]
            val luma = (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) / 255f
            if (luma >= 0.5f) 1f else 0f
        }
    }

    /** Image with the repaint region zeroed (mid-grey in [-1, 1]), as diffusers' `image * (mask < 0.5)`. */
    fun maskedImage(image: FloatArray, mask: FloatArray): FloatArray {
        require(image.size == 3 * PIXELS && mask.size == PIXELS)
        return FloatArray(image.size) { i -> if (mask[i % PIXELS] < 0.5f) image[i] else 0f }
    }

    /** 512x512 mask to the 64x64 latent grid, nearest neighbour (torch `interpolate` default). */
    fun maskToLatent(mask: FloatArray): FloatArray {
        require(mask.size == PIXELS)
        val scale = SIZE / LATENT
        return FloatArray(LATENT_PIXELS) { i -> mask[(i / LATENT) * scale * SIZE + (i % LATENT) * scale] }
    }

    /** VAE encoder output (posterior mean, unscaled) to SD latent space. */
    fun scaleLatent(raw: FloatArray): FloatArray = FloatArray(raw.size) { raw[it] * VAE_SCALE }

    /** 9-channel UNet sample [1, 9, 64, 64]: cat(latent 4, mask 1, masked-image latent 4). */
    fun unetSample(latent: FloatArray, latentMask: FloatArray, maskedImageLatent: FloatArray): FloatArray {
        require(latent.size == 4 * LATENT_PIXELS) { "latent has ${latent.size} values" }
        require(latentMask.size == LATENT_PIXELS) { "mask has ${latentMask.size} values" }
        require(maskedImageLatent.size == 4 * LATENT_PIXELS) { "masked-image latent has ${maskedImageLatent.size} values" }
        val out = FloatArray(9 * LATENT_PIXELS)
        latent.copyInto(out, 0)
        latentMask.copyInto(out, 4 * LATENT_PIXELS)
        maskedImageLatent.copyInto(out, 5 * LATENT_PIXELS)
        return out
    }

    /**
     * Runs the VAE encoder on the source image and on the masked image, and returns the scaled
     * latents with the latent mask. [encoder] is the `vae_encoder_npu` graph (sample -> latent).
     */
    fun encode(encoder: EpContextModel, imageArgb: IntArray, maskArgb: IntArray): Encoded {
        val image = imageToNchw(imageArgb)
        val mask = maskFromPixels(maskArgb)
        val inName = encoder.inputs.keys.single()
        val outName = encoder.outputs.keys.single()
        val imageLatent = scaleLatent(encoder.run(mapOf(inName to image)).getValue(outName))
        val maskedLatent = scaleLatent(encoder.run(mapOf(inName to maskedImage(image, mask))).getValue(outName))
        return Encoded(imageLatent, maskToLatent(mask), maskedLatent)
    }

    /** Scaled source-image latent (for image-to-image), latent mask, and scaled masked-image latent. */
    class Encoded(val imageLatent: FloatArray, val latentMask: FloatArray, val maskedImageLatent: FloatArray)
}
