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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import org.bindx.manager.cloud.ApiProtocol
import org.bindx.manager.cloud.CloudStreamer
import org.bindx.manager.cloud.EndpointLivenessChecker
import org.bindx.manager.cloud.KeyStoreVault
import org.bindx.manager.cloud.WebApiRepository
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
    val livenessChecker by lazy {
        val app = applicationContext as? ModelManagerApp
        val repo = app?.webApiRepo ?: WebApiRepository(this, vault)
        EndpointLivenessChecker(repo, vault, httpClient)
    }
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
                val endpoints = app.webApiRepo.endpoints.value.associateBy { it.id }
                val targetModality = modality.trim().uppercase()

                val livenessMap = runBlocking(Dispatchers.IO) {
                    endpoints.values.associate { ep ->
                        ep.id to livenessChecker.getOrCheckLiveness(ep)
                    }
                }

                return registered.any { m ->
                    val ep = endpoints[m.endpointId]
                    val liveness = ep?.let { livenessMap[it.id] }
                    val isAccessible = liveness?.isAccessible == true &&
                        (liveness.availableModelIds.isEmpty() || liveness.availableModelIds.any {
                            it.equals(m.modelId, ignoreCase = true) || it.equals(m.displayName, ignoreCase = true)
                        })
                    isAccessible && (
                        m.supportedModalities.any { it.equals(targetModality, ignoreCase = true) } ||
                            (targetModality in listOf("TEXT_LLM", "TEXT") && m.supportedModalities.any { it.equals("TEXT", ignoreCase = true) })
                    )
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

                val livenessMap = runBlocking(Dispatchers.IO) {
                    endpoints.values.associate { ep ->
                        ep.id to livenessChecker.getOrCheckLiveness(ep)
                    }
                }

                val array = JSONArray()
                for (m in filtered) {
                    val ep = endpoints[m.endpointId]
                    val liveness = ep?.let { livenessMap[it.id] }
                    val provider = ep?.name ?: m.author

                    val isAccessible = liveness?.isAccessible == true &&
                        (liveness.availableModelIds.isEmpty() || liveness.availableModelIds.any {
                            it.equals(m.modelId, ignoreCase = true) || it.equals(m.displayName, ignoreCase = true)
                        })
                    val errorMsg = if (!isAccessible) {
                        liveness?.error ?: "Model is not accessible from provider endpoint"
                    } else null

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
                        put("isAvailable", isAccessible)
                        if (errorMsg != null) {
                            put("classificationError", errorMsg)
                        }
                    }
                    array.put(obj)
                }
                return array.toString()
            }

            override fun streamInference(
                request: InferenceRequest,
                callback: IInferenceCallback,
            ): ParcelFileDescriptor {
                val app = applicationContext as? ModelManagerApp
                val repo = app?.webApiRepo
                val requestedModelId = request.preferredModelId?.takeIf { it.isNotBlank() } ?: ""

                val registeredModel = repo?.registeredModels?.value?.find { m ->
                    m.modelId.equals(requestedModelId, ignoreCase = true) ||
                    m.displayName.equals(requestedModelId, ignoreCase = true) ||
                    requestedModelId.contains(m.modelId, ignoreCase = true) ||
                    m.modelId.contains(requestedModelId, ignoreCase = true)
                }

                val endpoint = registeredModel?.let { m ->
                    repo.endpoints.value.find { it.id == m.endpointId }
                } ?: repo?.endpoints?.value?.find { ep ->
                    ep.name.equals(requestedModelId, ignoreCase = true) ||
                    ep.id.equals(requestedModelId, ignoreCase = true) ||
                    requestedModelId.startsWith(ep.name, ignoreCase = true)
                } ?: repo?.endpoints?.value?.firstOrNull()

                val routeName = endpoint?.name ?: registeredModel?.author ?: "Cloud Gateway"
                callback.onRoutingDecided("☁️ $routeName (${registeredModel?.displayName ?: requestedModelId})")

                val pipe = TokenPipeHelper.createPipe()
                val writePipe = pipe[1]

                val protocol: ApiProtocol
                val baseUrl: String
                val apiKey: String?
                val modelId: String

                if (endpoint != null) {
                    protocol = endpoint.protocol
                    baseUrl = endpoint.baseUrl
                    modelId = registeredModel?.modelId ?: requestedModelId
                    apiKey = repo?.getEndpointApiKey(endpoint.id)?.takeIf { it.isNotBlank() }
                        ?: vault.getApiKey(endpoint.name)?.takeIf { it.isNotBlank() }
                        ?: vault.getApiKey(endpoint.id)?.takeIf { it.isNotBlank() }

                    if (endpoint.hasApiKey && apiKey.isNullOrBlank()) {
                        val writer = TokenPipeHelper.openWriter(writePipe)
                        val errorMsg = "API key for \"${endpoint.name}\" is not configured in Model Manager."
                        try {
                            writer.writeError(BindXError.ERROR_UNAUTHORIZED, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_UNAUTHORIZED, errorMsg)
                        return pipe[0]
                    }
                } else if (requestedModelId.contains("gemini", ignoreCase = true)) {
                    protocol = ApiProtocol.GEMINI
                    baseUrl = "https://generativelanguage.googleapis.com"
                    modelId = requestedModelId
                    apiKey = vault.getApiKey("GEMINI")
                    if (apiKey.isNullOrBlank()) {
                        val writer = TokenPipeHelper.openWriter(writePipe)
                        val errorMsg = "Gemini API key is not configured in Model Manager."
                        try {
                            writer.writeError(BindXError.ERROR_UNAUTHORIZED, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_UNAUTHORIZED, errorMsg)
                        return pipe[0]
                    }
                } else {
                    val writer = TokenPipeHelper.openWriter(writePipe)
                    val errorMsg = "Web API model \"$requestedModelId\" not found in Model Manager."
                    try {
                        writer.writeError(BindXError.ERROR_NOT_FOUND, errorMsg)
                        writer.close()
                    } catch (_: Exception) {}
                    TokenPipeHelper.closePipe(writePipe)
                    callback.onError(BindXError.ERROR_NOT_FOUND, errorMsg)
                    return pipe[0]
                }

                val images = extractFrameImages(request.frameMemories)

                streamer.streamInference(
                    prompt = request.prompt,
                    systemPrompt = request.systemPrompt,
                    callback = callback,
                    writePipe = writePipe,
                    protocol = protocol,
                    baseUrl = baseUrl,
                    modelId = modelId,
                    apiKey = apiKey,
                    requestId = request.requestId,
                    modality = request.modality,
                    maxTokens = request.textParams?.maxTokens ?: registeredModel?.maxOutputTokens,
                    temperature = request.textParams?.temperature?.toDouble(),
                    topP = request.textParams?.topP?.toDouble(),
                    topK = request.textParams?.topK,
                    images = images,
                    thoughtTier = request.textParams?.thoughtTier,
                    maxThoughtTokens = request.maxThoughtTokens ?: request.textParams?.maxThoughtTokens,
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

    private fun extractFrameImages(memories: List<SharedMemory>): List<org.bindx.manager.cloud.ImagePayload> {
        if (memories.isEmpty()) return emptyList()
        val list = mutableListOf<org.bindx.manager.cloud.ImagePayload>()
        for (memory in memories) {
            try {
                org.bindx.core.FrameMemoryHelper.map(memory, closeOnRelease = false).use { frame ->
                    val mime = if (frame.format == org.bindx.core.FrameMemoryHelper.FORMAT_PNG) "image/png" else "image/jpeg"
                    val b64 = if (frame.format == org.bindx.core.FrameMemoryHelper.FORMAT_JPEG || frame.format == org.bindx.core.FrameMemoryHelper.FORMAT_PNG) {
                        val bytes = ByteArray(frame.pixels.remaining())
                        frame.pixels.duplicate().get(bytes)
                        java.util.Base64.getEncoder().encodeToString(bytes)
                    } else {
                        try {
                            val bmp = android.graphics.Bitmap.createBitmap(frame.width, frame.height, android.graphics.Bitmap.Config.ARGB_8888)
                            bmp.copyPixelsFromBuffer(frame.pixels.duplicate())
                            val stream = java.io.ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, stream)
                            java.util.Base64.getEncoder().encodeToString(stream.toByteArray())
                        } catch (e: Throwable) {
                            val bytes = ByteArray(frame.pixels.remaining())
                            frame.pixels.duplicate().get(bytes)
                            java.util.Base64.getEncoder().encodeToString(bytes)
                        }
                    }
                    list.add(org.bindx.manager.cloud.ImagePayload(mime, b64))
                }
            } catch (e: Throwable) {
                android.util.Log.w("CloudGatewayService", "Failed to extract frame memory image: ${e.message}")
            }
        }
        return list
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
