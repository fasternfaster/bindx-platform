package org.bindx.runtime.service

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.ui.models.ModelTuningPrefs

/**
 * STT path: Whisper load + transcribe, audit retention for audio payloads.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class SttInferencePath(
    private val context: Context,
    private val app: BindXApplication,
    private val activeJobs: ConcurrentHashMap<String, Job>,
) {
    private val TAG = "InferencePipeline"

    suspend fun execute(
        request: InferenceRequest,
        selectedModel: LocalModelEntity?,
        appInfo: AuthorizedApp,
        callback: PipedCallback,
        startTime: Long,
    ) {
        val modelName = selectedModel?.displayName ?: "Whisper Tiny"
        val route = "$modelName (whisper.cpp)"
        callback.onRoutingDecided(route)

        if (selectedModel == null) {
            callback.onError(BindXError.ERROR_NOT_FOUND, "No Whisper STT model is installed.")
            return
        }

        val pcm = WavPcm.decodePrompt(request.prompt)
        if (pcm == null || pcm.samples.isEmpty()) {
            callback.onError(
                BindXError.ERROR_INTERNAL,
                "STT prompt must be a data:audio/wav;base64, payload.",
            )
            return
        }

        val coldStt = !app.whisperEngine.isResident(selectedModel.modelId)
        if (coldStt) {
            callback.status?.onColdLoad(
                modality = Modality.STT,
                modelId = selectedModel.modelId,
                previousModality = app.lifecycleManager.loadedModelModality,
                previousModelId = app.lifecycleManager.loadedModelId,
                expectShaderCompile = false,
            )
        }
        callback.status?.onWarmup(Modality.STT, selectedModel.modelId)

        val uri = Uri.parse(selectedModel.fileUriString)
        val rawFile = if (uri.scheme == "file") File(uri.path ?: "") else null
        val filePath = if (rawFile != null && rawFile.exists() && rawFile.canRead()) rawFile.absolutePath else null
        var fd = -1
        if (filePath == null) {
            fd = try {
                app.safModelLoader.openNativeFd(uri)
            } catch (e: Exception) {
                Log.e(TAG, "STT openNativeFd failed: ${e.message}")
                -1
            }
        }
        val loaded = app.whisperEngine.load(filePath, fd, selectedModel.modelId)
        if (fd >= 0) {
            try {
                android.os.ParcelFileDescriptor.adoptFd(fd).close()
            } catch (_: Exception) {}
        }
        if (!loaded) {
            callback.onError(BindXError.ERROR_INTERNAL, "Failed to load Whisper model ${selectedModel.modelId}.")
            return
        }

        val nThreads = ModelTuningPrefs.resolveThreads(
            ModelTuningPrefs.prefs(context),
            selectedModel.modelId,
        )
        val transcript = app.whisperEngine.transcribe(pcm.samples, nThreads)
        if (transcript.isNullOrBlank()) {
            callback.onError(BindXError.ERROR_INTERNAL, "Whisper produced an empty transcript.")
            return
        }

        callback.status?.onFirstOutput(Modality.STT, selectedModel.modelId)
        callback.onToken(transcript)

        val promptTokens = (pcm.samples.size / WavPcm.WHISPER_RATE).coerceAtLeast(1)
        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
        val duration = System.currentTimeMillis() - startTime
        val auditPrompt = AuditRetention.retainSttAudioForAudit(app, request.prompt, request.requestId)
        app.database.inferenceAuditDao().insertLog(
            InferenceAuditLog(
                requestId = request.requestId,
                sessionId = request.sessionId ?: "",
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                modality = request.modality,
                promptText = auditPrompt,
                responseText = transcript,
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

        callback.onComplete("STOP", promptTokens, completionTokens, duration)
    }
}
