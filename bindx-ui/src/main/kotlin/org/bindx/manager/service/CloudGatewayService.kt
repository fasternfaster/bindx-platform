package org.bindx.manager.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TokenPipeHelper
import org.bindx.manager.cloud.CloudStreamer
import org.bindx.manager.cloud.KeyStoreVault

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

    private val binder =
        object : IBindXService.Stub() {
            override fun getServiceVersion(): Int = 1

            override fun registerSession(requestedModalities: List<String>?) {
            }

            override fun hasCapability(
                modality: String,
                minTier: String,
            ): Boolean = modality == Modality.TEXT_LLM && vault.hasApiKey("GEMINI")

            override fun getAvailableModelsJson(modality: String): String = """[{"id":"gemini-2.5-flash","modality":"TEXT_LLM","tier":"LARGE","isCloud":true}]"""

            override fun streamInference(
                request: InferenceRequest,
                callback: IInferenceCallback,
            ): ParcelFileDescriptor {
                callback.onRoutingDecided("CLOUD_GATEWAY")
                val pipe = TokenPipeHelper.createPipe()
                streamer.streamGemini(request.prompt, callback, pipe[1])
                return pipe[0]
            }

            override fun loadModel(
                requestId: String,
                modelId: String,
                modality: String,
                voice: String?,
                callback: IInferenceCallback,
            ): ParcelFileDescriptor {
                callback.onError(BindXError.ERROR_NOT_FOUND, "Cloud gateway cannot load an on-device model.")
                val pipe = TokenPipeHelper.createPipe()
                try {
                    pipe[1].close()
                } catch (_: Exception) {
                }
                return pipe[0]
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
        }

    override fun onBind(intent: Intent?): IBinder = binder
}
