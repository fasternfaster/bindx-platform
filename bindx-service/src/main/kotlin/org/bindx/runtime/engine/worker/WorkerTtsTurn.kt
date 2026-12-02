package org.bindx.runtime.engine.worker

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import org.bindx.core.BindXError
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.audio.WavPcm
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
    private val onSpeechPendingChanged: (Boolean) -> Unit = {},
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
        val targetPriority = android.os.Process.THREAD_PRIORITY_URGENT_AUDIO
        try {
            android.os.Process.setThreadPriority(targetPriority)
        } catch (_: Exception) {
        }
        Log.i(
            tag,
            "TTS chunk #$chunkIndex (session=${sessionId.take(8)}) priority=URGENT_AUDIO (-19)",
        )
        var speechPendingSet = false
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
            if (request.executionMode == ExecutionMode.PRELOAD) {
                finishPreload(writer, outboundTokenPipe, events, spec, isPhonon, modelUri, modelId, coldVoice, started)
                writer = null
                return
            }
            onSpeechPendingChanged(true)
            speechPendingSet = true
            emit(events, InferenceStatus.GENERATING, spec, "", "", started)

            val audioDir = File(phonon().context.cacheDir, "tts_audio").apply { mkdirs() }
            val stem = request.requestId.take(40).replace(Regex("[^A-Za-z0-9_-]"), "_")
            val pcmFile = File(audioDir, "tts_$stem.pcm")
            val audioFile = File(audioDir, "tts_$stem.wav")
            val lane = Lane2WavStream(writer)
            var sampleRate = if (isPhonon) PhononTtsEngine.DEFAULT_SAMPLE_RATE else PiperTtsEngine.DEFAULT_SAMPLE_RATE
            // The synthesis call, less the ONNX session load inside it, is the generation time.
            val loadBefore = onnx().loadNanosTotal()
            var synthNanos = 0L
            try {
                FileOutputStream(pcmFile).use { pcmOut ->
                    val onPcm: (ByteArray) -> Unit = { pcm ->
                        if (isCancelled?.invoke() == true) {
                            throw kotlinx.coroutines.CancellationException("TTS cancelled")
                        }
                        if (pcm.isNotEmpty()) {
                            lane.start(sampleRate)
                            lane.push(pcm)
                            pcmOut.write(pcm)
                        }
                    }
                    if (isPhonon) {
                        val voicePrompt = request.systemPrompt?.takeIf { it.isNotBlank() }
                            ?: TtsOptionsPrefs.load(phonon().context, modelId).voicePrompt
                        val manifest = phonon().getOrLoadManifest(modelUri, modelId)
                        sampleRate = manifest.sampleRate
                        val synthStart = System.nanoTime()
                        phonon().synthesizePcm(
                            text = request.prompt,
                            config = manifest,
                            voiceName = voicePrompt,
                            isCancelled = isCancelled,
                            onPcmChunk = onPcm,
                        )
                        synthNanos = System.nanoTime() - synthStart
                    } else {
                        val speakable = PiperTtsEngine.sanitizeForSpeech(request.prompt)
                        if (speakable.isBlank()) {
                            throw PiperTtsEngine.MissingConfigException(
                                "TTS text empty after sanitizeForSpeech; refusing to synthesize.",
                            )
                        }
                        val config = piper().getOrLoadConfig(modelUri, modelId)
                        sampleRate = config.sampleRate
                        val synthStart = System.nanoTime()
                        piper().synthesizePcm(
                            text = speakable,
                            modelUri = modelUri,
                            modelId = modelId,
                            config = config,
                            onPcmChunk = onPcm,
                        )
                        synthNanos = System.nanoTime() - synthStart
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                pcmFile.delete()
                throw e
            } catch (e: PiperTtsEngine.MissingConfigException) {
                pcmFile.delete()
                fail(writer, events, BindXError.ERROR_NOT_FOUND, e.message ?: "Piper voice JSON sidecar is missing.")
                return
            } catch (e: IllegalStateException) {
                pcmFile.delete()
                onnx().invalidate(modelId, e.message ?: "IllegalStateException")
                warmModelId = null
                fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "TTS failed")
                return
            } catch (e: OutOfMemoryError) {
                pcmFile.delete()
                onnx().invalidate(modelId, "OOM")
                warmModelId = null
                fail(writer, events, BindXError.ERROR_INTERNAL, "TTS ran out of memory for '$modelId'.")
                return
            }
            if (lane.pcmBytes == 0L) {
                pcmFile.delete()
                fail(writer, events, BindXError.ERROR_INTERNAL, "TTS produced no audio for '$modelId'.")
                return
            }
            lane.finish()
            val loadMs = (onnx().loadNanosTotal() - loadBefore) / 1_000_000L
            val generationMs = ((synthNanos / 1_000_000L) - loadMs).coerceAtLeast(1L)
            warmModelId = modelId
            writeConcreteWav(pcmFile, audioFile, sampleRate)
            pcmFile.delete()
            val chunksWritten = lane.chunksWritten
            val promptTokens = (request.prompt.length / 4).coerceAtLeast(1)
            val completionTokens = (audioFile.length() / 1024L).toInt().coerceAtLeast(1)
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
                .put("audioBytes", audioFile.length())
                .put("promptTokens", promptTokens)
                .put("completionTokens", completionTokens)
                .put("modelId", modelId)
                .put("route", spec.displayName)
                .put("loadDurationMs", loadMs)
                .put("coldLoad", coldVoice)
                .put("generationMs", generationMs)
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
            if (speechPendingSet) {
                try {
                    onSpeechPendingChanged(false)
                } catch (_: Exception) {
                }
            }
            try {
                android.os.Process.setThreadPriority(originalPriority)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Resident ONNX session only. A preload must not synthesize, so the parking strip can show the
     * voice loaded without playing the warmup phrase Piper and Phonon would otherwise speak.
     */
    private fun finishPreload(
        writer: TokenPipeWriter,
        outboundTokenPipe: ParcelFileDescriptor?,
        events: WorkerTurnEvents,
        spec: WorkerLoadSpec,
        isPhonon: Boolean,
        modelUri: Uri?,
        modelId: String,
        coldVoice: Boolean,
        started: Long,
    ) {
        val loadBefore = onnx().loadNanosTotal()
        try {
            warmVoiceSession(isPhonon, modelUri, modelId)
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
        val loadMs = (onnx().loadNanosTotal() - loadBefore) / 1_000_000L
        Log.i(tag, "TEST_PRELOAD_TTS model=$modelId cold=$coldVoice loadMs=$loadMs")
        emit(events, InferenceStatus.IDLE, spec, "", "", started)
        writer.close()
        try {
            TokenPipeHelper.closePipe(outboundTokenPipe)
        } catch (_: Exception) {
        }
        val audit = JSONObject()
            .put("promptTokens", 0)
            .put("completionTokens", 0)
            .put("modelId", modelId)
            .put("route", spec.displayName)
            .put("loadDurationMs", loadMs)
            .put("coldLoad", coldVoice)
            .put("generationMs", 0)
            .toString()
        events.onFinished(0, 0, 1L, audit)
    }

    private fun warmVoiceSession(isPhonon: Boolean, modelUri: Uri?, modelId: String) {
        if (isPhonon) {
            phonon().warmSessions(modelUri, modelId)
            return
        }
        piper().getOrLoadConfig(modelUri, modelId)
        val session = if (modelUri != null) {
            onnx().getSession(modelId) ?: onnx().loadSessionFromUri(modelId, modelUri)
        } else {
            onnx().getSession(modelId)
        }
        if (session == null) {
            val cause = onnx().lastLoadError(modelId) ?: "session was not created"
            throw PiperTtsEngine.MissingConfigException(
                "Piper ONNX session not loaded for '$modelId': $cause (uri=$modelUri).",
            )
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

    /**
     * One WAV on Lane 2: a streaming header once, then PCM. Later chunks stay raw PCM so the
     * playground player does not treat a second RIFF header as audio.
     */
    private class Lane2WavStream(private val writer: TokenPipeWriter) {
        private var staged = ByteArray(0)
        private var started = false
        var chunksWritten: Int = 0
            private set
        var pcmBytes: Long = 0
            private set

        fun start(sampleRate: Int) {
            if (started) return
            writer.writeLane2("data:audio/wav;base64,")
            chunksWritten++
            started = true
            write(WavPcm.openEndedWavHeader(sampleRate))
        }

        fun push(pcm: ByteArray) {
            if (pcm.isEmpty()) return
            pcmBytes += pcm.size
            write(pcm)
        }

        fun finish() {
            if (staged.isEmpty()) return
            writer.writeLane2(Base64.encodeToString(staged, Base64.NO_WRAP))
            chunksWritten++
            staged = ByteArray(0)
        }

        private fun write(bytes: ByteArray) {
            val merged = if (staged.isEmpty()) bytes else staged + bytes
            val usable = merged.size - merged.size % 3
            if (usable > 0) {
                val slice = if (usable == merged.size) merged else merged.copyOf(usable)
                writer.writeLane2(Base64.encodeToString(slice, Base64.NO_WRAP or Base64.NO_PADDING))
                chunksWritten++
            }
            staged = if (usable == merged.size) ByteArray(0) else merged.copyOfRange(usable, merged.size)
        }
    }

    private fun writeConcreteWav(pcmFile: File, wavFile: File, sampleRate: Int) {
        val pcmBytes = pcmFile.length().coerceAtMost((Int.MAX_VALUE - 36).toLong()).toInt()
        FileOutputStream(wavFile).use { out ->
            out.write(WavPcm.wavHeader(pcmBytes, sampleRate, channels = 1, bitsPerSample = 16))
            pcmFile.inputStream().use { input ->
                val buf = ByteArray(65536)
                var left = pcmBytes
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, left))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
            }
        }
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
