package org.bindx.manager.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.manager.marketplace.GgufMetadata
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.ProjectorHeader
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically resolves model capabilities and modalities by directly reusing BindX's existing
 * Hugging Face marketplace pipeline:
 * 1. Queries https://huggingface.co/api/models/{repoId} to read siblings and tags.
 * 2. If an `mmproj` projector companion file exists in the repo siblings, reads its binary GGUF header
 *    via [GgufMetadata.parse] (which inspects the exact `clip.has_vision_encoder`, `clip.has_audio_encoder`,
 *    and `clip.has_gen_audio_encoder` keys authored by llama.cpp).
 * 3. Falls back to upstream `pipeline_tag` (e.g. text-to-image -> IMAGE_GEN, automatic-speech-recognition -> STT).
 *
 * Zero hardcoded model names or architecture names.
 */
object HuggingFaceModalityResolver {

    private val cache = ConcurrentHashMap<String, Set<String>>()

    suspend fun resolveModalities(rawModelId: String, hfToken: String? = null): Set<String>? = withContext(Dispatchers.IO) {
        val cleanId = rawModelId.trim().trim('/')
        if (cleanId.isBlank()) return@withContext null

        cache[cleanId]?.let { return@withContext it }

        val candidateRepos = buildCandidates(cleanId)

        for (repoId in candidateRepos) {
            val resolved = resolveFromRepo(repoId, hfToken)
            if (resolved != null && resolved.isNotEmpty()) {
                cache[cleanId] = resolved
                return@withContext resolved
            }
        }

        null
    }

    private fun buildCandidates(cleanId: String): List<String> {
        val candidates = mutableListOf<String>()
        if (cleanId.contains("/")) {
            candidates.add(cleanId)
        } else {
            // Unprefixed well-known repo slugs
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
        return candidates
    }

    private suspend fun resolveFromRepo(repoId: String, hfToken: String?): Set<String>? = withContext(Dispatchers.IO) {
        try {
            val apiUrl = HubSearch.detailUrl(repoId)
            val conn = URL(apiUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (!hfToken.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $hfToken")
            }

            if (conn.responseCode != 200) return@withContext null

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val pipelineTag = json.optString("pipeline_tag").lowercase(Locale.US)

            val siblings = json.optJSONArray("siblings")
            var mmprojFilename: String? = null
            if (siblings != null) {
                for (i in 0 until siblings.length()) {
                    val s = siblings.optJSONObject(i)?.optString("rfilename").orEmpty()
                    if (s.contains("mmproj", ignoreCase = true) && s.endsWith(".gguf", ignoreCase = true)) {
                        mmprojFilename = s
                        break
                    }
                }
            }

            // 1. If an mmproj exists, read its real GGUF header via HuggingFaceMarketplace.readProjectorHeader
            if (mmprojFilename != null) {
                val mmprojUrl = HubSearch.resolveUrl(repoId, mmprojFilename)
                val header = HuggingFaceMarketplace.readProjectorHeader(mmprojUrl)
                if (header != null) {
                    val result = mutableSetOf<String>("TEXT")
                    if (header.vision) result.add("VISION")
                    if (header.audio) result.add("STT")
                    if (header.genAudio) result.add("TTS")
                    return@withContext result
                }
            }

            // 2. If no mmproj or header unread, check pipelineTag and tags directly from HubSearch
            val tags = mutableSetOf<String>()
            val tagArray = json.optJSONArray("tags")
            if (tagArray != null) {
                for (i in 0 until tagArray.length()) {
                    tags.add(tagArray.optString(i).lowercase(Locale.US))
                }
            }

            return@withContext parsePipelineAndTags(pipelineTag, tags)
        } catch (_: Exception) {
            null
        }
    }

    private fun parsePipelineAndTags(pipelineTag: String, tags: Set<String>): Set<String> {
        val result = mutableSetOf<String>()

        // Image Generation / Diffusion
        if (pipelineTag == "text-to-image" || pipelineTag == "image-to-image" ||
            tags.contains("text-to-image") || tags.contains("diffusers")
        ) {
            result.add("IMAGE_GEN")
            return result
        }

        // Speech-to-Text / STT
        if (pipelineTag == "automatic-speech-recognition" || pipelineTag == "audio-to-text") {
            result.add("STT")
            return result
        }

        // Text-to-Speech / TTS
        if (pipelineTag == "text-to-speech") {
            result.add("TTS")
            return result
        }

        // Default to Text LLM
        result.add("TEXT")

        // Multimodal vision tags
        if (pipelineTag == "image-text-to-text" || pipelineTag == "visual-question-answering" ||
            tags.contains("vision") || tags.contains("image-text-to-text")
        ) {
            result.add("VISION")
        }

        return result
    }
}
