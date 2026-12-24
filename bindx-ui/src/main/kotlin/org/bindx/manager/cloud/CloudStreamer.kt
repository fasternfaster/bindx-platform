package org.bindx.manager.cloud

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.bindx.core.BindXError
import org.bindx.core.GeneratedImage
import org.bindx.core.IInferenceCallback
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.runtime.common.ReasoningEffortSupport
import org.json.JSONArray
import org.json.JSONObject

data class ImagePayload(
    val mimeType: String,
    val base64Data: String,
)

data class AudioPayload(
    val format: String = "wav",
    val base64Data: String,
)

/**
 * llama.cpp reports prompt-read progress only when the request asks for it.
 * Official OpenAI rejects that field. Ask when this endpoint is already known to be llama.cpp,
 * or when it is a machine on the local network.
 */
internal fun wantsPromptProgress(protocol: ApiProtocol, baseUrl: String, chatTemplate: String?): Boolean {
    if (protocol != ApiProtocol.OPENAI_CHAT) return false
    if (!chatTemplate.isNullOrBlank()) return true
    val host = runCatching { java.net.URI(baseUrl).host }.getOrNull()?.lowercase(Locale.US) ?: return false
    if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
    if (host.endsWith(".local") || host.endsWith(".ts.net")) return true
    val parts = host.split('.')
    if (parts.size != 4) return false
    val nums = parts.map { it.toIntOrNull() ?: return false }
    if (nums[0] == 10) return true
    if (nums[0] == 192 && nums[1] == 168) return true
    if (nums[0] == 172 && nums[1] in 16..31) return true
    // Tailscale and other CGNAT addresses.
    return nums[0] == 100 && nums[1] in 64..127
}

class CloudStreamer(
    private val client: OkHttpClient,
    private val vault: KeyStoreVault,
) {
    internal var retry503DelayMs: Long = 1500L
    /**
     * Backward-compatible helper for Gemini endpoints.
     */
    fun streamGemini(
        prompt: String,
        callback: IInferenceCallback,
        writePipe: ParcelFileDescriptor,
        requestId: String = "",
        modelId: String = "gemini-2.5-flash",
        modality: String = "TEXT_LLM",
        onCallCreated: (Call) -> Unit = {},
        onCallFinished: () -> Unit = {},
        onTimeoutOrFailure: (() -> Unit)? = null,
    ) {
        val apiKey = vault.getApiKey("GEMINI")
        streamInference(
            prompt = prompt,
            systemPrompt = null,
            callback = callback,
            writePipe = writePipe,
            protocol = ApiProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelId = modelId,
            apiKey = apiKey,
            requestId = requestId,
            modality = modality,
            onCallCreated = onCallCreated,
            onCallFinished = onCallFinished,
        )
    }

    /**
     * Streams inference across external Web API protocols:
     * - OpenAI Chat Completions (/v1/chat/completions)
     * - OpenAI Responses (/v1/responses)
     * - Anthropic Messages (/v1/messages)
     * - Google Gemini (streamGenerateContent)
     */
    fun streamInference(
        prompt: String,
        systemPrompt: String? = null,
        callback: IInferenceCallback,
        writePipe: ParcelFileDescriptor,
        protocol: ApiProtocol = ApiProtocol.OPENAI_CHAT,
        baseUrl: String = "https://api.openai.com",
        modelId: String = "gpt-4o",
        apiKey: String? = null,
        requestId: String = "",
        modality: String = "TEXT_LLM",
        maxTokens: Int? = null,
        temperature: Double? = null,
        topP: Double? = null,
        topK: Int? = null,
        images: List<ImagePayload> = emptyList(),
        audios: List<AudioPayload> = emptyList(),
        thoughtTier: String? = null,
        maxThoughtTokens: Int? = null,
        messagesJson: String? = null,
        toolsJson: String? = null,
        returnPromptProgress: Boolean = false,
        onCallCreated: (Call) -> Unit = {},
        onCallFinished: () -> Unit = {},
        onTimeoutOrFailure: (() -> Unit)? = null,
        transcribe: Boolean = false,
        onUnsupportedReasoningEffort: ((List<String>) -> Unit)? = null,
        imageParams: ImageGenerationParams? = null,
        imageOutputDir: File? = null,
    ) {
        val writer = TokenPipeHelper.openWriter(writePipe)
        val startTime = System.currentTimeMillis()
        val statusDetail = InferenceStatusDetail.encode(
            modality = modality.ifBlank { "TEXT_LLM" },
            modelId = modelId,
            swapFrom = "",
            swapTo = "",
        )

        // Gemini cumulative monthly token cap enforcement (SEC-04.1)
        val currentMonth = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
        if (protocol == ApiProtocol.GEMINI && vault.isGeminiCapEnabled()) {
            val used = vault.getGeminiMonthlyTokens(currentMonth)
            val cap = vault.getGeminiTokenCap()
            if (used >= cap) {
                val errorMsg = "Monthly token cap reached for Google Gemini free tier ($used / $cap tokens). Fast-failing with ERROR_QUOTA_EXCEEDED (429)."
                try {
                    writer.writeError(BindXError.ERROR_QUOTA_EXCEEDED, errorMsg)
                    writer.close()
                } catch (_: Exception) {}
                TokenPipeHelper.closePipe(writePipe)
                callback.onError(BindXError.ERROR_QUOTA_EXCEEDED, errorMsg)
                return
            }
        }

        try {
            callback.onStatusUpdate(InferenceStatus.WARMING_UP, statusDetail, 0L)
        } catch (_: Exception) {}

        if (transcribe) {
            if (protocol != ApiProtocol.OPENAI_CHAT) {
                val errorMsg = "Silent transcription is not available for this Web API protocol."
                try {
                    writer.writeError(BindXError.ERROR_BAD_REQUEST, errorMsg)
                    writer.close()
                } catch (_: Exception) {}
                TokenPipeHelper.closePipe(writePipe)
                callback.onError(BindXError.ERROR_BAD_REQUEST, errorMsg)
                return
            }
            transcribeOpenAi(
                baseUrl = baseUrl,
                modelId = modelId,
                apiKey = apiKey,
                audios = audios,
                callback = callback,
                writer = writer,
                writePipe = writePipe,
                startTime = startTime,
                statusDetail = statusDetail,
                onCallCreated = onCallCreated,
                onCallFinished = onCallFinished,
                onTimeoutOrFailure = onTimeoutOrFailure,
            )
            return
        }

        val isImageGen = modality.equals("TEXT_TO_IMAGE", ignoreCase = true) || modality.equals("IMAGE_GEN", ignoreCase = true)
        if (isImageGen && (protocol == ApiProtocol.OPENAI_CHAT || protocol == ApiProtocol.OPENAI_RESPONSES)) {
            generateImageOpenAi(
                fullUrl = buildInferenceUrl(baseUrl, protocol, modelId, apiKey, modality),
                modelId = modelId,
                prompt = prompt,
                apiKey = apiKey,
                imageParams = imageParams,
                imageOutputDir = imageOutputDir,
                callback = callback,
                writer = writer,
                writePipe = writePipe,
                startTime = startTime,
                statusDetail = statusDetail,
                onCallCreated = onCallCreated,
                onCallFinished = onCallFinished,
                onTimeoutOrFailure = onTimeoutOrFailure,
            )
            return
        }

        val isTts = modality.equals("TTS", ignoreCase = true) || modality.equals("TEXT_TO_SPEECH", ignoreCase = true)
        val fullUrl = buildInferenceUrl(baseUrl, protocol, modelId, apiKey, modality)
        var activeThoughtTier = thoughtTier
        var activeMaxThoughtTokens = maxThoughtTokens
        var retriedEffort = false

        fun buildHttpRequest(): Request {
            val payload = buildPayload(
                protocol = protocol,
                modelId = modelId,
                prompt = prompt,
                systemPrompt = systemPrompt,
                maxTokens = maxTokens,
                temperature = temperature,
                topP = topP,
                topK = topK,
                images = images,
                audios = audios,
                modality = modality,
                thoughtTier = activeThoughtTier,
                maxThoughtTokens = activeMaxThoughtTokens,
                messagesJson = messagesJson,
                toolsJson = toolsJson,
                returnPromptProgress = returnPromptProgress,
            )

            val reqBuilder = Request.Builder()
                .url(fullUrl)
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", if (isTts) "audio/wav, audio/*, text/event-stream, application/json" else "text/event-stream")

            if (!apiKey.isNullOrBlank()) {
                when (protocol) {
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

            return reqBuilder
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }

        fun enqueueAttempt(attempt: Int) {
            val call = client.newCall(buildHttpRequest())
            onCallCreated(call)

            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        onCallFinished()
                        if (call.isCanceled()) {
                            try {
                                writer.close()
                            } catch (_: Exception) {}
                            TokenPipeHelper.closePipe(writePipe)
                            return
                        }
                        val errorMsg = e.localizedMessage ?: "Cloud gateway network failure."
                        onTimeoutOrFailure?.invoke()
                        try {
                            writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                            writer.close()
                        } catch (_: Exception) {
                        }
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (call.isCanceled()) {
                            onCallFinished()
                            response.close()
                            try {
                                writer.close()
                            } catch (_: Exception) {}
                            TokenPipeHelper.closePipe(writePipe)
                            return
                        }
                        if (!response.isSuccessful && response.code == 503 && attempt < 1) {
                            response.close()
                            if (retry503DelayMs > 0L) {
                                try {
                                    Thread.sleep(retry503DelayMs)
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                }
                            }
                            if (!call.isCanceled()) {
                                enqueueAttempt(attempt + 1)
                                return
                            }
                            onCallFinished()
                            try {
                                writer.close()
                            } catch (_: Exception) {}
                            TokenPipeHelper.closePipe(writePipe)
                            return
                        }
                        if (!response.isSuccessful) {
                            val errorBody = try {
                                response.body?.string()
                            } catch (_: Exception) {
                                null
                            }
                            val errorMsg = parseHttpError(response.code, response.message, errorBody)
                            if (response.code == 400 && !retriedEffort) {
                                val supported = ReasoningEffortSupport.parseSupportedLevelsFromError(errorMsg)
                                if (!supported.isNullOrEmpty()) {
                                    retriedEffort = true
                                    onUnsupportedReasoningEffort?.invoke(supported)
                                    val fallback = supported.first()
                                    activeThoughtTier = fallback
                                    activeMaxThoughtTokens = when {
                                        fallback == "off" -> 0
                                        activeMaxThoughtTokens == 0 -> null
                                        else -> activeMaxThoughtTokens
                                    }
                                    response.close()
                                    if (!call.isCanceled()) {
                                        enqueueAttempt(attempt)
                                        return
                                    }
                                    onCallFinished()
                                    try {
                                        writer.close()
                                    } catch (_: Exception) {}
                                    TokenPipeHelper.closePipe(writePipe)
                                    return
                                }
                            }
                            onCallFinished()
                            if (response.code in listOf(502, 504)) {
                                onTimeoutOrFailure?.invoke()
                            }
                            try {
                                writer.writeError(response.code, errorMsg)
                                writer.close()
                            } catch (_: Exception) {
                            }
                            TokenPipeHelper.closePipe(writePipe)
                            callback.onError(response.code, errorMsg)
                            return
                        }
                        onCallFinished()

                        val contentType = response.header("Content-Type", "")?.lowercase() ?: ""
                        if (contentType.contains("audio") || contentType.contains("octet-stream")) {
                            val durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                            var audioBytesCount = 0
                            try {
                                val audioBytes = response.body?.bytes() ?: ByteArray(0)
                                audioBytesCount = audioBytes.size
                                if (audioBytes.isNotEmpty()) {
                                    writer.writeRaw("data:audio/wav;base64,")
                                    val b64Audio = java.util.Base64.getEncoder().encodeToString(audioBytes)
                                    val chunkSize = 16384
                                    var offset = 0
                                    while (offset < b64Audio.length) {
                                        val end = (offset + chunkSize).coerceAtMost(b64Audio.length)
                                        writer.writeRaw(b64Audio.substring(offset, end))
                                        offset = end
                                    }
                                }
                                writer.close()
                            } catch (e: Exception) {
                                try {
                                    writer.close()
                                } catch (_: Exception) {}
                                TokenPipeHelper.closePipe(writePipe)
                                callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Audio stream error")
                                return
                            } finally {
                                TokenPipeHelper.closePipe(writePipe)
                            }
                            try {
                                callback.onStatusUpdate(InferenceStatus.IDLE, statusDetail, durationMs)
                            } catch (_: Exception) {}
                            val audioTokens = (audioBytesCount / 1024).coerceAtLeast(1)
                            val stats = InferenceStats(
                                finishReason = "STOP",
                                promptTokens = (prompt.length / 4).coerceAtLeast(1),
                                completionTokens = audioTokens,
                                durationMs = durationMs,
                                ttftMs = durationMs,
                                generationMs = durationMs,
                            )
                            callback.onComplete(stats)
                            return
                        }

                        var totalTokens = 0
                        var ttftMs = 0L
                        var firstTokenEmitted = false
                        var lastToolPreviewAtMs = 0L
                        var promptTokens = (prompt.length / 4).coerceAtLeast(1)
                        var finishReason = "STOP"
                        var inReasoningBlock = false
                        var serverTimings: WebApiTimings.Sample? = null
                        val contextCount = WebApiContextCount(promptTokens)
                        val toolCalls = WebApiToolCalls()

                        response.body?.source()?.let { source ->
                            val durationMs: Long
                            try {
                                while (!source.exhausted()) {
                                    if (call.isCanceled()) break
                                    val line = source.readUtf8Line() ?: break
                                    if (line.startsWith("data:")) {
                                        val data = line.removePrefix("data:").trim()
                                        if (data == "[DONE]") {
                                            break
                                        }

                                        val delta = parseSseData(protocol, data)
                                        val read = delta.promptRead
                                        if (read != null && !firstTokenEmitted) {
                                            val readDetail = InferenceStatusDetail.encode(
                                                modality = modality.ifBlank { "TEXT_LLM" },
                                                modelId = modelId,
                                                read = "${read.processed}/${read.total}",
                                            )
                                            try {
                                                // Code 5, not another warmup. Codes 0–4 are once
                                                // per turn, and Spoke's silence window counts a beat.
                                                callback.onStatusUpdate(
                                                    InferenceStatus.WORKER_ALIVE,
                                                    readDetail,
                                                    (System.currentTimeMillis() - startTime).coerceAtLeast(0L),
                                                )
                                            } catch (_: Exception) {}
                                        }
                                        if (delta.promptTokens > 0) promptTokens = delta.promptTokens
                                        if (delta.completionTokens > 0) totalTokens = delta.completionTokens
                                        if (delta.timings != null) serverTimings = delta.timings
                                        if (delta.finishReason != null) finishReason = delta.finishReason
                                        toolCalls.add(delta.toolFragments)
                                        if (delta.toolFragments.isNotEmpty()) {
                                            if (!firstTokenEmitted) {
                                                firstTokenEmitted = true
                                                ttftMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                                try {
                                                    callback.onPrefill(promptTokens, ttftMs)
                                                    callback.onStatusUpdate(InferenceStatus.GENERATING, statusDetail, ttftMs)
                                                } catch (_: Exception) {}
                                            }
                                            val nowMs = System.currentTimeMillis()
                                            if (nowMs - lastToolPreviewAtMs >= 120L) {
                                                toolCalls.latestPreview()?.let { (toolName, toolPreview) ->
                                                    lastToolPreviewAtMs = nowMs
                                                    val toolDetail = InferenceStatusDetail.encode(
                                                        modality = modality,
                                                        modelId = modelId,
                                                        toolName = toolName,
                                                        toolPreview = toolPreview,
                                                    )
                                                    try {
                                                        callback.onStatusUpdate(
                                                            InferenceStatus.WORKER_ALIVE,
                                                            toolDetail,
                                                            (nowMs - startTime).coerceAtLeast(0L),
                                                        )
                                                    } catch (_: Exception) {}
                                                }
                                            }
                                        }
                                        publishContext(callback, contextCount.onDelta(delta))

                                        if (delta.reasoning.isNotEmpty() || delta.text.isNotEmpty()) {
                                            if (!firstTokenEmitted) {
                                                firstTokenEmitted = true
                                                ttftMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                                try {
                                                    callback.onPrefill(promptTokens, ttftMs)
                                                    callback.onStatusUpdate(InferenceStatus.GENERATING, statusDetail, ttftMs)
                                                } catch (_: Exception) {}
                                            }
                                            val chunkBuilder = StringBuilder()
                                            if (delta.reasoning.isNotEmpty()) {
                                                if (!inReasoningBlock) {
                                                    chunkBuilder.append("<think>\n")
                                                    inReasoningBlock = true
                                                }
                                                chunkBuilder.append(delta.reasoning)
                                                totalTokens++
                                            }
                                            if (delta.text.isNotEmpty()) {
                                                if (inReasoningBlock) {
                                                    chunkBuilder.append("\n</think>\n")
                                                    inReasoningBlock = false
                                                }
                                                chunkBuilder.append(delta.text)
                                                totalTokens++
                                            }
                                            writer.writeRaw(chunkBuilder.toString())
                                        }
                                    }
                                }
                                if (inReasoningBlock && !call.isCanceled()) {
                                    writer.writeRaw("\n</think>\n")
                                    inReasoningBlock = false
                                }
                                if (call.isCanceled()) {
                                    writer.close()
                                    TokenPipeHelper.closePipe(writePipe)
                                    return@let
                                }
                                durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                writer.close()
                            } catch (e: Lane2WriteTimeoutException) {
                                try {
                                    writer.close()
                                } catch (_: Exception) {
                                }
                                TokenPipeHelper.closePipe(writePipe)
                                callback.onError(BindXError.ERROR_TIMEOUT, e.message ?: "Lane 2 write timed out")
                                return@let
                            } catch (e: Exception) {
                                try {
                                    writer.close()
                                } catch (_: Exception) {
                                }
                                TokenPipeHelper.closePipe(writePipe)
                                callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Pipe stream error")
                                return@let
                            } finally {
                                TokenPipeHelper.closePipe(writePipe)
                            }
                            try {
                                callback.onStatusUpdate(InferenceStatus.IDLE, statusDetail, durationMs)
                            } catch (_: Exception) {}
                            if (protocol == ApiProtocol.GEMINI && (promptTokens + totalTokens) > 0) {
                                try {
                                    vault.addGeminiTokens(currentMonth, (promptTokens + totalTokens).toLong())
                                } catch (_: Exception) {}
                            }
                            val contextTokens = contextCount.finalCount()
                            publishContext(callback, contextCount.finish())
                            val toolCallsJson = toolCalls.toJson()
                            val reportedFinish = if (toolCallsJson.isNotEmpty()) {
                                org.bindx.runtime.engine.EngineTurnCounts.FINISH_TOOL_CALL
                            } else {
                                finishReason
                            }
                            val timings = serverTimings
                            val stats = if (timings != null) {
                                InferenceStats(
                                    finishReason = reportedFinish,
                                    promptTokens = timings.promptTokens,
                                    completionTokens = timings.completionTokens,
                                    durationMs = durationMs,
                                    ttftMs = ttftMs,
                                    prefillMs = timings.promptMs,
                                    generationMs = timings.generationMs,
                                    contextTokens = contextTokens,
                                    toolCallsJson = toolCallsJson,
                                    apiTimings = true,
                                )
                            } else {
                                InferenceStats(
                                    finishReason = reportedFinish,
                                    promptTokens = promptTokens,
                                    completionTokens = totalTokens,
                                    durationMs = durationMs,
                                    ttftMs = ttftMs,
                                    contextTokens = contextTokens,
                                    toolCallsJson = toolCallsJson,
                                )
                            }
                            callback.onComplete(stats)
                        } ?: run {
                            try {
                                writer.close()
                            } catch (_: Exception) {
                            }
                            TokenPipeHelper.closePipe(writePipe)
                            callback.onError(BindXError.ERROR_INTERNAL, "Empty response body from cloud.")
                        }
                    }
                },
            )
        }
        enqueueAttempt(attempt = 0)
    }

    /**
     * A silent clip is a transcription, not a chat completion. The pipe carries only the
     * transcript text, so the composer does not receive an answer to the speech.
     */
    private fun transcribeOpenAi(
        baseUrl: String,
        modelId: String,
        apiKey: String?,
        audios: List<AudioPayload>,
        callback: IInferenceCallback,
        writer: org.bindx.core.TokenPipeWriter,
        writePipe: ParcelFileDescriptor,
        startTime: Long,
        statusDetail: String,
        onCallCreated: (Call) -> Unit,
        onCallFinished: () -> Unit,
        onTimeoutOrFailure: (() -> Unit)?,
    ) {
        val wavs = audios.mapNotNull { payload ->
            runCatching { Base64.getDecoder().decode(payload.base64Data) }.getOrNull()
        }
        if (wavs.isEmpty()) {
            val errorMsg = "Silent transcription has no audio."
            try {
                writer.writeError(BindXError.ERROR_BAD_REQUEST, errorMsg)
                writer.close()
            } catch (_: Exception) {}
            TokenPipeHelper.closePipe(writePipe)
            callback.onError(BindXError.ERROR_BAD_REQUEST, errorMsg)
            return
        }
        val wav = WebApiTranscription.concatWav(wavs)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", modelId)
            .addFormDataPart("language", "en")
            .addFormDataPart("response_format", "json")
            .build()
        val reqBuilder = Request.Builder()
            .url(WebApiSpeechUrls.transcription(baseUrl))
            .addHeader("Accept", "application/json")
            .post(body)
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        val call = client.newCall(reqBuilder.build())
        onCallCreated(call)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    onCallFinished()
                    if (call.isCanceled()) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        return
                    }
                    onTimeoutOrFailure?.invoke()
                    val errorMsg = e.localizedMessage ?: "Cloud gateway network failure."
                    try {
                        writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                        writer.close()
                    } catch (_: Exception) {}
                    TokenPipeHelper.closePipe(writePipe)
                    callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                }

                override fun onResponse(call: Call, response: Response) {
                    onCallFinished()
                    if (call.isCanceled()) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        return
                    }
                    val raw = try {
                        response.body?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (!response.isSuccessful) {
                        if (response.code in listOf(502, 503, 504)) onTimeoutOrFailure?.invoke()
                        val errorMsg = parseHttpError(response.code, response.message, raw)
                        try {
                            writer.writeError(response.code, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(response.code, errorMsg)
                        return
                    }
                    val parsed = WebApiTranscription.parse(raw)
                    if (parsed == null) {
                        val errorMsg = "Transcription response had no text."
                        try {
                            writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                        return
                    }
                    val durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                    try {
                        writer.writeRaw(parsed.text)
                        writer.close()
                    } catch (e: Exception) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Pipe stream error")
                        return
                    } finally {
                        TokenPipeHelper.closePipe(writePipe)
                    }
                    try {
                        callback.onStatusUpdate(InferenceStatus.IDLE, statusDetail, durationMs)
                    } catch (_: Exception) {}
                    callback.onComplete(
                        InferenceStats(
                            finishReason = "STOP",
                            promptTokens = parsed.inputTokens,
                            completionTokens = parsed.outputTokens,
                            durationMs = durationMs,
                            ttftMs = durationMs,
                            generationMs = durationMs,
                        ),
                    )
                }
            },
        )
    }

    private fun generateImageOpenAi(
        fullUrl: String,
        modelId: String,
        prompt: String,
        apiKey: String?,
        imageParams: ImageGenerationParams?,
        imageOutputDir: File?,
        callback: IInferenceCallback,
        writer: org.bindx.core.TokenPipeWriter,
        writePipe: ParcelFileDescriptor,
        startTime: Long,
        statusDetail: String,
        onCallCreated: (Call) -> Unit,
        onCallFinished: () -> Unit,
        onTimeoutOrFailure: (() -> Unit)?,
    ) {
        val payload = JSONObject().apply {
            put("model", modelId)
            put("prompt", prompt.trim())
            put("n", 1)
            put("size", "512x512")
            put("response_format", "b64_json")
        }
        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        val imageClient = if (client.readTimeoutMillis < 120_000) {
            client.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
        } else {
            client
        }
        val call = imageClient.newCall(reqBuilder.build())
        onCallCreated(call)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    onCallFinished()
                    if (call.isCanceled()) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        return
                    }
                    onTimeoutOrFailure?.invoke()
                    val errorMsg = e.localizedMessage ?: "Cloud gateway network failure."
                    try {
                        writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                        writer.close()
                    } catch (_: Exception) {}
                    TokenPipeHelper.closePipe(writePipe)
                    callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                }

                override fun onResponse(call: Call, response: Response) {
                    onCallFinished()
                    if (call.isCanceled()) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        return
                    }
                    val raw = try {
                        response.body?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (!response.isSuccessful) {
                        if (response.code in listOf(502, 503, 504)) onTimeoutOrFailure?.invoke()
                        val errorMsg = parseHttpError(response.code, response.message, raw)
                        try {
                            writer.writeError(response.code, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(response.code, errorMsg)
                        return
                    }
                    val b64 = runCatching {
                        JSONObject(raw).optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
                    }.getOrDefault("")
                    val bytes = if (b64.isNotBlank()) {
                        runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                    } else {
                        null
                    }
                    if (bytes == null || bytes.isEmpty()) {
                        val errorMsg = "Image generation response did not contain b64_json data."
                        try {
                            writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                        return
                    }
                    val outDir = imageOutputDir ?: File(System.getProperty("java.io.tmpdir", "/tmp"), "generated_images")
                    val outFile = try {
                        if (!outDir.exists()) outDir.mkdirs()
                        File(outDir, "img_${System.currentTimeMillis()}.png").apply {
                            writeBytes(bytes)
                        }
                    } catch (e: Exception) {
                        val errorMsg = e.localizedMessage ?: "Failed to save generated image."
                        try {
                            writer.writeError(BindXError.ERROR_INTERNAL, errorMsg)
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(BindXError.ERROR_INTERNAL, errorMsg)
                        return
                    }
                    val (width, height) = parsePngDimensions(bytes)
                    try {
                        writer.close()
                    } catch (_: Exception) {}
                    TokenPipeHelper.closePipe(writePipe)

                    val pfd = runCatching { ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
                    try {
                        callback.onImageGenerated(
                            GeneratedImage(
                                filePath = outFile.absolutePath,
                                mimeType = GeneratedImage.MIME_PNG,
                                width = width,
                                height = height,
                                byteSize = bytes.size.toLong(),
                                appliedParams = imageParams,
                                imageFd = pfd,
                            ),
                        )
                    } finally {
                        runCatching { pfd?.close() }
                    }
                    val durationMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                    try {
                        callback.onStatusUpdate(InferenceStatus.IDLE, statusDetail, durationMs)
                    } catch (_: Exception) {}
                    callback.onComplete(
                        InferenceStats(
                            finishReason = "STOP",
                            promptTokens = 0,
                            completionTokens = 1,
                            durationMs = durationMs,
                            ttftMs = durationMs,
                            generationMs = durationMs,
                        ),
                    )
                }
            },
        )
    }

    private fun parsePngDimensions(bytes: ByteArray): Pair<Int, Int> {
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (bytes.size >= 24 && pngMagic.indices.all { bytes[it] == pngMagic[it] }) {
            fun readInt32BE(offset: Int): Int =
                ((bytes[offset].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)
            val w = readInt32BE(16)
            val h = readInt32BE(20)
            if (w > 0 && h > 0) return w to h
        }
        return 512 to 512
    }

    private fun buildInferenceUrl(
        baseUrl: String,
        protocol: ApiProtocol,
        modelId: String,
        apiKey: String?,
        modality: String = "TEXT_LLM",
    ): String {
        val trimmed = baseUrl.trim().removeSuffix("/")
        val cleanBase = if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            if (trimmed.startsWith("localhost") || trimmed.startsWith("127.0.0.1") || trimmed.startsWith("192.168.") || trimmed.startsWith("10.")) {
                "http://$trimmed"
            } else {
                "https://$trimmed"
            }
        } else {
            trimmed
        }

        return when (protocol) {
            ApiProtocol.GEMINI -> {
                val keyParam = if (!apiKey.isNullOrBlank()) "?alt=sse&key=$apiKey" else "?alt=sse"
                if (cleanBase.contains("generativelanguage.googleapis.com")) {
                    "https://generativelanguage.googleapis.com/v1beta/models/$modelId:streamGenerateContent$keyParam"
                } else {
                    val base = if (cleanBase.endsWith("/v1beta")) cleanBase.removeSuffix("/v1beta") else cleanBase
                    "$base/v1beta/models/$modelId:streamGenerateContent$keyParam"
                }
            }

            ApiProtocol.OPENAI_CHAT -> {
                val base = if (cleanBase.endsWith("/v1")) cleanBase.removeSuffix("/v1") else cleanBase
                when {
                    modality.equals("TTS", ignoreCase = true) || modality.equals("TEXT_TO_SPEECH", ignoreCase = true) -> {
                        "$base/v1/audio/speech"
                    }
                    modality.equals("TEXT_TO_IMAGE", ignoreCase = true) || modality.equals("IMAGE_GEN", ignoreCase = true) -> {
                        "$base/v1/images/generations"
                    }
                    else -> "$base/v1/chat/completions"
                }
            }

            ApiProtocol.OPENAI_RESPONSES -> {
                val base = if (cleanBase.endsWith("/v1")) cleanBase.removeSuffix("/v1") else cleanBase
                if (modality.equals("TEXT_TO_IMAGE", ignoreCase = true) || modality.equals("IMAGE_GEN", ignoreCase = true)) {
                    "$base/v1/images/generations"
                } else {
                    "$base/v1/responses"
                }
            }

            ApiProtocol.ANTHROPIC_MESSAGES -> {
                val base = if (cleanBase.endsWith("/v1")) cleanBase.removeSuffix("/v1") else cleanBase
                "$base/v1/messages"
            }
        }
    }

    internal fun parseSpokeTurns(prompt: String): List<Pair<String, String>> {
        val turns = mutableListOf<Pair<String, String>>()
        val marker = Regex("""(?m)^(System|User|Assistant): """)
        val matches = marker.findAll(prompt).toList()
        if (matches.isEmpty()) return turns

        if (matches.first().range.first > 0) {
            val lead = prompt.substring(0, matches.first().range.first).trim()
            if (lead.isNotEmpty()) turns += Pair("user", lead)
        }
        for (i in matches.indices) {
            val roleStr = matches[i].groupValues[1]
            val role = when (roleStr) {
                "System" -> "system"
                "Assistant" -> "assistant"
                else -> "user"
            }
            val start = matches[i].range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else prompt.length
            val text = prompt.substring(start, end).trim()
            if (text.isNotEmpty()) {
                if (role == "system" && i == matches.size - 1 && text.contains("\n\n")) {
                    // System turn without a following User: marker (e.g. "System: ...\n\nUser query")
                    val splitIdx = text.indexOf("\n\n")
                    val sysPart = text.substring(0, splitIdx).trim()
                    val userPart = text.substring(splitIdx + 2).trim()
                    if (sysPart.isNotEmpty()) turns += Pair("system", sysPart)
                    if (userPart.isNotEmpty()) turns += Pair("user", userPart)
                } else {
                    turns += Pair(role, text)
                }
            }
        }
        return turns
    }

    internal fun formatOpenAiMessages(
        prompt: String,
        systemPrompt: String?,
        images: List<ImagePayload> = emptyList(),
        audios: List<AudioPayload> = emptyList(),
    ): JSONArray {
        val array = JSONArray()
        val effectiveSystem = systemPrompt?.trim()
        if (!effectiveSystem.isNullOrEmpty()) {
            array.put(
                JSONObject().apply {
                    put("role", "system")
                    put("content", effectiveSystem)
                },
            )
        }
        val turns = parseSpokeTurns(prompt)
        if (turns.isNotEmpty()) {
            for (turn in turns) {
                // If effectiveSystem was already set at top-level, skip duplicate system turns
                if (!effectiveSystem.isNullOrEmpty() && turn.first == "system") continue
                array.put(
                    JSONObject().apply {
                        put("role", turn.first)
                        put("content", turn.second)
                    },
                )
            }
        } else {
            val clean = prompt.trim()
            if (clean.startsWith("System: ")) {
                val rem = clean.removePrefix("System: ").trim()
                if (rem.contains("\n\n")) {
                    val sysPart = rem.substringBefore("\n\n").trim()
                    val userPart = rem.substringAfter("\n\n").trim()
                    if (array.length() == 0 && sysPart.isNotEmpty()) {
                        array.put(
                            JSONObject().apply {
                                put("role", "system")
                                put("content", sysPart)
                            },
                        )
                    }
                    if (userPart.isNotEmpty()) {
                        array.put(
                            JSONObject().apply {
                                put("role", "user")
                                put("content", userPart)
                            },
                        )
                    }
                } else {
                    if (array.length() == 0) {
                        array.put(
                            JSONObject().apply {
                                put("role", "system")
                                put("content", rem)
                            },
                        )
                    }
                }
            } else if (clean.isNotEmpty()) {
                array.put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", clean)
                    },
                )
            }
        }

        // CRITICAL: Guarantee at least one non-system (user) message for OpenAI compatibility
        var hasNonSystem = false
        for (i in 0 until array.length()) {
            val role = array.optJSONObject(i)?.optString("role")
            if (role != null && role != "system") {
                hasNonSystem = true
                break
            }
        }
        if (!hasNonSystem) {
            val fallbackText = prompt.removePrefix("System: ").substringAfter("\n\n", "").trim()
                .ifEmpty { prompt.trim().ifEmpty { "Hello" } }
            array.put(
                JSONObject().apply {
                    put("role", "user")
                    put("content", fallbackText)
                },
            )
        }

        attachOpenAiMedia(array, images, audios)
        return array
    }

    private fun attachOpenAiMedia(
        array: JSONArray,
        images: List<ImagePayload>,
        audios: List<AudioPayload>,
    ) {
        if (images.isNotEmpty()) {
            var targetIdx = -1
            for (i in array.length() - 1 downTo 0) {
                val role = array.optJSONObject(i)?.optString("role")
                if (role != "system") {
                    targetIdx = i
                    break
                }
            }
            if (targetIdx == -1 || array.optJSONObject(targetIdx)?.optString("role") != "user") {
                targetIdx = array.length()
                array.put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", "")
                    },
                )
            }
            val targetObj = array.getJSONObject(targetIdx)
            val existingContent = targetObj.optString("content", "")
            val contentArray = JSONArray()
            if (existingContent.isNotEmpty()) {
                contentArray.put(
                    JSONObject().apply {
                        put("type", "text")
                        put("text", existingContent)
                    },
                )
            }
            for (img in images) {
                contentArray.put(
                    JSONObject().apply {
                        put("type", "image_url")
                        put(
                            "image_url",
                            JSONObject().apply {
                                put("url", "data:${img.mimeType};base64,${img.base64Data}")
                            },
                        )
                    },
                )
            }
            for (audio in audios) {
                contentArray.put(
                    JSONObject().apply {
                        put("type", "input_audio")
                        put(
                            "input_audio",
                            JSONObject().apply {
                                put("data", audio.base64Data)
                                put("format", audio.format)
                            },
                        )
                    },
                )
            }
            targetObj.put("content", contentArray)
        } else if (audios.isNotEmpty()) {
            var targetIdx = -1
            for (i in array.length() - 1 downTo 0) {
                val role = array.optJSONObject(i)?.optString("role")
                if (role != "system") {
                    targetIdx = i
                    break
                }
            }
            if (targetIdx == -1 || array.optJSONObject(targetIdx)?.optString("role") != "user") {
                targetIdx = array.length()
                array.put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", "")
                    },
                )
            }
            val targetObj = array.getJSONObject(targetIdx)
            val existingContent = targetObj.optString("content", "")
            val contentArray = JSONArray()
            if (existingContent.isNotEmpty()) {
                contentArray.put(
                    JSONObject().apply {
                        put("type", "text")
                        put("text", existingContent)
                    },
                )
            }
            for (audio in audios) {
                contentArray.put(
                    JSONObject().apply {
                        put("type", "input_audio")
                        put(
                            "input_audio",
                            JSONObject().apply {
                                put("data", audio.base64Data)
                                put("format", audio.format)
                            },
                        )
                    },
                )
            }
            targetObj.put("content", contentArray)
        }
    }

    internal fun resolveTtsVoiceAndLang(modelId: String, voicePrompt: String?): Pair<String, String?> {
        val raw = voicePrompt?.trim().orEmpty()
        val isLfm3 = modelId.contains("lfm3", ignoreCase = true)
        if (raw.isEmpty()) {
            return if (isLfm3) Pair("female", "en") else Pair("alloy", null)
        }

        val lower = raw.lowercase(Locale.US)

        // Case 1: Picker labels like "Female (US)", "Male (DE)", "Female (UK)", "Male (ZH)"
        if ('(' in lower && lower.endsWith(")")) {
            val openIdx = lower.indexOf('(')
            val closeIdx = lower.lastIndexOf(')')
            val genderPart = lower.substring(0, openIdx).trim()
            val tag = lower.substring(openIdx + 1, closeIdx).trim()
            val gender = if (genderPart.contains("male") && !genderPart.contains("female")) "male" else "female"
            val lang = when (tag) {
                "us" -> "en"
                "uk" -> "en-gb"
                else -> tag
            }
            return Pair(gender, lang)
        }

        // Case 2: Direct "gender@locale" like "male@de" or "female@fr"
        if ('@' in lower) {
            val genderPart = lower.substringBefore('@').trim()
            val loc = lower.substringAfter('@').trim()
            val gender = if (genderPart.contains("male") && !genderPart.contains("female")) "male" else "female"
            val lang = when (loc) {
                "en-us", "us" -> "en"
                "uk" -> "en-gb"
                else -> loc
            }
            return Pair(gender, lang)
        }

        // Case 3: Just "male" or "female"
        if (lower == "male" || lower == "female") {
            return Pair(lower, if (isLfm3) "en" else null)
        }

        // Case 4: LFM3 model with other text containing male/female or "Default (US)"
        if (isLfm3) {
            val gender = if (lower.contains("male") && !lower.contains("female")) "male" else "female"
            return Pair(gender, "en")
        }

        // Case 5: Standard OpenAI voices ("alloy", "echo", "fable", "onyx", "nova", "shimmer") or custom voice name
        return Pair(raw, null)
    }

    internal fun buildPayload(
        protocol: ApiProtocol,
        modelId: String,
        prompt: String,
        systemPrompt: String?,
        maxTokens: Int?,
        temperature: Double?,
        topP: Double?,
        topK: Int?,
        images: List<ImagePayload> = emptyList(),
        audios: List<AudioPayload> = emptyList(),
        modality: String = "TEXT_LLM",
        thoughtTier: String? = null,
        maxThoughtTokens: Int? = null,
        messagesJson: String? = null,
        toolsJson: String? = null,
        returnPromptProgress: Boolean = false,
    ): JSONObject {
        val isTts = modality.equals("TTS", ignoreCase = true) || modality.equals("TEXT_TO_SPEECH", ignoreCase = true)
        if (protocol == ApiProtocol.OPENAI_CHAT && isTts) {
            val (resolvedVoice, resolvedLang) = resolveTtsVoiceAndLang(modelId, systemPrompt)
            return JSONObject().apply {
                put("model", modelId)
                put("input", prompt)
                put("voice", resolvedVoice)
                if (!resolvedLang.isNullOrBlank()) {
                    put("lang", resolvedLang)
                }
                put("response_format", "wav")
            }
        }

        return when (protocol) {
            ApiProtocol.OPENAI_CHAT -> JSONObject().apply {
                put("model", modelId)
                put("stream", true)
                put("stream_options", JSONObject().apply { put("include_usage", true) })
                if (returnPromptProgress) {
                    put("return_progress", true)
                    put("timings_per_token", true)
                }
                val resolvedMessages = WebApiTools.messagesBody(messagesJson, prompt)
                val messages = if (resolvedMessages != null) {
                    val array = JSONArray(resolvedMessages)
                    WebApiTools.stripOpenAiThoughtSignatures(array)
                    attachOpenAiMedia(array, images, audios)
                    array
                } else {
                    formatOpenAiMessages(prompt, systemPrompt, images, audios)
                }
                put("messages", messages)
                WebApiTools.toolsArray(toolsJson)?.let { tools ->
                    put("tools", tools)
                    put("tool_choice", "auto")
                    put("parallel_tool_calls", false)
                }
                if (maxTokens != null && maxTokens > 0) put("max_tokens", maxTokens)
                if (temperature != null) put("temperature", temperature)
                if (topP != null) put("top_p", topP)
                val normalizedTier = thoughtTier?.lowercase(Locale.US)
                val isThinkingOff = normalizedTier == "off" || normalizedTier == "none" || maxThoughtTokens == 0
                val effort = when {
                    isThinkingOff -> "none"
                    normalizedTier == "low" -> "low"
                    normalizedTier == "med" || normalizedTier == "medium" -> "medium"
                    normalizedTier == "high" -> "high"
                    normalizedTier == "xhigh" -> "xhigh"
                    else -> null
                }
                if (effort != null) put("reasoning_effort", effort)
                if (isThinkingOff) {
                    put("chat_template_kwargs", JSONObject().apply { put("enable_thinking", false) })
                    put("thinking_budget_tokens", 0)
                } else if (maxThoughtTokens != null && maxThoughtTokens > 0) {
                    put("chat_template_kwargs", JSONObject().apply { put("enable_thinking", true) })
                    put("thinking_budget_tokens", maxThoughtTokens)
                } else if (maxThoughtTokens != null && maxThoughtTokens < 0) {
                    put("chat_template_kwargs", JSONObject().apply { put("enable_thinking", true) })
                }
            }

            ApiProtocol.OPENAI_RESPONSES -> JSONObject().apply {
                put("model", modelId)
                put("stream", true)
                val resolvedMessages = WebApiTools.messagesBody(messagesJson, prompt)
                if (resolvedMessages != null) {
                    val instructions = WebApiTools.systemText(resolvedMessages, systemPrompt)
                    if (!instructions.isNullOrBlank()) put("instructions", instructions)
                    val input = WebApiTools.responsesInput(resolvedMessages)
                    if (images.isNotEmpty()) {
                        val contentArray = JSONArray()
                        for (img in images) {
                            contentArray.put(
                                JSONObject().apply {
                                    put("type", "input_image")
                                    put("image_url", "data:${img.mimeType};base64,${img.base64Data}")
                                },
                            )
                        }
                        input.put(
                            JSONObject().apply {
                                put("role", "user")
                                put("content", contentArray)
                            },
                        )
                    }
                    put("input", input)
                } else {
                    if (!systemPrompt.isNullOrBlank()) put("instructions", systemPrompt)
                    put("input", formatOpenAiMessages(prompt, null, images))
                }
                WebApiTools.toolsArray(toolsJson)?.let { tools ->
                    put("tools", WebApiTools.responsesTools(tools))
                }
                if (maxTokens != null && maxTokens > 0) put("max_output_tokens", maxTokens)
                if (temperature != null) put("temperature", temperature)
                if (topP != null) put("top_p", topP)
                val normalizedTier = thoughtTier?.lowercase(Locale.US)
                val isThinkingOff = normalizedTier == "off" || normalizedTier == "none" || maxThoughtTokens == 0
                val effort = when {
                    isThinkingOff -> null

                    normalizedTier == "low" -> "low"

                    normalizedTier == "med" || normalizedTier == "medium" -> "medium"

                    normalizedTier == "high" -> "high"

                    normalizedTier == "xhigh" -> "xhigh"

                    maxThoughtTokens != null && maxThoughtTokens < 0 -> "high"

                    maxThoughtTokens != null && maxThoughtTokens > 0 -> when {
                        maxThoughtTokens <= 2048 -> "low"
                        maxThoughtTokens <= 8192 -> "medium"
                        else -> "high"
                    }

                    else -> null
                }
                if (effort != null) {
                    put("reasoning", JSONObject().apply { put("effort", effort) })
                }
            }

            ApiProtocol.ANTHROPIC_MESSAGES -> JSONObject().apply {
                put("model", modelId)
                put("stream", true)
                val baseMaxTokens = if (maxTokens != null && maxTokens > 0) maxTokens else 4096
                val resolvedMessages = WebApiTools.messagesBody(messagesJson, prompt)
                val converted = resolvedMessages?.let { WebApiTools.anthropic(it, systemPrompt) }
                val effectiveSystem = if (converted != null) {
                    converted.system
                } else {
                    systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
                }
                if (!effectiveSystem.isNullOrBlank()) put("system", effectiveSystem)
                val messagesArray = JSONArray()
                if (converted != null) {
                    for (i in 0 until converted.messages.length()) {
                        messagesArray.put(converted.messages.getJSONObject(i))
                    }
                }
                val turns = if (converted != null) emptyList() else parseSpokeTurns(prompt)
                if (turns.isNotEmpty()) {
                    for (turn in turns) {
                        if (turn.first == "user" || turn.first == "assistant") {
                            messagesArray.put(
                                JSONObject().apply {
                                    put("role", turn.first)
                                    put("content", turn.second)
                                },
                            )
                        }
                    }
                } else if (converted == null) {
                    val clean = prompt.removePrefix("System: ").substringAfter("\n\n", "").trim()
                        .ifEmpty { prompt.trim().ifEmpty { "Hello" } }
                    messagesArray.put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", clean)
                        },
                    )
                }
                if (converted == null && messagesArray.length() == 0) {
                    val fallbackText = prompt.removePrefix("System: ").substringAfter("\n\n", "").trim()
                        .ifEmpty { prompt.trim().ifEmpty { "Hello" } }
                    messagesArray.put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", fallbackText)
                        },
                    )
                }
                if (images.isNotEmpty()) {
                    var targetIdx = -1
                    for (i in messagesArray.length() - 1 downTo 0) {
                        val role = messagesArray.optJSONObject(i)?.optString("role")
                        if (role == "user") {
                            targetIdx = i
                            break
                        }
                    }
                    if (targetIdx != -1) {
                        val targetObj = messagesArray.getJSONObject(targetIdx)
                        val existingRaw = targetObj.opt("content")
                        val contentArray = when (existingRaw) {
                            is JSONArray -> existingRaw
                            is String -> JSONArray().apply {
                                if (existingRaw.isNotEmpty()) {
                                    put(
                                        JSONObject().apply {
                                            put("type", "text")
                                            put("text", existingRaw)
                                        },
                                    )
                                }
                            }
                            else -> JSONArray()
                        }
                        for (img in images) {
                            contentArray.put(
                                JSONObject().apply {
                                    put("type", "image")
                                    put(
                                        "source",
                                        JSONObject().apply {
                                            put("type", "base64")
                                            put("media_type", img.mimeType)
                                            put("data", img.base64Data)
                                        },
                                    )
                                },
                            )
                        }
                        targetObj.put("content", contentArray)
                    }
                }
                put("messages", messagesArray)
                WebApiTools.toolsArray(toolsJson)?.let { tools ->
                    put("tools", WebApiTools.anthropicTools(tools))
                    put(
                        "tool_choice",
                        JSONObject().apply {
                            put("type", "auto")
                            put("disable_parallel_tool_use", true)
                        },
                    )
                }

                val normalizedTier = thoughtTier?.lowercase(Locale.US)
                val isThinkingOff = normalizedTier == "off" || normalizedTier == "none" || maxThoughtTokens == 0
                val anthropicBudget = when {
                    isThinkingOff -> 0
                    maxThoughtTokens != null && maxThoughtTokens > 0 -> maxThoughtTokens.coerceAtLeast(1024)
                    maxThoughtTokens != null && maxThoughtTokens < 0 -> 16384
                    normalizedTier == "low" -> 2048
                    normalizedTier == "med" || normalizedTier == "medium" -> 8192
                    normalizedTier == "high" -> 16384
                    else -> 0
                }
                if (anthropicBudget > 0) {
                    put(
                        "thinking",
                        JSONObject().apply {
                            put("type", "enabled")
                            put("budget_tokens", anthropicBudget)
                        },
                    )
                    put("max_tokens", if (baseMaxTokens <= anthropicBudget) anthropicBudget + 2048 else baseMaxTokens)
                } else {
                    put("max_tokens", baseMaxTokens)
                    if (temperature != null) put("temperature", temperature)
                }
                if (topP != null) put("top_p", topP)
                if (topK != null && topK > 0) put("top_k", topK)
            }

            ApiProtocol.GEMINI -> JSONObject().apply {
                val resolvedMessages = WebApiTools.messagesBody(messagesJson, prompt)
                val converted = resolvedMessages?.let { WebApiTools.gemini(it, systemPrompt) }
                val turns = if (converted != null) emptyList() else parseSpokeTurns(prompt)
                val contentsArray = JSONArray()
                var extractedSystem: String? = if (converted != null) {
                    converted.system
                } else {
                    systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
                }
                if (converted != null) {
                    for (i in 0 until converted.contents.length()) {
                        contentsArray.put(converted.contents.getJSONObject(i))
                    }
                }

                if (turns.isNotEmpty()) {
                    for (turn in turns) {
                        if (turn.first == "system") {
                            if (extractedSystem == null) extractedSystem = turn.second
                        } else {
                            val role = if (turn.first == "assistant") "model" else "user"
                            val partObj = JSONObject().apply { put("text", turn.second) }
                            contentsArray.put(
                                JSONObject().apply {
                                    put("role", role)
                                    put("parts", JSONArray().apply { put(partObj) })
                                },
                            )
                        }
                    }
                }
                if (converted == null && contentsArray.length() == 0) {
                    val clean = prompt.removePrefix("System: ").substringAfter("\n\n", "").trim()
                        .ifEmpty { prompt.trim().ifEmpty { "Hello" } }
                    contentsArray.put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().apply { put(JSONObject().apply { put("text", clean) }) })
                        },
                    )
                }
                if (images.isNotEmpty()) {
                    var targetItem: JSONObject? = null
                    for (i in contentsArray.length() - 1 downTo 0) {
                        val item = contentsArray.getJSONObject(i)
                        if (item.optString("role") == "user") {
                            targetItem = item
                            break
                        }
                    }
                    if (targetItem == null) {
                        targetItem = JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray())
                        }
                        contentsArray.put(targetItem)
                    }
                    val parts = targetItem.getJSONArray("parts")
                    for (img in images) {
                        parts.put(
                            JSONObject().apply {
                                put(
                                    "inline_data",
                                    JSONObject().apply {
                                        put("mime_type", img.mimeType)
                                        put("data", img.base64Data)
                                    },
                                )
                            },
                        )
                    }
                }
                put("contents", contentsArray)
                WebApiTools.toolsArray(toolsJson)?.let { tools ->
                    put("tools", JSONArray().put(WebApiTools.geminiTool(tools)))
                }

                if (!extractedSystem.isNullOrBlank()) {
                    put(
                        "system_instruction",
                        JSONObject().apply {
                            put("parts", JSONArray().apply { put(JSONObject().apply { put("text", extractedSystem) }) })
                        },
                    )
                }
                val normalizedTier = thoughtTier?.lowercase(Locale.US)
                val isThinkingOff = normalizedTier == "off" || normalizedTier == "none" || maxThoughtTokens == 0
                val geminiMajor = geminiMajorVersion(modelId)
                var geminiThinkingLevel: String? = null
                var geminiThinkingIncludeThoughts = false
                var geminiThinkingBudget: Int? = null
                if (geminiMajor >= 3) {
                    when {
                        isThinkingOff -> {
                            geminiThinkingLevel = if (geminiMajor == 3 && modelId.contains("flash", ignoreCase = true)) {
                                "minimal"
                            } else {
                                "low"
                            }
                            geminiThinkingIncludeThoughts = false
                        }
                        normalizedTier == "low" -> {
                            geminiThinkingLevel = "low"
                            geminiThinkingIncludeThoughts = true
                        }
                        normalizedTier == "med" || normalizedTier == "medium" -> {
                            geminiThinkingLevel = "medium"
                            geminiThinkingIncludeThoughts = true
                        }
                        normalizedTier == "high" -> {
                            geminiThinkingLevel = "high"
                            geminiThinkingIncludeThoughts = true
                        }
                        normalizedTier == "xhigh" -> {
                            geminiThinkingLevel = if (geminiMajor >= 4) "xhigh" else "high"
                            geminiThinkingIncludeThoughts = true
                        }
                        maxThoughtTokens != null && maxThoughtTokens < 0 -> {
                            geminiThinkingLevel = if (geminiMajor >= 4) "xhigh" else "high"
                            geminiThinkingIncludeThoughts = true
                        }
                        maxThoughtTokens != null && maxThoughtTokens > 0 -> {
                            geminiThinkingBudget = maxThoughtTokens
                            geminiThinkingIncludeThoughts = true
                        }
                    }
                } else {
                    geminiThinkingBudget = when {
                        isThinkingOff -> 0
                        maxThoughtTokens != null && maxThoughtTokens > 0 -> maxThoughtTokens
                        maxThoughtTokens != null && maxThoughtTokens < 0 -> -1
                        normalizedTier == "low" -> 2048
                        normalizedTier == "med" || normalizedTier == "medium" -> 8192
                        normalizedTier == "high" -> 16384
                        else -> null
                    }
                    geminiThinkingIncludeThoughts = geminiThinkingBudget != null && geminiThinkingBudget != 0
                }
                val hasThinkingConfig = geminiThinkingLevel != null || geminiThinkingBudget != null
                if (temperature != null || topP != null || topK != null || maxTokens != null || hasThinkingConfig) {
                    put(
                        "generationConfig",
                        JSONObject().apply {
                            if (temperature != null) put("temperature", temperature)
                            if (topP != null) put("topP", topP)
                            if (topK != null && topK > 0) put("topK", topK)
                            if (maxTokens != null && maxTokens > 0) put("maxOutputTokens", maxTokens)
                            if (geminiThinkingLevel != null) {
                                put(
                                    "thinkingConfig",
                                    JSONObject().apply {
                                        put("thinkingLevel", geminiThinkingLevel)
                                        if (geminiThinkingIncludeThoughts) put("includeThoughts", true)
                                    },
                                )
                            } else if (geminiThinkingBudget != null) {
                                put(
                                    "thinkingConfig",
                                    JSONObject().apply {
                                        put("thinkingBudget", geminiThinkingBudget)
                                        if (geminiThinkingIncludeThoughts) put("includeThoughts", true)
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    internal data class ParsedTokenDelta(
        val text: String,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val finishReason: String? = null,
        val reasoning: String = "",
        /** Provider total for this request, including thoughts. 0 when the event does not carry one. */
        val contextTokens: Int = 0,
        val toolFragments: List<ToolFragment> = emptyList(),
        /** llama.cpp read and generation timings, when this event carried them. */
        val timings: WebApiTimings.Sample? = null,
        /** llama.cpp prompt-read progress, when this event carried it. */
        val promptRead: PromptRead? = null,
    )

    /** Tokens evaluated so far over the prompt, from llama.cpp `prompt_progress`. */
    internal data class PromptRead(val processed: Int, val total: Int, val timeMs: Long)

    private fun promptReadOf(json: JSONObject): PromptRead? {
        val progress = json.optJSONObject("prompt_progress") ?: return null
        val total = progress.optInt("total", 0)
        if (total <= 0) return null
        return PromptRead(
            processed = progress.optInt("processed", 0).coerceAtLeast(0),
            total = total,
            timeMs = progress.optLong("time_ms", 0L).coerceAtLeast(0L),
        )
    }

    internal fun parseSseData(protocol: ApiProtocol, data: String): ParsedTokenDelta = try {
        val json = JSONObject(data)
        val parsed = when (protocol) {
            ApiProtocol.OPENAI_CHAT -> {
                var text = ""
                var reasoning = ""
                var finishReason: String? = null
                val choices = json.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val choice = choices.getJSONObject(0)
                    val delta = choice.optJSONObject("delta")
                    if (delta != null) {
                        if (!delta.isNull("reasoning_content")) {
                            reasoning = delta.optString("reasoning_content", "")
                        } else if (!delta.isNull("reasoning")) {
                            reasoning = delta.optString("reasoning", "")
                        }
                        if (!delta.isNull("content")) {
                            text = delta.optString("content", "")
                        }
                    }
                    if (choice.has("finish_reason") && !choice.isNull("finish_reason")) {
                        finishReason = choice.optString("finish_reason")
                    }
                }
                var pTokens = 0
                var cTokens = 0
                var contextTokens = 0
                val usage = json.optJSONObject("usage")
                if (usage != null) {
                    pTokens = usage.optInt("prompt_tokens", 0)
                    cTokens = usage.optInt("completion_tokens", 0)
                    contextTokens = webApiUsageContext(usage.optInt("total_tokens", 0), pTokens, cTokens)
                }
                ParsedTokenDelta(
                    text,
                    pTokens,
                    cTokens,
                    finishReason,
                    reasoning = reasoning,
                    contextTokens = contextTokens,
                    timings = WebApiTimings.sample(json),
                    promptRead = promptReadOf(json),
                )
            }

            ApiProtocol.OPENAI_RESPONSES -> {
                val type = json.optString("type")
                if (type == "response.output_text.delta") {
                    ParsedTokenDelta(json.optString("delta", ""))
                } else if (type == "response.reasoning_summary_text.delta" || type == "response.reasoning_text.delta") {
                    ParsedTokenDelta("", reasoning = json.optString("delta", ""))
                } else if (type == "response.completed") {
                    val resp = json.optJSONObject("response")
                    val usage = resp?.optJSONObject("usage")
                    val pTokens = usage?.optInt("input_tokens", 0) ?: 0
                    val cTokens = usage?.optInt("output_tokens", 0) ?: 0
                    val contextTokens = webApiUsageContext(usage?.optInt("total_tokens", 0) ?: 0, pTokens, cTokens)
                    ParsedTokenDelta("", pTokens, cTokens, "STOP", contextTokens = contextTokens)
                } else {
                    ParsedTokenDelta("")
                }
            }

            ApiProtocol.ANTHROPIC_MESSAGES -> {
                val type = json.optString("type")
                when (type) {
                    "content_block_delta" -> {
                        val delta = json.optJSONObject("delta")
                        val deltaType = delta?.optString("type")
                        val text = if (deltaType == "text_delta") delta.optString("text", "") else ""
                        val reasoning = if (deltaType == "thinking_delta") delta.optString("thinking", "") else ""
                        ParsedTokenDelta(text, reasoning = reasoning)
                    }

                    "message_start" -> {
                        val message = json.optJSONObject("message")
                        val usage = message?.optJSONObject("usage")
                        val pTokens = usage?.optInt("input_tokens", 0) ?: 0
                        ParsedTokenDelta("", promptTokens = pTokens)
                    }

                    "message_delta" -> {
                        val usage = json.optJSONObject("usage")
                        val cTokens = usage?.optInt("output_tokens", 0) ?: 0
                        val delta = json.optJSONObject("delta")
                        val finish = delta?.optString("stop_reason")
                        ParsedTokenDelta("", completionTokens = cTokens, finishReason = finish)
                    }

                    else -> ParsedTokenDelta("")
                }
            }

            ApiProtocol.GEMINI -> {
                val (text, reasoning) = extractGeminiParts(data)
                val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                val finishReason = if (candidate != null && candidate.has("finishReason") && !candidate.isNull("finishReason")) {
                    candidate.optString("finishReason").takeIf { it.isNotBlank() }
                } else {
                    null
                }
                var pTokens = 0
                var cTokens = 0
                var contextTokens = 0
                val usage = json.optJSONObject("usageMetadata")
                if (usage != null) {
                    pTokens = usage.optInt("promptTokenCount", 0)
                    cTokens = usage.optInt("candidatesTokenCount", 0)
                    val thoughts = usage.optInt("thoughtsTokenCount", 0)
                    contextTokens = webApiUsageContext(usage.optInt("totalTokenCount", 0), pTokens, cTokens, thoughts)
                }
                ParsedTokenDelta(text, pTokens, cTokens, finishReason = finishReason, reasoning = reasoning, contextTokens = contextTokens)
            }
        }
        parsed.copy(toolFragments = WebApiTools.fragments(protocol, json))
    } catch (_: Exception) {
        ParsedTokenDelta("")
    }

    private fun geminiMajorVersion(modelId: String): Int =
        Regex("""gemini-(\d+)""").find(modelId.lowercase(Locale.US))?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun extractGeminiParts(jsonString: String): Pair<String, String> = try {
        val json = JSONObject(jsonString)
        val candidates = json.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val candidate = candidates.getJSONObject(0)
            val content = candidate.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts != null && parts.length() > 0) {
                val textBuilder = StringBuilder()
                val thoughtBuilder = StringBuilder()
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val partText = part.optString("text", "")
                    if (part.optBoolean("thought", false)) {
                        thoughtBuilder.append(partText)
                    } else {
                        textBuilder.append(partText)
                    }
                }
                Pair(textBuilder.toString(), thoughtBuilder.toString())
            } else {
                Pair("", "")
            }
        } else {
            Pair("", "")
        }
    } catch (_: Exception) {
        Pair("", "")
    }

    private fun publishContext(callback: IInferenceCallback, count: Int?) {
        if (count == null || count <= 0) return
        try {
            callback.onContextTokens(count)
        } catch (_: Exception) {
        }
    }

    private fun parseHttpError(code: Int, message: String, errorBody: String?): String {
        if (!errorBody.isNullOrBlank()) {
            try {
                val json = JSONObject(errorBody)
                val errObj = json.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message", "")
                    if (msg.isNotBlank()) return "HTTP $code: $msg"
                }
                val rawMsg = json.optString("message", "")
                if (rawMsg.isNotBlank()) return "HTTP $code: $rawMsg"
            } catch (_: Exception) {}
        }
        return "HTTP $code: $message"
    }
}
