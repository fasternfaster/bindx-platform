package org.bindx.runtime.engine

/**
 * The speech recognizer that owns one Lane 4 session (SPEC STT-05.1).
 *
 * Lane 4 is one streaming recognizer, not several: it admits one session, hands the ring to whichever engine
 * the named pack runs on, and delivers that engine's partials and final transcript. Sherpa-ONNX occupies the
 * slot today, and the GGUF live session (STT-05.2) joins it as the second
 * implementation, chosen by what the pack's own headers declare rather than by a model-name list. A session
 * holds one engine for its whole life; switching mid-utterance is not offered.
 *
 * The surface is deliberately the small one a Lane 4 loop needs: load a folder, feed 16 kHz floats, read the
 * newest partial, close the utterance. Backpressure and the ring belong to the hub, not to the engine.
 */
interface StreamingSttEngine {
    /** Human-readable route label recorded in status and audit logs for this engine. */
    val routeName: String

    /** Load the pack in [modelDir]. False when the folder does not run on this engine; never throws. */
    fun load(modelDir: String): Boolean

    /** Forget the current utterance so the next one starts clean. */
    fun reset()

    /** Append PCM at 16 kHz. Returns the number of samples the engine has buffered. */
    fun feedPcm(samples: FloatArray): Long

    /** Newest text for the utterance in flight, empty before the first partial arrives. */
    fun getPartial(): String

    /** No more audio for this utterance; after this, [getPartial] returns the final transcript. */
    fun inputFinished()

    /**
     * Drop the utterance and do not return until the engine's own thread has stopped.
     * The next session starts only after this returns: a live thread left running refuses the next start.
     */
    fun cancel()

    /**
     * Why this engine will not run, for the refusal before the first partial (SPEC STT-05.2). Null when the
     * engine has nothing to report, which leaves the lane's generic message in place.
     */
    fun failureReason(): String? = null
}
