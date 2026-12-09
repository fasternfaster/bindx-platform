package org.bindx.manager.cloud

import java.net.URI
import java.net.URLEncoder
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

object SearchProviderAdapters {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private const val MAX_OUTPUT_CHARS = 256 * 1024

    fun buildPlatformToolsJson(
        configs: List<SearchProviderConfig>,
        isConfigured: (SearchProviderConfig) -> Boolean,
    ): String {
        val array = JSONArray()
        configs.filter { it.enabled && isConfigured(it) }.forEach { cfg ->
            val p = cfg.preset
            if (p.supportsSearch) {
                array.put(
                    JSONObject().apply {
                        put("toolName", "${p.id}_search")
                        put("providerId", p.id)
                        put("providerLabel", p.label)
                        put("source", "search_provider")
                        put("capability", "web_search")
                        put("title", "${p.label} Search")
                        val offsetHint = if (p.supportsOffset) " Pass offset to fetch more results for the same query." else ""
                        val readHint = if (p.supportsExtract) {
                            "Call ${p.id}_extract or open_page to read one page."
                        } else {
                            "Call open_page to read one page."
                        }
                        put("description", "Searches the web via ${p.label} and returns titles, addresses, and snippets.$offsetHint $readHint")
                        put("leavesPhone", true)
                        put(
                            "parametersSchema",
                            JSONObject().apply {
                                put("type", "object")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "query",
                                            JSONObject().apply {
                                                put("type", "string")
                                                put("description", "What to look up on the web.")
                                            },
                                        )
                                        if (p.supportsOffset) {
                                            put(
                                                "offset",
                                                JSONObject().apply {
                                                    put("type", "integer")
                                                    put("description", "0-based index of the first result to return. Omit or pass 0 for the first batch. Pass the next offset from a previous search to fetch more results.")
                                                },
                                            )
                                        }
                                        put(
                                            "max_results",
                                            JSONObject().apply {
                                                put("type", "integer")
                                                put("description", "Optional number of results to return in this batch (1-20).")
                                            },
                                        )
                                    },
                                )
                                put("required", JSONArray().put("query"))
                            },
                        )
                        put(
                            "options",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("key", "maxResults")
                                    put("label", "Results per search")
                                    put("type", "int")
                                    put("min", 1)
                                    put("max", 20)
                                    put("default", "5")
                                },
                            ),
                        )
                    },
                )
            }
            if (p.supportsExtract) {
                array.put(
                    JSONObject().apply {
                        put("toolName", "${p.id}_extract")
                        put("providerId", p.id)
                        put("providerLabel", p.label)
                        put("source", "search_provider")
                        put("capability", "web_extract")
                        put("title", "${p.label} Extract")
                        put("description", "Fetches and extracts readable page content from a URL via ${p.label}.")
                        put("leavesPhone", true)
                        put(
                            "parametersSchema",
                            JSONObject().apply {
                                put("type", "object")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "url",
                                            JSONObject().apply {
                                                put("type", "string")
                                                put("description", "HTTP or HTTPS URL to extract")
                                            },
                                        )
                                    },
                                )
                                put("required", JSONArray().put("url"))
                            },
                        )
                        put(
                            "options",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("key", "format")
                                    put("label", "Output format")
                                    put("type", "enum")
                                    put("choices", JSONArray(listOf("markdown", "text")))
                                    put("default", "markdown")
                                },
                            ),
                        )
                    },
                )
            }
        }
        return array.toString()
    }

    /** Enforces SEC-04.8: HTTPS required outside loopback/LAN addresses. */
    fun validateSearchUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "URL is required."
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "Invalid URL."
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return "URL must use http:// or https://."
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return "URL must include a hostname."
        if (scheme == "http" && !isLocalOrLanHost(host)) {
            return "Cleartext http:// is only allowed for loopback or local LAN hosts (SEC-04.8). Use https://."
        }
        return null
    }

    internal fun isLocalOrLanHost(host: String): Boolean {
        val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".ts.net")) return true
        if (h == "::1" || h == "0:0:0:0:0:0:0:1") return true
        if (h.contains(":")) {
            val first = h.substringBefore(":").toIntOrNull(16) ?: return false
            return (first in 0xFC00..0xFDFF) || (first in 0xFE80..0xFEBF)
        }
        if (!h.contains(".")) return true
        val parts = h.split(".")
        if (parts.size != 4) return false
        val bytes = parts.map { it.toIntOrNull() ?: return false }
        if (bytes.any { it !in 0..255 }) return false
        val b0 = bytes[0]
        val b1 = bytes[1]
        if (b0 == 127 || b0 == 10) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 169 && b1 == 254) return true
        return b0 == 100 && b1 in 64..127
    }

    fun executeTool(
        toolName: String,
        argumentsJson: String,
        optionsJson: String,
        repo: SearchProviderRepository,
        httpClient: OkHttpClient,
        registerCall: (Call) -> Unit = {},
        unregisterCall: () -> Unit = {},
    ): String {
        val started = System.currentTimeMillis()
        val (preset, isExtract) = parseToolTarget(toolName)
            ?: return errorJson(toolName, "Unknown platform tool: $toolName", started)
        val config = repo.providers.value.firstOrNull { it.preset == preset }
            ?: return errorJson(preset.id, "${preset.label} is not configured in BindX Manager.", started)
        if (!config.enabled) {
            return errorJson(preset.id, "${preset.label} is disabled in BindX Manager.", started)
        }
        if (!repo.isConfigured(config)) {
            return errorJson(preset.id, "${preset.label} is missing required credentials or URL.", started)
        }

        val apiKey = repo.getApiKey(config.id).orEmpty()
        val customHdrVal = repo.getCustomHeaderValue(config.id).orEmpty()
        return executeWithConfig(
            config = config,
            apiKey = apiKey,
            customHeaderValue = customHdrVal,
            isExtract = isExtract,
            argumentsJson = argumentsJson,
            optionsJson = optionsJson,
            httpClient = httpClient,
            registerCall = registerCall,
            unregisterCall = unregisterCall,
            startedMs = started,
        )
    }

    fun testProvider(
        config: SearchProviderConfig,
        apiKey: String,
        customHeaderValue: String,
        httpClient: OkHttpClient,
    ): Result<String> {
        val resultRaw = executeWithConfig(
            config = config,
            apiKey = apiKey,
            customHeaderValue = customHeaderValue,
            isExtract = false,
            argumentsJson = JSONObject().put("query", "BindX").put("max_results", 1).toString(),
            optionsJson = JSONObject().put("maxResults", "1").toString(),
            httpClient = httpClient,
            startedMs = System.currentTimeMillis(),
        )
        val obj = runCatching { JSONObject(resultRaw) }.getOrNull()
            ?: return Result.failure(IllegalStateException("Invalid response from ${config.preset.label}."))
        return if (obj.optBoolean("ok", false)) {
            Result.success("${config.preset.label} connected (${obj.optLong("latencyMs", 0L)} ms).")
        } else {
            Result.failure(IllegalStateException(obj.optString("error", "Test failed.")))
        }
    }

    internal fun parseToolTarget(toolName: String): Pair<SearchProviderPreset, Boolean>? {
        val lower = toolName.trim().lowercase()
        return when {
            lower.endsWith("_search") -> {
                val preset = SearchProviderPreset.fromId(lower.removeSuffix("_search")) ?: return null
                if (!preset.supportsSearch) null else preset to false
            }
            lower.endsWith("_extract") -> {
                val preset = SearchProviderPreset.fromId(lower.removeSuffix("_extract")) ?: return null
                if (!preset.supportsExtract) null else preset to true
            }
            else -> null
        }
    }

    private fun executeWithConfig(
        config: SearchProviderConfig,
        apiKey: String,
        customHeaderValue: String,
        isExtract: Boolean,
        argumentsJson: String,
        optionsJson: String,
        httpClient: OkHttpClient,
        registerCall: (Call) -> Unit = {},
        unregisterCall: () -> Unit = {},
        startedMs: Long,
    ): String {
        val args = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val opts = runCatching { JSONObject(optionsJson) }.getOrElse { JSONObject() }

        val baseUrl = config.baseUrl.ifBlank { config.preset.defaultBaseUrl }.trim().trimEnd('/')
        val baseErr = validateSearchUrl(baseUrl)
        if (baseErr != null) return errorJson(config.preset.id, baseErr, startedMs)

        var searchQuery = ""
        var searchMaxResults = 5
        var searchOffset = 0
        val request = if (isExtract) {
            val targetUrl = args.optString("url", "").trim()
            val urlErr = validateSearchUrl(targetUrl)
            if (urlErr != null) return errorJson(config.preset.id, urlErr, startedMs)
            val format = opts.optString("format", "markdown").ifBlank { "markdown" }
            buildExtractRequest(config, baseUrl, apiKey, targetUrl, format)
        } else {
            val query = args.optString("query", "").trim()
            if (query.isEmpty()) return errorJson(config.preset.id, "Query is required.", startedMs)
            val defaultMax = opts.optString("maxResults", "5").toIntOrNull() ?: 5
            val requestedMax = when {
                args.has("max_results") -> args.optInt("max_results", defaultMax)
                args.has("count") -> args.optInt("count", defaultMax)
                else -> defaultMax
            }
            val maxResults = requestedMax.coerceIn(1, 20)
            val offset = if (config.preset.supportsOffset) args.optInt("offset", 0).coerceAtLeast(0) else 0
            searchQuery = query
            searchMaxResults = maxResults
            searchOffset = offset
            buildSearchRequest(config, baseUrl, apiKey, customHeaderValue, query, maxResults, offset)
        } ?: return errorJson(config.preset.id, "${config.preset.label} does not support this operation.", startedMs)

        val call = httpClient.newCall(request)
        registerCall(call)
        return try {
            call.execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = bodyStr.take(240).replace('\n', ' ')
                    return errorJson(
                        config.preset.id,
                        "HTTP ${response.code}${if (snippet.isNotBlank()) ": $snippet" else ""}",
                        startedMs,
                    )
                }
                val formatted = if (isExtract) {
                    formatExtractResponse(config.preset, bodyStr)
                } else {
                    formatSearchResponse(
                        preset = config.preset,
                        bodyStr = bodyStr,
                        maxResults = searchMaxResults,
                        offset = searchOffset,
                        query = searchQuery,
                    )
                }.take(MAX_OUTPUT_CHARS)
                okJson(config.preset.id, formatted, startedMs)
            }
        } catch (e: Exception) {
            errorJson(config.preset.id, e.message ?: "Request failed.", startedMs)
        } finally {
            unregisterCall()
        }
    }

    internal fun buildSearchRequest(
        config: SearchProviderConfig,
        baseUrl: String,
        apiKey: String,
        customHeaderValue: String,
        query: String,
        maxResults: Int,
        offset: Int = 0,
    ): Request? {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val pageNo = (offset / maxResults.coerceAtLeast(1)) + 1
        return when (config.preset) {
            SearchProviderPreset.BRAVE -> {
                val braveOffset = (offset / maxResults.coerceAtLeast(1)).coerceIn(0, 9)
                val offsetParam = if (braveOffset > 0) "&offset=$braveOffset" else ""
                Request.Builder()
                    .url("$baseUrl/res/v1/web/search?q=$encodedQ&count=$maxResults$offsetParam")
                    .header("Accept", "application/json")
                    .header("X-Subscription-Token", apiKey)
                    .get()
                    .build()
            }

            SearchProviderPreset.FIRECRAWL -> Request.Builder()
                .url("$baseUrl/v1/search")
                .header("Authorization", "Bearer $apiKey")
                .post(
                    JSONObject()
                        .put("query", query)
                        .put("limit", maxResults)
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()

            SearchProviderPreset.PARALLEL -> Request.Builder()
                .url("$baseUrl/v1beta/search")
                .header("x-api-key", apiKey)
                .post(
                    JSONObject()
                        .put("objective", query)
                        .put("max_results", maxResults)
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()

            SearchProviderPreset.SEARXNG -> {
                val pageParam = if (pageNo > 1) "&pageno=$pageNo" else ""
                val builder = Request.Builder()
                    .url("$baseUrl/search?q=$encodedQ&format=json$pageParam")
                    .header("Accept", "application/json")
                    .get()
                if (config.customHeaderName.isNotBlank() && customHeaderValue.isNotBlank()) {
                    builder.header(config.customHeaderName.trim(), customHeaderValue)
                } else if (apiKey.isNotBlank()) {
                    builder.header("Authorization", "Bearer $apiKey")
                }
                builder.build()
            }

            SearchProviderPreset.JINA -> Request.Builder()
                .url("https://s.jina.ai/?q=$encodedQ")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $apiKey")
                .get()
                .build()

            SearchProviderPreset.TAVILY -> Request.Builder()
                .url("$baseUrl/search")
                .header("Authorization", "Bearer $apiKey")
                .post(
                    JSONObject()
                        .put("api_key", apiKey)
                        .put("query", query)
                        .put("max_results", maxResults)
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()

            SearchProviderPreset.EXA -> Request.Builder()
                .url("$baseUrl/search")
                .header("x-api-key", apiKey)
                .post(
                    JSONObject()
                        .put("query", query)
                        .put("numResults", maxResults)
                        .put("contents", JSONObject().put("text", true))
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()

            SearchProviderPreset.SERPER -> Request.Builder()
                .url("$baseUrl/search")
                .header("X-API-KEY", apiKey)
                .post(
                    JSONObject()
                        .put("q", query)
                        .put("num", maxResults)
                        .apply { if (pageNo > 1) put("page", pageNo) }
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()

            SearchProviderPreset.KAGI -> Request.Builder()
                .url("$baseUrl/api/v0/search?q=$encodedQ&limit=$maxResults")
                .header("Accept", "application/json")
                .header("Authorization", "Bot $apiKey")
                .get()
                .build()

            SearchProviderPreset.PERPLEXITY -> Request.Builder()
                .url("$baseUrl/search")
                .header("Authorization", "Bearer $apiKey")
                .post(
                    JSONObject()
                        .put("query", query)
                        .put("max_results", maxResults)
                        .toString()
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()
        }
    }

    private fun buildExtractRequest(
        config: SearchProviderConfig,
        baseUrl: String,
        apiKey: String,
        targetUrl: String,
        format: String,
    ): Request? = when (config.preset) {
        SearchProviderPreset.FIRECRAWL -> Request.Builder()
            .url("$baseUrl/v1/scrape")
            .header("Authorization", "Bearer $apiKey")
            .post(
                JSONObject()
                    .put("url", targetUrl)
                    .put("formats", JSONArray().put(if (format == "text") "markdown" else "markdown"))
                    .toString()
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()

        SearchProviderPreset.PARALLEL -> Request.Builder()
            .url("$baseUrl/v1beta/extract")
            .header("x-api-key", apiKey)
            .post(
                JSONObject()
                    .put("urls", JSONArray().put(targetUrl))
                    .put("full_content", true)
                    .toString()
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()

        SearchProviderPreset.JINA -> Request.Builder()
            .url("https://r.jina.ai/$targetUrl")
            .header("Accept", "text/plain")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()

        SearchProviderPreset.TAVILY -> Request.Builder()
            .url("$baseUrl/extract")
            .header("Authorization", "Bearer $apiKey")
            .post(
                JSONObject()
                    .put("api_key", apiKey)
                    .put("urls", JSONArray().put(targetUrl))
                    .toString()
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()

        SearchProviderPreset.EXA -> Request.Builder()
            .url("$baseUrl/contents")
            .header("x-api-key", apiKey)
            .post(
                JSONObject()
                    .put("ids", JSONArray().put(targetUrl))
                    .put("text", true)
                    .toString()
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()

        else -> null
    }

    internal fun formatSearchResponse(
        preset: SearchProviderPreset,
        bodyStr: String,
        maxResults: Int = Int.MAX_VALUE,
        offset: Int = 0,
        query: String = "",
    ): String {
        val root = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return bodyStr
        val hits = mutableListOf<Triple<String, String, String>>()
        when (preset) {
            SearchProviderPreset.BRAVE -> {
                val arr = root.optJSONObject("web")?.optJSONArray("results") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    hits += Triple(o.optString("title"), o.optString("url"), o.optString("description"))
                }
            }
            SearchProviderPreset.FIRECRAWL, SearchProviderPreset.JINA -> {
                val arr = root.optJSONArray("data") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val snippet = o.optString("description", o.optString("content", ""))
                    hits += Triple(o.optString("title"), o.optString("url"), snippet)
                }
            }
            SearchProviderPreset.PARALLEL, SearchProviderPreset.TAVILY, SearchProviderPreset.EXA,
            SearchProviderPreset.SEARXNG, SearchProviderPreset.PERPLEXITY,
            -> {
                val arr = root.optJSONArray("results") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val snippet = o.optString(
                        "content",
                        o.optString("snippet", o.optString("text", o.optJSONArray("excerpts")?.optString(0).orEmpty())),
                    )
                    hits += Triple(o.optString("title"), o.optString("url"), snippet)
                }
            }
            SearchProviderPreset.SERPER -> {
                val arr = root.optJSONArray("organic") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    hits += Triple(o.optString("title"), o.optString("link"), o.optString("snippet"))
                }
            }
            SearchProviderPreset.KAGI -> {
                val arr = root.optJSONArray("data") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optInt("t", 0) != 0) continue
                    hits += Triple(o.optString("title"), o.optString("url"), o.optString("snippet"))
                }
            }
        }
        if (hits.isEmpty()) return "No results returned by ${preset.label}."
        val shown = hits.take(maxResults.coerceAtLeast(1))
        val body = shown.mapIndexed { idx, (title, url, snippet) ->
            buildString {
                append("${offset + idx + 1}. ${title.ifBlank { url }}")
                if (url.isNotBlank()) append("\n   URL: $url")
                if (snippet.isNotBlank()) append("\n   ${snippet.trim().take(500)}")
            }
        }.joinToString("\n\n")
        if (preset.supportsOffset && query.isNotBlank() && shown.size >= maxResults) {
            val nextOffset = offset + shown.size
            return "$body\n\nFor more results, call ${preset.id}_search with {\"query\": ${JSONObject.quote(query)}, \"offset\": $nextOffset}."
        }
        return body
    }

    internal fun formatExtractResponse(preset: SearchProviderPreset, bodyStr: String): String {
        if (preset == SearchProviderPreset.JINA) return bodyStr.trim()
        val root = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return bodyStr
        return when (preset) {
            SearchProviderPreset.FIRECRAWL -> {
                val data = root.optJSONObject("data")
                data?.optString("markdown").orEmpty().ifBlank { data?.optString("content").orEmpty() }
            }
            SearchProviderPreset.PARALLEL, SearchProviderPreset.TAVILY, SearchProviderPreset.EXA -> {
                val first = root.optJSONArray("results")?.optJSONObject(0)
                first?.optString("full_content").orEmpty()
                    .ifBlank { first?.optString("raw_content").orEmpty() }
                    .ifBlank { first?.optString("text").orEmpty() }
            }
            else -> bodyStr
        }.ifBlank { "No extractable content returned by ${preset.label}." }
    }

    private fun okJson(provider: String, content: String, startedMs: Long): String = JSONObject()
        .put("ok", true)
        .put("provider", provider)
        .put("content", content)
        .put("latencyMs", (System.currentTimeMillis() - startedMs).coerceAtLeast(0L))
        .toString()

    private fun errorJson(provider: String, error: String, startedMs: Long): String = JSONObject()
        .put("ok", false)
        .put("provider", provider)
        .put("error", error)
        .put("latencyMs", (System.currentTimeMillis() - startedMs).coerceAtLeast(0L))
        .toString()
}
