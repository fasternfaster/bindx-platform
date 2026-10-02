package org.bindx.runtime.engine.worker

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bindx.core.AudioChunk
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback

/**
 * Text and vision execution for `:inference_worker`.
 * Native llama.cpp, LiteRT-LM, and QNN are constructed here, not in the daemon.
 * Audio and image sessions stay empty until a later slice.
 */
class InferenceWorkerService : Service() {
    private val tag = "InferenceWorker"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private var engines: CompositeInferenceEngine? = null
    private var textTurn: WorkerTextTurn? = null

    @Synchronized
    private fun turn(): WorkerTextTurn {
        val existing = textTurn
        if (existing != null) return existing
        val created = WorkerTextTurn(applicationContext, engines = { sharedEngines() })
        textTurn = created
        return created
    }

    @Synchronized
    private fun sharedEngines(): CompositeInferenceEngine {
        val existing = engines
        if (existing != null) return existing
        return CompositeInferenceEngine(applicationContext).also { engines = it }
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
            val events = object : WorkerTurnEvents {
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

                override fun onFinished(
                    chunksWritten: Int,
                    promptTokens: Int,
                    durationMs: Long,
                    auditJson: String,
                ) {
                    try {
                        callback.onExecutionFinished(chunksWritten, promptTokens, durationMs, auditJson)
                    } catch (_: Exception) {
                    }
                }
            }
            val job = scope.launch {
                try {
                    turn().run(request, outboundTokenPipe, largePromptPipe, spec, events)
                } finally {
                    jobs.remove(request.requestId)
                }
            }
            jobs[request.requestId] = job
        }

        override fun startAudioSession(
            request: InferenceRequest?,
            callback: IInferenceWorkerCallback?,
        ) {
        }

        override fun pushAudioChunk(
            requestId: String?,
            chunk: AudioChunk?,
        ) {
        }

        override fun endAudioSession(requestId: String?) {}

        override fun cancel(requestId: String?) {
            if (requestId != null) jobs.remove(requestId)?.cancel()
        }

        override fun unloadActiveModel() {
            textTurn?.unload()
        }

        override fun trimMemory(level: Int) {
            if (level >= TRIM_MEMORY_RUNNING_LOW) textTurn?.unload()
        }

        override fun getWorkerPid(): Int = Process.myPid()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        textTurn?.unload()
        super.onDestroy()
    }

    private companion object {
        const val TRIM_MEMORY_RUNNING_LOW = 10
    }
}
