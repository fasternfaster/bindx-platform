package org.bindx.runtime.engine

import android.util.Log
import java.io.File
import org.bindx.runtime.storage.Lfm3Family
import org.bindx.runtime.storage.LiveSpeechIn

/**
 * Lane 4 live speech-in from a model that also chats (SPEC STT-05.1, capability rule [`STT-05.2`](../../../../docs/spec/SPEC_STT.md)).
 *
 * The pack is an LFM3 GGUF plus its projector: the same weights the conversation is running on, recognising
 * while the microphone is still open. This class owns no weights and no context - it asks [LlamaEngine.ensureResident]
 * for the pack, and the native side holds the stream, its own small context and the thread.
 *
 * The two failure events are different on purpose (SPEC STT-05.2). A load that fails before any partial is a
 * refusal, and [failureReason] says which of the four answers came back. A failure after a partial has reached
 * the composer is not a refusal: the text the user already read stays, and the reason rides along separately.
 */
class LlamaLiveSttEngine(private val llama: LlamaEngine) : StreamingSttEngine {
    override val routeName: String = "Llama Live Streaming STT"

    private var started = false
    private var reason: String? = null

    /** The utterance once the stream is closed. [getPartial] keeps serving it, because Lane 4 reads the final
     *  transcript off the same call it read partials from and the session is already over by then. */
    private var closedText: String? = null

    /** Why the engine refused, or why it stopped. Null when nothing went wrong. */
    override fun failureReason(): String? = reason

    override fun load(modelDir: String): Boolean {
        reason = null
        val dir = File(modelDir)
        closedText = null
        val weights = LiveSpeechIn.weightsFile(dir)
        val projector = LiveSpeechIn.projectorFile(dir)
        if (weights == null || projector == null) {
            reason = "${dir.name} has no weights and projector pair to run live speech-in on"
            return false
        }
        when (llama.ensureResident(weights, projector)) {
            LlamaEngine.ResidentOutcome.RESIDENT, LlamaEngine.ResidentOutcome.LOADED_NOW -> Unit

            LlamaEngine.ResidentOutcome.FAILED -> {
                reason = llama.lastLoadError ?: "${dir.name} did not load"
                return false
            }
        }
        started = llama.startLiveAsr(Lfm3Family.LIVE_ASR_PROMPT)
        if (!started) {
            reason = llama.liveAsrError().ifBlank {
                "${dir.name} has no streaming audio encoder on this projector"
            }
            Log.e(TAG, "LIVE_ASR_START refused: $reason")
        } else {
            Log.i(TAG, "LIVE_ASR_START ${dir.name}")
        }
        return started
    }

    /** Scoped-storage equivalent of [load] for SAF `content://` packs. */
    fun loadFromUri(uri: android.net.Uri, context: android.content.Context): Boolean {
        reason = null
        closedText = null
        val accessor = org.bindx.runtime.storage.SafPackAccessor.fromUri(context, uri)
        val weights = LiveSpeechIn.weightsEntry(accessor)
        val projector = LiveSpeechIn.projectorEntry(accessor)
        val weightsUri = weights?.let { accessor.resolveUri(it.relPath) }
        val projectorUri = projector?.let { accessor.resolveUri(it.relPath) }
        if (weights == null || weightsUri == null || projectorUri == null) {
            reason = "Pack has no readable weights and projector pair for live speech-in"
            return false
        }
        when (llama.ensureResidentFromSaf(context, weightsUri, weights.name, projectorUri)) {
            LlamaEngine.ResidentOutcome.RESIDENT, LlamaEngine.ResidentOutcome.LOADED_NOW -> Unit

            LlamaEngine.ResidentOutcome.FAILED -> {
                reason = llama.lastLoadError ?: "${weights.name} did not load"
                return false
            }
        }
        started = llama.startLiveAsr(Lfm3Family.LIVE_ASR_PROMPT)
        if (!started) {
            reason = llama.liveAsrError().ifBlank {
                "${weights.name} has no streaming audio encoder on this projector"
            }
            Log.e(TAG, "LIVE_ASR_START refused (saf): $reason")
        } else {
            Log.i(TAG, "LIVE_ASR_START saf=${weights.name}")
        }
        return started
    }

    override fun feedPcm(samples: FloatArray): Long {
        if (started) llama.pushLiveAsr(samples)
        return samples.size.toLong()
    }

    override fun getPartial(): String = if (started) llama.pollLiveAsr() else closedText.orEmpty()

    override fun inputFinished() {
        if (!started) return
        // Finish keeps whatever it recognised even when the tail failed; the reason stays in liveAsrError.
        val finalText = llama.finishLiveAsr()
        closedText = finalText
        val stopped = llama.liveAsrError()
        if (stopped.isNotBlank()) {
            reason = stopped
            Log.w(TAG, "LIVE_ASR_TAIL_LOST chars=${finalText.length} reason=$stopped")
        }
        started = false
    }

    /**
     * A new utterance: drop whatever is in flight and open the stream again.
     *
     * Lane 4 calls this right after a successful load as well, which is why it restarts rather than only
     * cancels - cancelling here and leaving nothing running would strand the session the hub just started.
     */
    override fun reset() {
        reason = null
        closedText = null
        if (!started) return
        llama.cancelLiveAsr()
        started = llama.startLiveAsr(Lfm3Family.LIVE_ASR_PROMPT)
    }

    /**
     * Join the native session even when this object never saw it start. The thread is process-global, so a
     * previous owner that was dropped on cancel still has to be joined before the next [load].
     */
    override fun cancel() {
        llama.cancelLiveAsr()
        started = false
        closedText = null
    }

    private companion object {
        const val TAG = "BindXLlama"
    }
}
