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

        client.newCall(request).enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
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
                    val promptTokens = prompt.length / 4
                    response.body?.source()?.let { source ->
                        val durationMs: Long
                        try {
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                if (line.startsWith("data: ")) {
                                    val data = line.removePrefix("data: ").trim()
                                    val token = extractGeminiToken(data)
                                    if (token.isNotEmpty()) {
                                        totalTokens++
                                        writer.writeRaw(token)
                                    }
                                }
                            }
                            durationMs = System.currentTimeMillis() - startTime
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
                        val stats = org.bindx.core.InferenceStats("STOP", promptTokens, totalTokens, durationMs)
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
