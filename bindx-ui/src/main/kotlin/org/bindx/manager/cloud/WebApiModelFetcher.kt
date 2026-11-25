package org.bindx.manager.cloud

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Service to fetch models from a Web API endpoint using OkHttp guarded by LocalOrTailnetCleartextGuardListener.
 */
class WebApiModelFetcher(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .eventListenerFactory(LocalOrTailnetCleartextGuardListener.factory())
        .build(),
) {
    sealed class FetchResult {
        data class Success(val models: List<DiscoveredApiModel>) : FetchResult()
        data class Error(val message: String) : FetchResult()
    }

    suspend fun fetchModels(
        baseUrl: String,
        modelsPath: String,
        protocol: ApiProtocol,
        author: String,
        apiKey: String?,
        hfToken: String? = null,
    ): FetchResult = withContext(Dispatchers.IO) {
        val validation = EndpointSecurityValidator.validateBaseUrl(baseUrl)
        if (validation is EndpointSecurityValidator.ValidationResult.Invalid) {
            return@withContext FetchResult.Error(validation.reason)
        }

        val cleanBase = baseUrl.trim().removeSuffix("/")
        val cleanPath = if (modelsPath.startsWith("/")) modelsPath else "/$modelsPath"
        val fullUrl = "$cleanBase$cleanPath"

        val reqBuilder = Request.Builder().url(fullUrl).get()

        // Auth headers per protocol
        if (!apiKey.isNullOrBlank()) {
            when (protocol) {
                ApiProtocol.ANTHROPIC_MESSAGES -> {
                    reqBuilder.addHeader("x-api-key", apiKey)
                    reqBuilder.addHeader("anthropic-version", "2023-06-01")
                }

                ApiProtocol.GEMINI -> {
                    // For Gemini, key is often passed as ?key= or x-goog-api-key
                    reqBuilder.addHeader("x-goog-api-key", apiKey)
                }

                ApiProtocol.OPENAI_CHAT, ApiProtocol.OPENAI_RESPONSES -> {
                    reqBuilder.addHeader("Authorization", "Bearer $apiKey")
                }
            }
        }

        try {
            val response = client.newCall(reqBuilder.build()).execute()
            if (!response.isSuccessful) {
                return@withContext FetchResult.Error("HTTP ${response.code}: ${response.message}")
            }
            val body = response.body?.string() ?: return@withContext FetchResult.Error("Empty response body")
            val models = ApiModelMetadataParser.parseModelsResponse(body, author, protocol, hfToken)
            if (models.isEmpty()) {
                FetchResult.Error("No chat models discovered at $fullUrl")
            } else {
                val enriched = if (protocol == ApiProtocol.OPENAI_CHAT || protocol == ApiProtocol.OPENAI_RESPONSES) {
                    enrichWithLlamaServerProps(cleanBase, apiKey, models)
                } else {
                    models
                }
                FetchResult.Success(enriched)
            }
        } catch (e: SecurityException) {
            FetchResult.Error("Security policy violation: ${e.message}")
        } catch (e: Exception) {
            FetchResult.Error("Failed to fetch models: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Best-effort query to llama-server `/props` (and `/props?model=...` in router mode) to obtain
     * the authoritative Jinja `chat_template`. Silently no-ops on non-llama-server endpoints.
     */
    private fun enrichWithLlamaServerProps(
        cleanBase: String,
        apiKey: String?,
        models: List<DiscoveredApiModel>,
    ): List<DiscoveredApiModel> {
        val propsClient = client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()

        fun fetchPropsJson(url: String): JSONObject? = try {
            val req = Request.Builder().url(url).get().apply {
                if (!apiKey.isNullOrBlank()) addHeader("Authorization", "Bearer $apiKey")
            }.build()
            propsClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                JSONObject(body)
            }
        } catch (_: Exception) {
            null
        }

        val propsBase = if (cleanBase.endsWith("/v1")) cleanBase.removeSuffix("/v1") else cleanBase
        val rootProps = fetchPropsJson("$propsBase/props") ?: return models
        val rootTemplate = rootProps.optString("chat_template", "").takeIf { it.isNotBlank() }
        val rootAlias = rootProps.optString("model_alias", "")

        val templatesById = mutableMapOf<String, String>()
        if (rootTemplate != null) {
            if (models.size == 1) {
                templatesById[models[0].id] = rootTemplate
            } else if (rootAlias.isNotBlank()) {
                models.firstOrNull { it.id == rootAlias }?.let { templatesById[it.id] = rootTemplate }
            }
        }

        if (models.size > 1) {
            for (m in models.take(16)) {
                if (templatesById.containsKey(m.id)) continue
                val encoded = URLEncoder.encode(m.id, "UTF-8")
                val modelProps = fetchPropsJson("$propsBase/props?model=$encoded") ?: continue
                val tmpl = modelProps.optString("chat_template", "").takeIf { it.isNotBlank() } ?: continue
                templatesById[m.id] = tmpl
            }
        }

        if (templatesById.isEmpty()) return models
        return models.map { m ->
            val tmpl = templatesById[m.id] ?: return@map m
            m.copy(extraMetadata = m.extraMetadata + ("chat_template" to tmpl))
        }
    }
}
