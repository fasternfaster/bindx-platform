package org.bindx.runtime.engine.worker

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.engine.WhisperEngine
import org.bindx.runtime.service.LargePromptFrame
import org.bindx.runtime.storage.SafModelLoader
import org.json.JSONObject

/**
 * One-shot Whisper transcription inside `:inference_worker`.
 * Lane 4 streaming stays on Sherpa and does not call this turn.
 */
internal class WorkerBatchSttTurn(
    private val context: android.content.Context,
    private val whisper: () -> WhisperEngine,
) {
    private val tag = "InferenceWorker"
    private var opened = false

    fun unload() {
        if (!opened) return
        try {
            whisper().unload()
        } catch (e: Exception) {
            Log.w(tag, "whisper unload skipped: ${e.message}")
        }
    }

    fun run(
        request: InferenceRequest,
        outboundTokenPipe: ParcelFileDescriptor?,
        largePromptPipe: ParcelFileDescriptor?,
        spec: WorkerLoadSpec,
        events: WorkerTurnEvents,
    ) {
        val started = System.currentTimeMillis()
        var writer: TokenPipeWriter? = null
        var fd = -1
        try {
            if (outboundTokenPipe == null) {
                events.onError(BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
                return
            }
            writer = TokenPipeHelper.openWriter(outboundTokenPipe)
            opened = true
            val payload = if (largePromptPipe != null) LargePromptFrame.read(largePromptPipe) else null
            val prompt = payload?.prompt?.takeIf { it.isNotEmpty() } ?: request.prompt
            val pcm = WavPcm.decodePrompt(prompt)
            if (pcm == null || pcm.samples.isEmpty()) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "STT prompt must be a data:audio/wav;base64, payload.")
                writer = null
                return
            }
            val cold = !whisper().isResident(spec.modelId)
            if (cold) {
                emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started)
            }
            emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
            val uri = Uri.parse(spec.modelUri)
            val rawFile = if (uri.scheme == "file") File(uri.path ?: "") else null
            val filePath = if (rawFile != null && rawFile.exists() && rawFile.canRead()) rawFile.absolutePath else null
            if (filePath == null) {
                fd = try {
                    SafModelLoader(context).openNativeFd(uri)
                } catch (e: Exception) {
                    Log.e(tag, "STT openNativeFd failed: ${e.message}")
                    -1
                }
            }
            val loaded = whisper().load(filePath, fd, spec.modelId)
            if (fd >= 0) {
                try {
                    ParcelFileDescriptor.adoptFd(fd).close()
                } catch (_: Exception) {
                }
                fd = -1
            }
            if (!loaded) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "Failed to load Whisper model ${spec.modelId}.")
                writer = null
                return
            }
            val transcript = whisper().transcribe(pcm.samples, spec.nThreads)
            if (transcript.isNullOrBlank()) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "Whisper produced an empty transcript.")
                writer = null
                return
            }
            emit(events, InferenceStatus.GENERATING, spec, "", "", started)
            writer.writeLane2(transcript)
            val chunksWritten = 1
            val promptTokens = (pcm.samples.size / WavPcm.WHISPER_RATE).coerceAtLeast(1)
            val completionTokens = (transcript.length / 4).coerceAtLeast(1)
            val durationMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            emit(events, InferenceStatus.IDLE, spec, "", "", started)
            writer.close()
            writer = null
            try {
                TokenPipeHelper.closePipe(outboundTokenPipe)
            } catch (_: Exception) {
            }
            val audit = JSONObject()
                .put("responseText", transcript)
                .put("promptTokens", promptTokens)
                .put("completionTokens", completionTokens)
                .put("route", spec.displayName)
                .toString()
            events.onFinished(chunksWritten, promptTokens, durationMs, audit)
        } catch (e: Lane2WriteTimeoutException) {
            Log.w(tag, "TEST_IPC_02_3_WRITE_TIMEOUT")
            fail(writer, events, BindXError.ERROR_TIMEOUT, e.message ?: "Lane 2 write timed out")
        } catch (e: Lane2PipeClosedException) {
            Log.w(tag, "stt lane 2 closed: ${e.message}")
            fail(writer, events, BindXError.ERROR_PIPE_TRUNCATED, e.message ?: LANE2_EPIPE_MESSAGE)
        } catch (e: Exception) {
            Log.e(tag, "batch stt failed: ${e.message}", e)
            fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "Whisper worker failed")
        } finally {
            try {
                largePromptPipe?.close()
            } catch (_: Exception) {
            }
            if (fd >= 0) {
                try {
                    ParcelFileDescriptor.adoptFd(fd).close()
                } catch (_: Exception) {
                }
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
