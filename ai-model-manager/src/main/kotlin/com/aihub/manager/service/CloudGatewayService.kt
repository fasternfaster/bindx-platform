package com.aihub.manager.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import com.aihub.manager.cloud.CloudStreamer
import com.aihub.manager.cloud.KeyStoreVault
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class CloudGatewayService : Service() {

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val vault by lazy { KeyStoreVault(this) }
    private val streamer by lazy { CloudStreamer(httpClient, vault) }

    private val binder = object : IBindXService.Stub() {
        override fun getServiceVersion(): Int = 1

        override fun hasCapability(modality: String, minTier: String): Boolean {
            return modality == Modality.TEXT_LLM && vault.hasApiKey("GEMINI")
        }

        override fun getAvailableModelsJson(modality: String): String {
            return """[{"id":"gemini-2.5-flash","modality":"TEXT_LLM","tier":"LARGE","isCloud":true}]"""
        }

        override fun streamInference(request: InferenceRequest, callback: IInferenceCallback) {
            callback.onRoutingDecided("CLOUD_GATEWAY")
            streamer.streamGemini(request.prompt, callback)
        }

        override fun cancelInference(requestId: String) {
            // Cancellation can close active HTTP call
        }

        override fun recordSpokeAudit(
            request: InferenceRequest,
            responseText: String?,
            routeUsed: String?,
            durationMs: Long,
            promptTokens: Int,
            completionTokens: Int,
            timestampMs: Long
        ) {
            // Cloud gateway does not persist Hub inspector audit rows.
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
