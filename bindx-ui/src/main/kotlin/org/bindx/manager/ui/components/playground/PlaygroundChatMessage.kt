package org.bindx.manager.ui.components.playground

import java.util.UUID
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.runtime.common.attachment.ImageAttachmentMeta
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhaseMarks

enum class ChatRole {
    USER,
    ASSISTANT,
    SYSTEM,
}

data class PlaygroundChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val thinkingText: String? = null,
    val isStreaming: Boolean = false,
    val isStillThinking: Boolean = false,
    val telemetry: PlaygroundTelemetry? = null,
    val attachments: List<ImageAttachmentMeta> = emptyList(),
    /** Mic clips the user turn carried, and their total length (user rows). */
    val audioClips: Int = 0,
    val audioMs: Long = 0L,
    /** The video clip the user turn carried, as [PlaygroundVideo.summary] wrote it (user rows). */
    val videoLabel: String? = null,
    /** The clip's URI string and file name, for the thumbnail that opens a player (user rows). */
    val video: Pair<String, String>? = null,
    /** Progress (extractedCount, totalFrames) if video frames are currently decoding. */
    val videoProgress: Pair<Int, Int>? = null,
    /** Load, read and generate marks of this reply (assistant rows). Drives the live phase timers. */
    val phaseMarks: TurnPhaseMarks = TurnPhaseMarks(),
    /**
     * What the runtime reported for this reply (assistant rows). Holds only the prompt read after the read ends,
     * and every phase once the turn finishes.
     */
    val metrics: TurnMetrics? = null,
    val timestamp: Long = System.currentTimeMillis(),
)
