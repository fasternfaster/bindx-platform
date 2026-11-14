package org.bindx.manager.cloud

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Metadata source provenance attribution for modality resolution.
 */
enum class ModalitySource {
    API_SCHEMA,      // Tier 1: Ingested from explicit upstream schema (e.g. OpenRouter input_modalities, task)
    HF_HUB,          // Tier 2: Dynamically resolved from Hugging Face Hub (pipeline_tag, tags, base_model)
    KNOWN_REGISTRY,  // Tier 2b: Fallback canonical family prefix map
    DEFAULT_TEXT,    // Tier 3: Honest default fallback strictly to Text
    USER_OVERRIDE    // Tier 4: User manually selected or toggled modality chips in UI
}

enum class ApiProtocol(
    val displayName: String,
    val inferencePath: String,
    val defaultModelsPath: String = "/v1/models",
) {
    OPENAI_CHAT("OpenAI Chat Completions", "/v1/chat/completions", "/v1/models"),
    OPENAI_RESPONSES("OpenAI Responses", "/v1/responses", "/v1/models"),
    ANTHROPIC_MESSAGES("Anthropic Messages", "/v1/messages", "/v1/models"),
    GEMINI("Google Gemini", "/v1beta/models", "/v1beta/models");

    companion object {
        fun fromDisplayName(name: String): ApiProtocol? =
            values().find { it.displayName.equals(name, ignoreCase = true) }
    }
}

data class DiscoveredApiModel(
    val id: String,
    val displayName: String,
    val author: String,
    val supportedModalities: Set<String>, // e.g. "TEXT", "IMAGE", "AUDIO"
    val modalitySource: ModalitySource,
    val contextWindow: Int,
    val maxOutputTokens: Int?,
    val supportsReasoning: Boolean,
    val supportsTopK: Boolean,
    val extraMetadata: Map<String, String> = emptyMap(),
)

/**
 * Defensive parser that normalizes upstream vendor models payloads across:
 * - OpenAI/Anthropic/OpenRouter "data" array envelopes
 * - Gemini "models" array envelopes (stripping "models/" prefix)
 * - 4-Tier modality resolution pipeline without active probe inference
 */
object ApiModelMetadataParser {

    private val KNOWN_VISION_PREFIXES = listOf(
        "gemini-2", "gemini-3", "gpt-4o", "gpt-4.1", "gpt-5", "o3", "o4",
        "claude-3", "claude-4", "pixtral", "qwen2.5-vl", "qwen3-vl",
        "gemma-3", "gemma-4", "llama-4", "llava", "internvl", "minicpm-v"
    )

    private val PROPRIETARY_API_PREFIXES = listOf(
        "gpt-3.5", "gpt-4", "gpt-5", "o1", "o3", "o4", "dall-e", "tts-1", "sora",
        "claude-", "gemini-", "grok-"
    )

    fun isProprietaryCloudModel(modelId: String): Boolean {
        val clean = modelId.substringAfterLast("/").lowercase(Locale.US)
        return PROPRIETARY_API_PREFIXES.any { clean.startsWith(it) }
    }

    private val NON_CHAT_PREFIXES = listOf(
        "text-embedding", "whisper", "tts-", "dall-e", "gpt-image", "sora"
    )

    /**
     * Parses models JSON response into a list of DiscoveredApiModel objects.
     */
    suspend fun parseModelsResponse(
        jsonString: String,
        author: String,
        protocol: ApiProtocol,
        hfToken: String? = null
    ): List<DiscoveredApiModel> {
        val root = try {
            JSONObject(jsonString)
        } catch (_: Exception) {
            return emptyList()
        }

        val modelsArray: JSONArray = when {
            root.has("data") -> root.optJSONArray("data") ?: JSONArray()
            root.has("models") -> root.optJSONArray("models") ?: JSONArray()
            else -> JSONArray()
        }

        val result = mutableListOf<DiscoveredApiModel>()

        for (i in 0 until modelsArray.length()) {
            val item = modelsArray.optJSONObject(i) ?: continue
            val rawId = item.optString("id").ifEmpty { item.optString("name") }
            if (rawId.isEmpty()) continue

            // Gemini envelopes prefix with "models/"
            val modelId = rawId.removePrefix("models/")
            val lowerId = modelId.lowercase(Locale.US)

            // Filter out pure embedding endpoints
            if (lowerId.contains("embedding")) {
                continue
            }

            // Display Name
            val displayName = when {
                item.has("display_name") -> item.optString("display_name")
                item.has("displayName") -> item.optString("displayName")
                item.has("name") -> item.optString("name").removePrefix("models/")
                else -> modelId
            }

            // 4-Tier Modality Resolution (with dynamic HF Hub lookup)
            val (modalities, source) = resolveModalities(item, modelId, hfToken)

            // Context window defensive fallback
            val contextWindow = resolveContextWindow(item, lowerId)

            // Max output tokens limit
            val maxOutput = when {
                item.has("outputTokenLimit") -> item.optInt("outputTokenLimit")
                item.has("top_provider") -> item.optJSONObject("top_provider")?.optInt("max_completion_tokens")
                item.has("max_output_tokens") -> item.optInt("max_output_tokens")
                else -> null
            }

            // Reasoning & TopK Knobs
            val supportedParams = item.optJSONArray("supported_parameters")
            var supportsReasoning = false
            var supportsTopK = protocol == ApiProtocol.ANTHROPIC_MESSAGES || protocol == ApiProtocol.GEMINI

            if (supportedParams != null) {
                for (p in 0 until supportedParams.length()) {
                    val param = supportedParams.optString(p)
                    if (param == "reasoning" || param == "reasoning_effort" || param == "thinking") {
                        supportsReasoning = true
                    }
                    if (param == "top_k") {
                        supportsTopK = true
                    }
                }
            } else if (lowerId.contains("o1") || lowerId.contains("o3") || lowerId.contains("o4") || lowerId.contains("thinking")) {
                supportsReasoning = true
            }

            // Extra Metadata Map
            val extra = mutableMapOf<String, String>()
            item.optString("owned_by").takeIf { it.isNotEmpty() }?.let { extra["owned_by"] = it }
            item.optString("description").takeIf { it.isNotEmpty() }?.let { extra["description"] = it }
            item.optString("expiration_date").takeIf { it.isNotEmpty() }?.let { extra["expiration_date"] = it }
            HuggingFaceModalityResolver.cachedRepoId(modelId)?.let { extra["hf_repo"] = it }
            if (lowerId.endsWith(":free") || lowerId.contains("-free")) {
                extra["is_free_tier"] = "true"
            }

            item.optJSONObject("pricing")?.let { pricing ->
                val promptPrice = pricing.optString("prompt")
                val completionPrice = pricing.optString("completion")
                if (promptPrice == "0" && completionPrice == "0") {
                    extra["is_free_tier"] = "true"
                }
                if (promptPrice.isNotEmpty() && completionPrice.isNotEmpty()) {
                    extra["pricing"] = "\$$promptPrice / \$$completionPrice per 1M"
                }
            }

            result.add(
                DiscoveredApiModel(
                    id = modelId,
                    displayName = displayName,
                    author = author,
                    supportedModalities = modalities,
                    modalitySource = source,
                    contextWindow = contextWindow,
                    maxOutputTokens = maxOutput?.takeIf { it > 0 },
                    supportsReasoning = supportsReasoning,
                    supportsTopK = supportsTopK,
                    extraMetadata = extra
                )
            )
        }

        return result
    }

    private suspend fun resolveModalities(
        item: JSONObject,
        modelId: String,
        hfToken: String?
    ): Pair<Set<String>, ModalitySource> {
        val lowerId = modelId.lowercase(Locale.US)

        // Tier 1: Authoritative API Schema
        val arch = item.optJSONObject("architecture")
        if (arch != null && arch.has("input_modalities")) {
            val inputMods = arch.optJSONArray("input_modalities")
            if (inputMods != null) {
                val set = mutableSetOf<String>()
                for (j in 0 until inputMods.length()) {
                    val mod = inputMods.optString(j).uppercase(Locale.US)
                    when (mod) {
                        "TEXT" -> set.add("TEXT")
                        "IMAGE" -> set.add("VISION")
                        "AUDIO" -> { set.add("STT"); set.add("TTS") }
                    }
                }
                if (set.isNotEmpty()) {
                    return Pair(set, ModalitySource.API_SCHEMA)
                }
            }
        }

        // Schema task detection (e.g. Unsloth / Hugging Face / LM Studio)
        val task = item.optString("task").lowercase(Locale.US)
        if (task.contains("speech-recognition") || task.contains("stt") || item.has("audio_workflows")) {
            return Pair(setOf("STT"), ModalitySource.API_SCHEMA)
        }
        if (task.contains("image-generation") || task.contains("text-to-image") || task.contains("diffusion")) {
            return Pair(setOf("IMAGE_GEN"), ModalitySource.API_SCHEMA)
        }

        // LM Studio extended schema: type == "vlm"
        if (item.optString("type").equals("vlm", ignoreCase = true)) {
            return Pair(setOf("TEXT", "VISION"), ModalitySource.API_SCHEMA)
        }

        // Tier 2: Dynamic Hugging Face Hub Lookup (for open-source / non-proprietary models)
        if (!isProprietaryCloudModel(modelId)) {
            val hfModalities = HuggingFaceModalityResolver.resolveModalities(modelId, hfToken)
            if (hfModalities != null && hfModalities.isNotEmpty()) {
                return Pair(hfModalities, ModalitySource.HF_HUB)
            }
        }

        // Tier 2b: Fallback canonical family prefix map
        if (lowerId.contains("whisper")) {
            return Pair(setOf("STT"), ModalitySource.KNOWN_REGISTRY)
        }
        if (lowerId.contains("sd-") || lowerId.contains("diffusion") || lowerId.contains("flux") || lowerId.contains("dall-e")) {
            return Pair(setOf("IMAGE_GEN"), ModalitySource.KNOWN_REGISTRY)
        }
        if (KNOWN_VISION_PREFIXES.any { lowerId.contains(it) } || lowerId.contains("-vl") || lowerId.contains("omni")) {
            return Pair(setOf("TEXT", "VISION"), ModalitySource.KNOWN_REGISTRY)
        }

        // Tier 3: Honest Default strictly to TEXT
        return Pair(setOf("TEXT"), ModalitySource.DEFAULT_TEXT)
    }

    private fun resolveContextWindow(item: JSONObject, lowerId: String): Int {
        // Explicit fields
        if (item.has("context_length")) {
            val len = item.optInt("context_length")
            if (len > 0) return len
        }
        if (item.has("inputTokenLimit")) {
            val len = item.optInt("inputTokenLimit")
            if (len > 0) return len
        }
        if (item.has("max_model_len")) {
            val len = item.optInt("max_model_len")
            if (len > 0) return len
        }
        if (item.has("context_window")) {
            val len = item.optInt("context_window")
            if (len > 0) return len
        }

        // Static prefix heuristics
        return when {
            lowerId.startsWith("gemini-2") || lowerId.startsWith("gemini-3") -> 1_000_000
            lowerId.startsWith("claude-3") || lowerId.startsWith("claude-4") -> 200_000
            lowerId.startsWith("gpt-4o") || lowerId.startsWith("o1") || lowerId.startsWith("o3") || lowerId.startsWith("o4") -> 128_000
            lowerId.startsWith("qwen2.5") -> 32_768
            else -> 8_192 // Honest default
        }
    }
}
