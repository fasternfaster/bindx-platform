package org.bindx.manager.cloud

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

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
                FetchResult.Success(models)
            }
        } catch (e: SecurityException) {
            FetchResult.Error("Security policy violation: ${e.message}")
        } catch (e: Exception) {
            FetchResult.Error("Failed to fetch models: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }
}
