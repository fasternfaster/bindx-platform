package org.bindx.runtime.engine.worker

import android.net.Uri
import android.os.SharedMemory
import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.runtime.engine.LiteRtLiveSttEngine
import org.bindx.runtime.engine.LlamaLiveSttEngine
import org.bindx.runtime.engine.SherpaSttEngine
import org.bindx.runtime.engine.StreamingSttEngine
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.ManifestPackGrouper
import org.json.JSONObject

/**
 * Lane 4 speech-in sessions. The hub admits one session, owns the ring, and drives whichever
 * [StreamingSttEngine] the named folder runs on; a failed load calls [IInferenceWorkerCallback.onError]
 * and does not transcribe the utterance with Whisper.
 */
internal class WorkerAudioHub(
    private val context: android.content.Context,
    private val scope: CoroutineScope,
    private val engines: (java.io.File) -> StreamingSttEngine,
    private val modelRoots: List<File> = defaultModelRoots(context),
    private val favoriteModelId: () -> String? = { null },
    private val safEngines: (Uri) -> StreamingSttEngine = { engines(File("")) },
) {
    private val tag = "InferenceWorker"

    /** Where the model library lives; the same root the picker and the catalog use. */
    private companion object {
        const val MODEL_ROOT = "/sdcard/Documents/LLM Models"

        fun defaultModelRoots(context: android.content.Context): List<File> = listOfNotNull(
            File(MODEL_ROOT),
            runCatching { File(context.filesDir, "models") }.getOrNull(),
            runCatching { context.getExternalFilesDir(null)?.let { File(it, "models") } }.getOrNull(),
        )
    }

    private class Session(
        val request: InferenceRequest,
        val callback: IInferenceWorkerCallback,
        val audioBuffer: SharedMemory,
        val mapped: AudioRingMemoryHelper.MappedBuffer,
        val pointerChannel: Channel<Long>,
        val startedMs: Long,
        var workerReadOffset: Long = 0L,
        var job: Job? = null,
    )

    private val sessions = ConcurrentHashMap<String, Session>()

    fun start(request: InferenceRequest, audioBuffer: SharedMemory, callback: IInferenceWorkerCallback) {
        val id = request.requestId
        if (id.isNullOrBlank()) {
            try {
                callback.onError(BindXError.ERROR_INTERNAL, "Audio session is missing a request id.")
            } catch (_: Exception) {
            }
            AudioRingMemoryHelper.discard(audioBuffer)
            return
        }
        val mapped = try {
            AudioRingMemoryHelper.mapReadOnly(audioBuffer)
        } catch (e: Exception) {
            Log.e(tag, "Failed to map audioBuffer read-only: ${e.message}", e)
            try {
                callback.onError(BindXError.ERROR_INTERNAL, "Failed to map audio ring buffer")
            } catch (_: Exception) {
            }
            AudioRingMemoryHelper.discard(audioBuffer)
            return
        }
        val channel = Channel<Long>(capacity = Channel.UNLIMITED)
        val session = Session(request, callback, audioBuffer, mapped, channel, System.currentTimeMillis())
        sessions[id] = session
        session.job = scope.launch {
            runSession(session)
        }
    }

    fun advanceWritePointer(requestId: String?, bytesWritten: Long) {
        if (requestId == null) return
        val session = sessions[requestId]
        if (session == null) {
            Log.w(tag, "audio write pointer for unknown session: $requestId")
            return
        }
        val result = session.pointerChannel.trySend(bytesWritten)
        if (result.isFailure) {
            Log.w(tag, "audio write pointer dropped for $requestId")
        }
    }

    fun end(requestId: String?) {
        if (requestId == null) return
        sessions[requestId]?.pointerChannel?.close()
    }

    fun cancel(requestId: String?) {
        if (requestId == null) return
        val session = sessions.remove(requestId) ?: return
        cleanup(session)
    }

    fun cancelAll() {
        sessions.keys.toList().forEach { cancel(it) }
    }

    private fun cleanup(session: Session) {
        sessions.remove(session.request.requestId)
        session.pointerChannel.close()
        session.job?.cancel()
        try {
            session.mapped.close()
        } catch (_: Exception) {
        }
        AudioRingMemoryHelper.discard(session.audioBuffer)
    }

    private suspend fun runSession(session: Session) {
        val request = session.request
        val callback = session.callback
        var engine: StreamingSttEngine? = null
        try {
            runSessionBody(session, request, callback) { engine = it }
        } catch (_: CancellationException) {
            // The microphone closed. finally joins the native session before this coroutine ends.
        } catch (e: Exception) {
            Log.e(tag, "audio session failed: ${e.message}", e)
            try {
                callback.onError(BindXError.ERROR_INTERNAL, e.message ?: "STT streaming error")
            } catch (_: Exception) {
            }
        } finally {
            // Cancel joins the live thread. Dropping the engine without that leaves g_live.running set,
            // and the next microphone tap is refused until the process restarts.
            try {
                engine?.cancel()
            } catch (e: Exception) {
                Log.w(tag, "audio session cancel failed: ${e.message}")
            }
            cleanup(session)
        }
    }

    private suspend fun runSessionBody(
        session: Session,
        request: InferenceRequest,
        callback: IInferenceWorkerCallback,
        onEngine: (StreamingSttEngine) -> Unit,
    ) {
        val dir = resolveDir(request.preferredModelId)
        val safUri = if (dir == null) {
            listOfNotNull(request.preferredModelId, favoriteModelId())
                .firstOrNull {
                    it.startsWith("content://", ignoreCase = true) ||
                        it.startsWith("file://", ignoreCase = true) ||
                        it.endsWith(".litertlm", ignoreCase = true)
                }
                ?.let { raw ->
                    runCatching {
                        if (raw.startsWith("content://", ignoreCase = true) || raw.startsWith("file://", ignoreCase = true)) {
                            Uri.parse(raw)
                        } else {
                            Uri.fromFile(File(raw))
                        }
                    }.getOrNull()
                }
        } else {
            null
        }
        if (dir == null && safUri == null) {
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                "No valid streaming STT model found or model failed to load.",
            )
            return
        }
        status(callback, InferenceStatus.LOADING_WEIGHTS, request, System.currentTimeMillis() - session.startedMs)
        val engine = if (dir != null) engines(dir) else safEngines(safUri!!)
        onEngine(engine)
        val loaded = when {
            dir != null -> engine.load(dir.absolutePath)
            engine is SherpaSttEngine && safUri != null -> engine.loadFromUri(safUri, context)
            engine is LlamaLiveSttEngine && safUri != null -> engine.loadFromUri(safUri, context)
            engine is LiteRtLiveSttEngine && safUri != null -> engine.loadFromUri(safUri, context)
            else -> false
        }
        if (!loaded) {
            callback.onError(
                BindXError.ERROR_NOT_FOUND,
                engine.failureReason()
                    ?: "No valid streaming STT model found or model failed to load.",
            )
            return
        }
        engine.reset()
        // WARMING_UP fans out as IAudioStreamCallback.onReady — clients must wait before pushing PCM.
        status(callback, InferenceStatus.WARMING_UP, request, System.currentTimeMillis() - session.startedMs)
        Log.i(tag, "TEST_AUDIO_STREAM_READY: requestId=${request.requestId} modelDir=${dir?.absolutePath ?: safUri.toString()}")
        var bytes = 0L
        var lastPartial = ""
        var sawPartial = false
        for (bytesWritten in session.pointerChannel) {
            var available = (bytesWritten - session.workerReadOffset).toInt()
            if (available <= 0) continue
            if (available > AudioRingMemoryHelper.BUFFER_SIZE) {
                val skipped = available - AudioRingMemoryHelper.BUFFER_SIZE
                Log.w(
                    tag,
                    "Audio ring buffer overrun: skipping $skipped bytes " +
                        "(readOffset=${session.workerReadOffset} write=$bytesWritten capacity=${AudioRingMemoryHelper.BUFFER_SIZE})",
                )
                // Advance past overwritten samples; only the last BUFFER_SIZE bytes remain valid.
                session.workerReadOffset = bytesWritten - AudioRingMemoryHelper.BUFFER_SIZE
                available = AudioRingMemoryHelper.BUFFER_SIZE
            }
            // Samples must be 16-bit aligned
            val alignedBytes = available - (available % 2)
            if (alignedBytes <= 0) continue

            val (floats, newReadOffset) = AudioRingMemoryHelper.readCircularToFloats(
                buffer = session.mapped.byteBuffer,
                readOffset = session.workerReadOffset,
                length = alignedBytes,
            )
            session.workerReadOffset = newReadOffset
            bytes += alignedBytes
            engine.feedPcm(floats)
            val partial = engine.getPartial().trim()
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
        engine.inputFinished()
        val transcript = engine.getPartial().trim()
        val durationMs = (System.currentTimeMillis() - session.startedMs).coerceAtLeast(1L)
        val promptTokens = (bytes / 32000L).toInt().coerceAtLeast(1)
        val completionTokens = (transcript.length / 4).coerceAtLeast(1)
        val barge = request.systemPrompt?.contains("barge_confirm", ignoreCase = true) == true ||
            request.sessionId?.contains("barge_confirm", ignoreCase = true) == true
        val modelTag = dir?.name?.takeIf { it.isNotBlank() }
            ?: safUri?.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "streaming"
        val route = if (barge) {
            "${engine.routeName} · $modelTag [barge-confirm]"
        } else {
            "${engine.routeName} · $modelTag"
        }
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
    }

    internal fun resolveDir(preferredModelId: String?): File? {
        if (!preferredModelId.isNullOrBlank()) {
            // A request that names a pack gets that pack or a refusal - it never quietly falls back to a
            // default, which is how "the model is named on the request, so it is not the daemon's guess"
            // (SPEC STT-05.1) used to break: an installed Sherpa folder won against the pack you asked for.
            return resolveNamedDir(preferredModelId)
        }
        // Unnamed request: prefer the user's favorite streaming model if resolved, then scan modelRoots.
        favoriteModelId()?.takeIf { it.isNotBlank() }?.let { resolveNamedDir(it) }?.let { return it }
        for (root in modelRoots) {
            if (!root.isDirectory) continue
            val top = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase(Locale.US) } ?: continue
            top.firstOrNull { isStreamingSttFolder(it) }?.let { return it }
            for (sub in top) {
                val nested = sub.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase(Locale.US) } ?: continue
                nested.firstOrNull { isStreamingSttFolder(it) }?.let { return it }
            }
        }
        return null
    }

    private fun resolveNamedDir(modelId: String): File? {
        // A client may name it four ways: catalog id (the weights file's base name), a folder name, a
        // path, or the catalog's own content:// or file:// URI.
        val named = LiveSpeechIn.decodeUriToPath(modelId) ?: modelId.removePrefix("file://")
        val direct = buildList {
            add(File(named))
            modelRoots.forEach { root -> add(File(root, named)) }
        }
        direct.firstOrNull { isStreamingSttFolder(it) }?.let { return it }
        direct.mapNotNull { it.parentFile }
            .firstOrNull { parent -> parent !in modelRoots && isStreamingSttFolder(parent) }
            ?.let { return it }
        for (root in modelRoots) {
            findPackFolderNamed("$named.gguf", root)?.let { return it }
            findStreamingFolderById(modelId, root)?.let { return it }
        }
        return null
    }

    private fun findStreamingFolderById(modelId: String, root: File): File? {
        if (!root.isDirectory) return null
        val top = root.listFiles()?.filter { it.isDirectory } ?: return null
        for (dir in top + top.flatMap { it.listFiles()?.filter { sub -> sub.isDirectory }.orEmpty() }) {
            if (isStreamingSttFolder(dir) &&
                ManifestPackGrouper.readManifestId(dir).equals(modelId, ignoreCase = true)
            ) {
                return dir
            }
        }
        return null
    }

    /** The folder holding [wanted], searched to a depth that covers <root>/<vendor>/<pack>/ and <root>/<pack>/. */
    private fun findPackFolderNamed(wanted: String, root: File): File? {
        if (!root.isDirectory) return null
        val top = root.listFiles()?.toList() ?: emptyList()
        for (dir in listOf(root) + top + top.flatMap { it.listFiles()?.toList() ?: emptyList() }) {
            if (dir.isDirectory && File(dir, wanted).isFile) return dir
        }
        return null
    }

    /**
     * A folder this lane can run speech in from: a canonical `bindx.json` Sherpa-ONNX bundle,
     * or a pack whose own headers declare a streaming audio encoder (SPEC STT-05.2).
     */
    private fun isStreamingSttFolder(folder: File): Boolean =
        folder.isDirectory && (ManifestPackGrouper.isSherpaPack(folder) || LiveSpeechIn.isLive(folder))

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
