package org.bindx.manager.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TokenPipeHelper
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.CloudStreamer
import org.bindx.manager.cloud.KeyStoreVault
import org.json.JSONArray
import org.json.JSONObject

class CloudGatewayService : Service() {
    private val httpClient by lazy {
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val vault by lazy { KeyStoreVault(this) }
    private val streamer by lazy { CloudStreamer(httpClient, vault) }
    private val activeCalls = ConcurrentHashMap<String, Call>()

    private val binder =
        object : IBindXService.Stub() {
            override fun getServiceVersion(): Int = 1

            override fun registerSession(requestedModalities: List<String>?) {
            }

            override fun hasCapability(
                modality: String,
                minTier: String,
            ): Boolean {
                val app = applicationContext as? ModelManagerApp ?: return false
                val registered = app.webApiRepo.registeredModels.value
                val targetModality = modality.trim().uppercase()
                return registered.any { m ->
                    m.supportedModalities.any { it.equals(targetModality, ignoreCase = true) } ||
                        (targetModality in listOf("TEXT_LLM", "TEXT") && m.supportedModalities.any { it.equals("TEXT", ignoreCase = true) })
                }
            }

            override fun getAvailableModelsJson(modality: String): String {
                val app = applicationContext as? ModelManagerApp ?: return "[]"
                val registered = app.webApiRepo.registeredModels.value
                val endpoints = app.webApiRepo.endpoints.value.associateBy { it.id }
                val targetModality = modality.trim().uppercase()
                val filtered = registered.filter { m ->
                    targetModality.isEmpty() ||
                        m.supportedModalities.any { it.equals(targetModality, ignoreCase = true) } ||
                        (targetModality in listOf("TEXT_LLM", "TEXT") && m.supportedModalities.any { it.equals("TEXT", ignoreCase = true) })
                }

                val array = JSONArray()
                for (m in filtered) {
                    val ep = endpoints[m.endpointId]
                    val provider = ep?.name ?: m.author
                    val obj = JSONObject().apply {
                        put("id", m.modelId)
                        put("displayName", m.displayName)
                        put("modality", if (m.supportedModalities.any { it.equals("IMAGE", ignoreCase = true) }) "VISION" else "TEXT_LLM")
                        put("tier", "LARGE")
                        put("sizeBytes", 0L)
                        put("format", "API")
                        put("isCloud", true)
                        put("providerName", provider)
                        put("contextWindow", m.contextWindow)
                        put("endpointId", m.endpointId)
                        put("protocol", ep?.protocol?.name ?: "")
                        put("supportsReasoning", m.supportsReasoning)
                        put("modalitySource", m.modalitySource.name)
                        put("modalitiesCsv", m.supportedModalities.joinToString(","))
                    }
                    array.put(obj)
                }
                return array.toString()
            }

            override fun streamInference(
                request: InferenceRequest,
                callback: IInferenceCallback,
            ): ParcelFileDescriptor {
                callback.onRoutingDecided("CLOUD_GATEWAY")
                val pipe = TokenPipeHelper.createPipe()
                streamer.streamGemini(
                    prompt = request.prompt,
                    callback = callback,
                    writePipe = pipe[1],
                    requestId = request.requestId,
                    modelId = request.preferredModelId ?: "gemini",
                    modality = request.modality,
                    onCallCreated = { call -> activeCalls[request.requestId] = call },
                    onCallFinished = { activeCalls.remove(request.requestId) },
                )
                return pipe[0]
            }

            override fun loadModel(
                requestId: String,
                modelId: String,
                modality: String,
                voice: String?,
                callback: IInferenceCallback,
            ): ParcelFileDescriptor {
                val detail = InferenceStatusDetail.encode(
                    modality = modality.ifBlank { "TEXT_LLM" },
                    modelId = modelId,
                    swapFrom = "",
                    swapTo = "",
                )
                try {
                    callback.onStatusUpdate(InferenceStatus.IDLE, detail, 0L)
                    callback.onComplete(InferenceStats("STOP", 0, 0, 0))
                } catch (_: Exception) {}
                val pipe = TokenPipeHelper.createPipe()
                try {
                    pipe[1].close()
                } catch (_: Exception) {}
                return pipe[0]
            }

            override fun cancelInference(requestId: String) {
                val call = activeCalls.remove(requestId)
                if (call != null) {
                    android.util.Log.i("CloudGatewayService", "Cancelling active HTTP call for requestId=$requestId")
                    call.cancel()
                }
            }

            override fun recordSpokeAudit(
                request: InferenceRequest,
                responseText: String?,
                routeUsed: String?,
                durationMs: Long,
                promptTokens: Int,
                completionTokens: Int,
                timestampMs: Long,
            ) {
                // Cloud gateway does not persist Hub inspector audit rows.
            }

            override fun startAudioStream(
                request: InferenceRequest,
                callback: IAudioStreamCallback,
            ): SharedMemory? {
                callback.onError(501, "Audio streaming not supported via Cloud Gateway")
                return null
            }

            override fun advanceAudioWritePointer(
                requestId: String,
                bytesWritten: Long,
            ) {
            }

            override fun endAudioStream(requestId: String) {
            }

            override fun countContextSuffix(text: String?): Int = -1

            // The cloud gateway runs no on-device inference workers.
            override fun getResidentModalities(): List<String> = emptyList()

            override fun reportSpeechPace(queuedAudioMs: Int, unsentChars: Int) {}

            override fun unregisterCloudModel(endpointId: String, modelId: String): Boolean {
                val app = applicationContext as? ModelManagerApp ?: return false
                app.webApiRepo.removeModel(endpointId, modelId)
                return true
            }
        }

    override fun onBind(intent: Intent?): IBinder = binder
}
