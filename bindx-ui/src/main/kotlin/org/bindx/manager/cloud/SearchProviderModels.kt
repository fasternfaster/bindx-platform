package org.bindx.manager.cloud

import org.json.JSONObject

enum class SearchProviderPreset(
    val id: String,
    val label: String,
    val supportsSearch: Boolean,
    val supportsExtract: Boolean,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
    val defaultBaseUrl: String,
    val apiKeyHint: String,
    val supportsOffset: Boolean = false,
) {
    BRAVE(
        id = "brave",
        label = "Brave Search",
        supportsSearch = true,
        supportsExtract = false,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.search.brave.com",
        apiKeyHint = "BSA...",
        supportsOffset = true,
    ),
    FIRECRAWL(
        id = "firecrawl",
        label = "Firecrawl",
        supportsSearch = true,
        supportsExtract = true,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.firecrawl.dev",
        apiKeyHint = "fc-...",
    ),
    PARALLEL(
        id = "parallel",
        label = "Parallel",
        supportsSearch = true,
        supportsExtract = true,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.parallel.ai",
        apiKeyHint = "par_...",
    ),
    SEARXNG(
        id = "searxng",
        label = "SearXNG",
        supportsSearch = true,
        supportsExtract = false,
        requiresApiKey = false,
        requiresBaseUrl = true,
        defaultBaseUrl = "",
        apiKeyHint = "Optional",
        supportsOffset = true,
    ),
    JINA(
        id = "jina",
        label = "Jina",
        supportsSearch = true,
        supportsExtract = true,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://s.jina.ai",
        apiKeyHint = "jina_...",
    ),
    TAVILY(
        id = "tavily",
        label = "Tavily",
        supportsSearch = true,
        supportsExtract = true,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.tavily.com",
        apiKeyHint = "tvly-...",
    ),
    EXA(
        id = "exa",
        label = "Exa",
        supportsSearch = true,
        supportsExtract = true,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.exa.ai",
        apiKeyHint = "exa-...",
    ),
    SERPER(
        id = "serper",
        label = "Serper",
        supportsSearch = true,
        supportsExtract = false,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://google.serper.dev",
        apiKeyHint = "Serper API key",
        supportsOffset = true,
    ),
    KAGI(
        id = "kagi",
        label = "Kagi",
        supportsSearch = true,
        supportsExtract = false,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://kagi.com",
        apiKeyHint = "Kagi API token",
    ),
    PERPLEXITY(
        id = "perplexity",
        label = "Perplexity Search",
        supportsSearch = true,
        supportsExtract = false,
        requiresApiKey = true,
        requiresBaseUrl = false,
        defaultBaseUrl = "https://api.perplexity.ai",
        apiKeyHint = "pplx-...",
    ),
    ;

    companion object {
        fun fromId(raw: String?): SearchProviderPreset? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class SearchProviderConfig(
    val id: String,
    val preset: SearchProviderPreset,
    val enabled: Boolean = true,
    val baseUrl: String = preset.defaultBaseUrl,
    val customHeaderName: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("preset", preset.id)
        put("enabled", enabled)
        put("baseUrl", baseUrl)
        put("customHeaderName", customHeaderName)
    }

    companion object {
        fun fromJson(obj: JSONObject): SearchProviderConfig? {
            val preset = SearchProviderPreset.fromId(obj.optString("preset", "")) ?: return null
            val id = obj.optString("id", preset.id).ifBlank { preset.id }
            return SearchProviderConfig(
                id = id,
                preset = preset,
                enabled = obj.optBoolean("enabled", true),
                baseUrl = obj.optString("baseUrl", preset.defaultBaseUrl),
                customHeaderName = obj.optString("customHeaderName", ""),
            )
        }
    }
}
