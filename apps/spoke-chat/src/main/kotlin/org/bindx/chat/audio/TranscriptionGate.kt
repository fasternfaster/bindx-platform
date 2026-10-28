package org.bindx.chat.audio

/**
 * One ticket per transcription (Sprint 22 Task 15, cancel). [cancel] retires the live ticket, so a result,
 * error or partial that arrives after the user cancelled is dropped instead of reaching the composer.
 * A new transcription opens a new ticket; an old ticket never becomes live again.
 */
class TranscriptionGate {
    private var current = 0L
    private var live = false

    /** Start a transcription and return its ticket. */
    @Synchronized
    fun open(): Long {
        current += 1
        live = true
        return current
    }

    /** Retire the live ticket. Returns true when a transcription was running. */
    @Synchronized
    fun cancel(): Boolean {
        val wasLive = live
        live = false
        current += 1
        return wasLive
    }

    /** True when [ticket] is the live one, so its result may reach the host. */
    @Synchronized
    fun admits(ticket: Long): Boolean = live && ticket == current

    /** True while a transcription holds a live ticket. */
    @Synchronized
    fun isOpen(): Boolean = live

    /** The transcription for [ticket] delivered its result. */
    @Synchronized
    fun close(ticket: Long) {
        if (ticket == current) live = false
    }
}
