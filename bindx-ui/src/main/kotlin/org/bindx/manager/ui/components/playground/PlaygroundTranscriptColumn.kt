package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Shared transcript for the text and vision playgrounds.
 * [userBubble] stays at the call site: vision adds video, attachments, and the fullscreen click.
 * The chat icon and amber tint match [AssistantMessageBubble] so the text path looks the same.
 */
@Composable
internal fun PlaygroundTranscriptColumn(
    messages: List<PlaygroundChatMessage>,
    scrollState: ScrollState,
    streamFollow: NestedScrollConnection,
    followingBottom: State<Boolean>,
    followMaxPx: IntArray,
    assistantModelName: String,
    modalityIcon: ImageVector = Icons.AutoMirrored.Filled.Chat,
    modalityTint: Color = Color(0xFFF59E0B),
    userBubble: @Composable (PlaygroundChatMessage, PlaygroundChatMessage?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(streamFollow)
            .pinFollowGrowth(scrollState, followingBottom, followMaxPx)
            .verticalScrollWithIndicator(scrollState)
            .padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((index, msg) in messages.withIndex()) {
            key(msg.id) {
                if (msg.role == ChatRole.USER) {
                    val reply = messages.getOrNull(index + 1)?.takeIf { it.role == ChatRole.ASSISTANT }
                    userBubble(msg, reply)
                } else {
                    AssistantMessageBubble(
                        text = msg.text,
                        modelName = assistantModelName,
                        thinkingText = msg.thinkingText,
                        isGenerating = msg.isStreaming,
                        isStillThinking = msg.isStillThinking,
                        ttftMs = msg.telemetry?.ttftMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                        tokensPerSec = msg.telemetry?.tokPerSec?.takeIf { msg.showsBubbleFooter() } ?: 0.0,
                        totalTokens = msg.telemetry?.totalTokens?.takeIf { msg.showsBubbleFooter() } ?: 0,
                        durationMs = msg.telemetry?.durationMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                        modalityIcon = modalityIcon,
                        modalityTint = modalityTint,
                        reportAppId = "org.bindx.manager",
                        captionSlot = { PlaygroundTurnCaption(msg) },
                    )
                }
            }
        }
    }
}
