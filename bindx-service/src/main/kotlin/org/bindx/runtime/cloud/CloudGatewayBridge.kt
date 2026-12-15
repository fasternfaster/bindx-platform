package org.bindx.runtime.cloud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Log
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.runtime.common.ReasoningEffortSupport
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONArray

sealed class CloudFetchResult {
    data class Success(val models: List<LocalModelEntity>) : CloudFetchResult()
    data object GatewayUninstalled : CloudFetchResult()
    data class Unavailable(val reason: String) : CloudFetchResult()
}

/**
 * Connects :bindx-service to :bindx-ui's CloudGatewayService across BIND_CLOUD signature bridge
 * to synchronize registered Web API models and route Web API inference turns (AST-05.10.4, SEC-04.5, SEC-04.10).
 */
open class CloudGatewayBridge(
    private val context: Context,
    private val bindTimeoutMs: Long = BIND_TIMEOUT_MS,
) {
    companion object {
        private const val TAG = "CloudGatewayBridge"
        const val CLOUD_PACKAGE = "org.bindx.manager"
        const val CLOUD_SERVICE = "org.bindx.manager.service.CloudGatewayService"
        const val BIND_ACTION = "org.bindx.manager.action.BIND_CLOUD"
        private const val BIND_TIMEOUT_MS = 3_000L

        private val cloudMaxOutputTokens = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val cloudSupportedReasoningEfforts = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

        fun maxOutputTokensFor(modelId: String): Int = cloudMaxOutputTokens[modelId] ?: 0

        fun supportedReasoningEffortsFor(modelId: String): List<String> =
            cloudSupportedReasoningEfforts[modelId].orEmpty()

        fun recordSupportedReasoningEfforts(modelId: String, levels: List<String>) {
            val normalized = levels.mapNotNull { ReasoningEffortSupport.normalizeTier(it) }.distinct()
            if (normalized.isEmpty()) return
            cloudSupportedReasoningEfforts[modelId] = normalized
            val providerId = org.bindx.runtime.common.WebApiModelIds.providerModelId(modelId)
            if (providerId != modelId) {
                cloudSupportedReasoningEfforts[providerId] = normalized
            }
        }
    }

    @Volatile var onGatewayDied: (() -> Unit)? = null

    private val bindMutex = Mutex()

    @Volatile private var boundService: IBindXService? = null
    private var activeConnection: ServiceConnection? = null

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(TAG, "CloudGatewayService binder died")
        boundService = null
        activeConnection = null
        onGatewayDied?.invoke()
    }

    open fun isCloudGatewayInstalled(): Boolean = try {
        context.packageManager.getPackageInfo(CLOUD_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        false
    }

    open fun disconnect() {
        val conn = activeConnection
        boundService = null
        activeConnection = null
        if (conn != null) {
            runCatching { context.unbindService(conn) }
        }
        cloudMaxOutputTokens.clear()
        cloudSupportedReasoningEfforts.clear()
    }

    suspend fun getService(): IBindXService? = bindMutex.withLock {
        val current = boundService
        if (current != null && current.asBinder().isBinderAlive) {
            return@withLock current
        }
        val client = withTimeoutOrNull(bindTimeoutMs) { bindInternal() }
        if (client != null) {
            boundService = client
            try {
                client.asBinder().linkToDeath(deathRecipient, 0)
            } catch (_: Exception) {}
        } else {
            Log.w(TAG, "Timed out or failed binding to CloudGatewayService")
        }
        return@withLock client
    }

    open suspend fun streamInference(
        request: InferenceRequest,
        callback: IInferenceCallback,
    ): ParcelFileDescriptor? {
        val service = getService() ?: return null
        return try {
            service.streamInference(request, callback)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to streamInference on CloudGatewayService", e)
            null
        }
    }

    open suspend fun loadModel(
        requestId: String,
        modelId: String,
        modality: String,
        voice: String?,
        callback: IInferenceCallback,
    ): ParcelFileDescriptor? {
        val service = getService() ?: return null
        return try {
            service.loadModel(requestId, modelId, modality, voice, callback)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to loadModel on CloudGatewayService", e)
            null
        }
    }

    open suspend fun startAudioStream(
        request: InferenceRequest,
        callback: IAudioStreamCallback,
    ): SharedMemory? {
        val service = getService() ?: return null
        return try {
            service.startAudioStream(request, callback)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to startAudioStream on CloudGatewayService", e)
            null
        }
    }

    open fun advanceAudioWritePointer(requestId: String, bytesWritten: Long) {
        try {
            val service = boundService
            if (service != null && service.asBinder().isBinderAlive) {
                service.advanceAudioWritePointer(requestId, bytesWritten)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to advanceAudioWritePointer on CloudGatewayService: ${e.message}")
        }
    }

    open fun endAudioStream(requestId: String) {
        try {
            val service = boundService
            if (service != null && service.asBinder().isBinderAlive) {
                service.endAudioStream(requestId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to endAudioStream on CloudGatewayService: ${e.message}")
        }
    }

    open suspend fun getAvailablePlatformToolsJson(): String {
        val service = getService() ?: return "[]"
        return try {
            service.getAvailablePlatformToolsJson() ?: "[]"
        } catch (e: Exception) {
            Log.w(TAG, "Failed to getAvailablePlatformToolsJson on CloudGatewayService: ${e.message}")
            "[]"
        }
    }

    open suspend fun executePlatformTool(
        requestId: String,
        toolName: String,
        argumentsJson: String,
        optionsJson: String,
    ): ParcelFileDescriptor? {
        val service = getService() ?: return null
        return try {
            service.executePlatformTool(requestId, toolName, argumentsJson, optionsJson)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to executePlatformTool on CloudGatewayService: ${e.message}")
            null
        }
    }

    open suspend fun cancelPlatformTool(requestId: String) {
        try {
            val service = boundService ?: getService()
            if (service != null && service.asBinder().isBinderAlive) {
                service.cancelPlatformTool(requestId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancelPlatformTool on CloudGatewayService: ${e.message}")
        }
    }

    open fun cancelInference(requestId: String) {
        try {
            val service = boundService
            if (service != null && service.asBinder().isBinderAlive) {
                service.cancelInference(requestId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancelInference on CloudGatewayService: ${e.message}")
        }
    }

    open suspend fun fetchCloudModelsResult(): CloudFetchResult {
        if (!isCloudGatewayInstalled()) {
            disconnect()
            return CloudFetchResult.GatewayUninstalled
        }
        val service = getService()
            ?: return if (!isCloudGatewayInstalled()) {
                disconnect()
                CloudFetchResult.GatewayUninstalled
            } else {
                CloudFetchResult.Unavailable("BindX Manager gateway unavailable")
            }
        return try {
            val json = service.getAvailableModelsJson("")
            val models = org.bindx.runtime.ui.models.ApiModelOverrides.apply(context, parseCloudModels(json))
            CloudFetchResult.Success(models)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to getAvailableModelsJson from CloudGatewayService", e)
            if (!isCloudGatewayInstalled()) {
                disconnect()
                CloudFetchResult.GatewayUninstalled
            } else {
                CloudFetchResult.Unavailable("BindX Manager gateway unavailable")
            }
        }
    }

    open suspend fun fetchCloudModels(): List<LocalModelEntity> =
        (fetchCloudModelsResult() as? CloudFetchResult.Success)?.models ?: emptyList()

    open suspend fun removeCloudModel(endpointId: String, modelId: String): Boolean {
        val service = getService() ?: return false
        return try {
            service.unregisterCloudModel(endpointId, modelId)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregisterCloudModel on CloudGatewayService", e)
            false
        }
    }

    private fun parseCloudModels(jsonStr: String): List<LocalModelEntity> {
        if (jsonStr.isBlank()) return emptyList()
        val list = mutableListOf<LocalModelEntity>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id")
                if (id.isBlank()) continue
                val displayName = obj.optString("displayName", id)
                val modality = obj.optString("modality", "TEXT_LLM")
                val providerName = obj.optString("providerName", "")
                val contextWindow = obj.optInt("contextWindow", 4096)
                val maxOutputTokens = obj.optInt("maxOutputTokens", 0)
                val endpointId = obj.optString("endpointId", "default")
                val modalitiesCsv = obj.optString("modalitiesCsv", modality)

                val isAvailable = obj.optBoolean("isAvailable", true)
                val classificationError = obj.optString("classificationError", "").takeIf { it.isNotBlank() }
                val fileUri = "webapi://$endpointId/$id"
                if (maxOutputTokens > 0) {
                    cloudMaxOutputTokens[fileUri] = maxOutputTokens
                    cloudMaxOutputTokens[id] = maxOutputTokens
                }
                val supportedEfforts = ReasoningEffortSupport.parseCsv(obj.optString("supportedReasoningEfforts", ""))
                if (supportedEfforts.isNotEmpty()) {
                    cloudSupportedReasoningEfforts[fileUri] = supportedEfforts
                    cloudSupportedReasoningEfforts[id] = supportedEfforts
                    ModelTuningPrefs.reconcileSupportedReasoningEfforts(
                        context.getSharedPreferences(ModelTuningPrefs.PREFS_NAME, Context.MODE_PRIVATE),
                        fileUri,
                        supportedEfforts,
                    )
                }

                val chatTemplate = obj.optString("chatTemplate", "")
                val templateCanThink = if (chatTemplate.isNotBlank()) {
                    when (org.bindx.runtime.engine.LlamaEngine.templateCapsSupportsThinking(chatTemplate)) {
                        1 -> true
                        0 -> false
                        else -> null
                    }
                } else {
                    null
                }
                val resolvedCanThink: Boolean? = templateCanThink ?: if (obj.has("canThink") && !obj.isNull("canThink")) {
                    obj.getBoolean("canThink")
                } else {
                    null
                }

                list.add(
                    LocalModelEntity(
                        modelId = fileUri,
                        displayName = displayName,
                        modality = modality,
                        tier = obj.optString("tier", ""),
                        contextWindow = contextWindow,
                        fileUriString = fileUri,
                        sizeBytes = 0L,
                        isAvailable = isAvailable,
                        pairedProjectorUriString = null,
                        hasSidecar = false,
                        modalitiesCsv = modalitiesCsv,
                        pairedDraftModelUriString = null,
                        classificationError = classificationError,
                        defaultTemperature = null,
                        defaultTopK = null,
                        isCloud = true,
                        providerName = providerName,
                        apiProtocol = obj.optString("protocol", ""),
                        supportsReasoning = resolvedCanThink == true,
                        modalitySource = obj.optString("modalitySource", "DEFAULT_TEXT"),
                        liveSpeechIn = obj.optBoolean("audioStream", false),
                        canThink = resolvedCanThink,
                    ),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error parsing cloud models JSON", e)
        }
        return list
    }

    private suspend fun bindInternal(): IBindXService? = suspendCancellableCoroutine { cont ->
        val intent = Intent(BIND_ACTION).apply {
            component = ComponentName(CLOUD_PACKAGE, CLOUD_SERVICE)
        }

        var resumed = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (!resumed) {
                    resumed = true
                    val client = IBindXService.Stub.asInterface(service)
                    cont.resume(client)
                } else {
                    runCatching { context.unbindService(this) }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
                if (activeConnection === this) activeConnection = null
            }

            override fun onBindingDied(name: ComponentName?) {
                boundService = null
                if (activeConnection === this) activeConnection = null
                runCatching { context.unbindService(this) }
                if (!resumed) {
                    resumed = true
                    cont.resume(null)
                }
                onGatewayDied?.invoke()
            }

            override fun onNullBinding(name: ComponentName?) {
                boundService = null
                if (activeConnection === this) activeConnection = null
                runCatching { context.unbindService(this) }
                if (!resumed) {
                    resumed = true
                    cont.resume(null)
                }
            }
        }

        try {
            val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (bound) {
                activeConnection = connection
            } else {
                if (!resumed) {
                    resumed = true
                    cont.resume(null)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Cannot bind to CloudGatewayService: ${e.message}")
            if (!resumed) {
                resumed = true
                cont.resume(null)
            }
        }

        cont.invokeOnCancellation {
            if (!resumed) {
                resumed = true
                if (activeConnection === connection) activeConnection = null
                runCatching { context.unbindService(connection) }
            }
        }
    }
}
