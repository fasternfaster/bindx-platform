package org.bindx.runtime.engine.worker

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.ExecutionMode
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EpContextUNetResidency
import org.bindx.runtime.engine.LiteRtLiveSttEngine
import org.bindx.runtime.engine.LlamaLiveSttEngine
import org.bindx.runtime.engine.OnnxEngine
import org.bindx.runtime.engine.PhononTtsEngine
import org.bindx.runtime.engine.PiperTtsEngine
import org.bindx.runtime.engine.SherpaSttEngine
import org.bindx.runtime.engine.WhisperEngine
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.storage.LiveSpeechIn

/**
 * Native execution for `:inference_worker`.
 * Text, vision, Sherpa, Whisper, Piper, and image diffusion are constructed here.
 */
class InferenceWorkerService : Service() {
    private val tag = "InferenceWorker"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val releaseGate = WorkerReleaseGate { kind -> releaseNow(kind) }
    private val textTurnMutex = Mutex()
    private var engines: CompositeInferenceEngine? = null
    private var textTurn: WorkerTextTurn? = null
    private var sherpaEngine: SherpaSttEngine? = null
    private var whisperEngine: WhisperEngine? = null
    private var onnxEngine: OnnxEngine? = null
    private var piperEngine: PiperTtsEngine? = null
    private var phononEngine: PhononTtsEngine? = null
    private var ttsTurn: WorkerTtsTurn? = null
    private var batchStt: WorkerBatchSttTurn? = null
    private var imageTurn: WorkerImageTurn? = null
    private var audioHub: WorkerAudioHub? = null
    private var diagnostics: WorkerDiagnostics? = null

    @Synchronized
    private fun sharedEngines(): CompositeInferenceEngine {
        val existing = engines
        if (existing != null) return existing
        return CompositeInferenceEngine(applicationContext).also { engines = it }
    }

    @Synchronized
    private fun turn(): WorkerTextTurn {
        val existing = textTurn
        if (existing != null) return existing
        val created = WorkerTextTurn(applicationContext, engines = { sharedEngines() })
        textTurn = created
        return created
    }

    @Synchronized
    private fun sherpa(): SherpaSttEngine = sherpaEngine ?: SherpaSttEngine().also { sherpaEngine = it }

    @Synchronized
    private fun whisper(): WhisperEngine = whisperEngine ?: WhisperEngine().also { whisperEngine = it }

    @Synchronized
    private fun onnx(): OnnxEngine = onnxEngine ?: OnnxEngine(applicationContext).also { onnxEngine = it }

    @Synchronized
    private fun piper(): PiperTtsEngine = piperEngine ?: PiperTtsEngine(applicationContext, onnx()).also { piperEngine = it }

    @Synchronized
    private fun phonon(): PhononTtsEngine = phononEngine ?: PhononTtsEngine(applicationContext, onnx()).also { phononEngine = it }

    @Synchronized
    private fun tts(): WorkerTtsTurn = ttsTurn ?: WorkerTtsTurn(
        piper = { piper() },
        phonon = { phonon() },
        onnx = { onnx() },
        onSpeechPendingChanged = { pending -> engines?.llamaEngine?.setSpeechPending(pending) },
    ).also { ttsTurn = it }

    @Synchronized
    private fun batch(): WorkerBatchSttTurn = batchStt ?: WorkerBatchSttTurn(applicationContext, whisper = { whisper() }, sherpa = { sherpa() }).also { batchStt = it }

    @Synchronized
    private fun image(): WorkerImageTurn = imageTurn ?: WorkerImageTurn(
        applicationContext,
        qnn = { sharedEngines().qnnEngine },
    ).also { imageTurn = it }

    @Synchronized
    private fun audio(): WorkerAudioHub = audioHub ?: WorkerAudioHub(
        applicationContext,
        scope,
        engines = { dir ->
            // The pack decides the engine (SPEC STT-05.2); the ring, the queue and the phases do not change.
            if (LiveSpeechIn.isLive(dir)) LlamaLiveSttEngine(sharedEngines().llamaEngine) else sherpa()
        },
        safEngines = { uri ->
            if (LiveSpeechIn.isLiteRtAudio(applicationContext, uri)) {
                LiteRtLiveSttEngine(sharedEngines().liteRtLlmEngine, applicationContext)
            } else {
                val accessor = org.bindx.runtime.storage.SafPackAccessor.fromUri(applicationContext, uri)
                if (LiveSpeechIn.isLive(accessor)) LlamaLiveSttEngine(sharedEngines().llamaEngine) else sherpa()
            }
        },
    ).also { audioHub = it }

    @Synchronized
    private fun probes(): WorkerDiagnostics = diagnostics ?: WorkerDiagnostics(
        applicationContext,
        piper = { piper() },
        whisper = { whisper() },
        sherpa = { sherpa() },
        llama = { engines?.llamaEngine },
    ).also { diagnostics = it }

    private fun eventsFor(callback: IInferenceWorkerCallback, peak: WorkerPeakRss? = null) = object : WorkerTurnEvents {
        override fun onStatus(code: Int, detail: String, elapsedMs: Long) {
            try {
                callback.onStatusUpdate(code, detail, elapsedMs)
            } catch (_: Exception) {
            }
        }

        override fun onError(code: Int, message: String) {
            try {
                callback.onError(code, message)
            } catch (_: Exception) {
            }
        }

        override fun onFinished(chunksWritten: Int, promptTokens: Int, durationMs: Long, auditJson: String) {
            try {
                callback.onExecutionFinished(chunksWritten, promptTokens, durationMs, peak?.stamp(auditJson) ?: auditJson)
            } catch (_: Exception) {
            }
        }

        override fun onDiffusionProgress(progress: DiffusionProgress) {
            try {
                callback.onDiffusionProgress(progress)
            } catch (_: Exception) {
            }
        }

        override fun onDiffusionPreview(preview: DiffusionPreview) {
            try {
                callback.onDiffusionPreview(preview)
            } catch (_: Exception) {
            }
        }

        override fun onImageGenerated(image: GeneratedImage) {
            try {
                callback.onImageGenerated(image)
            } catch (_: Exception) {
            }
        }

        override fun onContextTokens(contextTokens: Int) {
            try {
                callback.onContextTokens(contextTokens)
            } catch (_: Exception) {
            }
        }

        override fun onPrefill(promptTokens: Int, prefillMs: Long) {
            try {
                callback.onPrefill(promptTokens, prefillMs)
            } catch (_: Exception) {
            }
        }

        override fun onAudioChunk(pcm: ByteArray, sampleRate: Int) {
            try {
                callback.onAudioChunk(pcm, sampleRate)
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseText() {
        textTurn?.unload()
        try {
            engines?.unload()
        } catch (e: Exception) {
            Log.w(tag, "text unload skipped: ${e.message}")
        }
    }

    private fun releaseTts() {
        ttsTurn?.unload()
    }

    private fun releaseStt() {
        audioHub?.cancelAll()
        batchStt?.unload()
        try {
            sherpaEngine?.unload()
        } catch (e: Exception) {
            Log.w(tag, "sherpa unload skipped: ${e.message}")
        }
        try {
            whisperEngine?.unload()
        } catch (e: Exception) {
            Log.w(tag, "whisper unload skipped: ${e.message}")
        }
    }

    private fun releaseImage() {
        try {
            EpContextUNetResidency.evict("image release")
        } catch (e: Exception) {
            Log.w(tag, "unet warm release skipped: ${e.message}")
        }
        try {
            engines?.qnnEngine?.unloadDiffusionModel()
        } catch (e: Exception) {
            Log.w(tag, "diffusion unload skipped: ${e.message}")
        }
    }

    private fun releaseNow(kind: String) {
        when (kind) {
            "TEXT" -> releaseText()
            "TTS" -> releaseTts()
            "STT" -> releaseStt()
            "IMAGE" -> releaseImage()
            "ALL" -> releaseAll()
        }
    }

    private fun requestRelease(kind: String) {
        if (!releaseGate.request(kind)) Log.i(tag, "release $kind deferred until the running job ends")
    }

    private fun releaseAll() {
        releaseText()
        releaseTts()
        releaseStt()
        releaseImage()
    }

    private val binder = object : IInferenceWorker.Stub() {
        override fun executeInference(
            request: InferenceRequest?,
            outboundTokenPipe: ParcelFileDescriptor?,
            largePromptPipe: ParcelFileDescriptor?,
            callback: IInferenceWorkerCallback?,
            loadSpecJson: String?,
        ) {
            if (request == null || callback == null) {
                Log.e(tag, "executeInference missing request or callback")
                return
            }
            val spec = try {
                WorkerLoadSpec.fromJson(loadSpecJson.orEmpty())
            } catch (e: Exception) {
                Log.e(tag, "load spec rejected: ${e.message}")
                callback.onError(BindXError.ERROR_INTERNAL, "Worker load spec was rejected: ${e.message}")
                return
            }
            WorkerSignalMask.install()
            val startedAt = System.currentTimeMillis()
            val detail = InferenceStatusDetail.encode(
                modality = spec.modality.ifBlank { request.modality },
                modelId = spec.modelId,
                swapFrom = spec.swapFrom,
                swapTo = spec.swapTo,
            )
            val peak = WorkerPeakRss()
            val events = WorkerAliveGate(eventsFor(callback, peak), detail, startedAt)
            val modality = request.modality
            releaseGate.jobStarted()
            val job = scope.launch {
                try {
                    when {
                        Modality.isImageRequest(modality) -> {
                            peak.begin()
                            image().run(request, outboundTokenPipe, spec, events)
                        }

                        // LFM3 speech-out uses the resident GGUF. Idle text runs the full turn under the mutex.
                        // A text reply already on that model speaks without the mutex, so speech can wait
                        // on the native lock and the reply can yield. A different GGUF still waits, then loads.
                        modality.equals(Modality.TTS, ignoreCase = true) && spec.format.equals("GGUF", ignoreCase = true) -> {
                            val text = turn()
                            if (textTurnMutex.tryLock()) {
                                try {
                                    peak.begin()
                                    text.run(request, outboundTokenPipe, largePromptPipe, spec, events, isCancelled = { !isActive })
                                } finally {
                                    textTurnMutex.unlock()
                                }
                            } else if (text.canSpeakDuringText(spec)) {
                                peak.begin()
                                text.speakDuringText(
                                    request,
                                    outboundTokenPipe,
                                    largePromptPipe,
                                    spec,
                                    events,
                                    isCancelled = { !isActive },
                                )
                            } else {
                                Log.i(tag, "LFM3_TURN speech waits on text mutex reason=${text.overlapBlockReason(spec)}")
                                textTurnMutex.withLock {
                                    peak.begin()
                                    text.run(request, outboundTokenPipe, largePromptPipe, spec, events, isCancelled = { !isActive })
                                }
                            }
                        }

                        modality.equals(Modality.TTS, ignoreCase = true) -> {
                            peak.begin()
                            tts().run(request, outboundTokenPipe, spec, events, isCancelled = { !isActive })
                        }

                        modality.equals(Modality.STT, ignoreCase = true) &&
                            request.executionMode == ExecutionMode.PRELOAD -> textTurnMutex.withLock {
                            peak.begin()
                            turn().run(
                                request,
                                outboundTokenPipe,
                                largePromptPipe,
                                spec,
                                events,
                                isCancelled = { !isActive },
                            )
                        }

                        modality.equals(Modality.STT, ignoreCase = true) -> {
                            peak.begin()
                            batch().run(request, outboundTokenPipe, largePromptPipe, spec, events)
                        }

                        else -> textTurnMutex.withLock {
                            peak.begin()
                            turn().run(
                                request,
                                outboundTokenPipe,
                                largePromptPipe,
                                spec,
                                events,
                                isCancelled = { !isActive },
                            )
                        }
                    }
                } finally {
                    events.close()
                    jobs.remove(request.requestId)
                    releaseGate.jobFinished()
                }
            }
            jobs[request.requestId] = job
        }

        override fun startAudioSession(
            request: InferenceRequest?,
            audioBuffer: SharedMemory?,
            callback: IInferenceWorkerCallback?,
        ) {
            if (request == null || audioBuffer == null || callback == null) {
                Log.e(tag, "startAudioSession missing request, audioBuffer or callback")
                return
            }
            audio().start(request, audioBuffer, callback)
        }

        override fun advanceAudioWritePointer(requestId: String?, bytesWritten: Long) {
            audio().advanceWritePointer(requestId, bytesWritten)
        }

        override fun endAudioSession(requestId: String?) {
            audio().end(requestId)
        }

        override fun cancel(requestId: String?) {
            if (requestId == null) return
            jobs.remove(requestId)?.cancel()
            audioHub?.cancel(requestId)
        }

        override fun runDiagnostic(probeType: String?, args: Bundle?): String = probes().run(probeType, args)

        override fun unloadResident(kind: String?) {
            when (val k = kind?.uppercase()) {
                "TEXT", "TTS", "STT", "IMAGE", "ALL" -> {
                    Log.i(tag, "unloadResident kind=$k")
                    requestRelease(k)
                }

                else -> Log.w(tag, "unloadResident ignored kind=$kind")
            }
        }

        override fun unloadActiveModel() {
            requestRelease("TEXT")
        }

        override fun trimMemory(level: Int) {
            if (org.bindx.runtime.engine.MemoryPressure.releasesOnTrim(level)) requestRelease("ALL")
        }

        override fun getWorkerPid(): Int = Process.myPid()

        override fun countContextSuffix(text: String?): Int {
            val body = text ?: return -1
            if (body.isEmpty()) return 0
            val llama = engines?.llamaEngine ?: return -1
            return llama.countTokens(body)
        }

        override fun templateSupportsTools(): Int {
            val llama = engines?.llamaEngine ?: return -1
            return llama.templateSupportsTools()
        }

        override fun reportSpeechPace(queuedAudioMs: Int, unsentChars: Int) {
            engines?.llamaEngine?.setSpeechPace(queuedAudioMs, unsentChars)
        }

        override fun getResidentContextsJson(): String = engines?.llamaEngine?.residentContextsJson() ?: "{}"

        override fun releaseAuxiliaryContexts(): Long = engines?.llamaEngine?.releaseAuxiliaryContexts() ?: 0L
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        releaseAll()
        super.onDestroy()
    }
}
