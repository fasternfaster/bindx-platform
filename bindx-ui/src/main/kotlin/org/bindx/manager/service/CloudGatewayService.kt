package org.bindx.manager.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.bindx.manager.cloud.ApiProtocol
import org.bindx.manager.cloud.CloudStreamer
import org.bindx.manager.cloud.EndpointLiveness
import org.bindx.manager.cloud.EndpointLivenessChecker
import org.bindx.manager.cloud.KeyStoreVault
import org.bindx.manager.cloud.WebApiAudioStream
import org.bindx.manager.cloud.WebApiRepository
import org.bindx.manager.cloud.WebApiTools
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
        app?.livenessChecker ?: run {
            val repo = app?.webApiRepo ?: WebApiRepository(this, vault)
            EndpointLivenessChecker(repo, vault, context = this, baseClient = httpClient)
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val realtimeSessions = ConcurrentHashMap<String, org.bindx.manager.cloud.WebApiRealtimeTranscriber>()
    private val realtimeClient by lazy {
        httpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    private fun warmUpEndpoints(
        force: Boolean = false,
        priorityEndpointId: String? = null,
    ) {
        val app = applicationContext as? ModelManagerApp ?: return
        val endpoints = app.webApiRepo.endpoints.value
        val (prioritized, rest) = if (!priorityEndpointId.isNullOrBlank()) {
            endpoints.partition { it.id == priorityEndpointId }
        } else {
            emptyList<org.bindx.manager.cloud.WebApiEndpoint>() to endpoints
        }
        serviceScope.launch {
            prioritized.forEach { ep ->
                launch { runCatching { livenessChecker.getOrCheckLiveness(ep, force = force) } }
            }
            rest.forEach { ep ->
                launch { runCatching { livenessChecker.getOrCheckLiveness(ep, force = force) } }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        warmUpEndpoints(force = false)
    }

    private val binder =
        object : IBindXService.Stub() {
            override fun getServiceVersion(): Int = 1

            override fun registerSession(requestedModalities: List<String>?) {
                val priorityId = requestedModalities
                    ?.firstOrNull { it.startsWith("priority_endpoint:") }
                    ?.removePrefix("priority_endpoint:")
                    ?.takeIf { it.isNotBlank() }
                warmUpEndpoints(force = false, priorityEndpointId = priorityId)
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
                        (
                            liveness.availableModelIds.isEmpty() || liveness.availableModelIds.any {
                                it.equals(m.modelId, ignoreCase = true) || it.equals(m.displayName, ignoreCase = true)
                            }
                            )
                    val isTextMatch = (targetModality in listOf(Modality.TEXT_LLM, "TEXT")) &&
                        m.supportedModalities.any { it.equals(Modality.TEXT_LLM, ignoreCase = true) || it.equals("TEXT", ignoreCase = true) }
                    isAccessible && (
                        m.supportedModalities.any { it.equals(targetModality, ignoreCase = true) } || isTextMatch
                        )
                }
            }

            override fun getAvailableModelsJson(modality: String): String {
                val app = applicationContext as? ModelManagerApp ?: return "[]"
                val registered = app.webApiRepo.registeredModels.value
                val endpoints = app.webApiRepo.endpoints.value.associateBy { it.id }
                val targetModality = modality.trim().uppercase()
                val filtered = registered.filter { m ->
                    val isTextMatch = (targetModality in listOf(Modality.TEXT_LLM, "TEXT")) &&
                        m.supportedModalities.any { it.equals(Modality.TEXT_LLM, ignoreCase = true) || it.equals("TEXT", ignoreCase = true) }
                    targetModality.isEmpty() ||
                        m.supportedModalities.any { it.equals(targetModality, ignoreCase = true) } ||
                        isTextMatch
                }

                val array = JSONArray()
                for (m in filtered) {
                    val ep = endpoints[m.endpointId]
                    val liveness = ep?.let { livenessChecker.getCachedLiveness(it.id) }
                    val provider = ep?.name ?: m.author

                    val isChecking = liveness == null
                    val isAccessible = !isChecking && liveness!!.isAccessible &&
                        (
                            liveness.availableModelIds.isEmpty() || liveness.availableModelIds.any {
                                it.equals(m.modelId, ignoreCase = true) || it.equals(m.displayName, ignoreCase = true)
                            }
                            )
                    val errorMsg = when {
                        isChecking -> "Connectivity check in progress"
                        !isAccessible -> liveness?.error ?: "Model is not accessible from provider endpoint"
                        else -> null
                    }

                    if (isChecking && ep != null) {
                        serviceScope.launch(Dispatchers.IO) {
                            livenessChecker.getOrCheckLiveness(ep)
                        }
                    }

                    val normalizedModalities = m.supportedModalities.map {
                        if (it.equals("TEXT", ignoreCase = true)) Modality.TEXT_LLM else it
                    }

                    val obj = JSONObject().apply {
                        put("id", m.modelId)
                        put("displayName", m.displayName)
                        put(
                            "modality",
                            when {
                                normalizedModalities.any { it.equals(Modality.TEXT_LLM, ignoreCase = true) } -> Modality.TEXT_LLM
                                normalizedModalities.any { it.equals(Modality.VISION, ignoreCase = true) } -> Modality.VISION
                                normalizedModalities.any { it.equals(Modality.TEXT_TO_IMAGE, ignoreCase = true) } -> Modality.TEXT_TO_IMAGE
                                normalizedModalities.any { it.equals(Modality.STT, ignoreCase = true) } -> Modality.STT
                                normalizedModalities.any { it.equals(Modality.TTS, ignoreCase = true) } -> Modality.TTS
                                else -> Modality.TEXT_LLM
                            },
                        )
                        put(
                            "tier",
                            m.tier.ifBlank {
                                org.bindx.manager.cloud.ApiModelTierResolver.inferTierFromModelId(
                                    m.modelId,
                                    m.extraMetadata,
                                )
                            },
                        )
                        put("sizeBytes", 0L)
                        put("format", "API")
                        put("isCloud", true)
                        put("providerName", provider)
                        put("contextWindow", m.contextWindow)
                        if (m.maxOutputTokens != null && m.maxOutputTokens > 0) put("maxOutputTokens", m.maxOutputTokens)
                        put("endpointId", m.endpointId)
                        put("protocol", ep?.protocol?.name ?: "")
                        put("supportsReasoning", m.supportsReasoning == true)
                        if (m.supportsReasoning != null) put("canThink", m.supportsReasoning)
                        m.extraMetadata["chat_template"]?.takeIf { it.isNotBlank() }?.let { put("chatTemplate", it) }
                        put("modalitySource", m.modalitySource.name)
                        put("modalitiesCsv", normalizedModalities.joinToString(","))
                        put("audioStream", WebApiAudioStream.marked(m.extraMetadata))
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
                val providerModelId = org.bindx.runtime.common.WebApiModelIds.providerModelId(requestedModelId)
                val endpointHint = org.bindx.runtime.common.WebApiModelIds.endpointId(requestedModelId)

                val registeredModel = repo?.registeredModels?.value?.let { models ->
                    val hinted = if (endpointHint == null) models else models.filter { it.endpointId == endpointHint }
                    hinted.find { it.modelId.equals(providerModelId, ignoreCase = true) }
                        ?: hinted.find { it.displayName.equals(providerModelId, ignoreCase = true) }
                        ?: if (endpointHint != null) {
                            null
                        } else {
                            models.find { m ->
                                m.modelId.equals(providerModelId, ignoreCase = true) ||
                                    m.displayName.equals(providerModelId, ignoreCase = true) ||
                                    providerModelId.contains(m.modelId, ignoreCase = true) ||
                                    m.modelId.contains(providerModelId, ignoreCase = true)
                            }
                        }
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
                val audios = extractAudioClips(request.audioMemories)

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
                    maxTokens = request.textParams?.maxTokens?.takeIf { it > 0 } ?: registeredModel?.maxOutputTokens,
                    temperature = request.textParams?.temperature?.toDouble(),
                    topP = request.textParams?.topP?.toDouble(),
                    topK = request.textParams?.topK,
                    images = images,
                    audios = audios,
                    thoughtTier = request.textParams?.thoughtTier,
                    maxThoughtTokens = request.maxThoughtTokens ?: request.textParams?.maxThoughtTokens,
                    messagesJson = WebApiTools.messagesBody(
                        request.chatMessagesJson,
                        request.prompt,
                    ),
                    toolsJson = request.toolsJson,
                    onCallCreated = { call -> activeCalls[request.requestId] = call },
                    onCallFinished = { activeCalls.remove(request.requestId) },
                    transcribe = request.silent && audios.isNotEmpty(),
                    onTimeoutOrFailure = {
                        if (endpoint != null) {
                            livenessChecker.setCachedLiveness(
                                endpoint.id,
                                EndpointLiveness(isAccessible = false, error = "Connection failed or timed out"),
                            )
                            serviceScope.launch {
                                val liveness = livenessChecker.checkLiveness(endpoint)
                                livenessChecker.setCachedLiveness(endpoint.id, liveness)
                            }
                        }
                    },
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
                realtimeSessions.remove(requestId)?.cancel()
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
                val route = resolveLiveRoute(request.preferredModelId.orEmpty())
                if (route.errorCode != 0) {
                    callback.onError(route.errorCode, route.errorMessage)
                    return null
                }
                if (route.protocol != ApiProtocol.OPENAI_CHAT) {
                    callback.onError(
                        BindXError.ERROR_BAD_REQUEST,
                        "Streaming speech-in is not available for this Web API protocol.",
                    )
                    return null
                }
                if (!route.audioStream) {
                    callback.onError(
                        BindXError.ERROR_BAD_REQUEST,
                        "This Web API model is not a live speech-in source.",
                    )
                    return null
                }
                val session = org.bindx.manager.cloud.WebApiRealtimeTranscriber(
                    client = realtimeClient,
                    modelId = route.modelId,
                    callback = callback,
                    scope = serviceScope,
                    onClosed = { realtimeSessions.remove(request.requestId) },
                )
                realtimeSessions[request.requestId] = session
                return try {
                    session.open(
                        org.bindx.manager.cloud.WebApiSpeechUrls.realtime(route.baseUrl, route.modelId),
                        route.apiKey,
                    )
                } catch (e: Exception) {
                    realtimeSessions.remove(request.requestId)
                    session.cancel()
                    callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Web API live speech-in failed to open.")
                    null
                }
            }

            override fun advanceAudioWritePointer(
                requestId: String,
                bytesWritten: Long,
            ) {
                realtimeSessions[requestId]?.advance(bytesWritten)
            }

            override fun endAudioStream(requestId: String) {
                realtimeSessions[requestId]?.end()
            }

            override fun countContextSuffix(text: String?): Int = -1

            // No on-device template. Cloud turns do not send tool schemas yet.
            override fun templateSupportsTools(): Int = -1

            // The cloud gateway runs no on-device inference workers.
            override fun getResidentModalities(): List<String> = emptyList()

            override fun reportSpeechPace(queuedAudioMs: Int, unsentChars: Int) {}

            override fun unregisterCloudModel(endpointId: String, modelId: String): Boolean {
                val app = applicationContext as? ModelManagerApp ?: return false
                app.webApiRepo.removeModel(endpointId, modelId)
                return true
            }

            override fun getModelContextTuningJson(modelId: String): String = ""

            override fun setModelContextTuning(modelId: String, contextTokens: Int, growToCeiling: Boolean): String = ""

            override fun resolveModel(constraint: org.bindx.core.ModelConstraint): org.bindx.core.ModelAssigned? = null

            override fun registerRecipe(recipe: org.bindx.core.AiRecipe): org.bindx.core.RecipeResolution =
                org.bindx.core.RecipeResolution(emptyList())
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

    private fun extractAudioClips(memories: List<SharedMemory>): List<org.bindx.manager.cloud.AudioPayload> {
        if (memories.isEmpty()) return emptyList()
        val list = mutableListOf<org.bindx.manager.cloud.AudioPayload>()
        for (memory in memories) {
            try {
                org.bindx.core.AudioMemoryHelper.map(memory, closeOnRelease = false).use { clip ->
                    val floatSamples = clip.toFloatArray()
                    val numSamples = floatSamples.size
                    val dataSize = numSamples * 2
                    val totalSize = 36 + dataSize
                    val out = java.io.ByteArrayOutputStream(44 + dataSize)
                    val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    header.put("RIFF".toByteArray())
                    header.putInt(totalSize)
                    header.put("WAVE".toByteArray())
                    header.put("fmt ".toByteArray())
                    header.putInt(16)
                    header.putShort(1.toShort()) // PCM
                    header.putShort(1.toShort()) // Mono
                    header.putInt(16000)
                    header.putInt(32000)
                    header.putShort(2.toShort())
                    header.putShort(16.toShort())
                    header.put("data".toByteArray())
                    header.putInt(dataSize)
                    out.write(header.array())

                    val buf = java.nio.ByteBuffer.allocate(dataSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    for (f in floatSamples) {
                        val s = (f.coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
                        buf.putShort(s)
                    }
                    out.write(buf.array())
                    val b64 = java.util.Base64.getEncoder().encodeToString(out.toByteArray())
                    list.add(org.bindx.manager.cloud.AudioPayload(format = "wav", base64Data = b64))
                }
            } catch (e: Throwable) {
                android.util.Log.w("CloudGatewayService", "Failed to extract audio clip: ${e.message}")
            }
        }
        return list
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        realtimeSessions.values.forEach { it.cancel() }
        realtimeSessions.clear()
        super.onDestroy()
        serviceScope.cancel()
    }

    private data class LiveRoute(
        val protocol: ApiProtocol = ApiProtocol.OPENAI_CHAT,
        val baseUrl: String = "",
        val modelId: String = "",
        val displayName: String = "",
        val apiKey: String? = null,
        val audioStream: Boolean = false,
        val errorCode: Int = 0,
        val errorMessage: String = "",
    )

    /** Same endpoint and key lookup as a chat turn, for the live speech-in socket. */
    private fun resolveLiveRoute(requestedModelId: String): LiveRoute {
        val app = applicationContext as? ModelManagerApp
        val repo = app?.webApiRepo
        val providerModelId = org.bindx.runtime.common.WebApiModelIds.providerModelId(requestedModelId)
        val endpointHint = org.bindx.runtime.common.WebApiModelIds.endpointId(requestedModelId)
        val registeredModel = repo?.registeredModels?.value?.let { models ->
            val hinted = if (endpointHint == null) models else models.filter { it.endpointId == endpointHint }
            hinted.find { it.modelId.equals(providerModelId, ignoreCase = true) }
                ?: hinted.find { it.displayName.equals(providerModelId, ignoreCase = true) }
                ?: if (endpointHint != null) {
                    null
                } else {
                    models.find { m ->
                        m.modelId.equals(providerModelId, ignoreCase = true) ||
                            m.displayName.equals(providerModelId, ignoreCase = true) ||
                            providerModelId.contains(m.modelId, ignoreCase = true) ||
                            m.modelId.contains(providerModelId, ignoreCase = true)
                    }
                }
        }
        val endpoint = registeredModel?.let { m ->
            repo.endpoints.value.find { it.id == m.endpointId }
        } ?: repo?.endpoints?.value?.find { ep ->
            ep.name.equals(requestedModelId, ignoreCase = true) ||
                ep.id.equals(requestedModelId, ignoreCase = true) ||
                requestedModelId.startsWith(ep.name, ignoreCase = true)
        } ?: repo?.endpoints?.value?.firstOrNull()
        if (endpoint == null) {
            return LiveRoute(
                errorCode = BindXError.ERROR_NOT_FOUND,
                errorMessage = "Web API model \"$requestedModelId\" not found in Model Manager.",
            )
        }
        val apiKey = repo?.getEndpointApiKey(endpoint.id)?.takeIf { it.isNotBlank() }
            ?: vault.getApiKey(endpoint.name)?.takeIf { it.isNotBlank() }
            ?: vault.getApiKey(endpoint.id)?.takeIf { it.isNotBlank() }
        if (endpoint.hasApiKey && apiKey.isNullOrBlank()) {
            return LiveRoute(
                errorCode = BindXError.ERROR_UNAUTHORIZED,
                errorMessage = "API key for \"${endpoint.name}\" is not configured in Model Manager.",
            )
        }
        return LiveRoute(
            protocol = endpoint.protocol,
            baseUrl = endpoint.baseUrl,
            modelId = registeredModel?.modelId ?: providerModelId,
            displayName = registeredModel?.displayName ?: requestedModelId,
            apiKey = apiKey,
            audioStream = registeredModel?.let { WebApiAudioStream.marked(it.extraMetadata) } == true,
        )
    }
}
