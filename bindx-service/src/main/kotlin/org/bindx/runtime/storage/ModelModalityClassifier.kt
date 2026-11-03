package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.json.JSONObject

/**
 * Classifies models from sidecar JSON fields and weight-file metadata only.
 * Filenames are never used as a classification signal.
 * Extracted from [SafModelLoader]. Behavior unchanged.
 */
internal object ModelModalityClassifier {
    // 3: a GGUF whose mmproj has an audio encoder is tagged STT (speech-in); bumping rescans on upgrade.
    // 4: LFM3 variants from general.tags, one-model-per-folder mmproj rule, classificationError, VIDEO tag.
    // 5: an mmproj with a speech-out decoder (clip.has_gen_audio_encoder, LFM3-Audio / Omni) adds TTS.
    // 6: contextWindow without a sidecar is the GGUF's declared context_length (was a fixed 2048).
    const val CLASSIFICATION_SCHEMA = 6

    fun sidecarLookupKeys(
        id: String,
        jsonFileName: String,
    ): List<String> {
        val keys = linkedSetOf<String>()
        if (id.isNotBlank()) keys.add(id)
        val withoutJson = jsonFileName.removeSuffix(".json")
        if (withoutJson.isNotBlank()) keys.add(withoutJson)
        // Voice configs ship as `voice.onnx.json` next to weight `voice.onnx`
        if (withoutJson.endsWith(".onnx", ignoreCase = true)) {
            keys.add(withoutJson.dropLast(".onnx".length))
        }
        return keys.toList()
    }

    fun classifyFromSidecar(json: JSONObject): String? {
        // Prefer first usable entry when modality is comma-separated or modalities[] is present
        val modalityField = json.optString("modality")
        if (modalityField.contains(',') || modalityField.contains(';')) {
            modalityField.split(',', ';').map { it.trim() }.forEach { part ->
                normalizeKnownModality(part)?.let { return it }
            }
        } else {
            normalizeKnownModality(modalityField)?.let { return it }
        }
        val modalitiesArr = json.optJSONArray("modalities")
        if (modalitiesArr != null) {
            for (i in 0 until modalitiesArr.length()) {
                normalizeKnownModality(modalitiesArr.optString(i))?.let { return it }
            }
        }
        normalizeKnownModality(json.optString("task"))?.let { return it }
        normalizeKnownModality(json.optString("pipeline_tag"))?.let { return it }
        normalizeKnownModality(json.optString("use_case"))?.let { return it }

        val className = json.optString("_class_name")
        if (className.contains("Diffusion", ignoreCase = true) ||
            className.contains("StableDiffusion", ignoreCase = true)
        ) {
            return Modality.TEXT_TO_IMAGE
        }
        if (json.has("_diffusers_version")) {
            return Modality.TEXT_TO_IMAGE
        }

        val runtime = json.optString("runtime")
        if (runtime.contains("geniex", ignoreCase = true) || runtime.contains("qairt", ignoreCase = true)) {
            return Modality.TEXT_LLM
        }
        if (json.has("dialog")) {
            return Modality.TEXT_LLM
        }

        val engine = json.optString("engine")
        when {
            engine.equals("PIPER", ignoreCase = true) || engine.equals("PHONON_ONNX", ignoreCase = true) || engine.equals("PHONON", ignoreCase = true) -> return Modality.TTS

            engine.equals("WHISPER_CPP", ignoreCase = true) || engine.equals("WHISPER", ignoreCase = true) -> return Modality.STT

            engine.equals("STABLE_DIFFUSION_CPP", ignoreCase = true) ||
                engine.equals("STABLE_DIFFUSION", ignoreCase = true) -> return Modality.TEXT_TO_IMAGE

            engine.equals("QNN", ignoreCase = true) && (
                json.optString("use_case").contains("image", ignoreCase = true) ||
                    json.optString("modality").contains("image", ignoreCase = true) ||
                    json.optString("modality").contains("diffusion", ignoreCase = true)
                ) -> return Modality.TEXT_TO_IMAGE

            engine.equals("LLAMA_CPP", ignoreCase = true) -> return Modality.TEXT_LLM
        }

        if (json.has("phoneme_id_map") || json.has("piper_version") ||
            (json.has("espeak") && json.has("audio"))
        ) {
            return Modality.TTS
        }

        val architectures = json.optJSONArray("architectures")
        val arch =
            when {
                architectures != null && architectures.length() > 0 -> architectures.optString(0)
                else -> json.optString("model_type")
            }
        modalityFromArchitecture(arch)?.let { return it }
        return null
    }

    /**
     * Prefer explicit context_window, then context_length / n_ctx (GGUF/HF sidecars).
     * Returns 2048 only when none are present (weak default - UI must not treat it as a hard max).
     */
    fun parseContextWindow(json: JSONObject): Int {
        val candidates =
            listOf(
                json.optInt("context_window", 0),
                json.optInt("context_length", 0),
                json.optInt("n_ctx", 0),
                json.optJSONObject("dialog")?.optJSONObject("context")?.optInt("size", 0) ?: 0,
                json.optJSONObject("llama")?.optInt("context_length", 0) ?: 0,
                json.optJSONObject("llama")?.optInt("n_ctx", 0) ?: 0,
            )
        // 0 = unknown / not applicable (e.g. Whisper). UI must not treat this as a hard max.
        return candidates.firstOrNull { it > 0 } ?: 0
    }

    /**
     * Build a CSV of modality tags for multi-chip UI.
     * Supports `modalities` JSON array, comma-separated `modality`/`task`, and any-to-any / omni flags.
     */
    fun modalitiesCsvFromSidecar(json: JSONObject): String {
        val tags = linkedSetOf<String>()

        fun addRaw(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split(',', ';', '|').map { it.trim() }.filter { it.isNotBlank() }.forEach { part ->
                val omni = part.uppercase().replace('-', '_').replace(' ', '_')
                if (omni in setOf("ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY")) {
                    tags.add("ANY_TO_ANY")
                } else {
                    normalizeKnownModality(part)?.let { tags.add(it) } ?: tags.add(part.trim())
                }
            }
        }

        val arr = json.optJSONArray("modalities")
        if (arr != null) {
            for (i in 0 until arr.length()) addRaw(arr.optString(i))
        }
        addRaw(json.optString("modality"))
        addRaw(json.optString("task"))
        addRaw(json.optString("pipeline_tag"))
        addRaw(json.optString("use_case"))

        if (json.optBoolean("any_to_any", false) || json.optBoolean("omni", false) ||
            json.optString("architecture").equals("any-to-any", ignoreCase = true) ||
            json.optString("model_type").contains("omni", ignoreCase = true)
        ) {
            tags.add("ANY_TO_ANY")
        }

        return tags.joinToString(",")
    }

    fun normalizeKnownModality(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val key =
            raw
                .trim()
                .uppercase()
                .replace('-', '_')
                .replace(' ', '_')
        Modality.ALL.firstOrNull { it.equals(raw.trim(), ignoreCase = true) || it == key }?.let { return it }
        return when (key) {
            "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> Modality.TEXT_LLM
            "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> Modality.TTS
            "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> Modality.STT
            "IMAGE_GENERATION", "IMAGE_DIFFUSION", "TEXT_TO_IMAGE" -> Modality.TEXT_TO_IMAGE
            "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> Modality.IMAGE_EDIT
            "IMAGE_TEXT_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE_TO_TEXT" -> Modality.VISION
            else -> null
        }
    }

    fun modalityFromArchitecture(arch: String?): String? {
        if (arch.isNullOrBlank()) return null
        val a = arch.lowercase()
        return when {
            a.contains("whisper") -> Modality.STT
            a.contains("clip") -> Modality.VISION
            a.contains("diffusion") || a == "ldm" -> Modality.TEXT_TO_IMAGE
            else -> Modality.TEXT_LLM
        }
    }

    fun resolveModality(
        sidecarModality: String?,
        fileModality: String?,
        hasProjector: Boolean,
        isGenieOrQnn: Boolean = false,
        isLiteRt: Boolean = false,
    ): String {
        sidecarModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        fileModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        if (hasProjector) return Modality.VISION
        if (isGenieOrQnn) return Modality.TEXT_LLM
        return Modality.UNCLASSIFIED
    }
}
