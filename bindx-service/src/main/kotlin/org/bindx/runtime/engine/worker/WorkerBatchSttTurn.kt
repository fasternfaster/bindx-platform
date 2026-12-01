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
import org.bindx.runtime.engine.SherpaSttEngine
import org.bindx.runtime.engine.WhisperEngine
import org.bindx.runtime.service.LargePromptFrame
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.ManifestPackGrouper
import org.bindx.runtime.storage.SafModelLoader
import org.json.JSONObject

/**
 * Batch STT transcription inside `:inference_worker`.
 * Handles both Whisper (whisper.cpp) and Sherpa-ONNX streaming/batch models for audio file and snippet turns.
 * Lane 4 continuous streaming stays on WorkerAudioHub.
 */
internal class WorkerBatchSttTurn(
    private val context: android.content.Context,
    private val whisper: () -> WhisperEngine,
    private val sherpa: () -> SherpaSttEngine = { SherpaSttEngine() },
) {
    private val tag = "InferenceWorker"
    private var opened = false
    private var residentSherpaDir: String? = null

    fun unload() {
        if (!opened) return
        try {
            whisper().unload()
        } catch (e: Exception) {
            Log.w(tag, "whisper unload skipped: ${e.message}")
        }
        try {
            sherpa().unload()
            residentSherpaDir = null
        } catch (e: Exception) {
            Log.w(tag, "sherpa unload skipped: ${e.message}")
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

            val resolvedSherpaDir = resolveSherpaDir(spec)
            val isSafSherpa = spec.modelUri.startsWith("content://", ignoreCase = true) &&
                ManifestPackGrouper.isSherpaPack(
                    org.bindx.runtime.storage.SafPackAccessor.fromUri(context, Uri.parse(spec.modelUri)),
                )
            val isSherpa = spec.format.equals("SHERPA", ignoreCase = true) || resolvedSherpaDir != null || isSafSherpa

            val transcript: String
            val cold: Boolean
            var loadDurationMs = 0L
            // The transcribe call (encoder and decoder) after the model is resident.
            var generationMs = 0L

            if (isSherpa) {
                val dir = resolvedSherpaDir?.takeIf { ManifestPackGrouper.isSherpaPack(it) }
                val safUri = if (dir == null && spec.modelUri.isNotBlank()) {
                    runCatching { Uri.parse(spec.modelUri) }.getOrNull()
                } else {
                    null
                }
                if (dir == null && safUri == null) {
                    fail(writer, events, BindXError.ERROR_NOT_FOUND, "No valid Sherpa-ONNX STT model directory found for ${spec.modelId}.")
                    writer = null
                    return
                }
                val sherpaKey = dir?.absolutePath ?: safUri.toString()
                cold = !sherpa().isResident() || residentSherpaDir != sherpaKey
                if (cold) {
                    emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started)
                    val loadStart = System.currentTimeMillis()
                    val loaded = if (dir != null) {
                        sherpa().loadFromDir(dir.absolutePath, numThreads = spec.nThreads.coerceAtLeast(1))
                    } else {
                        sherpa().loadFromUri(safUri!!, context, numThreads = spec.nThreads.coerceAtLeast(1))
                    }
                    loadDurationMs = System.currentTimeMillis() - loadStart
                    if (!loaded) {
                        fail(writer, events, BindXError.ERROR_INTERNAL, "Failed to load Sherpa-ONNX model ${spec.modelId} from $sherpaKey.")
                        writer = null
                        return
                    }
                    residentSherpaDir = sherpaKey
                    emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
                }
                sherpa().reset()
                emit(events, InferenceStatus.GENERATING, spec, "", "", started)
                val genStart = System.nanoTime()
                sherpa().feedPcm(pcm.samples)
                sherpa().inputFinished()
                val result = sherpa().getPartial().trim()
                generationMs = ((System.nanoTime() - genStart) / 1_000_000L).coerceAtLeast(1L)
                sherpa().reset()
                if (result.isBlank()) {
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Sherpa-ONNX produced an empty transcript.")
                    writer = null
                    return
                }
                transcript = result
            } else {
                cold = !whisper().isResident(spec.modelId)
                if (cold) {
                    emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started)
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
                    val loadStart = System.currentTimeMillis()
                    val loaded = whisper().load(filePath, fd, spec.modelId)
                    loadDurationMs = System.currentTimeMillis() - loadStart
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
                    emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
                }
                emit(events, InferenceStatus.GENERATING, spec, "", "", started)
                val genStart = System.nanoTime()
                val result = whisper().transcribe(pcm.samples, spec.nThreads)
                generationMs = ((System.nanoTime() - genStart) / 1_000_000L).coerceAtLeast(1L)
                if (result.isNullOrBlank()) {
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Whisper produced an empty transcript.")
                    writer = null
                    return
                }
                transcript = result
            }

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
                .put("coldLoad", cold)
                .put("loadDurationMs", loadDurationMs)
                .put("generationMs", generationMs)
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
            fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "STT worker failed")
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

    private fun resolveSherpaDir(spec: WorkerLoadSpec): File? {
        val candidates = mutableListOf<File>()
        val decodedUri = LiveSpeechIn.decodeUriToPath(spec.modelUri)
        if (!decodedUri.isNullOrBlank()) {
            val f = File(decodedUri)
            candidates.add(if (f.isFile) f.parentFile ?: f else f)
        }
        val uri = try {
            Uri.parse(spec.modelUri)
        } catch (_: Exception) {
            null
        }
        val path = if (uri?.scheme == "file") uri.path else spec.modelUri
        if (!path.isNullOrBlank()) {
            val f = File(path)
            candidates.add(if (f.isFile) f.parentFile ?: f else f)
        }
        val roots = listOfNotNull(
            File("/sdcard/Documents/LLM Models"),
            runCatching { File(context.filesDir, "models") }.getOrNull(),
            runCatching { context.getExternalFilesDir(null)?.let { File(it, "models") } }.getOrNull(),
        )
        if (spec.modelId.isNotBlank()) {
            val f = File(spec.modelId)
            candidates.add(if (f.isFile) f.parentFile ?: f else f)
            roots.forEach { root -> candidates.add(File(root, spec.modelId)) }
        }
        candidates.firstOrNull { ManifestPackGrouper.isSherpaPack(it) }?.let { return it }
        if (spec.modelId.isNotBlank()) {
            for (root in roots) {
                if (!root.isDirectory) continue
                val top = root.listFiles()?.filter { it.isDirectory }.orEmpty()
                for (dir in top + top.flatMap { it.listFiles()?.filter { sub -> sub.isDirectory }.orEmpty() }) {
                    if (ManifestPackGrouper.isSherpaPack(dir) &&
                        ManifestPackGrouper.readManifestId(dir).equals(spec.modelId, ignoreCase = true)
                    ) {
                        return dir
                    }
                }
            }
        }
        return null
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
