package org.bindx.runtime.engine

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Daemon-side mirror of worker residency. Hub chrome reads these flags.
 * Idle status does not clear them. TEXT stays on [LifecycleManager].
 */
class WorkerResidencyMirror {
    val stt = AtomicBoolean(false)
    val tts = AtomicBoolean(false)
    val image = AtomicBoolean(false)

    fun mark(kind: String) {
        when (kind.uppercase()) {
            "STT" -> stt.set(true)
            "TTS" -> tts.set(true)
            "IMAGE" -> image.set(true)
        }
    }

    /** TEXT is intentionally a no-op. ALL clears every flag this mirror owns. */
    fun clearKind(kind: String) {
        when (kind.uppercase()) {
            "STT" -> stt.set(false)
            "TTS" -> tts.set(false)
            "IMAGE" -> image.set(false)
            "ALL" -> clear()
        }
    }

    fun clear() {
        stt.set(false)
        tts.set(false)
        image.set(false)
    }
}
