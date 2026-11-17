package org.bindx.manager.cloud

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class EndpointLiveness(
    val isAccessible: Boolean,
    val availableModelIds: Set<String> = emptySet(),
    val error: String? = null,
    val checkedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Validates external Web API endpoint liveness and accessibility.
 * Checks API key presence and performs a GET on the endpoint's modelsPath
 * with a short timeout and cached results.
 */
class EndpointLivenessChecker(
    private val repo: WebApiRepository,
    private val vault: KeyStoreVault,
    private val context: android.content.Context? = null,
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3000, TimeUnit.MILLISECONDS)
        .eventListenerFactory(LocalOrTailnetCleartextGuardListener.factory())
        .build(),
) {
    private val cache = ConcurrentHashMap<String, EndpointLiveness>()
    private val checkMutexes = ConcurrentHashMap<String, Mutex>()

    companion object {
        const val TTL_MS = 30_000L // 30 seconds cache TTL
    }

    fun notifyCloudModelsChanged() {
        val ctx = context ?: return
        listOf("org.bindx.runtime", "org.bindx.chat", "org.bindx.notes").forEach { pkg ->
            try {
                val intent = android.content.Intent("org.bindx.runtime.action.SYNC_CLOUD_MODELS").apply {
                    setPackage(pkg)
                }
                ctx.sendBroadcast(intent)
            } catch (_: Exception) {}
        }
    }

    fun invalidate(endpointId: String) {
        cache.remove(endpointId)
        notifyCloudModelsChanged()
    }

    fun invalidateAll() {
        cache.clear()
        notifyCloudModelsChanged()
    }

    fun setCachedLiveness(endpointId: String, liveness: EndpointLiveness) {
        cache[endpointId] = liveness
        notifyCloudModelsChanged()
    }

    fun getCachedLiveness(endpointId: String): EndpointLiveness? = cache[endpointId]

    suspend fun getOrCheckLiveness(endpoint: WebApiEndpoint, force: Boolean = false): EndpointLiveness {
        val cached = cache[endpoint.id]
        val now = System.currentTimeMillis()
        if (!force && cached != null && (now - cached.checkedAtMs < TTL_MS)) {
            return cached
        }
        val mutex = checkMutexes.computeIfAbsent(endpoint.id) { Mutex() }
        return mutex.withLock {
            val recheck = cache[endpoint.id]
            val nowAfterLock = System.currentTimeMillis()
            if (!force && recheck != null && (nowAfterLock - recheck.checkedAtMs < TTL_MS)) {
                return@withLock recheck
            }
            checkLiveness(endpoint)
        }
    }

    suspend fun checkLiveness(endpoint: WebApiEndpoint): EndpointLiveness = withContext(Dispatchers.IO) {
        val apiKey = repo.getEndpointApiKey(endpoint.id)?.takeIf { it.isNotBlank() }
            ?: vault.getApiKey(endpoint.name)?.takeIf { it.isNotBlank() }
            ?: vault.getApiKey(endpoint.id)?.takeIf { it.isNotBlank() }

        if (endpoint.hasApiKey && apiKey.isNullOrBlank()) {
            val res = EndpointLiveness(
                isAccessible = false,
                availableModelIds = emptySet(),
                error = "API key for \"${endpoint.name}\" is not configured in Model Manager.",
                checkedAtMs = System.currentTimeMillis(),
            )
            cache[endpoint.id] = res
            notifyCloudModelsChanged()
            return@withContext res
        }

        val validation = EndpointSecurityValidator.validateBaseUrl(endpoint.baseUrl)
        if (validation is EndpointSecurityValidator.ValidationResult.Invalid) {
            val res = EndpointLiveness(
                isAccessible = false,
                availableModelIds = emptySet(),
                error = validation.reason,
                checkedAtMs = System.currentTimeMillis(),
            )
            cache[endpoint.id] = res
            notifyCloudModelsChanged()
            return@withContext res
        }

        val cleanBase = endpoint.baseUrl.trim().removeSuffix("/")
        val path = if (endpoint.modelsPath.startsWith("/")) endpoint.modelsPath else "/${endpoint.modelsPath}"
        val fullUrl = "$cleanBase$path"

        val reqBuilder = Request.Builder().url(fullUrl).get()
        if (!apiKey.isNullOrBlank()) {
            when (endpoint.protocol) {
                ApiProtocol.ANTHROPIC_MESSAGES -> {
                    reqBuilder.addHeader("x-api-key", apiKey)
                    reqBuilder.addHeader("anthropic-version", "2023-06-01")
                }

                ApiProtocol.GEMINI -> {
                    reqBuilder.addHeader("x-goog-api-key", apiKey)
                }

                ApiProtocol.OPENAI_CHAT, ApiProtocol.OPENAI_RESPONSES -> {
                    reqBuilder.addHeader("Authorization", "Bearer $apiKey")
                }
            }
        }

        try {
            val response = baseClient.newCall(reqBuilder.build()).execute()
            if (!response.isSuccessful) {
                val errorMsg = if (response.code == 401) {
                    "HTTP 401: Unauthorized (Invalid or missing API key for ${endpoint.name})"
                } else {
                    "HTTP ${response.code}: ${response.message}"
                }
                val res = EndpointLiveness(
                    isAccessible = false,
                    availableModelIds = emptySet(),
                    error = errorMsg,
                    checkedAtMs = System.currentTimeMillis(),
                )
                cache[endpoint.id] = res
                notifyCloudModelsChanged()
                return@withContext res
            }

            val body = response.body?.string() ?: ""
            val discovered = ApiModelMetadataParser.parseModelsResponse(body, endpoint.name, endpoint.protocol, null)
            val modelIds = discovered.map { it.id }.toSet()
            repo.applyAudioStream(
                endpoint.id,
                discovered.associate { it.id to WebApiAudioStream.marked(it.extraMetadata) },
            )

            val res = EndpointLiveness(
                isAccessible = true,
                availableModelIds = modelIds,
                error = null,
                checkedAtMs = System.currentTimeMillis(),
            )
            cache[endpoint.id] = res
            notifyCloudModelsChanged()
            res
        } catch (e: SecurityException) {
            val res = EndpointLiveness(
                isAccessible = false,
                availableModelIds = emptySet(),
                error = "Security policy violation: ${e.message}",
                checkedAtMs = System.currentTimeMillis(),
            )
            cache[endpoint.id] = res
            notifyCloudModelsChanged()
            res
        } catch (e: Exception) {
            val res = EndpointLiveness(
                isAccessible = false,
                availableModelIds = emptySet(),
                error = e.localizedMessage ?: "Failed to reach endpoint",
                checkedAtMs = System.currentTimeMillis(),
            )
            cache[endpoint.id] = res
            notifyCloudModelsChanged()
            res
        }
    }
}
