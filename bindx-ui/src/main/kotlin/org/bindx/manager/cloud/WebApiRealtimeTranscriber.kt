package org.bindx.manager.cloud

import android.os.SharedMemory
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.json.JSONObject

/**
 * One live speech-in socket: PCM16 from the Lane 4 ring goes out as
 * `input_audio_buffer.append`, and the accumulated transcript comes back as partials.
 * Spoke sends 16 kHz. A session that announces another rate fails before the microphone opens.
 */
internal class WebApiRealtimeTranscriber(
    private val client: OkHttpClient,
    private val modelId: String,
    private val callback: IAudioStreamCallback,
    private val scope: CoroutineScope,
    private val onClosed: () -> Unit,
) {
    private val events = WebApiRealtimeEvents()
    private val pointers = Channel<Long>(Channel.UNLIMITED)
    private val done = CompletableDeferred<String>()
    private val released = AtomicBoolean(false)
    private var socket: WebSocket? = null
    private var mapped: AudioRingMemoryHelper.MappedBuffer? = null
    private var memory: SharedMemory? = null
    private var pumpJob: Job? = null

    @Volatile private var ready = false
    @Volatile private var closed = false
    @Volatile private var ending = false

    fun open(url: String, apiKey: String?): SharedMemory {
        val region = AudioRingMemoryHelper.createRegion()
        memory = region
        mapped = AudioRingMemoryHelper.mapReadWrite(region)
        val builder = Request.Builder().url(url)
        if (!apiKey.isNullOrBlank()) builder.addHeader("Authorization", "Bearer $apiKey")
        socket = client.newWebSocket(builder.build(), listener)
        pumpJob = scope.launch { pump() }
        return region
    }

    fun advance(bytesWritten: Long) {
        if (!ready || closed) return
        pointers.trySend(bytesWritten)
    }

    fun end() {
        scope.launch {
            pointers.close()
            pumpJob?.join()
            if (closed) return@launch
            ending = true
            val sent = try {
                socket?.send("""{"type":"input_audio_buffer.commit","final":true}""") == true
            } catch (_: Exception) {
                false
            }
            if (!sent) {
                finish(events.transcript())
                return@launch
            }
            val text = try {
                withTimeoutOrNull(FINAL_WAIT_MS) { done.await() } ?: events.transcript()
            } catch (_: Exception) {
                return@launch
            }
            finish(text)
        }
    }

    fun cancel() {
        if (closed) return
        closed = true
        pointers.close()
        pumpJob?.cancel()
        try {
            socket?.cancel()
        } catch (_: Exception) {
        }
        release()
    }

    private suspend fun pump() {
        val map = mapped ?: return
        var read = 0L
        for (written in pointers) {
            if (closed) break
            var available = (written - read).toInt()
            if (available <= 0) continue
            if (available > AudioRingMemoryHelper.BUFFER_SIZE) {
                read = written - AudioRingMemoryHelper.BUFFER_SIZE.toLong()
                available = AudioRingMemoryHelper.BUFFER_SIZE
            }
            val pcm = ByteArray(available)
            AudioRingMemoryHelper.readCircular(
                buffer = map.byteBuffer,
                dest = pcm,
                destOffset = 0,
                length = available,
                readOffset = read,
            )
            read = written
            val payload = JSONObject()
                .put("type", "input_audio_buffer.append")
                .put("audio", Base64.getEncoder().encodeToString(pcm))
                .toString()
            val sent = try {
                socket?.send(payload) == true
            } catch (_: Exception) {
                false
            }
            if (!sent) break
        }
    }

    private fun finish(text: String) {
        if (closed) return
        closed = true
        try {
            callback.onFinalTranscript(text)
        } catch (_: Exception) {
        }
        try {
            socket?.close(1000, "end")
        } catch (_: Exception) {
        }
        release()
    }

    private fun fail(code: Int, message: String) {
        if (closed) {
            if (!done.isCompleted) done.complete(events.transcript())
            return
        }
        closed = true
        pointers.close()
        if (!done.isCompleted) done.completeExceptionally(IllegalStateException(message))
        try {
            callback.onError(code, message)
        } catch (_: Exception) {
        }
        try {
            socket?.cancel()
        } catch (_: Exception) {
        }
        release()
    }

    private fun release() {
        if (!released.compareAndSet(false, true)) return
        try {
            mapped?.close()
        } catch (_: Exception) {
        }
        memory?.let { runCatching { AudioRingMemoryHelper.discard(it) } }
        onClosed()
    }

    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closed) return
            when (val effect = events.apply(text)) {
                is WebApiRealtimeEvents.Effect.Session -> {
                    if (effect.sampleRate != WebApiTranscription.SAMPLE_RATE) {
                        fail(
                            BindXError.ERROR_BAD_REQUEST,
                            "Web API live speech-in announced ${effect.sampleRate} Hz; " +
                                "Spoke sends ${WebApiTranscription.SAMPLE_RATE} Hz PCM.",
                        )
                        return
                    }
                    ready = true
                    val detail = InferenceStatusDetail.encode(
                        modality = Modality.STT,
                        modelId = modelId,
                        swapFrom = "",
                        swapTo = "",
                    )
                    try {
                        callback.onStatusUpdate(InferenceStatus.WARMING_UP, detail, 0L)
                        callback.onReady()
                    } catch (_: Exception) {
                    }
                }

                is WebApiRealtimeEvents.Effect.Transcript -> {
                    if (effect.text.isNotBlank()) {
                        try {
                            callback.onPartialToken(effect.text)
                        } catch (_: Exception) {
                        }
                    }
                    if (ending && !done.isCompleted) done.complete(effect.text)
                }

                is WebApiRealtimeEvents.Effect.Failed -> fail(BindXError.ERROR_INTERNAL, effect.message)

                WebApiRealtimeEvents.Effect.Ignore -> Unit
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (!done.isCompleted) done.complete(events.transcript())
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!done.isCompleted) done.complete(events.transcript())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code ?: BindXError.ERROR_INTERNAL
            val message = t.message ?: "Web API live speech-in connection failed."
            fail(code, message)
        }
    }

    private companion object {
        const val FINAL_WAIT_MS = 8_000L
    }
}
