package org.bindx.manager.ui.components.playground

import java.util.UUID
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.runtime.common.attachment.ImageAttachmentMeta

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
    val timestamp: Long = System.currentTimeMillis(),
)
