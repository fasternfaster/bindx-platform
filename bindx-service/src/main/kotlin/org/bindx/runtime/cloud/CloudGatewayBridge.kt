package org.bindx.runtime.cloud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import org.bindx.core.IBindXService
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONArray
import kotlin.coroutines.resume

/**
 * Connects :bindx-service to :bindx-ui's CloudGatewayService across BIND_CLOUD signature bridge
 * to synchronize registered Web API models (AST-05.10.4, SEC-04.5).
 */
class CloudGatewayBridge(private val context: Context) {
    companion object {
        private const val TAG = "CloudGatewayBridge"
        const val CLOUD_PACKAGE = "org.bindx.manager"
        const val CLOUD_SERVICE = "org.bindx.manager.service.CloudGatewayService"
        const val BIND_ACTION = "org.bindx.manager.action.BIND_CLOUD"
    }

    suspend fun fetchCloudModels(): List<LocalModelEntity> {
        val service = bind() ?: return emptyList()
        return try {
            val json = service.getAvailableModelsJson("")
            org.bindx.runtime.ui.models.ApiModelOverrides.apply(context, parseCloudModels(json))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to getAvailableModelsJson from CloudGatewayService", e)
            emptyList()
        }
    }

    suspend fun removeCloudModel(endpointId: String, modelId: String): Boolean {
        val service = bind() ?: return false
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
                val endpointId = obj.optString("endpointId", "default")
                val modalitiesCsv = obj.optString("modalitiesCsv", modality)

                list.add(
                    LocalModelEntity(
                        modelId = id,
                        displayName = displayName,
                        modality = modality,
                        tier = obj.optString("tier", "LARGE"),
                        contextWindow = contextWindow,
                        fileUriString = "webapi://$endpointId/$id",
                        sizeBytes = 0L,
                        isAvailable = true,
                        pairedProjectorUriString = null,
                        hasSidecar = false,
                        modalitiesCsv = modalitiesCsv,
                        pairedDraftModelUriString = null,
                        classificationError = null,
                        defaultTemperature = null,
                        defaultTopK = null,
                        isCloud = true,
                        providerName = providerName,
                        apiProtocol = obj.optString("protocol", ""),
                        supportsReasoning = obj.optBoolean("supportsReasoning", false),
                        modalitySource = obj.optString("modalitySource", "DEFAULT_TEXT"),
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error parsing cloud models JSON", e)
        }
        return list
    }

    private suspend fun bind(): IBindXService? = suspendCancellableCoroutine { cont ->
        val intent = Intent(BIND_ACTION).apply {
            component = ComponentName(CLOUD_PACKAGE, CLOUD_SERVICE)
        }

        var resumed = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (!resumed) {
                    resumed = true
                    val client = IBindXService.Stub.asInterface(service)
                    try {
                        context.unbindService(this)
                    } catch (_: Exception) {}
                    cont.resume(client)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
            }
        }

        try {
            val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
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
            try {
                context.unbindService(connection)
            } catch (_: Exception) {}
        }
    }
}
