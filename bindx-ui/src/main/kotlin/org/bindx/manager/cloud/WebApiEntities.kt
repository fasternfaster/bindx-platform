package org.bindx.manager.cloud

import org.bindx.core.Modality
import org.json.JSONArray
import org.json.JSONObject

/**
 * Represents a registered external Web API endpoint.
 */
data class WebApiEndpoint(
    val id: String, // Unique UUID or slug
    val name: String, // Friendly user-facing label (becomes Author)
    val baseUrl: String, // http://LAN or https://remote
    val protocol: ApiProtocol, // OpenAI Chat, Responses, Anthropic, Gemini
    val modelsPath: String = protocol.defaultModelsPath,
    val hasApiKey: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("baseUrl", baseUrl)
        put("protocol", protocol.name)
        put("modelsPath", modelsPath)
        put("hasApiKey", hasApiKey)
    }

    companion object {
        fun fromJson(obj: JSONObject): WebApiEndpoint = WebApiEndpoint(
            id = obj.getString("id"),
            name = obj.getString("name"),
            baseUrl = obj.getString("baseUrl"),
            protocol = ApiProtocol.valueOf(obj.getString("protocol")),
            modelsPath = obj.optString("modelsPath", "/v1/models"),
            hasApiKey = obj.optBoolean("hasApiKey", false),
        )
    }
}

/**
 * Persisted Web API Model entity registered by an endpoint.
 */
data class RegisteredApiModel(
    val endpointId: String,
    val modelId: String,
    val displayName: String,
    val author: String,
    val supportedModalities: Set<String>,
    val modalitySource: ModalitySource,
    val contextWindow: Int,
    val maxOutputTokens: Int?,
    val supportsReasoning: Boolean? = null,
    val supportsTopK: Boolean,
    val extraMetadata: Map<String, String> = emptyMap(),
    val tier: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("endpointId", endpointId)
        put("modelId", modelId)
        put("displayName", displayName)
        put("author", author)
        put("supportedModalities", JSONArray(supportedModalities.toList()))
        put("modalitySource", modalitySource.name)
        put("contextWindow", contextWindow)
        if (maxOutputTokens != null) put("maxOutputTokens", maxOutputTokens)
        if (supportsReasoning != null) put("supportsReasoning", supportsReasoning)
        put(KEY_REASONING_TRISTATE, true)
        put("supportsTopK", supportsTopK)
        if (tier.isNotBlank()) put("tier", tier)
        val extraJson = JSONObject()
        extraMetadata.forEach { (k, v) -> extraJson.put(k, v) }
        put("extraMetadata", extraJson)
    }

    companion object {
        private const val KEY_REASONING_TRISTATE = "reasoningTriState"

        fun fromJson(obj: JSONObject): RegisteredApiModel {
            val modalities = mutableSetOf<String>()
            val modArray = obj.optJSONArray("supportedModalities")
            if (modArray != null) {
                for (i in 0 until modArray.length()) {
                    val raw = modArray.getString(i)
                    modalities.add(if (raw.equals("TEXT", ignoreCase = true)) Modality.TEXT_LLM else raw)
                }
            } else {
                modalities.add(Modality.TEXT_LLM)
            }

            val extra = mutableMapOf<String, String>()
            val extraObj = obj.optJSONObject("extraMetadata")
            if (extraObj != null) {
                val keys = extraObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    extra[k] = extraObj.getString(k)
                }
            }

            val triState = obj.optBoolean(KEY_REASONING_TRISTATE, false)
            val rawReasoning = if (obj.has("supportsReasoning") && !obj.isNull("supportsReasoning")) {
                obj.getBoolean("supportsReasoning")
            } else {
                null
            }
            val supportsReasoning = if (triState) {
                rawReasoning
            } else {
                // Legacy pre-tri-state records defaulted unknown to false; preserve true, migrate false -> null.
                if (rawReasoning == true) true else null
            }

            return RegisteredApiModel(
                endpointId = obj.getString("endpointId"),
                modelId = obj.getString("modelId"),
                displayName = obj.getString("displayName"),
                author = obj.getString("author"),
                supportedModalities = modalities,
                modalitySource = ModalitySource.valueOf(obj.optString("modalitySource", "DEFAULT_TEXT")),
                contextWindow = obj.optInt("contextWindow", 8192),
                maxOutputTokens = if (obj.has("maxOutputTokens")) obj.optInt("maxOutputTokens") else null,
                supportsReasoning = supportsReasoning,
                supportsTopK = obj.optBoolean("supportsTopK", false),
                extraMetadata = extra,
                tier = obj.optString("tier", "").ifBlank {
                    ApiModelTierResolver.inferTierFromModelId(obj.getString("modelId"), extra)
                },
            )
        }
    }
}
