package org.bindx.manager.server

import java.io.IOException
import java.util.Base64
import java.util.UUID
import org.bindx.client.InferenceEvent
import org.bindx.runtime.common.WebApiModelIds
import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI-compatible HTTP router (SEC-08.4 – SEC-08.7).
 * Handles Bearer authentication, modality authorization, audit-only upstream proxy gating,
 * SSE streaming with client-disconnect cancellation, and non-streaming JSON envelopes.
 */
class OpenAiRouter(
    private val clientStore: LocalApiClientStore,
    private val backend: LocalApiBackend,
    private val allowUpstreamWebApiProxyProvider: () -> Boolean,
    private val hubGrantLookup: ((String) -> HubClientGrant?)? = null,
) : HttpRouter {

    override suspend fun route(request: HttpRequest): HttpResult {
        val normalizedPath = normalizeApiPath(request.path)
        val requiredModality = when {
            normalizedPath == "/v1/models" && request.method == "GET" -> null
            normalizedPath == "/v1/props" && request.method == "GET" -> null
            normalizedPath == "/v1/chat/completions" && request.method == "POST" -> "TEXT_LLM"
            normalizedPath == "/v1/responses" && request.method == "POST" -> "TEXT_LLM"
            normalizedPath == "/v1/audio/transcriptions" && request.method == "POST" -> "SPEECH_TO_TEXT"
            normalizedPath == "/v1/audio/speech" && request.method == "POST" -> "TEXT_TO_SPEECH"
            normalizedPath == "/v1/images/generations" && request.method == "POST" -> "TEXT_TO_IMAGE"
            else -> return HttpResult.Buffered.openAiError(
                404,
                "Unknown endpoint: ${request.method} ${request.path}",
                type = "not_found_error",
            )
        }

        val auth = clientStore.authorizeRequest(
            authorizationHeader = request.header("authorization"),
            requiredModality = requiredModality,
            hubGrantLookup = hubGrantLookup,
        )
        val authorized = when (auth) {
            is BearerAuthResult.Unauthorized -> {
                return HttpResult.Buffered.openAiError(401, auth.reason, type = "authentication_error", code = "invalid_api_key")
            }

            is BearerAuthResult.Forbidden -> {
                return HttpResult.Buffered.openAiError(403, auth.reason, type = "permission_error", code = "modality_not_granted")
            }

            is BearerAuthResult.Authorized -> auth
        }

        val allowProxy = allowUpstreamWebApiProxyProvider()

        return when (normalizedPath) {
            "/v1/models" -> handleModels(authorized, allowProxy)
            "/v1/props" -> handleProps(request, authorized, allowProxy)
            "/v1/chat/completions" -> handleChatCompletions(request, authorized, allowProxy)
            "/v1/responses" -> handleResponses(request, authorized, allowProxy)
            "/v1/audio/transcriptions" -> handleAudioTranscriptions(request, authorized, allowProxy)
            "/v1/audio/speech" -> handleAudioSpeech(request, authorized, allowProxy)
            "/v1/images/generations" -> handleImagesGenerations(request, authorized, allowProxy)
            else -> HttpResult.Buffered.openAiError(
                501,
                "Endpoint ${request.path} not yet implemented",
                type = "not_implemented_error",
            )
        }
    }

    private suspend fun handleModels(
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val normalizedGrants = auth.grantedModalities.map { LocalApiClientStore.normalizeModalityAlias(it) }.toSet()
        val models = backend.listModels(
            grantedModalities = auth.grantedModalities,
            allowUpstreamWebApiProxy = allowProxy,
        ).filter { LocalApiClientStore.normalizeModalityAlias(it.modality) in normalizedGrants }
        return HttpResult.Buffered.json(200, OpenAiTextCodec.encodeModelsList(models))
    }

    private suspend fun handleProps(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val normalizedGrants = auth.grantedModalities.map { LocalApiClientStore.normalizeModalityAlias(it) }.toSet()
        val models = backend.listModels(
            grantedModalities = auth.grantedModalities,
            allowUpstreamWebApiProxy = allowProxy,
        ).filter { LocalApiClientStore.normalizeModalityAlias(it.modality) in normalizedGrants }

        val requestedModel = request.query
            ?.split('&')
            ?.map { it.split('=', limit = 2) }
            ?.firstOrNull { it.size == 2 && it[0] == "model" }
            ?.get(1)
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }

        val target = models.firstOrNull { !requestedModel.isNullOrBlank() && it.id == requestedModel }
            ?: models.firstOrNull { it.isResident }
            ?: models.firstOrNull { LocalApiClientStore.normalizeModalityAlias(it.modality) == "TEXT_LLM" }
            ?: models.firstOrNull()

        val json = OpenAiTextCodec.encodeLlamaRouterProps(
            modelId = target?.id,
            contextWindow = target?.contextWindow ?: 8192,
            hasVisionGrant = "VISION" in normalizedGrants,
            hasAudioGrant = "SPEECH_TO_TEXT" in normalizedGrants || "TEXT_TO_SPEECH" in normalizedGrants,
        )
        return HttpResult.Buffered.json(200, json)
    }

    private suspend fun handleChatCompletions(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val parsed = try {
            OpenAiTextCodec.parseChatCompletionRequest(request.body.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Invalid chat/completions JSON: ${e.message}")
        }

        if (parsed.model != null && WebApiModelIds.isWebApiUri(parsed.model) && !allowProxy) {
            return HttpResult.Buffered.openAiError(
                403,
                "External Web API model \"${parsed.model}\" is blocked because Proxy External Web APIs (Auditing Only) is OFF.",
                type = "permission_error",
                code = "upstream_proxy_disabled",
            )
        }

        val visionImages = if (parsed.hasImages) {
            if (!hasVisionGrant(auth)) {
                return HttpResult.Buffered.openAiError(
                    403,
                    "Client \"${auth.client.appName}\" does not have VISION modality permission for image inputs.",
                    type = "permission_error",
                    code = "modality_not_granted",
                )
            }
            try {
                parsed.imageDataUris.map { OpenAiVisionDecoder.decodeDataUri(it) }
            } catch (e: Exception) {
                return HttpResult.Buffered.openAiError(400, "Invalid image_url payload: ${e.message}")
            }
        } else {
            emptyList()
        }

        val requestChars = (parsed.chatMessagesJson.length) + (parsed.toolsJson?.length ?: 0)
        val estimatedTokens = (requestChars / 3.5).toInt()
        val targetModelMeta = resolveModelMeta(parsed.model, auth, allowProxy)
        if (targetModelMeta != null && targetModelMeta.contextWindow > 0 && estimatedTokens >= targetModelMeta.contextWindow) {
            val kb = "%.1f".format(request.body.size / 1024.0)
            return HttpResult.Buffered.openAiError(
                statusCode = 400,
                message = "Prompt (~$estimatedTokens tokens, $kb KB) exceeds the context window (${targetModelMeta.contextWindow} tokens) configured for \"${targetModelMeta.id}\". Increase this model's context length in BindX -> Models -> Tuning, or reduce prompt/tools size.",
                type = "invalid_request_error",
                code = "context_length_exceeded",
            )
        }

        val requestId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val created = System.currentTimeMillis() / 1000L
        val modelLabel = parsed.model ?: "bindx-default"
        val textReq = LocalApiTextRequest(
            requestId = requestId,
            virtualPackageName = auth.client.virtualPackageName,
            modelId = parsed.model,
            prompt = parsed.prompt,
            systemPrompt = parsed.systemPrompt,
            chatMessagesJson = parsed.chatMessagesJson,
            toolsJson = parsed.toolsJson,
            temperature = parsed.temperature,
            topP = parsed.topP,
            topK = parsed.topK,
            maxTokens = parsed.maxTokens,
            maxThoughtTokens = parsed.maxThoughtTokens,
            thoughtTier = parsed.thoughtTier,
            applyChatTemplate = parsed.applyChatTemplate,
            allowWebApi = allowProxy,
            visionImages = visionImages,
        )

        return if (parsed.stream) {
            HttpResult.Streaming(contentType = "text/event-stream; charset=utf-8") { writer ->
                try {
                    writer.writeSseData(
                        OpenAiTextCodec.encodeChatCompletionChunkJson(
                            id = requestId,
                            createdEpochSec = created,
                            model = modelLabel,
                            role = "assistant",
                        ),
                    )
                    var finishReason = "stop"
                    var inThink = false
                    backend.streamText(textReq).collect { event ->
                        when (event) {
                            is InferenceEvent.Token -> {
                                val tok = event.text
                                when {
                                    tok.contains("<think>") && tok.contains("</think>") -> {
                                        val before = tok.substringBefore("<think>")
                                        if (before.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    contentDelta = before,
                                                ),
                                            )
                                        }
                                        val between = tok.substringAfter("<think>").substringBefore("</think>")
                                        if (between.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    reasoningDelta = between,
                                                ),
                                            )
                                        }
                                        inThink = false
                                        val after = tok.substringAfter("</think>")
                                        if (after.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    contentDelta = after,
                                                ),
                                            )
                                        }
                                    }

                                    tok.contains("<think>") -> {
                                        inThink = true
                                        val after = tok.substringAfter("<think>")
                                        if (after.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    reasoningDelta = after,
                                                ),
                                            )
                                        }
                                    }

                                    tok.contains("</think>") -> {
                                        val before = tok.substringBefore("</think>")
                                        if (before.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    reasoningDelta = before,
                                                ),
                                            )
                                        }
                                        inThink = false
                                        val after = tok.substringAfter("</think>")
                                        if (after.isNotEmpty()) {
                                            writer.writeSseData(
                                                OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                    id = requestId,
                                                    createdEpochSec = created,
                                                    model = modelLabel,
                                                    contentDelta = after,
                                                ),
                                            )
                                        }
                                    }

                                    inThink -> {
                                        writer.writeSseData(
                                            OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                id = requestId,
                                                createdEpochSec = created,
                                                model = modelLabel,
                                                reasoningDelta = tok,
                                            ),
                                        )
                                    }

                                    else -> {
                                        writer.writeSseData(
                                            OpenAiTextCodec.encodeChatCompletionChunkJson(
                                                id = requestId,
                                                createdEpochSec = created,
                                                model = modelLabel,
                                                contentDelta = tok,
                                            ),
                                        )
                                    }
                                }
                            }

                            is InferenceEvent.Complete -> {
                                finishReason = event.finishReason.ifBlank { "stop" }
                            }

                            is InferenceEvent.Error -> {
                                finishReason = "error"
                                val enriched = enrichEngineError(
                                    rawMessage = event.message,
                                    modelId = modelLabel,
                                    contextWindow = targetModelMeta?.contextWindow,
                                    requestBytes = request.body.size,
                                    estimatedTokens = estimatedTokens,
                                )
                                LocalApiServerStateHolder.recordRequest(
                                    method = "STREAM",
                                    path = request.path,
                                    statusCode = 500,
                                    clientName = auth.client.appName,
                                    detail = enriched,
                                )
                            }

                            else -> Unit
                        }
                    }
                    writer.writeSseData(
                        OpenAiTextCodec.encodeChatCompletionChunkJson(
                            id = requestId,
                            createdEpochSec = created,
                            model = modelLabel,
                            finishReason = finishReason,
                        ),
                    )
                    writer.writeSseData("[DONE]")
                } catch (io: IOException) {
                    backend.cancel(requestId)
                    throw io
                }
            }
        } else {
            val rawOut = StringBuilder()
            var promptTokens = 0
            var completionTokens = 0
            var finishReason = "stop"
            var errorMessage: String? = null

            backend.streamText(textReq).collect { event ->
                when (event) {
                    is InferenceEvent.Token -> rawOut.append(event.text)
                    is InferenceEvent.Complete -> {
                        promptTokens = event.promptTokens
                        completionTokens = event.completionTokens
                        finishReason = event.finishReason.ifBlank { "stop" }
                    }

                    is InferenceEvent.Error -> {
                        errorMessage = event.message
                    }

                    else -> Unit
                }
            }

            if (errorMessage != null) {
                val enriched = enrichEngineError(
                    rawMessage = errorMessage!!,
                    modelId = modelLabel,
                    contextWindow = targetModelMeta?.contextWindow,
                    requestBytes = request.body.size,
                    estimatedTokens = estimatedTokens,
                )
                return HttpResult.Buffered.openAiError(500, enriched, type = "server_error")
            }

            val (reasoning, content) = OpenAiTextCodec.splitThinkingAndContent(rawOut.toString())
            val json = OpenAiTextCodec.encodeChatCompletionJson(
                id = requestId,
                createdEpochSec = created,
                model = modelLabel,
                content = content,
                reasoningContent = reasoning,
                finishReason = finishReason,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
            )
            HttpResult.Buffered.json(200, json)
        }
    }

    private suspend fun handleResponses(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val parsed = try {
            OpenAiTextCodec.parseResponsesRequest(request.body.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Invalid responses JSON: ${e.message}")
        }

        if (parsed.model != null && WebApiModelIds.isWebApiUri(parsed.model) && !allowProxy) {
            return HttpResult.Buffered.openAiError(
                403,
                "External Web API model \"${parsed.model}\" is blocked because Proxy External Web APIs (Auditing Only) is OFF.",
                type = "permission_error",
                code = "upstream_proxy_disabled",
            )
        }

        val visionImages = if (parsed.hasImages) {
            if (!hasVisionGrant(auth)) {
                return HttpResult.Buffered.openAiError(
                    403,
                    "Client \"${auth.client.appName}\" does not have VISION modality permission for image inputs.",
                    type = "permission_error",
                    code = "modality_not_granted",
                )
            }
            try {
                parsed.imageDataUris.map { OpenAiVisionDecoder.decodeDataUri(it) }
            } catch (e: Exception) {
                return HttpResult.Buffered.openAiError(400, "Invalid input_image payload: ${e.message}")
            }
        } else {
            emptyList()
        }

        val requestChars = (parsed.chatMessagesJson?.length ?: parsed.prompt.length) + (parsed.toolsJson?.length ?: 0)
        val estimatedTokens = (requestChars / 3.5).toInt()
        val targetModelMeta = resolveModelMeta(parsed.model, auth, allowProxy)
        if (targetModelMeta != null && targetModelMeta.contextWindow > 0 && estimatedTokens >= targetModelMeta.contextWindow) {
            val kb = "%.1f".format(request.body.size / 1024.0)
            return HttpResult.Buffered.openAiError(
                statusCode = 400,
                message = "Prompt (~$estimatedTokens tokens, $kb KB) exceeds the context window (${targetModelMeta.contextWindow} tokens) configured for \"${targetModelMeta.id}\". Increase this model's context length in BindX -> Models -> Tuning, or reduce prompt/tools size.",
                type = "invalid_request_error",
                code = "context_length_exceeded",
            )
        }

        val responseId = "resp_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val created = System.currentTimeMillis() / 1000L
        val modelLabel = parsed.model ?: "bindx-default"
        val textReq = LocalApiTextRequest(
            requestId = responseId,
            virtualPackageName = auth.client.virtualPackageName,
            modelId = parsed.model,
            prompt = parsed.prompt,
            systemPrompt = parsed.instructions,
            chatMessagesJson = parsed.chatMessagesJson,
            toolsJson = parsed.toolsJson,
            temperature = parsed.temperature,
            topP = parsed.topP,
            topK = parsed.topK,
            maxTokens = parsed.maxOutputTokens,
            maxThoughtTokens = parsed.maxThoughtTokens,
            thoughtTier = parsed.thoughtTier,
            allowWebApi = allowProxy,
            visionImages = visionImages,
        )

        return if (parsed.stream) {
            HttpResult.Streaming(contentType = "text/event-stream; charset=utf-8") { writer ->
                try {
                    val rawOut = StringBuilder()
                    var promptTokens = 0
                    var completionTokens = 0
                    backend.streamText(textReq).collect { event ->
                        when (event) {
                            is InferenceEvent.Token -> {
                                rawOut.append(event.text)
                                writer.writeSseEvent(
                                    "response.output_text.delta",
                                    OpenAiTextCodec.encodeResponsesDeltaEvent(responseId, event.text),
                                )
                            }

                            is InferenceEvent.Complete -> {
                                promptTokens = event.promptTokens
                                completionTokens = event.completionTokens
                            }

                            else -> Unit
                        }
                    }
                    val (reasoning, content) = OpenAiTextCodec.splitThinkingAndContent(rawOut.toString())
                    val finalResp = OpenAiTextCodec.encodeResponsesJson(
                        id = responseId,
                        createdEpochSec = created,
                        model = modelLabel,
                        outputText = content,
                        reasoningText = reasoning,
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                    )
                    writer.writeSseEvent(
                        "response.completed",
                        OpenAiTextCodec.encodeResponsesCompletedEvent(finalResp),
                    )
                } catch (io: IOException) {
                    backend.cancel(responseId)
                    throw io
                }
            }
        } else {
            val rawOut = StringBuilder()
            var promptTokens = 0
            var completionTokens = 0
            var errorMessage: String? = null
            backend.streamText(textReq).collect { event ->
                when (event) {
                    is InferenceEvent.Token -> rawOut.append(event.text)
                    is InferenceEvent.Complete -> {
                        promptTokens = event.promptTokens
                        completionTokens = event.completionTokens
                    }

                    is InferenceEvent.Error -> errorMessage = event.message
                    else -> Unit
                }
            }
            if (errorMessage != null) {
                val enriched = enrichEngineError(
                    rawMessage = errorMessage!!,
                    modelId = modelLabel,
                    contextWindow = targetModelMeta?.contextWindow,
                    requestBytes = request.body.size,
                    estimatedTokens = estimatedTokens,
                )
                return HttpResult.Buffered.openAiError(500, enriched, type = "server_error")
            }
            val (reasoning, content) = OpenAiTextCodec.splitThinkingAndContent(rawOut.toString())
            val json = OpenAiTextCodec.encodeResponsesJson(
                id = responseId,
                createdEpochSec = created,
                model = modelLabel,
                outputText = content,
                reasoningText = reasoning,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
            )
            HttpResult.Buffered.json(200, json)
        }
    }

    private suspend fun handleAudioTranscriptions(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val parts = try {
            OpenAiAudioCodec.parseMultipartFormData(request.header("content-type"), request.body)
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Invalid multipart/form-data: ${e.message}")
        }

        val filePart = parts["file"]
            ?: return HttpResult.Buffered.openAiError(400, "Missing required multipart field: file")
        val model = parts["model"]?.textUtf8()?.trim()?.takeIf { it.isNotEmpty() }
        val language = parts["language"]?.textUtf8()?.trim()?.takeIf { it.isNotEmpty() }
        val responseFormat = parts["response_format"]?.textUtf8()?.trim()?.lowercase().orEmpty().ifEmpty { "json" }

        if (model != null && WebApiModelIds.isWebApiUri(model) && !allowProxy) {
            return HttpResult.Buffered.openAiError(
                403,
                "External Web API model \"$model\" is blocked because Proxy External Web APIs (Auditing Only) is OFF.",
                type = "permission_error",
                code = "upstream_proxy_disabled",
            )
        }

        val normalized = try {
            OpenAiAudioCodec.normalizeTo16kMonoWav(filePart.bytes)
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Failed to decode audio file: ${e.message}")
        }

        val sttReq = LocalApiSttRequest(
            requestId = "stt-${UUID.randomUUID().toString().replace("-", "").take(16)}",
            virtualPackageName = auth.client.virtualPackageName,
            modelId = model,
            wav16kMonoBytes = normalized.wav16kMono,
            language = language,
            allowWebApi = allowProxy,
        )
        val result = backend.transcribeAudio(sttReq)
        if (result.error != null) {
            return HttpResult.Buffered.openAiError(500, result.error, type = "server_error")
        }

        return when (responseFormat) {
            "text" -> HttpResult.Buffered.text(200, result.text)
            "verbose_json" -> {
                val json = JSONObject().apply {
                    put("task", "transcribe")
                    put("language", language ?: "en")
                    put("duration", normalized.durationSec)
                    put("text", result.text)
                }.toString()
                HttpResult.Buffered.json(200, json)
            }

            else -> {
                val json = JSONObject().put("text", result.text).toString()
                HttpResult.Buffered.json(200, json)
            }
        }
    }

    private suspend fun handleAudioSpeech(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val obj = try {
            JSONObject(request.body.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Invalid audio/speech JSON: ${e.message}")
        }

        val input = obj.optString("input").trim()
        if (input.isEmpty()) {
            return HttpResult.Buffered.openAiError(400, "Missing required field: input")
        }
        val model = obj.optString("model").takeIf { it.isNotBlank() }
        val voice = obj.optString("voice").takeIf { it.isNotBlank() }
        val responseFormat = obj.optString("response_format", "wav").trim().lowercase()
        val speed = if (obj.has("speed") && !obj.isNull("speed")) obj.optDouble("speed", 1.0).toFloat() else null

        if (responseFormat !in listOf("wav", "pcm")) {
            return HttpResult.Buffered.openAiError(
                400,
                "Unsupported response_format \"$responseFormat\". Supported formats: wav, pcm.",
            )
        }

        if (model != null && WebApiModelIds.isWebApiUri(model) && !allowProxy) {
            return HttpResult.Buffered.openAiError(
                403,
                "External Web API model \"$model\" is blocked because Proxy External Web APIs (Auditing Only) is OFF.",
                type = "permission_error",
                code = "upstream_proxy_disabled",
            )
        }

        val ttsReq = LocalApiTtsRequest(
            requestId = "tts-${UUID.randomUUID().toString().replace("-", "").take(16)}",
            virtualPackageName = auth.client.virtualPackageName,
            modelId = model,
            inputText = input,
            voice = voice,
            speed = speed,
            allowWebApi = allowProxy,
        )
        val result = backend.synthesizeSpeech(ttsReq)
        if (result.error != null) {
            return HttpResult.Buffered.openAiError(500, result.error, type = "server_error")
        }

        return when (responseFormat) {
            "pcm" -> HttpResult.Buffered(
                statusCode = 200,
                contentType = "audio/pcm",
                body = result.pcm16Mono,
                extraHeaders = mapOf("X-Audio-Sample-Rate" to result.sampleRate.toString()),
            )

            else -> {
                val wavBytes = OpenAiAudioCodec.encodeWavFromPcm(result.pcm16Mono, result.sampleRate, channels = 1)
                HttpResult.Buffered(
                    statusCode = 200,
                    contentType = "audio/wav",
                    body = wavBytes,
                )
            }
        }
    }

    private suspend fun handleImagesGenerations(
        request: HttpRequest,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): HttpResult {
        val obj = try {
            JSONObject(request.body.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return HttpResult.Buffered.openAiError(400, "Invalid images/generations JSON: ${e.message}")
        }

        val prompt = obj.optString("prompt").trim()
        if (prompt.isEmpty()) {
            return HttpResult.Buffered.openAiError(400, "Missing required field: prompt")
        }
        val model = obj.optString("model").takeIf { it.isNotBlank() }
        val size = obj.optString("size").takeIf { it.isNotBlank() }
        val n = obj.optInt("n", 1).coerceIn(1, 4)
        val steps = when {
            obj.has("steps") && !obj.isNull("steps") -> obj.optInt("steps", 0).coerceAtLeast(0)
            obj.has("num_inference_steps") && !obj.isNull("num_inference_steps") -> obj.optInt("num_inference_steps", 0).coerceAtLeast(0)
            else -> 0
        }
        val cfgScale = when {
            obj.has("cfg_scale") && !obj.isNull("cfg_scale") -> obj.optDouble("cfg_scale", 0.0).toFloat().coerceAtLeast(0f)
            obj.has("guidance_scale") && !obj.isNull("guidance_scale") -> obj.optDouble("guidance_scale", 0.0).toFloat().coerceAtLeast(0f)
            else -> 0f
        }
        val seed = if (obj.has("seed") && !obj.isNull("seed")) obj.optLong("seed", 0L) else 0L
        val negativePrompt = obj.optString("negative_prompt").takeIf { it.isNotBlank() }
        val responseFormat = obj.optString("response_format", "b64_json").trim().lowercase()
        if (responseFormat != "b64_json") {
            return HttpResult.Buffered.openAiError(
                400,
                "Unsupported response_format \"$responseFormat\". BindX supports response_format: \"b64_json\".",
            )
        }

        if (model != null && WebApiModelIds.isWebApiUri(model) && !allowProxy) {
            return HttpResult.Buffered.openAiError(
                403,
                "External Web API model \"$model\" is blocked because Proxy External Web APIs (Auditing Only) is OFF.",
                type = "permission_error",
                code = "upstream_proxy_disabled",
            )
        }

        val imgReq = LocalApiImageRequest(
            requestId = "img-${UUID.randomUUID().toString().replace("-", "").take(16)}",
            virtualPackageName = auth.client.virtualPackageName,
            modelId = model,
            prompt = prompt,
            size = size,
            count = n,
            steps = steps,
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
            allowWebApi = allowProxy,
        )
        val result = backend.generateImages(imgReq)
        if (result.error != null) {
            return HttpResult.Buffered.openAiError(500, result.error, type = "server_error")
        }

        val dataArr = JSONArray()
        for (png in result.pngImages) {
            val b64 = Base64.getEncoder().encodeToString(png)
            dataArr.put(JSONObject().put("b64_json", b64))
        }
        val responseJson = JSONObject().apply {
            put("created", System.currentTimeMillis() / 1000L)
            put("data", dataArr)
        }.toString()
        return HttpResult.Buffered.json(200, responseJson)
    }

    private suspend fun resolveModelMeta(
        requestedModelId: String?,
        auth: BearerAuthResult.Authorized,
        allowProxy: Boolean,
    ): LocalApiModelEntry? {
        val models = runCatching {
            backend.listModels(
                grantedModalities = auth.grantedModalities,
                allowUpstreamWebApiProxy = allowProxy,
            )
        }.getOrNull().orEmpty()
        if (models.isEmpty()) return null
        return models.firstOrNull { !requestedModelId.isNullOrBlank() && it.id == requestedModelId }
            ?: models.firstOrNull { it.isResident }
            ?: models.firstOrNull { LocalApiClientStore.normalizeModalityAlias(it.modality) == "TEXT_LLM" }
    }

    private fun enrichEngineError(
        rawMessage: String,
        modelId: String,
        contextWindow: Int?,
        requestBytes: Int,
        estimatedTokens: Int,
    ): String {
        if (!rawMessage.contains("failed to produce tokens", ignoreCase = true)) {
            return rawMessage
        }
        val kb = "%.1f".format(requestBytes / 1024.0)
        val ctxPart = contextWindow?.let { "model \"$modelId\" n_ctx=$it" } ?: "model \"$modelId\""
        return "Context window likely exceeded or prompt rejected ($kb KB, ~$estimatedTokens est. tokens; $ctxPart). " +
            "Increase this model's context length in BindX -> Models -> Tuning or reduce prompt/tools size."
    }

    private fun hasVisionGrant(auth: BearerAuthResult.Authorized): Boolean =
        auth.grantedModalities.any { LocalApiClientStore.normalizeModalityAlias(it) == "VISION" }

    companion object {
        /**
         * Normalizes OpenAI paths so clients configured with either `http://host:port` or
         * `http://host:port/v1` (or accidental `/v1/v1/...` or trailing `/`) all route cleanly.
         */
        internal fun normalizeApiPath(rawPath: String): String {
            var p = rawPath.trim().replace(Regex("/{2,}"), "/").trimEnd('/')
            if (p.isEmpty()) return "/"
            while (p.startsWith("/v1/v1/")) {
                p = p.removePrefix("/v1")
            }
            return when (p) {
                "/models" -> "/v1/models"
                "/props" -> "/v1/props"
                "/chat/completions" -> "/v1/chat/completions"
                "/responses" -> "/v1/responses"
                "/audio/transcriptions" -> "/v1/audio/transcriptions"
                "/audio/speech" -> "/v1/audio/speech"
                "/images/generations" -> "/v1/images/generations"
                else -> p
            }
        }
    }
}
