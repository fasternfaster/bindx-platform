package org.bindx.manager.cloud

import org.bindx.core.BindXError
import org.bindx.core.IInferenceCallback
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

class CloudStreamer(
    private val client: OkHttpClient,
    private val vault: KeyStoreVault
) {

    fun streamGemini(prompt: String, callback: IInferenceCallback) {
        val apiKey = vault.getApiKey("GEMINI") ?: run {
            callback.onError(BindXError.ERROR_UNAUTHORIZED, "Gemini API key is not configured in BindX Manager.")
            return
        }

        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse&key=$apiKey"
        val payload = JSONObject().apply {
            put("contents", listOf(JSONObject().apply {
                put("parts", listOf(JSONObject().apply { put("text", prompt) }))
            }))
        }

        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback.onError(BindXError.ERROR_INTERNAL, e.localizedMessage ?: "Cloud gateway network failure.")
            }

            override fun onResponse(call: Call, response: Response) {
                if (!response.isSuccessful) {
                    callback.onError(response.code, "Gemini cloud error: ${response.message}")
                    return
                }

                var totalTokens = 0
                response.body?.source()?.let { source ->
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("data: ")) {
                            val data = line.removePrefix("data: ").trim()
                            val token = extractGeminiToken(data)
                            if (token.isNotEmpty()) {
                                totalTokens++
                                callback.onToken(token)
                            }
                        }
                    }
                    callback.onComplete("STOP", prompt.length / 4, totalTokens)
                } ?: run {
                    callback.onError(BindXError.ERROR_INTERNAL, "Empty response body from cloud.")
                }
            }
        })
    }

    private fun extractGeminiToken(jsonString: String): String {
        return try {
            val json = JSONObject(jsonString)
            json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        } catch (_: Exception) {
            ""
        }
    }
}
