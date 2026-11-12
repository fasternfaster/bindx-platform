package org.bindx.runtime.storage

import java.io.File

/**
 * Does this model folder recognise speech while it arrives (SPEC STT-05.2)?
 *
 * The answer is the encoder, not the chat template: every LFM3 variant that hears carries the same causal
 * audio encoder, and LFM3-Omni ships no named `asr` template yet streams correctly on a 334-second fixture
 * (Sprint 32, host probe). A pack that hears without that encoder - a Gemma 4 `gemma4a` projector - stays
 * the silent whole-clip turn, and a folder whose headers cannot be read is not live.
 */
internal object LiveSpeechIn {
    /** The weights GGUF of a folder: a `.gguf` that is not a projector. Null when the folder has none. */
    fun weightsFile(folder: File): File? =
        folder.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && !isProjector(f.name) }
            ?.firstOrNull()

    /** The projector GGUF of a folder (the one llama.cpp pairs with the weights). */
    fun projectorFile(folder: File): File? =
        folder.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && isProjector(f.name) }
            ?.firstOrNull()

    private fun isProjector(name: String) = name.contains("mmproj", ignoreCase = true)

    /**
     * True when the folder holds an LFM3 pack that hears. Reads only the two GGUF headers; never a filename
     * other than the weights/projector split, and never a model name.
     */
    fun isLive(folder: File): Boolean {
        val weights = weightsFile(folder) ?: return false
        val projector = projectorFile(folder) ?: return false
        val info = weights.inputStream().use { WeightFileInspector.inspectGgufInfo(it, weights.name) } ?: return false
        if (!Lfm3Family.hearsLive(Lfm3Family.variant(info))) return false
        val proj = projector.inputStream().use { WeightFileInspector.inspectGgufInfo(it, projector.name) } ?: return false
        return proj.hasAudioEncoder == true
    }
}
