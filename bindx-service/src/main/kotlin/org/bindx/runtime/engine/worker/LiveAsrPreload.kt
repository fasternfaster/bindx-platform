package org.bindx.runtime.engine.worker

/**
 * Whether a live-ASR start left the audio encoder resident.
 *
 * A streaming pack starts a session; the caller cancels it and the encoder stays on the weights.
 * A pack that hears but does not stream (Gemma) still builds that encoder inside the start, then
 * refuses the session. That refusal means the encoder is resident. Any other refusal is a failure.
 */
internal object LiveAsrPreload {
    fun warmed(started: Boolean, error: String): Boolean = started || error.contains("not a streaming", ignoreCase = true)
}
