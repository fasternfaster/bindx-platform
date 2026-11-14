package org.bindx.manager.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically resolves model capabilities and modalities by querying the Hugging Face Model API:
 * https://huggingface.co/api/models/{repo_id}
 *
 * Reads:
 * - pipeline_tag (e.g. "text-to-image", "automatic-speech-recognition", "text-to-speech", "image-text-to-text", "any-to-any")
 * - tags (e.g. "vision", "audio", "speech", "omni", "multimodal")
 * - base_model (follows quants like lmstudio-community/gemma-4-E2B-it-GGUF back to google/gemma-4-E2B-it)
 */
object HuggingFaceModalityResolver {

    private val cache = ConcurrentHashMap<String, Set<String>>()

    suspend fun resolveModalities(rawModelId: String, hfToken: String? = null): Set<String>? = withContext(Dispatchers.IO) {
        val cleanId = rawModelId.trim().trim('/')
        if (cleanId.isBlank()) return@withContext null

        cache[cleanId]?.let { return@withContext it }

        // Determine candidate Hugging Face repo IDs
        val candidates = mutableListOf<String>()
        if (cleanId.contains("/")) {
            candidates.add(cleanId)
        } else {
            // Unprefixed model name like "sd-turbo" -> stabilityai/sd-turbo
            when (cleanId.lowercase(Locale.US)) {
                "sd-turbo" -> candidates.add("stabilityai/sd-turbo")
                "whisper-tiny" -> candidates.add("openai/whisper-tiny")
                "whisper-base" -> candidates.add("openai/whisper-base")
                "whisper-small" -> candidates.add("openai/whisper-small")
                "whisper-medium" -> candidates.add("openai/whisper-medium")
                "whisper-large-v3" -> candidates.add("openai/whisper-large-v3")
                else -> candidates.add(cleanId)
            }
        }

        for (candidate in candidates) {
            val resolved = queryHfApi(candidate, hfToken)
            if (resolved != null && resolved.isNotEmpty()) {
                cache[cleanId] = resolved
                return@withContext resolved
            }
        }

        null
    }

    private fun queryHfApi(repoId: String, hfToken: String?, depth: Int = 0): Set<String>? {
        if (depth > 2) return null
        try {
            val url = URL("https://huggingface.co/api/models/$repoId")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (!hfToken.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $hfToken")
            }

            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val pipelineTag = json.optString("pipeline_tag").lowercase(Locale.US)

                val tags = mutableSetOf<String>()
                val tagArray = json.optJSONArray("tags")
                if (tagArray != null) {
                    for (i in 0 until tagArray.length()) {
                        tags.add(tagArray.optString(i).lowercase(Locale.US))
                    }
                }

                var modalities = parsePipelineAndTags(pipelineTag, tags, repoId)

                // If pipeline is generic (like any-to-any) or empty, and it has a base_model, inspect base model's config.json
                val baseModelTag = tags.firstOrNull { it.startsWith("base_model:") && !it.contains(":quantized:") }
                val targetRepoForConfig = if (baseModelTag != null) baseModelTag.substringAfter("base_model:") else repoId

                val configModalities = fetchConfigJsonModalities(targetRepoForConfig, hfToken)
                if (configModalities != null && configModalities.isNotEmpty()) {
                    return configModalities
                }

                if (modalities.isNotEmpty()) {
                    return modalities
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun fetchConfigJsonModalities(repoId: String, hfToken: String?): Set<String>? {
        try {
            val url = URL("https://huggingface.co/$repoId/raw/main/config.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (!hfToken.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $hfToken")
            }
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)

                val result = mutableSetOf<String>("TEXT")

                val hasVision = json.has("vision_config") || json.has("image_token_id")
                val hasAudioEncoder = json.has("audio_encoder_config") || json.has("audio_config")
                val hasAudioOut = json.has("codebooks") || json.has("audio_vocab_size") || json.has("audio_out_token_id")

                val arch = json.optJSONArray("architectures")?.optString(0) ?: ""

                when {
                    arch.contains("Lfm3Omni", ignoreCase = true) -> {
                        result.add("VISION")
                        result.add("STT")
                        result.add("TTS")
                    }
                    arch.contains("Lfm3Audio", ignoreCase = true) -> {
                        // LFM3-Audio has no vision config
                        result.add("STT")
                        result.add("TTS")
                    }
                    arch.contains("Gemma4", ignoreCase = true) -> {
                        // Gemma 4 supports Vision and Audio input (STT), no audio speech synthesis (TTS)
                        if (hasVision) result.add("VISION")
                        if (hasAudioEncoder) result.add("STT")
                    }
                    else -> {
                        if (hasVision) result.add("VISION")
                        if (hasAudioEncoder) result.add("STT")
                        if (hasAudioOut) result.add("TTS")
                    }
                }
                return result
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun parsePipelineAndTags(pipelineTag: String, tags: Set<String>, modelId: String): Set<String> {
        val result = mutableSetOf<String>()
        val lowerId = modelId.lowercase(Locale.US)

        // 1. Check for Image Gen / Diffusion
        if (pipelineTag == "text-to-image" || pipelineTag == "image-to-image" ||
            tags.contains("text-to-image") || tags.contains("diffusers")
        ) {
            result.add("IMAGE_GEN")
            return result
        }

        // 2. Check for pure STT
        if (pipelineTag == "automatic-speech-recognition" || pipelineTag == "audio-to-text") {
            result.add("STT")
            return result
        }

        // 3. Check for pure TTS
        if (pipelineTag == "text-to-speech") {
            result.add("TTS")
            return result
        }

        // 4. Default LLM starts with TEXT
        result.add("TEXT")

        // 5. Check LFM3 Audio specifically (never Vision)
        if (lowerId.contains("lfm3-audio") || tags.contains("lfm3-audio")) {
            result.add("STT")
            result.add("TTS")
            return result
        }

        // 6. Omni / Full Multimodal
        if (lowerId.contains("omni") || tags.contains("omni")) {
            result.add("VISION")
            result.add("STT")
            result.add("TTS")
            return result
        }

        // 7. Multimodal checks from pipeline or tags
        if (pipelineTag == "image-text-to-text" || pipelineTag == "visual-question-answering" ||
            tags.contains("vision") || tags.contains("image-text-to-text") || tags.contains("vlm")
        ) {
            result.add("VISION")
        }

        // Audio Input (STT) vs Output (TTS)
        if (tags.contains("speech-to-text") || tags.contains("stt") || tags.contains("asr")) {
            result.add("STT")
        }
        if (tags.contains("text-to-speech") || tags.contains("tts")) {
            result.add("TTS")
        }

        return result
    }
}
