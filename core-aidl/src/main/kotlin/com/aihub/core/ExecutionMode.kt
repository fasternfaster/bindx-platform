package com.aihub.core

object ExecutionMode {
    /**
     * Calling app is in the foreground. If the caller disconnects or is killed,
     * native inference is aborted via Binder DeathRecipient to preserve battery.
     */
    const val INTERACTIVE = "INTERACTIVE"

    /**
     * Asynchronous or background batch job (e.g. background summarization, offline transcription).
     * AI Hub finishes computation in a background foreground-service and caches results.
     */
    const val BACKGROUND_BATCH = "BACKGROUND_BATCH"
}
