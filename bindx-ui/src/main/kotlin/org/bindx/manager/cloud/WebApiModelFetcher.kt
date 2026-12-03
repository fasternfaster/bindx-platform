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

    data class PropsProbeResult(
        val isLlamaServer: Boolean,
        val chatTemplate: String?,
        val error: String? = null,
    )

    data class BulkPropsProbeResult(
        val isLlamaServer: Boolean,
        val templatesById: Map<String, String>,
        val probedCount: Int,
        val error: String? = null,
    )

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
                FetchResult.Success(models)
            }
        } catch (e: SecurityException) {
            FetchResult.Error("Security policy violation: ${e.message}")
        } catch (e: Exception) {
            FetchResult.Error("Failed to fetch models: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    private fun looksLikeLlamaServerProps(obj: JSONObject): Boolean =
        obj.has("chat_template") ||
            obj.has("role") ||
            obj.has("build_info") ||
            obj.has("default_generation_settings")

    private fun fetchPropsJson(propsClient: OkHttpClient, url: String, apiKey: String?): JSONObject? = try {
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

    /**
     * Explicit or lazy query to llama-server `/props` (and `/props?model=...` in router mode)
     * for a single model to obtain its Jinja `chat_template`.
     */
    suspend fun probeModelProps(
        baseUrl: String,
        apiKey: String?,
        modelId: String,
    ): PropsProbeResult = withContext(Dispatchers.IO) {
        val validation = EndpointSecurityValidator.validateBaseUrl(baseUrl)
        if (validation is EndpointSecurityValidator.ValidationResult.Invalid) {
            return@withContext PropsProbeResult(
                isLlamaServer = false,
                chatTemplate = null,
                error = validation.reason,
            )
        }

        val propsBase = baseUrl.trim().removeSuffix("/").removeSuffix("/v1")
        val shortClient = client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val rootProps = fetchPropsJson(shortClient, "$propsBase/props", apiKey)
        if (rootProps == null || !looksLikeLlamaServerProps(rootProps)) {
            return@withContext PropsProbeResult(
                isLlamaServer = false,
                chatTemplate = null,
                error = "Endpoint does not expose llama-server /props",
            )
        }

        val role = rootProps.optString("role", "")
        val rootTemplate = rootProps.optString("chat_template", "").takeIf { it.isNotBlank() }
        val rootAlias = rootProps.optString("model_alias", "")

        if (role != "router" && rootTemplate != null && (rootAlias.isBlank() || rootAlias == modelId)) {
            return@withContext PropsProbeResult(isLlamaServer = true, chatTemplate = rootTemplate)
        }

        val loadClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        val encoded = URLEncoder.encode(modelId, "UTF-8")
        val modelProps = fetchPropsJson(loadClient, "$propsBase/props?model=$encoded", apiKey)
        val tmpl = modelProps?.optString("chat_template", "")?.takeIf { it.isNotBlank() }
        PropsProbeResult(
            isLlamaServer = true,
            chatTemplate = tmpl,
            error = if (tmpl == null) "No chat_template returned for $modelId" else null,
        )
    }

    /**
     * Explicit bulk query to llama-server `/props` (and `/props?model=...` in router mode)
     * across [modelIds]. Never called automatically during model discovery.
     */
    suspend fun probeModelsProps(
        baseUrl: String,
        apiKey: String?,
        modelIds: List<String>,
        onProgress: ((completed: Int, total: Int, currentModelId: String) -> Unit)? = null,
    ): BulkPropsProbeResult = withContext(Dispatchers.IO) {
        val validation = EndpointSecurityValidator.validateBaseUrl(baseUrl)
        if (validation is EndpointSecurityValidator.ValidationResult.Invalid) {
            return@withContext BulkPropsProbeResult(
                isLlamaServer = false,
                templatesById = emptyMap(),
                probedCount = 0,
                error = validation.reason,
            )
        }

        val propsBase = baseUrl.trim().removeSuffix("/").removeSuffix("/v1")
        val shortClient = client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val rootProps = fetchPropsJson(shortClient, "$propsBase/props", apiKey)
        if (rootProps == null || !looksLikeLlamaServerProps(rootProps)) {
            return@withContext BulkPropsProbeResult(
                isLlamaServer = false,
                templatesById = emptyMap(),
                probedCount = 0,
                error = "Endpoint does not expose llama-server /props",
            )
        }

        val role = rootProps.optString("role", "")
        val rootTemplate = rootProps.optString("chat_template", "").takeIf { it.isNotBlank() }
        val rootAlias = rootProps.optString("model_alias", "")
        val templatesById = mutableMapOf<String, String>()

        if (role != "router") {
            if (rootTemplate != null) {
                if (modelIds.size == 1) {
                    templatesById[modelIds[0]] = rootTemplate
                } else if (rootAlias.isNotBlank()) {
                    modelIds.firstOrNull { it == rootAlias }?.let { templatesById[it] = rootTemplate }
                }
            }
            return@withContext BulkPropsProbeResult(
                isLlamaServer = true,
                templatesById = templatesById,
                probedCount = modelIds.size,
            )
        }

        val loadClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        modelIds.forEachIndexed { index, id ->
            onProgress?.invoke(index, modelIds.size, id)
            val encoded = URLEncoder.encode(id, "UTF-8")
            val modelProps = fetchPropsJson(loadClient, "$propsBase/props?model=$encoded", apiKey)
            val tmpl = modelProps?.optString("chat_template", "")?.takeIf { it.isNotBlank() }
            if (tmpl != null) {
                templatesById[id] = tmpl
            }
        }

        BulkPropsProbeResult(
            isLlamaServer = true,
            templatesById = templatesById,
            probedCount = modelIds.size,
        )
    }
}
