package org.bindx.runtime.storage

/**
 * LiquidAI LFM3 family (Sprint 23). Every variant is `general.architecture = lfm3`; the base GGUF's
 * `general.tags` tell them apart, and the paired mmproj must carry the encoders the variant needs:
 *
 * - TEXT (LFM3-1.7B): no mmproj.
 * - VL (LFM3-VL): vision encoder; sees images and video (frames at 2 fps, a timestamp per frame pair).
 * - AUDIO (LFM3-Audio): audio encoder; hears speech (speech-in). Speech-out (LiquidCodec) is not wired.
 * - OMNI (LFM3-Omni): vision + audio encoders; sees images and video, hears speech.
 *
 * A multimodal variant without its mmproj, or with an mmproj that lacks an encoder it needs, is a
 * classification error: the model is listed but cannot load, and the error says why.
 */
internal object Lfm3Family {
    const val ARCH = "lfm3"

    /** modalitiesCsv tag of a model that takes video as frames. */
    const val VIDEO_TAG = "VIDEO"

    enum class Variant(val label: String, val needsVision: Boolean, val needsAudio: Boolean, val seesVideo: Boolean) {
        TEXT("LFM3", false, false, false),
        VL("LFM3-VL", true, false, true),
        AUDIO("LFM3-Audio", false, true, false),
        OMNI("LFM3-Omni", true, true, true),
    }

    /** The variant of an LFM3 base GGUF, or null for any other architecture (or an mmproj). */
    fun variant(info: WeightFileInspector.GgufInfo?): Variant? {
        if (info == null || !info.architecture.equals(ARCH, ignoreCase = true)) return null
        return variantFromTags(info.tags)
    }

    fun variantFromTags(tags: List<String>): Variant {
        val t = tags.map { it.lowercase() }.toSet()
        return when {
            "lfm3-omni" in t || "omni" in t -> Variant.OMNI
            "audio" in t || "speech" in t -> Variant.AUDIO
            "image-text-to-text" in t || "vision" in t || "video-text-to-text" in t -> Variant.VL
            else -> Variant.TEXT
        }
    }

    /**
     * The live system prompt. A pack whose weights ship a named `asr` chat template carries its own
     * (`tokenizer.chat_template.asr`); LFM3-Omni does not, and Liquid's Omni modeling code still
     * implements `transcribe_live` with the same chunked layout, so the prompt is this literal.
     */
    const val LIVE_ASR_PROMPT = "Perform live ASR."

    /**
     * True when the pack can recognise speech while it arrives. The encoder is the question, not the
     * chat template: every LFM3 variant that hears (`AUDIO`, `OMNI`) carries the same causal audio
     * encoder, so all of them stream. A pack without an audio encoder does not.
     */
    fun hearsLive(variant: Variant?): Boolean = variant != null && variant.needsAudio

    /** Why [variant] cannot run with the paired mmproj ([projectorName] null = none in the folder), or null. */
    fun projectorProblem(
        variant: Variant,
        modelName: String,
        projectorName: String?,
        projector: WeightFileInspector.GgufInfo?,
    ): String? {
        if (!variant.needsVision && !variant.needsAudio) {
            return if (projectorName == null) null else "$modelName is ${variant.label} (text only) but its folder holds $projectorName."
        }
        if (projectorName == null) {
            return "$modelName is ${variant.label} and needs its mmproj GGUF in the same folder."
        }
        val missing = buildList {
            if (variant.needsVision && projector?.hasVisionEncoder != true) add("vision")
            if (variant.needsAudio && projector?.hasAudioEncoder != true) add("audio")
        }
        if (missing.isEmpty()) return null
        return "$projectorName has no ${missing.joinToString(" or ")} encoder, which ${variant.label} needs."
    }
}
