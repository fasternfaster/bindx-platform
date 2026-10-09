package org.bindx.chat.viewmodel

import org.bindx.core.Modality

/**
 * Silence is the only cancel (SPOKE-01.8). The text, vision, and image walls
 * stay at these values and are not abort deadlines while liveness is fresh.
 */
internal object SpokeTurnWatch {
    const val TEXT_WALL_MS = 300_000L
    const val VISION_WALL_MS = 120_000L
    const val IMAGE_WALL_MS = 60_000L
    const val TEXT_IDLE_MS = 35_000L
    const val VISION_IDLE_MS = 35_000L

    /** Image silence window already used by the chat turn. Not the 60s wall. */
    const val IMAGE_IDLE_MS = 120_000L

    fun idleTimeoutMs(modality: String): Long =
        if (modality.equals(Modality.TEXT_TO_IMAGE, ignoreCase = true)) IMAGE_IDLE_MS else TEXT_IDLE_MS

    fun describeIdleTimeoutMs(): Long = VISION_IDLE_MS

    fun shouldCancel(silenceMs: Long, idleMs: Long): Boolean = silenceMs >= idleMs

    /** A fresh heartbeat, token, partial, thinking update, or diffusion step outruns the wall. */
    fun outrunsWall(elapsedMs: Long, silenceMs: Long, wallMs: Long, idleMs: Long): Boolean =
        elapsedMs > wallMs && silenceMs < idleMs
}
