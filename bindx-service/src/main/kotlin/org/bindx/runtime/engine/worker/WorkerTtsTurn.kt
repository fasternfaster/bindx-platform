package org.bindx.runtime.engine.worker

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.engine.OnnxEngine
import org.bindx.runtime.engine.PhononTtsEngine
import org.bindx.runtime.engine.PiperTtsEngine
import org.json.JSONObject

/**
 * Neural TTS inside `:inference_worker`. Supports Piper VITS and Phonon flow-matching.
 * One warm OrtSession per voice / engine family.
 */
internal class WorkerTtsTurn(
    private val piper: () -> PiperTtsEngine,
    private val phonon: () -> PhononTtsEngine,
    private val onnx: () -> OnnxEngine,
) {
    private val tag = "InferenceWorker"
    private var warmModelId: String? = null
    private var opened = false
    private val sessionChunkCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun unload() {
        if (!opened) return
        val id = warmModelId
        warmModelId = null
        sessionChunkCounts.clear()
        try {
            phonon().resetWarmState()
        } catch (_: Exception) {}
        try {
            if (id != null) onnx().unload(id) else onnx().unloadAll()
        } catch (e: Exception) {
            Log.w(tag, "TTS unload skipped: ${e.message}")
        }
    }

    fun run(
        request: InferenceRequest,
        outboundTokenPipe: ParcelFileDescriptor?,
        spec: WorkerLoadSpec,
        events: WorkerTurnEvents,
        isCancelled: (() -> Boolean)? = null,
    ) {
        val started = System.currentTimeMillis()
        var writer: TokenPipeWriter? = null
        val modelId = spec.modelId.ifBlank { "piper_tts" }
        val sessionId = request.sessionId ?: request.requestId
        if (sessionChunkCounts.size > 64) sessionChunkCounts.clear()
        val chunkIndex = sessionChunkCounts.compute(sessionId) { _, count -> (count ?: 0) + 1 } ?: 1

        val originalPriority = try {
            android.os.Process.getThreadPriority(android.os.Process.myTid())
        } catch (_: Exception) {
            android.os.Process.THREAD_PRIORITY_DEFAULT
        }
        val targetPriority = if (chunkIndex <= 2) {
            android.os.Process.THREAD_PRIORITY_URGENT_AUDIO
        } else {
            android.os.Process.THREAD_PRIORITY_DEFAULT
        }
        try {
            android.os.Process.setThreadPriority(targetPriority)
        } catch (_: Exception) {
        }
        Log.i(
            tag,
            "TTS chunk #$chunkIndex (session=${sessionId.take(8)}) priority=${if (chunkIndex <= 2) "URGENT_AUDIO (-19)" else "DEFAULT (0)"}",
        )
        try {
            if (outboundTokenPipe == null) {
                events.onError(BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
                return
            }
            writer = TokenPipeHelper.openWriter(outboundTokenPipe)
            opened = true
            if (warmModelId != null && warmModelId != modelId) {
                try {
                    onnx().unload(warmModelId!!)
                } catch (_: Exception) {
                }
                warmModelId = null
            }
            val coldVoice = warmModelId != modelId
            if (coldVoice) {
                emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started)
            }
            emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
            val modelUri = spec.modelUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            val isPhonon = PhononTtsEngine.isPhononModel(modelId, modelUri)

            val audioFile = try {
                if (isPhonon) {
                    val voicePrompt = request.systemPrompt?.takeIf { it.isNotBlank() }
                        ?: TtsOptionsPrefs.load(phonon().context, modelId).voicePrompt
                    phonon().synthesizeToFile(
                        text = request.prompt,
                        modelDirUri = modelUri,
                        modelId = modelId,
                        voiceName = voicePrompt,
                        isCancelled = isCancelled,
                    )
                } else {
                    piper().synthesizeToFile(request.prompt, modelUri, modelId)
                }
            } catch (e: PiperTtsEngine.MissingConfigException) {
                fail(writer, events, BindXError.ERROR_NOT_FOUND, e.message ?: "Piper voice JSON sidecar is missing.")
                return
            } catch (e: IllegalStateException) {
                onnx().invalidate(modelId, e.message ?: "IllegalStateException")
                warmModelId = null
                fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "TTS failed")
                return
            } catch (e: OutOfMemoryError) {
                onnx().invalidate(modelId, "OOM")
                warmModelId = null
                fail(writer, events, BindXError.ERROR_INTERNAL, "TTS ran out of memory for '$modelId'.")
                return
            }
            warmModelId = modelId
            val audioBytes = audioFile.readBytes()
            val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
            emit(events, InferenceStatus.GENERATING, spec, "", "", started)
            var chunksWritten = 0
            writer.writeLane2("data:audio/wav;base64,")
            chunksWritten++
            val chunkSize = 32768
            var offset = 0
            while (offset < base64Audio.length) {
                val end = (offset + chunkSize).coerceAtMost(base64Audio.length)
                writer.writeLane2(base64Audio.substring(offset, end))
                chunksWritten++
                offset = end
            }
            val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
            val completionTokens = (audioBytes.size / 1024).coerceAtLeast(1)
            val durationMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            emit(events, InferenceStatus.IDLE, spec, "", "", started)
            writer.close()
            writer = null
            try {
                TokenPipeHelper.closePipe(outboundTokenPipe)
            } catch (_: Exception) {
            }
            val audit = JSONObject()
                .put("audioFile", audioFile.absolutePath)
                .put("audioBytes", audioBytes.size.toLong())
                .put("promptTokens", promptTokens)
                .put("completionTokens", completionTokens)
                .put("modelId", modelId)
                .put("route", spec.displayName)
                .toString()
            events.onFinished(chunksWritten, promptTokens, durationMs, audit)
        } catch (e: kotlinx.coroutines.CancellationException) {
            Log.i(tag, "TTS turn cancelled: ${e.message}")
            fail(writer, events, BindXError.ERROR_CANCELLED, "TTS cancelled")
        } catch (e: Lane2WriteTimeoutException) {
            Log.w(tag, "TEST_IPC_02_3_WRITE_TIMEOUT")
            fail(writer, events, BindXError.ERROR_TIMEOUT, e.message ?: "Lane 2 write timed out")
        } catch (e: Lane2PipeClosedException) {
            Log.w(tag, "tts lane 2 closed: ${e.message}")
            fail(writer, events, BindXError.ERROR_PIPE_TRUNCATED, e.message ?: "Lane 2 pipe closed")
        } catch (e: Exception) {
            Log.e(tag, "tts turn failed: ${e.message}", e)
            fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "TTS worker failed")
        } finally {
            try {
                android.os.Process.setThreadPriority(originalPriority)
            } catch (_: Exception) {
            }
        }
    }

    private fun emit(
        events: WorkerTurnEvents,
        code: Int,
        spec: WorkerLoadSpec,
        swapFrom: String,
        swapTo: String,
        started: Long,
    ) {
        val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, swapFrom, swapTo)
        events.onStatus(code, detail, (System.currentTimeMillis() - started).coerceAtLeast(0L))
    }

    private fun fail(
        writer: TokenPipeWriter?,
        events: WorkerTurnEvents,
        code: Int,
        message: String,
    ) {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        events.onError(code, message)
    }
}
