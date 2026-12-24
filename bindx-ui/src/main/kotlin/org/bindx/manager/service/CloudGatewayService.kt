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
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.SearchProviderAdapters
import org.bindx.manager.cloud.SearchProviderRepository
import org.bindx.manager.cloud.WebApiAudioStream
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.manager.cloud.WebApiModelFetcher
import org.bindx.manager.cloud.WebApiRepository
import org.bindx.manager.server.LocalApiServerPrefs
import org.bindx.manager.server.LocalApiServerStateHolder
import org.bindx.manager.server.SelfLoopbackGuard
import org.bindx.runtime.common.ReasoningEffortSupport
import org.bindx.manager.cloud.wantsPromptProgress
import org.bindx.manager.cloud.WebApiTools
import org.json.JSONArray
import org.json.JSONObject

class CloudGatewayService : Service() {
    private val serverPrefs by lazy { LocalApiServerPrefs(this) }

    private val httpClient by lazy {
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(
                SelfLoopbackGuard.createOutboundLoopbackInterceptor(
                    localInstanceIdProvider = { serverPrefs.getOrCreateServerInstanceId() },
                    activePortProvider = {
                        val st = LocalApiServerStateHolder.status.value
                        if (st.running) st.port else serverPrefs.loadConfig().port
                    },
                ),
            )
            .build()
    }

    companion object {
        const val PROPS_PROBE_MODALITY = "PROPS_PROBE"
    }

    private val vault by lazy { KeyStoreVault(this) }
    private val streamer by lazy { CloudStreamer(httpClient, vault) }
    private val modelFetcher by lazy { WebApiModelFetcher() }
    private val nonLlamaEndpoints = ConcurrentHashMap<String, Boolean>()
    private val inFlightPropsProbes = ConcurrentHashMap<String, Boolean>()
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

    private fun resolveModelAndEndpoint(
        repo: WebApiRepository?,
        requestedModelId: String,
    ): Pair<RegisteredApiModel?, WebApiEndpoint?> {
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

        return registeredModel to endpoint
    }

    private suspend fun probeAndPersistModelProps(
        app: ModelManagerApp,
        endpoint: WebApiEndpoint,
        model: RegisteredApiModel,
        force: Boolean,
    ): WebApiModelFetcher.PropsProbeResult {
        if (!force) {
            if (endpoint.protocol != ApiProtocol.OPENAI_CHAT && endpoint.protocol != ApiProtocol.OPENAI_RESPONSES) {
                return WebApiModelFetcher.PropsProbeResult(isLlamaServer = false, chatTemplate = null)
            }
            val cached = model.extraMetadata["chat_template"]
            if (!cached.isNullOrBlank()) {
                return WebApiModelFetcher.PropsProbeResult(isLlamaServer = true, chatTemplate = cached)
            }
            if (nonLlamaEndpoints[endpoint.id] == true) {
                return WebApiModelFetcher.PropsProbeResult(isLlamaServer = false, chatTemplate = null)
            }
        }

        val key = "${endpoint.id}|${model.modelId}"
        if (inFlightPropsProbes.putIfAbsent(key, true) != null) {
            return WebApiModelFetcher.PropsProbeResult(isLlamaServer = true, chatTemplate = model.extraMetadata["chat_template"])
        }
        return try {
            val res = modelFetcher.probeModelProps(
                baseUrl = endpoint.baseUrl,
                apiKey = app.webApiRepo.getEndpointApiKey(endpoint.id),
                modelId = model.modelId,
            )
            if (!res.isLlamaServer) {
                nonLlamaEndpoints[endpoint.id] = true
            } else {
                nonLlamaEndpoints.remove(endpoint.id)
            }
            if (!res.chatTemplate.isNullOrBlank()) {
                val changed = app.webApiRepo.updateModelExtraMetadata(
                    endpointId = endpoint.id,
                    modelId = model.modelId,
                    updates = mapOf("chat_template" to res.chatTemplate),
                )
                if (changed) {
                    app.livenessChecker.notifyCloudModelsChanged()
                }
            }
            res
        } finally {
            inFlightPropsProbes.remove(key)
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
                        m.extraMetadata[ReasoningEffortSupport.EXTRA_METADATA_KEY]
                            ?.takeIf { it.isNotBlank() }
                            ?.let { put("supportedReasoningEfforts", it) }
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
                val (registeredModel, endpoint) = resolveModelAndEndpoint(repo, requestedModelId)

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

                val streamCallback = if (
                    app != null &&
                    endpoint != null &&
                    registeredModel != null &&
                    registeredModel.extraMetadata["chat_template"].isNullOrBlank() &&
                    (protocol == ApiProtocol.OPENAI_CHAT || protocol == ApiProtocol.OPENAI_RESPONSES)
                ) {
                    object : IInferenceCallback.Stub() {
                        override fun onRoutingDecided(r: String?) = callback.onRoutingDecided(r)
                        override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) =
                            callback.onStatusUpdate(statusCode, detailMessage, elapsedMillis)
                        override fun onPrefill(promptTokens: Int, elapsedMs: Long) = callback.onPrefill(promptTokens, elapsedMs)
                        override fun onComplete(stats: InferenceStats) {
                            callback.onComplete(stats)
                            serviceScope.launch(Dispatchers.IO) {
                                probeAndPersistModelProps(app, endpoint, registeredModel, force = false)
                            }
                        }
                        override fun onError(errorCode: Int, errorMessage: String?) = callback.onError(errorCode, errorMessage)
                        override fun onConsentRequired(consentIntent: Intent) = callback.onConsentRequired(consentIntent)
                        override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) = callback.onParamsAcknowledged(ack)
                        override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) = callback.onDiffusionProgress(progress)
                        override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) = callback.onDiffusionPreview(preview)
                        override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) = callback.onImageGenerated(image)
                        override fun onContextTokens(count: Int) = callback.onContextTokens(count)
                        override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) = callback.onAudioChunk(pcm, sampleRate)
                        override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) = callback.onModelAssigned(assigned)
                    }
                } else {
                    callback
                }

                val cachedSupported = ReasoningEffortSupport.parseCsv(
                    registeredModel?.extraMetadata?.get(ReasoningEffortSupport.EXTRA_METADATA_KEY),
                )
                val effectiveTier = ReasoningEffortSupport.coerceTier(request.textParams?.thoughtTier, cachedSupported)
                val rawMaxThought = request.maxThoughtTokens ?: request.textParams?.maxThoughtTokens
                val effectiveMaxThought = when {
                    cachedSupported.isNotEmpty() && effectiveTier == "off" -> 0
                    cachedSupported.isNotEmpty() && rawMaxThought == 0 -> null
                    else -> rawMaxThought
                }

                streamer.streamInference(
                    prompt = request.prompt,
                    systemPrompt = request.systemPrompt,
                    callback = streamCallback,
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
                    thoughtTier = effectiveTier,
                    maxThoughtTokens = effectiveMaxThought,
                    messagesJson = WebApiTools.messagesBody(
                        request.chatMessagesJson,
                        request.prompt,
                    ),
                    toolsJson = request.toolsJson,
                    returnPromptProgress = wantsPromptProgress(
                        protocol,
                        baseUrl,
                        registeredModel?.extraMetadata?.get("chat_template"),
                    ),
                    onCallCreated = { call -> activeCalls[request.requestId] = call },
                    onCallFinished = { activeCalls.remove(request.requestId) },
                    transcribe = request.silent && audios.isNotEmpty(),
                    imageParams = request.imageParams,
                    imageOutputDir = java.io.File(filesDir, "generated_images"),
                    onUnsupportedReasoningEffort = { levels ->
                        if (repo != null && endpoint != null && registeredModel != null) {
                            repo.updateModelExtraMetadata(
                                endpoint.id,
                                registeredModel.modelId,
                                mapOf(
                                    ReasoningEffortSupport.EXTRA_METADATA_KEY to
                                        ReasoningEffortSupport.encodeCsv(levels),
                                ),
                            )
                        }
                    },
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
                val pipe = TokenPipeHelper.createPipe()
                try {
                    pipe[1].close()
                } catch (_: Exception) {}

                val app = applicationContext as? ModelManagerApp
                if (modality == PROPS_PROBE_MODALITY) {
                    serviceScope.launch(Dispatchers.IO) {
                        val (registeredModel, endpoint) = resolveModelAndEndpoint(app?.webApiRepo, modelId)
                        if (app == null || registeredModel == null || endpoint == null) {
                            runCatching { callback.onError(BindXError.ERROR_BAD_REQUEST, "Model or endpoint not found") }
                            return@launch
                        }
                        val res = probeAndPersistModelProps(app, endpoint, registeredModel, force = true)
                        if (!res.isLlamaServer) {
                            runCatching {
                                callback.onError(BindXError.ERROR_INTERNAL, res.error ?: "Endpoint does not expose /props")
                            }
                        } else {
                            val reason = if (!res.chatTemplate.isNullOrBlank()) {
                                "PROPS_TEMPLATE_FOUND"
                            } else {
                                "PROPS_NO_TEMPLATE"
                            }
                            runCatching { callback.onComplete(InferenceStats(reason, 0, 0, 0)) }
                        }
                    }
                    return pipe[0]
                }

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

                if (app != null) {
                    serviceScope.launch(Dispatchers.IO) {
                        val (registeredModel, endpoint) = resolveModelAndEndpoint(app.webApiRepo, modelId)
                        if (registeredModel != null && endpoint != null) {
                            probeAndPersistModelProps(app, endpoint, registeredModel, force = false)
                        }
                    }
                }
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

            override fun getAvailablePlatformToolsJson(): String {
                val repo = (applicationContext as? ModelManagerApp)?.searchProviderRepo
                    ?: SearchProviderRepository(this@CloudGatewayService, vault)
                return SearchProviderAdapters.buildPlatformToolsJson(
                    configs = repo.providers.value,
                    isConfigured = repo::isConfigured,
                )
            }

            override fun executePlatformTool(
                requestId: String,
                toolName: String,
                argumentsJson: String,
                optionsJson: String,
            ): ParcelFileDescriptor? {
                val pipe = ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                val repo = (applicationContext as? ModelManagerApp)?.searchProviderRepo
                    ?: SearchProviderRepository(this@CloudGatewayService, vault)
                serviceScope.launch {
                    val payload = try {
                        SearchProviderAdapters.executeTool(
                            toolName = toolName,
                            argumentsJson = argumentsJson,
                            optionsJson = optionsJson,
                            repo = repo,
                            httpClient = httpClient,
                            registerCall = { call -> activeCalls[requestId] = call },
                            unregisterCall = { activeCalls.remove(requestId) },
                        )
                    } catch (e: Exception) {
                        JSONObject()
                            .put("ok", false)
                            .put("provider", toolName)
                            .put("error", e.message ?: "Platform tool execution failed.")
                            .toString()
                    }
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                            out.write(payload.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    } catch (_: Exception) {
                        runCatching { writeFd.close() }
                    }
                }
                return readFd
            }

            override fun cancelPlatformTool(requestId: String) {
                activeCalls.remove(requestId)?.cancel()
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
