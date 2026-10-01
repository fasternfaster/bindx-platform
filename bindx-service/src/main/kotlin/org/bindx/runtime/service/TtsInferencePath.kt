package org.bindx.runtime.service

import android.net.Uri
import android.util.Base64
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * TTS path: single-flight Piper synth, warm OrtSession, chunked base64 audio.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class TtsInferencePath(
    private val app: BindXApplication,
    private val activeJobs: ConcurrentHashMap<String, Job>,
    private val ttsJobs: ConcurrentHashMap<String, Job>,
    private val ttsWarm: TtsWarmState,
) {
    private val TAG = "InferencePipeline"

    @Volatile
    var activeTtsRequestId: String? = null

    /** Cancel any in-flight TTS jobs so only one Piper synth runs at a time. */
    fun cancelOtherTtsJobs(exceptRequestId: String) {
        for ((id, job) in ttsJobs.entries.toList()) {
            if (id != exceptRequestId) {
                Log.i(TAG, "Cancelling duplicate TTS job $id (single-flight; keeping $exceptRequestId)")
                job.cancel()
                ttsJobs.remove(id)
                activeJobs.remove(id)?.cancel()
            }
        }
    }

    fun onCancelRequest(requestId: String) {
        ttsJobs.remove(requestId)?.cancel()
        if (activeTtsRequestId == requestId) activeTtsRequestId = null
    }

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
    ) {
        val modelName = selectedModel?.displayName ?: "Piper Neural TTS (ONNX)"
        val route = "$modelName (ONNX/VITS)"
        callback.onRoutingDecided(route)

        val modelUri = selectedModel?.fileUriString?.let { Uri.parse(it) }
        val modelId = selectedModel?.modelId ?: "piper_tts"

        // Single-flight: kill duplicate concurrent Piper synths (same prompt appeared twice in logcat).
        cancelOtherTtsJobs(request.requestId)
        activeTtsRequestId = request.requestId
        ttsJobs[request.requestId] = coroutineContext[Job]!!

        // Drop work if the spoke already cancelled this request (single-flight / barge-in).
        coroutineContext.ensureActive()

        Log.i(
            TAG,
            "TTS start requestId=${request.requestId} modelId=$modelId uri=$modelUri " +
                "promptChars=${request.prompt.length} preferred=${request.preferredModelId}",
        )

        // Keep OrtSession warm across sentence chunks of the same voice.
        // Unload only: new LLM loadModel, idle timeout, cancel, voice change, or invalidate-on-failure.
        if (ttsWarm.modelId != null && ttsWarm.modelId != modelId) {
            Log.i(TAG, "TTS voice change ${ttsWarm.modelId} -> $modelId; unloading previous session")
            try {
                app.onnxEngine.unload(ttsWarm.modelId!!)
            } catch (_: Exception) {}
            ttsWarm.modelId = null
        }

        val coldVoice = ttsWarm.modelId != modelId
        if (coldVoice) {
            callback.status?.onColdLoad(
                modality = Modality.TTS,
                modelId = modelId,
                previousModality = app.lifecycleManager.loadedModelModality,
                previousModelId = app.lifecycleManager.loadedModelId,
                expectShaderCompile = false,
            )
        }
        callback.status?.onWarmup(Modality.TTS, modelId)

        val audioFile = try {
            // Defense in depth: sanitize again on hub (spoke also sanitizes display≠synth).
            val file = app.piperTtsEngine.synthesizeToFile(request.prompt, modelUri, modelId)
            ttsWarm.modelId = modelId
            if (app.onnxEngine.isResident(modelId)) {
                Log.i(TAG, "TTS keep-warm modelId=$modelId (no per-chunk unload)")
            }
            file
        } catch (e: CancellationException) {
            // Log aborted TTS turn - prompt + [ABORTED] marker, survives cancellation via NonCancellable
            Log.i(TAG, "TTS aborted by user requestId=${request.requestId}")
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    app.database.inferenceAuditDao().insertLog(
                        InferenceAuditLog(
                            requestId = request.requestId,
                            sessionId = request.sessionId ?: "",
                            packageName = appInfo.packageName,
                            appName = appInfo.appName,
                            modality = request.modality,
                            promptText = request.prompt,
                            responseText = "[TTS stopped by user]\n\n[ABORTED: user cancelled]",
                            systemPrompt = request.systemPrompt,
                            promptTokens = (request.prompt.length / 4).coerceAtLeast(1),
                            completionTokens = 1,
                            routeUsed = "$route (ABORTED)",
                            durationMs = System.currentTimeMillis() - startTime,
                        ),
                    )
                }
            } catch (_: Exception) {}
            throw e
        } catch (e: org.bindx.runtime.engine.PiperTtsEngine.MissingConfigException) {
            Log.e(TAG, "Piper TTS config missing for '$modelId': ${e.message}")
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                e.message
                    ?: "Piper voice JSON sidecar missing phoneme_id_map. Place .json next to the .onnx (same folder).",
            )
            return
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Piper TTS failed for '$modelId': ${e.message}", e)
            app.onnxEngine.invalidate(modelId, e.message ?: "IllegalStateException")
            ttsWarm.modelId = null
            callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "Piper TTS failed")
            return
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM during TTS for '$modelId' — fail loud", e)
            app.onnxEngine.invalidate(modelId, "OOM")
            ttsWarm.modelId = null
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "Piper TTS OOM for '$modelId'. On-device LLM+TTS parallel is unsafe under memory pressure.",
            )
            return
        } finally {
            ttsJobs.remove(request.requestId)
            if (activeTtsRequestId == request.requestId) activeTtsRequestId = null
        }

        coroutineContext.ensureActive()

        val audioBytes = audioFile.readBytes()
        val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)

        // Stream synthesized audio in 32KB chunks to safely avoid Android Binder TransactionTooLargeException
        val header = "data:audio/wav;base64,"
        val chunkSize = 32768
        callback.status?.onFirstOutput(Modality.TTS, modelId)
        callback.onToken(header)
        var offset = 0
        while (offset < base64Audio.length) {
            coroutineContext.ensureActive()
            val end = (offset + chunkSize).coerceAtMost(base64Audio.length)
            callback.onToken(base64Audio.substring(offset, end))
            offset = end
        }

        val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
        val completionTokens = (audioBytes.size / 1024).coerceAtLeast(1)
        val duration = System.currentTimeMillis() - startTime
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = request.prompt,
                responseText = "[WAV Audio: ${audioBytes.size} bytes, file: ${audioFile.absolutePath}]",
                systemPrompt = request.systemPrompt,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                routeUsed = route,
                durationMs = duration,
            ),
        )

        app.database.authorizedAppDao().recordTokens(
            appInfo.packageName,
            appInfo.certHash,
            (promptTokens + completionTokens).toLong(),
        )

        activeJobs.remove(request.requestId)

        callback.onComplete("STOP", promptTokens, completionTokens)
    }
}
