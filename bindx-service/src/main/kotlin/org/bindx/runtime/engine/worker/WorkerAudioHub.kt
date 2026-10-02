package org.bindx.runtime.engine.worker

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.bindx.core.AudioChunk
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.runtime.engine.SherpaSttEngine
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.json.JSONObject

/**
 * Lane 4 Sherpa sessions. A failed load calls [IInferenceWorkerCallback.onError]
 * and does not transcribe the utterance with Whisper.
 */
internal class WorkerAudioHub(
    private val context: android.content.Context,
    private val scope: CoroutineScope,
    private val sherpa: () -> SherpaSttEngine,
) {
    private val tag = "InferenceWorker"

    private class Session(
        val request: InferenceRequest,
        val callback: IInferenceWorkerCallback,
        val channel: Channel<AudioChunk>,
        val startedMs: Long,
        var job: Job? = null,
    )

    private val sessions = ConcurrentHashMap<String, Session>()

    fun start(request: InferenceRequest, callback: IInferenceWorkerCallback) {
        val id = request.requestId
        if (id.isNullOrBlank()) {
            try {
                callback.onError(BindXError.ERROR_INTERNAL, "Audio session is missing a request id.")
            } catch (_: Exception) {
            }
            return
        }
        val channel = Channel<AudioChunk>(capacity = 128)
        val session = Session(request, callback, channel, System.currentTimeMillis())
        sessions[id] = session
        session.job = scope.launch {
            try {
                runSession(session)
            } catch (_: CancellationException) {
                sessions.remove(id)
            } catch (e: Exception) {
                Log.e(tag, "audio session failed: ${e.message}", e)
                try {
                    callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT streaming error")
                } catch (_: Exception) {
                }
                sessions.remove(id)
            }
        }
    }

    fun push(requestId: String?, chunk: AudioChunk?) {
        if (requestId == null || chunk == null) return
        val session = sessions[requestId]
        if (session == null) {
            Log.w(tag, "audio chunk for unknown session: $requestId")
            return
        }
        val result = session.channel.trySend(chunk)
        if (result.isFailure) {
            Log.w(tag, "audio chunk dropped for $requestId")
        }
    }

    fun end(requestId: String?) {
        if (requestId == null) return
        sessions[requestId]?.channel?.close()
    }

    fun cancel(requestId: String?) {
        if (requestId == null) return
        val session = sessions.remove(requestId) ?: return
        session.channel.close()
        session.job?.cancel()
    }

    fun cancelAll() {
        sessions.keys.toList().forEach { cancel(it) }
    }

    private suspend fun runSession(session: Session) {
        val request = session.request
        val callback = session.callback
        val dir = resolveDir(request.preferredModelId)
        if (dir == null) {
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "No valid Sherpa-ONNX streaming STT model found or model failed to load.",
            )
            sessions.remove(request.requestId)
            return
        }
        status(callback, InferenceStatus.LOADING_WEIGHTS, request, System.currentTimeMillis() - session.startedMs)
        val loaded = sherpa().loadFromDir(dir.absolutePath)
        if (!loaded) {
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "No valid Sherpa-ONNX streaming STT model found or model failed to load.",
            )
            sessions.remove(request.requestId)
            return
        }
        sherpa().reset()
        status(callback, InferenceStatus.WARMING_UP, request, System.currentTimeMillis() - session.startedMs)
        var bytes = 0L
        var lastPartial = ""
        var sawPartial = false
        for (chunk in session.channel) {
            val pcmBytes = chunk.pcmData
            if (pcmBytes.isNotEmpty()) {
                bytes += pcmBytes.size
                val sampleCount = pcmBytes.size / 2
                val floats = FloatArray(sampleCount)
                val buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    floats[i] = buffer.short / 32768.0f
                }
                sherpa().feedPcm(floats)
                val partial = sherpa().getPartial().trim()
                if (partial.isNotEmpty() && partial != lastPartial) {
                    lastPartial = partial
                    if (!sawPartial) {
                        sawPartial = true
                        status(callback, InferenceStatus.GENERATING, request, System.currentTimeMillis() - session.startedMs)
                    }
                    try {
                        callback.onPartialTranscript(request.requestId, partial)
                    } catch (e: Exception) {
                        Log.w(tag, "partial transcript failed: ${e.message}")
                    }
                }
            }
            if (chunk.isLast) break
        }
        sherpa().inputFinished()
        val transcript = sherpa().getPartial().trim()
        val durationMs = (System.currentTimeMillis() - session.startedMs).coerceAtLeast(1L)
        val promptTokens = (bytes / 32000L).toInt().coerceAtLeast(1)
        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
        val barge = request.systemPrompt?.contains("barge_confirm", ignoreCase = true) == true ||
            request.sessionId?.contains("barge_confirm", ignoreCase = true) == true
        val route = if (barge) "Sherpa-ONNX Streaming STT [barge-confirm]" else "Sherpa-ONNX Streaming STT"
        status(callback, InferenceStatus.IDLE, request, durationMs)
        val audit = JSONObject()
            .put("responseText", transcript)
            .put("promptTokens", promptTokens)
            .put("completionTokens", completionTokens)
            .put("route", route)
            .toString()
        try {
            callback.onExecutionFinished(0, promptTokens, durationMs, audit)
        } catch (_: Exception) {
        }
        sessions.remove(request.requestId)
    }

    private fun resolveDir(preferredModelId: String?): File? {
        val candidates = mutableListOf<File>()
        if (!preferredModelId.isNullOrBlank()) {
            candidates.add(File(preferredModelId))
            candidates.add(File("/sdcard/Documents/LLM Models/$preferredModelId"))
        }
        candidates.addAll(
            listOf(
                File("/sdcard/Documents/LLM Models/sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-80ms-int8"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06"),
                File("/sdcard/Documents/LLM Models/sherpa-onnx-x-asr-160ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05"),
                File(context.filesDir, "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
                File(context.getExternalFilesDir(null), "models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile"),
            ),
        )
        return candidates.firstOrNull { it.isDirectory && File(it, "tokens.txt").exists() }
    }

    private fun status(callback: IInferenceWorkerCallback, code: Int, request: InferenceRequest, elapsed: Long) {
        val detail = InferenceStatusDetail.encode(
            modality = request.modality.ifBlank { "STT" },
            modelId = request.preferredModelId.orEmpty(),
            swapFrom = "",
            swapTo = "",
        )
        try {
            callback.onStatusUpdate(code, detail, elapsed.coerceAtLeast(0L))
        } catch (_: Exception) {
        }
    }
}
