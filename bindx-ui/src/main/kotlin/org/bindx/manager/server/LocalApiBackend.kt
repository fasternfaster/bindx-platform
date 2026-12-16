package org.bindx.manager.server

import android.content.Context
import android.content.ServiceConnection
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.BindXError
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.common.WebApiModelIds
import org.bindx.runtime.common.audio.AudioDecoder
import org.json.JSONArray

data class LocalApiModelEntry(
    val id: String,
    val ownedBy: String,
    val modality: String,
    val isCloud: Boolean,
    val contextWindow: Int = 8192,
    val isResident: Boolean = false,
    val createdEpochSec: Long = System.currentTimeMillis() / 1000L,
)

data class LocalApiTextRequest(
    val requestId: String,
    val virtualPackageName: String,
    val modelId: String?,
    val prompt: String,
    val systemPrompt: String?,
    val chatMessagesJson: String?,
    val toolsJson: String?,
    val temperature: Float? = null,
    val topP: Float? = null,
    val topK: Int? = null,
    val maxTokens: Int? = null,
    val maxThoughtTokens: Int? = null,
    val thoughtTier: String? = null,
    val applyChatTemplate: Boolean? = null,
    val allowWebApi: Boolean,
    val visionImages: List<DecodedVisionImage> = emptyList(),
)

data class LocalApiSttRequest(
    val requestId: String,
    val virtualPackageName: String,
    val modelId: String?,
    val wav16kMonoBytes: ByteArray,
    val language: String?,
    val allowWebApi: Boolean,
)

data class LocalApiSttResult(
    val text: String,
    val error: String? = null,
)

data class LocalApiTtsRequest(
    val requestId: String,
    val virtualPackageName: String,
    val modelId: String?,
    val inputText: String,
    val voice: String?,
    val speed: Float?,
    val allowWebApi: Boolean,
)

data class LocalApiTtsResult(
    val pcm16Mono: ByteArray,
    val sampleRate: Int = 24_000,
    val error: String? = null,
)

data class LocalApiImageRequest(
    val requestId: String,
    val virtualPackageName: String,
    val modelId: String?,
    val prompt: String,
    val size: String?,
    val count: Int = 1,
    val steps: Int = 0,
    val cfgScale: Float = 0f,
    val seed: Long = 0L,
    val negativePrompt: String? = null,
    val allowWebApi: Boolean,
)

data class LocalApiImageResult(
    val pngImages: List<ByteArray>,
    val error: String? = null,
)

/**
 * Abstraction over BindX IPC so OpenAI HTTP endpoints can be unit-tested on JVM
 * and wired to BindXClient inside LocalApiServerService.
 */
interface LocalApiBackend {
    suspend fun listModels(
        grantedModalities: Set<String>,
        allowUpstreamWebApiProxy: Boolean,
    ): List<LocalApiModelEntry>

    fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent>

    suspend fun transcribeAudio(request: LocalApiSttRequest): LocalApiSttResult =
        LocalApiSttResult(text = "", error = "STT backend not configured")

    suspend fun synthesizeSpeech(request: LocalApiTtsRequest): LocalApiTtsResult =
        LocalApiTtsResult(pcm16Mono = ByteArray(0), error = "TTS backend not configured")

    suspend fun generateImages(request: LocalApiImageRequest): LocalApiImageResult =
        LocalApiImageResult(pngImages = emptyList(), error = "Image generation backend not configured")

    fun cancel(requestId: String)
}

/**
 * Production implementation backed by org.bindx.client.BindXClient over signature-verified AIDL.
 */
class BindXLocalApiBackend(
    private val context: Context,
) : LocalApiBackend {

    @Volatile
    private var client: BindXClient? = null

    @Volatile
    private var connection: ServiceConnection? = null

    private suspend fun ensureConnected(): BindXClient? {
        val existing = client
        if (existing != null) return existing
        val deferred = CompletableDeferred<BindXClient?>()
        val conn = BindXClient.connect(
            context = context,
            requestedModalities = setOf(
                Modality.TEXT_LLM,
                Modality.VISION,
                Modality.STT,
                Modality.TTS,
                Modality.TEXT_TO_IMAGE,
            ),
            onReady = { readyClient ->
                client = readyClient
                if (!deferred.isCompleted) deferred.complete(readyClient)
            },
            onError = { err ->
                Log.w(TAG, "BindXClient connect error: ${err.message}")
                if (!deferred.isCompleted) deferred.complete(null)
            },
        )
        connection = conn
        return withTimeoutOrNull(8_000L) { deferred.await() }
    }

    override suspend fun listModels(
        grantedModalities: Set<String>,
        allowUpstreamWebApiProxy: Boolean,
    ): List<LocalApiModelEntry> {
        val c = ensureConnected() ?: return emptyList()
        val normalizedGrants = grantedModalities.map { LocalApiClientStore.normalizeModalityAlias(it) }.toSet()
        val hubModalities = buildList {
            if ("TEXT_LLM" in normalizedGrants) add(Modality.TEXT_LLM)
            if ("VISION" in normalizedGrants) add(Modality.VISION)
            if ("SPEECH_TO_TEXT" in normalizedGrants) add(Modality.STT)
            if ("TEXT_TO_SPEECH" in normalizedGrants) add(Modality.TTS)
            if ("TEXT_TO_IMAGE" in normalizedGrants) add(Modality.TEXT_TO_IMAGE)
        }.ifEmpty { listOf(Modality.TEXT_LLM) }

        val seen = linkedMapOf<String, LocalApiModelEntry>()
        for (mod in hubModalities) {
            val rawJson = runCatching { c.getAvailableModelsJson(mod) }.getOrNull().orEmpty()
            if (rawJson.isBlank()) continue
            runCatching {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optString("modelId").ifBlank { obj.optString("id") }
                    if (id.isBlank()) continue
                    val isCloud = obj.optBoolean("isCloud", false) || WebApiModelIds.isWebApiUri(id)
                    if (isCloud && !allowUpstreamWebApiProxy) continue
                    val modelModality = obj.optString("modality", mod)
                    val normalizedModelModality = LocalApiClientStore.normalizeModalityAlias(modelModality)
                    if (normalizedModelModality !in normalizedGrants) continue
                    val owner = if (isCloud) {
                        obj.optString("providerName").ifBlank { "bindx-web-api" }
                    } else {
                        "bindx-local"
                    }
                    seen.putIfAbsent(
                        id,
                        LocalApiModelEntry(
                            id = id,
                            ownedBy = owner,
                            modality = modelModality,
                            isCloud = isCloud,
                            contextWindow = obj.optInt("contextWindow", 8192).takeIf { it > 0 } ?: 8192,
                            isResident = obj.optBoolean("isResident", false),
                        ),
                    )
                }
            }
        }
        return seen.values.toList()
    }

    override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> = flow {
        val c = ensureConnected()
        if (c == null) {
            emit(InferenceEvent.Error(BindXError.ERROR_INTERNAL, "BindX runtime service is not connected"))
            return@flow
        }
        val textParams = TextGenerationParams(
            temperature = request.temperature,
            topP = request.topP,
            topK = request.topK,
            maxTokens = request.maxTokens,
            maxThoughtTokens = request.maxThoughtTokens,
            thoughtTier = request.thoughtTier,
            applyChatTemplate = request.applyChatTemplate,
        )
        val attributedSession = "${request.virtualPackageName}|openai-${UUID.randomUUID()}"
        var baseRequest = InferenceRequest(
            requestId = request.requestId,
            prompt = request.prompt,
            systemPrompt = request.systemPrompt,
            modality = if (request.visionImages.isNotEmpty()) Modality.VISION else Modality.TEXT_LLM,
            preferredModelId = request.modelId?.takeIf { it.isNotBlank() },
            executionMode = ExecutionMode.INTERACTIVE,
            allowWebApi = request.allowWebApi,
            sessionId = attributedSession,
            textParams = textParams,
            maxThoughtTokens = request.maxThoughtTokens,
            historyInPrompt = true,
            chatMessagesJson = request.chatMessagesJson,
            toolsJson = request.toolsJson,
        )
        // Pipe large prompts / chatMessagesJson (e.g. Hermes system prompt + tools) to avoid Binder limits
        val chatJsonLen = request.chatMessagesJson?.length ?: 0
        if (chatJsonLen > 64 * 1024) {
            baseRequest = TextPipeHelper.createPipedRequest(
                baseRequest.copy(
                    prompt = request.chatMessagesJson!!,
                    chatMessagesJson = InferenceRequest.CHAT_MESSAGES_IN_PROMPT,
                ),
            )
        } else if (request.prompt.length > 64 * 1024) {
            baseRequest = TextPipeHelper.createPipedRequest(baseRequest)
        }
        val inferenceRequest = if (request.visionImages.isNotEmpty()) {
            val frameInputs = request.visionImages.map { img ->
                FrameMemoryHelper.FrameInput(
                    bytes = img.bytes,
                    width = img.width,
                    height = img.height,
                    format = img.format,
                )
            }
            FrameMemoryHelper.attachFrames(baseRequest, frameInputs)
        } else {
            baseRequest
        }
        emitAll(
            c.streamEvents(inferenceRequest)
                .catch { cause ->
                    Log.w(TAG, "Stream ${request.requestId} error: ${cause.message}")
                    emit(InferenceEvent.Error(BindXError.ERROR_INTERNAL, cause.message ?: "Inference failed"))
                }
                .onCompletion { cause ->
                    if (cause != null) {
                        Log.d(TAG, "Stream ${request.requestId} ended with ${cause.javaClass.simpleName}")
                    }
                },
        )
    }

    override suspend fun transcribeAudio(request: LocalApiSttRequest): LocalApiSttResult {
        val c = ensureConnected()
            ?: return LocalApiSttResult(text = "", error = "BindX runtime service is not connected")
        val dataUri = AudioDecoder.encodeWavToDataUri(request.wav16kMonoBytes)
        val attributedSession = "${request.virtualPackageName}|stt-${UUID.randomUUID()}"
        var sttReq = InferenceRequest(
            requestId = request.requestId,
            prompt = dataUri,
            modality = Modality.STT,
            preferredModelId = request.modelId?.takeIf { it.isNotBlank() },
            executionMode = ExecutionMode.INTERACTIVE,
            allowWebApi = request.allowWebApi,
            sessionId = attributedSession,
            textParams = TextGenerationParams(maxTokens = 1024),
        )
        if (dataUri.length > 64 * 1024) {
            sttReq = TextPipeHelper.createPipedRequest(sttReq)
        }
        val transcript = StringBuilder()
        var errMsg: String? = null
        c.streamEvents(sttReq)
            .catch { cause -> errMsg = cause.message ?: "STT failed" }
            .collect { event ->
            when (event) {
                is InferenceEvent.Token -> transcript.append(event.text)
                is InferenceEvent.Error -> errMsg = event.message
                else -> Unit
            }
        }
        return LocalApiSttResult(text = transcript.toString().trim(), error = errMsg)
    }

    override suspend fun synthesizeSpeech(request: LocalApiTtsRequest): LocalApiTtsResult {
        val c = ensureConnected()
            ?: return LocalApiTtsResult(ByteArray(0), error = "BindX runtime service is not connected")
        val attributedSession = "${request.virtualPackageName}|tts-${UUID.randomUUID()}"
        val ttsReq = InferenceRequest(
            requestId = request.requestId,
            prompt = request.inputText,
            systemPrompt = request.voice?.takeIf { it.isNotBlank() },
            modality = Modality.TTS,
            preferredModelId = request.modelId?.takeIf { it.isNotBlank() },
            executionMode = ExecutionMode.INTERACTIVE,
            allowWebApi = request.allowWebApi,
            sessionId = attributedSession,
            textParams = TextGenerationParams(maxTokens = 2048),
        )
        val pcmOut = ByteArrayOutputStream()
        val b64Out = StringBuilder()
        var sampleRate = 24_000
        var errMsg: String? = null
        c.streamEvents(ttsReq)
            .catch { cause -> errMsg = cause.message ?: "TTS failed" }
            .collect { event ->
            when (event) {
                is InferenceEvent.AudioChunk -> {
                    sampleRate = event.sampleRate
                    pcmOut.write(event.pcm)
                }

                is InferenceEvent.Token -> {
                    b64Out.append(event.text)
                }

                is InferenceEvent.Error -> {
                    errMsg = event.message
                }

                else -> Unit
            }
        }
        if (errMsg != null) {
            return LocalApiTtsResult(ByteArray(0), sampleRate, error = errMsg)
        }
        if (pcmOut.size() > 0) {
            return LocalApiTtsResult(pcmOut.toByteArray(), sampleRate)
        }
        val b64Text = b64Out.toString().substringAfter("base64,").replace(Regex("\\s+"), "")
        if (b64Text.isNotEmpty()) {
            val decoded = runCatching { Base64.getDecoder().decode(b64Text) }.getOrNull()
            if (decoded != null) {
                val wavParsed = OpenAiAudioCodec.parseWav(decoded)
                return if (wavParsed != null) {
                    LocalApiTtsResult(
                        pcm16Mono = OpenAiAudioCodec.downmixToMono16(wavParsed.first, wavParsed.third),
                        sampleRate = wavParsed.second,
                    )
                } else {
                    LocalApiTtsResult(pcm16Mono = decoded, sampleRate = sampleRate)
                }
            }
        }
        return LocalApiTtsResult(ByteArray(0), sampleRate, error = "TTS engine produced no audio bytes")
    }

    override suspend fun generateImages(request: LocalApiImageRequest): LocalApiImageResult {
        val c = ensureConnected()
            ?: return LocalApiImageResult(emptyList(), error = "BindX runtime service is not connected")
        val results = mutableListOf<ByteArray>()
        val count = request.count.coerceIn(1, 4)
        for (i in 0 until count) {
            val attributedSession = "${request.virtualPackageName}|img-${UUID.randomUUID()}"
            val imgReq = InferenceRequest(
                requestId = "${request.requestId}-$i",
                prompt = request.prompt,
                modality = Modality.TEXT_TO_IMAGE,
                preferredModelId = request.modelId?.takeIf { it.isNotBlank() },
                executionMode = ExecutionMode.INTERACTIVE,
                allowWebApi = request.allowWebApi,
                sessionId = attributedSession,
                imageParams = ImageGenerationParams(
                    steps = request.steps,
                    cfgScale = request.cfgScale,
                    seed = request.seed,
                    negativePrompt = request.negativePrompt,
                    seedRandom = request.seed == 0L,
                ),
            )
            var imageBytes: ByteArray? = null
            var errMsg: String? = null
            c.streamEvents(imgReq)
                .catch { cause -> errMsg = cause.message ?: "Image generation failed" }
                .collect { event ->
                when (event) {
                    is InferenceEvent.ImageReady -> {
                        val pfd = event.image.imageFd
                        if (pfd != null) {
                            imageBytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
                        }
                    }

                    is InferenceEvent.Error -> {
                        errMsg = event.message
                    }

                    else -> Unit
                }
            }
            if (errMsg != null) {
                return LocalApiImageResult(emptyList(), error = errMsg)
            }
            if (imageBytes != null && imageBytes!!.isNotEmpty()) {
                results.add(imageBytes!!)
            }
        }
        if (results.isEmpty()) {
            return LocalApiImageResult(emptyList(), error = "Diffusion engine produced no image")
        }
        return LocalApiImageResult(results)
    }

    override fun cancel(requestId: String) {
        // Cancellation propagates via Flow collection cancellation -> BindXClient.streamEvents awaitClose -> service.cancelInference.
    }

    fun close() {
        val conn = connection
        connection = null
        client = null
        if (conn is BindXClient.Companion.ReconnectingServiceConnection) {
            runCatching { conn.unbind() }
        } else if (conn != null) {
            runCatching { context.applicationContext.unbindService(conn) }
        }
    }

    companion object {
        private const val TAG = "BindXLocalApiBackend"
    }
}
