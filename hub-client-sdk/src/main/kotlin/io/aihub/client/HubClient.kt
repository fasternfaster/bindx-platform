package io.aihub.client

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.aihub.core.AiHubError
import com.aihub.core.ExecutionMode
import com.aihub.core.IHubAiService
import com.aihub.core.IInferenceCallback
import com.aihub.core.InferenceRequest
import com.aihub.core.Modality
import com.aihub.core.ModelTier
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Discovered model metadata returned by AI Hub daemon.
 */
data class DiscoveredModel(
    val id: String,
    val displayName: String,
    val modality: String,
    val tier: String,
    val sizeBytes: Long,
    val isResident: Boolean
)

/**
 * High-level Kotlin Flow client for the AI Hub on-device daemon.
 *
 * Provides lifecycle management, automatic cancellation handling on flow collection stop,
 * frictionless consent redirection, and Play Store installation discovery.
 */
class HubClient private constructor(
    private val context: Context,
    private val service: IHubAiService
) {

    val serviceVersion: Int
        get() = try {
            service.serviceVersion
        } catch (e: Exception) {
            -1
        }

    fun hasCapability(modality: String, minTier: String = ModelTier.NANO): Boolean {
        return try {
            service.hasCapability(modality, minTier)
        } catch (e: Exception) {
            false
        }
    }

    fun getAvailableModelsJson(modality: String = Modality.TEXT_LLM): String {
        return try {
            service.getAvailableModelsJson(modality)
        } catch (e: Exception) {
            "[]"
        }
    }

    /**
     * Primary API: Stream token strings directly using Kotlin Coroutines Flow.
     */
    fun prompt(
        text: String,
        systemPrompt: String? = null,
        modality: String = Modality.TEXT_LLM,
        minTier: String = ModelTier.NANO,
        allowCloudFallback: Boolean = false,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
        preferredModelId: String? = null,
        sessionId: String? = null
    ): Flow<String> = callbackFlow {
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = text,
            systemPrompt = systemPrompt,
            modality = modality,
            minTier = minTier,
            preferredModelId = preferredModelId,
            executionMode = ExecutionMode.INTERACTIVE,
            temperature = temperature,
            maxTokens = maxTokens,
            allowCloudFallback = allowCloudFallback
        )

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {
                // Routing metadata (LOCAL_NPU, LOCAL_CPU, CLOUD_GATEWAY)
            }

            override fun onToken(token: String) {
                trySend(token)
            }

            override fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int) {
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                close(AiHubException(errorCode, errorMessage))
            }

            override fun onConsentRequired(consentIntent: Intent) {
                consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(consentIntent)
            }
        }

        try {
            service.streamInference(request, callback)
        } catch (e: Exception) {
            close(e)
        }

        awaitClose {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {
                // Daemon might have terminated or unbound
            }
        }
    }

    /**
     * Persist a client-side audit row on Hub (does not run inference).
     * Used by Spoke Chat so platform SpeechRecognizer turns appear in Inspector
     * with the same [sessionId] as TEXT_LLM / TTS. Optional [prompt] may be a
     * `data:audio/...;base64,` payload; Hub respects Keep user voice retention.
     */
    fun recordSpokeAudit(
        prompt: String,
        responseText: String,
        modality: String = Modality.STT,
        sessionId: String? = null,
        routeUsed: String = "Platform SpeechRecognizer",
        durationMs: Long = 0L,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        timestampMs: Long = 0L,
        systemPrompt: String? = null
    ) {
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = prompt,
            systemPrompt = systemPrompt,
            modality = modality
        )
        try {
            service.recordSpokeAudit(
                request,
                responseText,
                routeUsed,
                durationMs,
                promptTokens,
                completionTokens,
                timestampMs
            )
        } catch (e: Exception) {
            // Binder 1MB cap: retry transcript-only if the WAV payload was too large.
            if (prompt.startsWith("data:audio", ignoreCase = true)) {
                try {
                    val slim = request.copy(prompt = "")
                    service.recordSpokeAudit(
                        slim,
                        responseText,
                        routeUsed,
                        durationMs,
                        promptTokens,
                        completionTokens,
                        timestampMs
                    )
                } catch (retry: Exception) {
                    android.util.Log.w("HubClient", "recordSpokeAudit failed: ${retry.message}")
                }
            } else {
                android.util.Log.w("HubClient", "recordSpokeAudit failed: ${e.message}")
            }
        }
    }

    /**
     * Advanced API: Stream full lifecycle events including routing, consent intents, tokens, and completion metrics.
     */
    fun streamEvents(request: InferenceRequest): Flow<InferenceEvent> = callbackFlow {
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {
                trySend(InferenceEvent.Routing(route))
            }

            override fun onToken(token: String) {
                trySend(InferenceEvent.Token(token))
            }

            override fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int) {
                trySend(InferenceEvent.Complete(finishReason, promptTokens, completionTokens))
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                trySend(InferenceEvent.Error(errorCode, errorMessage))
                close(AiHubException(errorCode, errorMessage))
            }

            override fun onConsentRequired(consentIntent: Intent) {
                try {
                    consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(consentIntent)
                } catch (_: Exception) {}
                trySend(InferenceEvent.ConsentRequired(consentIntent))
            }
        }

        try {
            service.streamInference(request, callback)
        } catch (e: Exception) {
            close(e)
        }

        awaitClose {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {
                // Ignore disconnect exceptions
            }
        }
    }

    /**
     * Queries the AI Hub daemon for all installed models matching the requested modality.
     * Returns an empty list if the service is unavailable or no models are installed.
     */
    fun getAvailableModels(modality: String = Modality.TEXT_LLM): List<DiscoveredModel> {
        val jsonStr = try {
            service.getAvailableModelsJson(modality)
        } catch (_: Exception) {
            "[]"
        }
        val result = mutableListOf<DiscoveredModel>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(
                    DiscoveredModel(
                        id = obj.getString("id"),
                        displayName = obj.getString("displayName"),
                        modality = obj.getString("modality"),
                        tier = obj.getString("tier"),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        isResident = obj.optBoolean("isResident", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return result
    }

    companion object {
        const val AI_HUB_PACKAGE = "com.aihub.daemon"
        const val AI_HUB_ACTION = "com.aihub.daemon.action.BIND_SERVICE"
        const val AI_MANAGER_PACKAGE = "com.aihub.manager"

        /**
         * Checks if the AI Hub daemon is installed on this device.
         */
        fun isInstalled(context: Context): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        AI_HUB_PACKAGE,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(AI_HUB_PACKAGE, 0)
                }
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }

        /**
         * Directs the user to Google Play to download AI Hub.
         */
        fun openInstallPage(context: Context) {
            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$AI_HUB_PACKAGE")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (e: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$AI_HUB_PACKAGE")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(
                        context,
                        "AI Hub daemon is required. Please install com.aihub.daemon APK.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        /**
         * Opens the AI Hub application dashboard.
         */
        fun openAiHub(context: Context) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(AI_HUB_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                openInstallPage(context)
            }
        }

        /**
         * Directs the user to Model Manager to download local AI models (optional).
         */
        fun openModelManager(context: Context) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(AI_MANAGER_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                // If Model Manager is not installed, direct user to AI Hub
                openAiHub(context)
            }
        }

        /**
         * Ensures AI Hub and required capability are ready. If missing, triggers setup receipt.
         */
        fun ensureReady(
            context: Context,
            recipe: AiRecipe,
            onReady: (HubClient) -> Unit,
            onNeedsSetup: (Intent) -> Unit
        ) {
            if (!isInstalled(context)) {
                openInstallPage(context)
                return
            }

            connect(context, onReady = { client ->
                val hasCapability = client.hasCapability(recipe.requiredModality, recipe.minTier)
                if (hasCapability) {
                    onReady(client)
                } else {
                    // Direct to AI Hub capability request (Model Manager is optional)
                    val hubIntent = Intent("com.aihub.daemon.action.REQUEST_CAPABILITY").apply {
                        setPackage(AI_HUB_PACKAGE)
                        putExtra("EXTRA_MODALITY", recipe.requiredModality)
                        putExtra("EXTRA_CALLING_APP", recipe.callingAppName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    onNeedsSetup(hubIntent)
                }
            })
        }

        /**
         * Connects to the local AI Hub daemon.
         */
        fun connect(
            context: Context,
            onReady: (HubClient) -> Unit,
            onError: ((Throwable) -> Unit)? = null
        ): ServiceConnection? {
            val intent = Intent(AI_HUB_ACTION).apply {
                setPackage(AI_HUB_PACKAGE)
            }

            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder == null) {
                        onError?.invoke(IllegalStateException("Received null IBinder from AI Hub"))
                        return
                    }
                    val aidlService = IHubAiService.Stub.asInterface(binder)
                    try {
                        aidlService.serviceVersion
                    } catch (_: Exception) {}
                    onReady(HubClient(context.applicationContext, aidlService))
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    onError?.invoke(IllegalStateException("AI Hub service disconnected"))
                }

                override fun onBindingDied(name: ComponentName?) {
                    onError?.invoke(IllegalStateException("AI Hub binding died"))
                }
            }

            var flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                flags = flags or Context.BIND_INCLUDE_CAPABILITIES
            }
            // On Android 14+ (API 34), allow bound service to start activities for consent
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
            }

            try {
                val bound = context.bindService(intent, connection, flags)
                if (!bound) {
                    onError?.invoke(
                        IllegalStateException(
                            "Failed to bind to AI Hub daemon. Ensure com.aihub.daemon is installed and running."
                        )
                    )
                    return null
                }
            } catch (e: Exception) {
                onError?.invoke(e)
                return null
            }
            return connection
        }
    }
}

data class AiRecipe(
    val requiredModality: String = Modality.TEXT_LLM,
    val minTier: String = ModelTier.NANO,
    val suggestedModelId: String = "smollm2-360m-instruct",
    val callingAppName: String = "Spoke App",
    val purpose: String = "On-device neural inference"
) {
    fun toIntent(): Intent {
        return Intent("com.aihub.manager.action.FULFILL_RECIPE").apply {
            setPackage("com.aihub.manager")
            putExtra("EXTRA_RECIPE_MODALITY", requiredModality)
            putExtra("EXTRA_SUGGESTED_MODEL", suggestedModelId)
            putExtra("EXTRA_CALLING_APP_NAME", callingAppName)
            putExtra("EXTRA_PURPOSE", purpose)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

class AiHubException(val errorCode: Int, message: String) :
    RuntimeException("AI Hub error [$errorCode]: $message")
