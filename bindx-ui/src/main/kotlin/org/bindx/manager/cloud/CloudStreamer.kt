package org.bindx.manager.cloud

import android.os.ParcelFileDescriptor
import java.io.IOException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.bindx.core.BindXError
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.json.JSONObject

class CloudStreamer(
    private val client: OkHttpClient,
    private val vault: KeyStoreVault,
) {
    fun streamGemini(
        prompt: String,
        callback: IInferenceCallback,
        writePipe: ParcelFileDescriptor,
        requestId: String = "",
        modelId: String = "gemini-2.5-flash",
        modality: String = "TEXT_LLM",
        onCallCreated: (Call) -> Unit = {},
        onCallFinished: () -> Unit = {},
    ) {
        val writer = TokenPipeHelper.openWriter(writePipe)
        val apiKey =
            vault.getApiKey("GEMINI") ?: run {
                try {
                    writer.writeError(BindXError.ERROR_UNAUTHORIZED, "Gemini API key is not configured in BindX Manager.")
                    writer.close()
                } catch (_: Exception) {
                }
                TokenPipeHelper.closePipe(writePipe)
                callback.onError(BindXError.ERROR_UNAUTHORIZED, "Gemini API key is not configured in BindX Manager.")
                return
            }

        val startTime = System.currentTimeMillis()
        val statusDetail = InferenceStatusDetail.encode(
            modality = modality.ifBlank { "TEXT_LLM" },
            modelId = modelId,
            swapFrom = "",
            swapTo = "",
        )
        try {
            callback.onStatusUpdate(InferenceStatus.WARMING_UP, statusDetail, 0L)
        } catch (_: Exception) {}

        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse&key=$apiKey"
        val payload =
            JSONObject().apply {
                put(
                    "contents",
                    listOf(
                        JSONObject().apply {
                            put("parts", listOf(JSONObject().apply { put("text", prompt) }))
                        },
                    ),
                )
            }

        val request =
            Request
                .Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

        val call = client.newCall(request)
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
                    onCallFinished()
                    if (call.isCanceled()) {
                        try {
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(writePipe)
                        return
                    }
                    if (!response.isSuccessful) {
                        val errorMsg = "Gemini cloud error: ${response.message}"
                        try {
                            writer.writeError(response.code, errorMsg)
                            writer.close()
                        } catch (_: Exception) {
                        }
                        TokenPipeHelper.closePipe(writePipe)
                        callback.onError(response.code, errorMsg)
                        return
                    }

                    var totalTokens = 0
                    var ttftMs = 0L
                    var firstTokenEmitted = false
                    val promptTokens = (prompt.length / 4).coerceAtLeast(1)
                    response.body?.source()?.let { source ->
                        val durationMs: Long
                        try {
                            while (!source.exhausted()) {
                                if (call.isCanceled()) break
                                val line = source.readUtf8Line() ?: break
                                if (line.startsWith("data: ")) {
                                    val data = line.removePrefix("data: ").trim()
                                    val token = extractGeminiToken(data)
                                    if (token.isNotEmpty()) {
                                        if (!firstTokenEmitted) {
                                            firstTokenEmitted = true
                                            ttftMs = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                                            try {
                                                callback.onPrefill(promptTokens, ttftMs)
                                                callback.onStatusUpdate(InferenceStatus.GENERATING, statusDetail, ttftMs)
                                            } catch (_: Exception) {}
                                        }
                                        totalTokens++
                                        writer.writeRaw(token)
                                    }
                                }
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
                        val stats = InferenceStats("STOP", promptTokens, totalTokens, durationMs, ttftMs = ttftMs)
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

    private fun extractGeminiToken(jsonString: String): String = try {
        val json = JSONObject(jsonString)
        json
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
    } catch (_: Exception) {
        ""
    }
}
