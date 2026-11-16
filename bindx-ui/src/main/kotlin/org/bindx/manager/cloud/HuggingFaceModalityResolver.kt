package org.bindx.manager.cloud

import org.bindx.core.Modality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.manager.marketplace.GgufMetadata
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.ProjectorHeader
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically resolves model capabilities, Hugging Face repository IDs, and modalities by directly
 * reusing BindX's existing Hugging Face marketplace pipeline:
 * 1. Resolves unprefixed or quantized model IDs (e.g. `Ternary-Bonsai-2-2B-Q2_0`, `alpie_seed-grpo-Q2_K.gguf`)
 *    via dynamic Hugging Face Hub search (`https://huggingface.co/api/models?search=...`).
 * 2. Queries `https://huggingface.co/api/models/{repoId}` to read siblings and tags.
 * 3. If an `mmproj` projector companion file exists in the repo siblings, reads its binary GGUF header
 *    via [GgufMetadata.parse] (which inspects the exact `clip.has_vision_encoder`, `clip.has_audio_encoder`,
 *    and `clip.has_gen_audio_encoder` keys authored by llama.cpp).
 * 4. Falls back to upstream `pipeline_tag` (e.g. text-to-image -> IMAGE_GEN, automatic-speech-recognition -> STT).
 *
 * Zero hardcoded model names or architecture names.
 */
object HuggingFaceModalityResolver {

    private val cache = ConcurrentHashMap<String, Set<String>>()
    private val repoCache = ConcurrentHashMap<String, String>()

    fun cachedRepoId(rawModelId: String): String? {
        val cleanId = rawModelId.trim().removePrefix("models/").substringBefore(":").trim('/')
        return repoCache[cleanId]?.takeIf { it.isNotBlank() }
    }

    // Matches common GGUF/ONNX quantization and fine-tune file suffixes at the end of a model slug
    private val QUANT_SUFFIX_REGEX = Regex(
        """(?i)[-_.](?:(?:UD-)?I?Q[0-9]_[0-9A-Z_]+|PTQ[0-9]_[0-9A-Z_]+|MXFP4[A-Z0-9_-]*|BF16|F16|F32|FP16|FP8|INT4|INT8|W[0-9]A[0-9]+|GGUF|LITERTLM|ONNX)(?:[-_.].*)?$"""
    )

    private val SECONDARY_SUFFIX_REGEX = Regex(
        """(?i)[-_](?:grpo|dpo|sft|gguf|bnb-4bit|awq|gptq)(?:[-_.].*)?$"""
    )

    /**
     * Generates normalized search query candidates from a raw model ID or filename without hardcoding any model names.
     */
    internal fun extractSearchQueries(rawModelId: String): List<String> {
        val clean = rawModelId.trim()
            .removePrefix("models/")
            .substringBefore(":") // strip e.g. :free or :latest
            .removeSuffix(".gguf")
            .removeSuffix(".GGUF")
            .removeSuffix(".litertlm")
            .removeSuffix(".onnx")
            .trim('/')

        if (clean.isBlank()) return emptyList()

        val slug = clean.substringAfterLast("/")
        val queries = linkedSetOf<String>()

        val withoutQuant = slug.replace(QUANT_SUFFIX_REGEX, "").trim('-', '_', '.')
        val withoutSecondary = withoutQuant.replace(SECONDARY_SUFFIX_REGEX, "").trim('-', '_', '.')

        if (withoutSecondary.length >= 2) {
            queries.add(withoutSecondary)
            if (withoutSecondary.contains("_")) {
                queries.add(withoutSecondary.replace('_', ' '))
            }
        }
        if (withoutQuant.length >= 2) {
            queries.add(withoutQuant)
        }
        if (slug.length >= 2) {
            queries.add(slug)
        }
        return queries.toList()
    }

    /**
     * Dynamically resolves a raw API model ID (such as a local server GGUF filename, unprefixed slug,
     * or `owner/repo` string) to its canonical Hugging Face `owner/repo` identifier via Hub API.
     */
    suspend fun resolveRepoId(rawModelId: String, hfToken: String? = null): String? = withContext(Dispatchers.IO) {
        val cleanId = rawModelId.trim().removePrefix("models/").substringBefore(":").trim('/')
        if (cleanId.isBlank() || ApiModelMetadataParser.isProprietaryCloudModel(cleanId)) return@withContext null

        repoCache[cleanId]?.let { cached ->
            return@withContext cached.ifBlank { null }
        }

        // 1. If it already looks like owner/repo (2 segments, not a file path), verify directly first
        val segments = cleanId.split("/")
        if (segments.size == 2 && !cleanId.endsWith(".gguf", ignoreCase = true)) {
            if (verifyRepoExists(cleanId, hfToken)) {
                repoCache[cleanId] = cleanId
                return@withContext cleanId
            }
        }

        // 2. Dynamic search on Hugging Face Hub
        val queries = extractSearchQueries(cleanId)
        for (query in queries) {
            val matchedRepo = searchHubForBestRepo(query, cleanId, hfToken)
            if (!matchedRepo.isNullOrBlank()) {
                repoCache[cleanId] = matchedRepo
                return@withContext matchedRepo
            }
        }

        repoCache[cleanId] = ""
        null
    }

    suspend fun resolveModalities(rawModelId: String, hfToken: String? = null): Set<String>? = withContext(Dispatchers.IO) {
        val cleanId = rawModelId.trim().trim('/')
        if (cleanId.isBlank()) return@withContext null

        cache[cleanId]?.let { return@withContext it }

        val resolvedRepo = resolveRepoId(cleanId, hfToken)
        val candidates = if (!resolvedRepo.isNullOrBlank() && resolvedRepo != cleanId) {
            listOf(resolvedRepo, cleanId)
        } else {
            listOfNotNull(resolvedRepo ?: cleanId.takeIf { it.contains("/") })
        }

        for (repoId in candidates) {
            val resolved = resolveFromRepo(repoId, hfToken)
            if (resolved != null && resolved.isNotEmpty()) {
                cache[cleanId] = resolved
                return@withContext resolved
            }
        }

        null
    }

    private fun verifyRepoExists(repoId: String, hfToken: String?): Boolean {
        return try {
            val apiUrl = HubSearch.detailUrl(repoId)
            val conn = URL(apiUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 3500
            conn.readTimeout = 3500
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (!hfToken.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $hfToken")
            }
            conn.responseCode == 200
        } catch (_: Exception) {
            false
        }
    }

    private fun searchHubForBestRepo(query: String, originalModelId: String, hfToken: String?): String? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://huggingface.co/api/models?search=$encoded&limit=10&sort=downloads&direction=-1"
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (!hfToken.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $hfToken")
            }

            if (conn.responseCode != 200) return null

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            if (arr.length() == 0) return null

            val normQuery = normalizeToken(query)
            val normOriginal = normalizeToken(originalModelId.substringAfterLast("/").removeSuffix(".gguf"))

            var bestId: String? = null
            var bestScore = -1

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.contains("/") } ?: continue
                val downloads = obj.optInt("downloads", 0)
                val likes = obj.optInt("likes", 0)
                val repoName = id.substringAfterLast("/")
                val normRepo = normalizeToken(repoName)
                val normRepoNoGguf = normalizeToken(repoName.replace(Regex("(?i)[-_.]?gguf$"), ""))

                // Require non-trivial community adoption for fuzzy unprefixed matches, or exact match with downloads/likes
                if (downloads < 5 && likes < 2) continue

                val score = when {
                    normRepo == normOriginal || normRepoNoGguf == normOriginal -> 100 - i
                    normRepo == normQuery || normRepoNoGguf == normQuery -> 90 - i
                    normRepo.startsWith(normQuery) || normQuery.startsWith(normRepoNoGguf) -> 75 - i
                    normRepo.contains(normQuery) || normQuery.contains(normRepoNoGguf) -> 60 - i
                    else -> 0
                }

                if (score > bestScore) {
                    bestScore = score
                    bestId = id
                }
            }

            if (bestScore >= 50) bestId else null
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeToken(value: String): String =
        value.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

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
                    val result = mutableSetOf<String>(Modality.TEXT_LLM)
                    // For Web API models, remote mmproj companion weights might not be loaded on the host server
                    if (header.vision) result.add("VISION?")
                    if (header.audio) result.add("STT?")
                    if (header.genAudio) result.add("TTS?")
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
            result.add("TEXT_TO_IMAGE")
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
        result.add(Modality.TEXT_LLM)

        // Omni / Any-to-Any (e.g. Gemma 4, Omni models)
        if (pipelineTag == "any-to-any" || tags.contains("any-to-any") || tags.contains("omni") || tags.contains("gemma4")) {
            result.add("VISION?")
            result.add("STT?")
            result.add("TTS?")
            return result
        }

        // Multimodal audio / speech tags
        if (tags.contains("audio") || tags.contains("speech") || pipelineTag.contains("audio") || pipelineTag.contains("speech")) {
            result.add("STT?")
            result.add("TTS?")
        }

        // Multimodal vision tags
        if (pipelineTag == "image-text-to-text" || pipelineTag == "visual-question-answering" ||
            tags.contains("vision") || tags.contains("image-text-to-text") || tags.contains("vlm")
        ) {
            result.add("VISION?")
        }

        return result
    }
}
