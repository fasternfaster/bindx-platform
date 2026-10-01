package org.bindx.runtime.engine.worker

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import org.bindx.core.AudioChunk
import org.bindx.core.InferenceRequest
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback

/**
 * Private process entry for native inference. Slice 1 accepts the binder and
 * reports the worker pid. Engine instances stay in the daemon until a later slice.
 */
class InferenceWorkerService : Service() {
    private val binder =
        object : IInferenceWorker.Stub() {
            override fun executeInference(
                request: InferenceRequest?,
                outboundTokenPipe: ParcelFileDescriptor?,
                largePromptPipe: ParcelFileDescriptor?,
                callback: IInferenceWorkerCallback?,
            ) {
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

            override fun cancel(requestId: String?) {}

            override fun unloadActiveModel() {}

            override fun trimMemory(level: Int) {}

            override fun getWorkerPid(): Int = Process.myPid()
        }

    override fun onBind(intent: Intent?): IBinder = binder
}
