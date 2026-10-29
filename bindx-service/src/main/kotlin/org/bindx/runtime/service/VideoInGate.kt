package org.bindx.runtime.service

import org.bindx.runtime.storage.Lfm3Family

/**
 * Video-in gate (`InferenceRequest.framesAreVideo`). A video turn runs only on a model whose catalog
 * modalities carry [Lfm3Family.VIDEO_TAG] (LFM3-VL, LFM3-Omni) and only on the llama.cpp engine. Any other
 * model refuses the turn with a clear reason. The frames are never sent on as separate images.
 */
object VideoInGate {
    /** Daemon check before the worker: the request shape and the selected model. Null when the turn may run. */
    fun modelProblem(
        framesAreVideo: Boolean,
        frameCount: Int,
        silent: Boolean,
        modelName: String,
        modalitiesCsv: String?,
    ): String? {
        if (!framesAreVideo) return null
        if (frameCount == 0) return "A video turn carries no frames."
        if (silent) return "A silent turn cannot carry video."
        if (!seesVideo(modalitiesCsv)) {
            return "$modelName cannot read video. Pick an LFM3-VL or LFM3-Omni model for video."
        }
        return null
    }

    /** Worker check once the engine is resident: video needs llama.cpp with a loaded projector. */
    fun engineProblem(framesAreVideo: Boolean, llama: Boolean, llamaHasProjector: Boolean, modelName: String): String? {
        if (!framesAreVideo) return null
        if (!llama) return "$modelName cannot read video: video runs only on GGUF (llama.cpp) models."
        if (!llamaHasProjector) return "$modelName cannot read video: no projector (mmproj) is loaded."
        return null
    }

    fun seesVideo(modalitiesCsv: String?): Boolean =
        modalitiesCsv.orEmpty().split(',').any { it.trim().equals(Lfm3Family.VIDEO_TAG, ignoreCase = true) }
}
